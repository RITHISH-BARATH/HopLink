package com.hoplink.domain.routing

import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.MessageStatus

sealed interface ServicePacketCreationResult {
    data class Created(val packet: MeshPacket) : ServicePacketCreationResult
    data class Invalid(val reason: ValidationFailure) : ServicePacketCreationResult
}

/**
 * UI- and transport-independent multi-hop mesh routing engine for HopLink.
 */
class MessageRouter(
    val localNodeId: String,
    private val clock: Clock = Clock.SYSTEM,
    private val packetIdGenerator: PacketIdGenerator = PacketIdGenerator.UUID_V4,
    val seenPacketStore: SeenPacketStore = InMemorySeenPacketStore(),
    val forwardingQueueStore: ForwardingQueueStore = InMemoryForwardingQueueStore(),
    val outboundMessageStore: OutboundMessageStore = InMemoryOutboundMessageStore(),
    @Volatile var neighborFilter: NeighborFilter = NeighborFilter.ALLOW_ALL,
    private val defaultTtl: Int = HopLinkConstants.DEFAULT_TTL,
    private val defaultExpiryWindowMs: Long = HopLinkConstants.DEFAULT_EXPIRY_MS,
    private val defaultRetryIntervalMs: Long = HopLinkConstants.DEFAULT_RETRY_INTERVAL_MS,
    private val defaultMaxRetries: Int = HopLinkConstants.DEFAULT_MAX_RETRIES
) {
    init {
        require(localNodeId.isNotBlank()) { "localNodeId must not be blank" }
        require(defaultTtl in 1..HopLinkConstants.MAX_TTL) {
            "defaultTtl must be in 1..${HopLinkConstants.MAX_TTL}"
        }
    }

    private var relayedCount = 0
    private var droppedDuplicatesCount = 0
    private var ttlExhaustedCount = 0
    private var ackGeneratedCount = 0
    private var ackReturnedCount = 0
    private var blockedByFilterCount = 0

    private val uploadedServicePacketIds = LinkedHashSet<String>()

    @Synchronized
    fun metrics(): RoutingMetrics = RoutingMetrics(
        relayedCount = relayedCount,
        droppedDuplicatesCount = droppedDuplicatesCount,
        ttlExhaustedCount = ttlExhaustedCount,
        ackGeneratedCount = ackGeneratedCount,
        ackReturnedCount = ackReturnedCount,
        blockedByFilterCount = blockedByFilterCount
    )

    /**
     * Originates an ordinary user text message from [localNodeId] to [recipientNodeId].
     */
    @Synchronized
    fun sendTextMessage(
        recipientNodeId: String,
        text: String,
        connectedPeerNodeIds: Set<String>,
        ttl: Int = defaultTtl,
        expiryWindowMs: Long = defaultExpiryWindowMs,
        maxRetries: Int = defaultMaxRetries,
        retryIntervalMs: Long? = null
    ): OutboundSendResult {
        val now = clock.nowMs()
        val packet = MeshPacket(
            packetId = packetIdGenerator.nextId(),
            type = PacketType.TEXT,
            senderNodeId = localNodeId,
            recipientNodeId = recipientNodeId,
            payload = text,
            ackForPacketId = null,
            createdAtMs = now,
            expiresAtMs = now + expiryWindowMs,
            ttl = ttl,
            hopCount = 0,
            lastHopNodeId = localNodeId
        )

        val validation = PacketValidator.validate(packet, now)
        if (validation is PacketValidationResult.Invalid) {
            return OutboundSendResult.Invalid(validation.reason)
        }

        seenPacketStore.markSeen(packet.packetId, packet.expiresAtMs)

        val initialRecord = OutboundMessageRecord(
            packet = packet,
            status = MessageStatus.SENDING,
            attemptCount = 0,
            maxRetries = maxRetries,
            retryIntervalMs = retryIntervalMs ?: defaultRetryIntervalMs,
            lastAttemptAtMs = null,
            sentToPeerNodeIds = emptySet(),
            useSteppedBackoff = (retryIntervalMs == null)
        )
        outboundMessageStore.saveNew(initialRecord)

        return dispatchStoredOutboundLocked(packet, connectedPeerNodeIds, now)
    }

    /**
     * Creates and registers an outbound `PacketType.SOS` packet addressed to a `service:`
     * contact (`hopCount = 0`, `hopPath = listOf(senderDisplayName)`).
     *
     * Separating creation from mesh dispatch allows `MeshMessagingEngine` to attempt
     * direct online gateway upload first (Stage 1) and fall back to [dispatchServicePacketToMesh]
     * only if offline or if upload fails.
     */
    @Synchronized
    fun createServicePacket(
        recipientServiceId: String,
        text: String,
        senderDisplayName: String,
        ttl: Int = defaultTtl,
        expiryWindowMs: Long = defaultExpiryWindowMs,
        maxRetries: Int = defaultMaxRetries,
        retryIntervalMs: Long? = null
    ): ServicePacketCreationResult {
        val now = clock.nowMs()
        val cleanName = sanitizeDisplayName(senderDisplayName)
        val packet = MeshPacket(
            packetId = packetIdGenerator.nextId(),
            type = PacketType.SOS,
            senderNodeId = localNodeId,
            recipientNodeId = recipientServiceId,
            payload = text,
            ackForPacketId = null,
            createdAtMs = now,
            expiresAtMs = now + expiryWindowMs,
            ttl = ttl,
            hopCount = 0,
            lastHopNodeId = localNodeId,
            hopPath = listOf(cleanName)
        )

        val validation = PacketValidator.validate(packet, now)
        if (validation is PacketValidationResult.Invalid) {
            return ServicePacketCreationResult.Invalid(validation.reason)
        }

        seenPacketStore.markSeen(packet.packetId, packet.expiresAtMs)
        outboundMessageStore.saveNew(
            OutboundMessageRecord(
                packet = packet,
                status = MessageStatus.SENDING,
                attemptCount = 0,
                maxRetries = maxRetries,
                retryIntervalMs = retryIntervalMs ?: defaultRetryIntervalMs,
                lastAttemptAtMs = null,
                sentToPeerNodeIds = emptySet(),
                useSteppedBackoff = (retryIntervalMs == null)
            )
        )
        return ServicePacketCreationResult.Created(packet)
    }

    /**
     * Marks a locally created `SOS` packet [MessageStatus.DELIVERED] after a successful
     * Stage 1 direct internet gateway upload (`hopCount = 0`), without flooding Bluetooth.
     */
    @Synchronized
    fun markDirectGatewayDelivered(packetId: String): OutboundMessageRecord? {
        val now = clock.nowMs()
        val updated = outboundMessageStore.markDirectGatewayDelivered(packetId, now) ?: return null
        ackReturnedCount++
        forwardingQueueStore.remove(packetId)
        return updated
    }

    /**
     * Dispatches a previously created `SOS` packet onto the offline Bluetooth/Wi-Fi mesh.
     */
    @Synchronized
    fun dispatchServicePacketToMesh(
        packetId: String,
        connectedPeerNodeIds: Set<String>
    ): OutboundSendResult {
        val now = clock.nowMs()
        val record = outboundMessageStore.get(packetId)
            ?: return OutboundSendResult.Invalid(ValidationFailure.INVALID_PACKET_ID)
        return dispatchStoredOutboundLocked(record.packet, connectedPeerNodeIds, now)
    }

    private fun dispatchStoredOutboundLocked(
        packet: MeshPacket,
        connectedPeerNodeIds: Set<String>,
        nowMs: Long
    ): OutboundSendResult {
        val targetPeers = MessageForwarder.selectTargetPeers(
            localNodeId = localNodeId,
            packet = packet,
            connectedPeerNodeIds = connectedPeerNodeIds,
            excludedNodeIds = setOf(localNodeId),
            neighborFilter = neighborFilter
        )

        if (targetPeers.isEmpty()) {
            return OutboundSendResult.QueuedOffline(
                packet = packet,
                status = MessageStatus.SENDING
            )
        }

        val updated = outboundMessageStore.markTransmitted(packet.packetId, targetPeers, nowMs)
        val status = updated?.status ?: MessageStatus.SENT_TO_PEER

        if (packet.recipientNodeId !in targetPeers) {
            forwardingQueueStore.upsert(
                QueuedRelayEntry(
                    packet = packet,
                    excludedNodeIds = setOf(localNodeId),
                    sentToNodeIds = targetPeers,
                    queuedAtMs = nowMs
                )
            )
        }

        val commands = targetPeers.map { peerId -> TransmitCommand(peerId, packet) }
        return OutboundSendResult.Dispatched(
            packet = packet,
            status = status,
            commands = commands
        )
    }

    /**
     * Originates a TTL-bounded, deduplicated [PacketType.PEER_ANNOUNCE] packet.
     */
    @Synchronized
    fun createPeerAnnounce(
        displayName: String,
        connectedPeerNodeIds: Set<String>,
        ttl: Int = defaultTtl,
        expiryWindowMs: Long = HopLinkConstants.DEFAULT_ANNOUNCE_EXPIRY_MS
    ): OutboundSendResult {
        val now = clock.nowMs()
        val sanitizedName = sanitizeDisplayName(displayName)

        val packet = MeshPacket(
            packetId = packetIdGenerator.nextId(),
            type = PacketType.PEER_ANNOUNCE,
            senderNodeId = localNodeId,
            recipientNodeId = HopLinkConstants.BROADCAST_NODE_ID,
            payload = sanitizedName,
            ackForPacketId = null,
            createdAtMs = now,
            expiresAtMs = now + expiryWindowMs,
            ttl = ttl,
            hopCount = 0,
            lastHopNodeId = localNodeId
        )

        val validation = PacketValidator.validate(packet, now)
        if (validation is PacketValidationResult.Invalid) {
            return OutboundSendResult.Invalid(validation.reason)
        }

        seenPacketStore.markSeen(packet.packetId, packet.expiresAtMs)

        val targetPeers = MessageForwarder.selectTargetPeers(
            localNodeId = localNodeId,
            packet = packet,
            connectedPeerNodeIds = connectedPeerNodeIds,
            excludedNodeIds = setOf(localNodeId),
            neighborFilter = neighborFilter
        )

        if (targetPeers.isEmpty()) {
            return OutboundSendResult.QueuedOffline(
                packet = packet,
                status = MessageStatus.SENDING
            )
        }

        val commands = targetPeers.map { peerId -> TransmitCommand(peerId, packet) }
        return OutboundSendResult.Dispatched(
            packet = packet,
            status = MessageStatus.SENT_TO_PEER,
            commands = commands
        )
    }

    /**
     * Entry point for raw UTF-8 JSON bytes received from Nearby Connections `Payload.BYTES`.
     */
    @Synchronized
    fun onRawPacketReceived(
        fromPeerNodeId: String,
        rawBytes: ByteArray,
        connectedPeerNodeIds: Set<String>
    ): RouteDecision {
        val now = clock.nowMs()
        return when (val decoded = PacketSerializer.decodeAndValidate(rawBytes, now)) {
            is PacketDecodeResult.Failure -> {
                if (decoded.reason == ValidationFailure.TTL_EXHAUSTED) {
                    ttlExhaustedCount++
                }
                RouteDecision.DroppedInvalid(decoded.reason)
            }
            is PacketDecodeResult.Success -> onPacketReceived(
                fromPeerNodeId = fromPeerNodeId,
                packet = decoded.packet,
                connectedPeerNodeIds = connectedPeerNodeIds
            )
        }
    }

    /**
     * Processes a decoded [MeshPacket] received from directly connected neighbor [fromPeerNodeId].
     */
    @Synchronized
    fun onPacketReceived(
        fromPeerNodeId: String,
        packet: MeshPacket,
        connectedPeerNodeIds: Set<String>
    ): RouteDecision {
        val now = clock.nowMs()

        if (fromPeerNodeId.isBlank() || fromPeerNodeId == localNodeId) {
            return RouteDecision.Dropped(packet.packetId, DropReason.INVALID_SOURCE_PEER)
        }
        if (!neighborFilter.canCommunicate(localNodeId, fromPeerNodeId)) {
            blockedByFilterCount++
            return RouteDecision.Dropped(packet.packetId, DropReason.BLOCKED_BY_NEIGHBOR_FILTER)
        }

        val validation = PacketValidator.validate(packet, now)
        if (validation is PacketValidationResult.Invalid) {
            if (validation.reason == ValidationFailure.TTL_EXHAUSTED) {
                ttlExhaustedCount++
            }
            return RouteDecision.DroppedInvalid(validation.reason, packetId = packet.packetId)
        }

        if (packet.senderNodeId == localNodeId) {
            return RouteDecision.Dropped(packet.packetId, DropReason.LOOP_OWN_PACKET)
        }

        if (seenPacketStore.hasSeen(packet.packetId, now)) {
            // Destination re-ACK: if a duplicate TEXT arrives for THIS node, do NOT deliver a
            // duplicate chat message, but emit a fresh return ACK so lost ACKs recover cleanly.
            if (packet.type == PacketType.TEXT && packet.recipientNodeId == localNodeId) {
                val reAck = handleLocalTextDelivery(fromPeerNodeId, packet, connectedPeerNodeIds, now)
                return RouteDecision.DuplicateTextReAcked(
                    packet = packet,
                    generatedAck = reAck.generatedAck,
                    ackCommands = reAck.ackCommands
                )
            }
            // Gateway re-ACK: if this online gateway already uploaded this SOS packet, do NOT
            // re-upload it, but emit a fresh return ACK back to packet.senderNodeId.
            if (packet.type == PacketType.SOS && packet.packetId in uploadedServicePacketIds) {
                val reAck = handleLocalTextDelivery(fromPeerNodeId, packet, connectedPeerNodeIds, now)
                return RouteDecision.DuplicateServiceReAcked(
                    packet = packet,
                    generatedAck = reAck.generatedAck,
                    ackCommands = reAck.ackCommands
                )
            }

            droppedDuplicatesCount++
            return RouteDecision.Dropped(packet.packetId, DropReason.DUPLICATE)
        }

        // Multi-hop PEER_ANNOUNCE discovery packet
        if (packet.type == PacketType.PEER_ANNOUNCE) {
            return handlePeerAnnounce(fromPeerNodeId, packet, connectedPeerNodeIds, now)
        }

        // Service contact SOS packet -> hand off to engine for gateway check / offline relay
        if (packet.type == PacketType.SOS) {
            seenPacketStore.markSeen(packet.packetId, packet.expiresAtMs)
            return RouteDecision.ServicePacketReceived(
                packet = packet,
                fromPeerNodeId = fromPeerNodeId
            )
        }

        if (packet.type == PacketType.ACK && packet.ackForPacketId != null) {
            forwardingQueueStore.remove(packet.ackForPacketId)
        }

        // Addressed to THIS node
        if (packet.recipientNodeId == localNodeId) {
            return when (packet.type) {
                PacketType.TEXT -> {
                    seenPacketStore.markSeen(packet.packetId, packet.expiresAtMs)
                    handleLocalTextDelivery(fromPeerNodeId, packet, connectedPeerNodeIds, now)
                }

                PacketType.ACK -> handleLocalAckDelivery(packet, now)

                PacketType.RELAYED -> handleLocalRelayNotice(fromPeerNodeId, packet)

                PacketType.PEER_ANNOUNCE ->
                    handlePeerAnnounce(fromPeerNodeId, packet, connectedPeerNodeIds, now)

                PacketType.SOS ->
                    RouteDecision.ServicePacketReceived(packet, fromPeerNodeId)
            }
        }

        if (packet.type == PacketType.RELAYED) {
            ttlExhaustedCount++
            return RouteDecision.Dropped(packet.packetId, DropReason.TTL_EXHAUSTED)
        }

        // Intermediate multi-hop forwarding for regular packets
        seenPacketStore.markSeen(packet.packetId, packet.expiresAtMs)
        return forwardAcrossMeshLocked(
            fromPeerNodeId = fromPeerNodeId,
            packet = packet,
            localDisplayName = null,
            connectedPeerNodeIds = connectedPeerNodeIds,
            nowMs = now
        )
    }

    /**
     * Generates a genuine return `ACK` packet addressed back to `servicePacket.senderNodeId`
     * after this node successfully uploads [servicePacket] to the internet gateway (`HTTP 2xx`).
     */
    @Synchronized
    fun createGatewayAckForServicePacket(
        servicePacket: MeshPacket,
        connectedPeerNodeIds: Set<String>
    ): RouteDecision.DeliveredText {
        val now = clock.nowMs()
        if (uploadedServicePacketIds.size >= HopLinkConstants.MAX_FORWARD_QUEUE_SIZE) {
            uploadedServicePacketIds.firstOrNull()?.let { uploadedServicePacketIds.remove(it) }
        }
        uploadedServicePacketIds.add(servicePacket.packetId)
        forwardingQueueStore.remove(servicePacket.packetId)
        return handleLocalTextDelivery(
            fromPeerNodeId = servicePacket.lastHopNodeId,
            incomingText = servicePacket,
            connectedPeerNodeIds = connectedPeerNodeIds,
            nowMs = now
        )
    }

    /**
     * Relays an incoming `PacketType.SOS` packet across the offline mesh when this node
     * is offline (or when gateway upload failed), appending [localDisplayName] to `hopPath`.
     */
    @Synchronized
    fun forwardServicePacketOffline(
        fromPeerNodeId: String,
        packet: MeshPacket,
        localDisplayName: String,
        connectedPeerNodeIds: Set<String>
    ): RouteDecision {
        val now = clock.nowMs()
        return forwardAcrossMeshLocked(
            fromPeerNodeId = fromPeerNodeId,
            packet = packet,
            localDisplayName = localDisplayName,
            connectedPeerNodeIds = connectedPeerNodeIds,
            nowMs = now
        )
    }

    private fun forwardAcrossMeshLocked(
        fromPeerNodeId: String,
        packet: MeshPacket,
        localDisplayName: String?,
        connectedPeerNodeIds: Set<String>,
        nowMs: Long
    ): RouteDecision {
        if (!MessageForwarder.canForward(packet)) {
            ttlExhaustedCount++
            return RouteDecision.Dropped(packet.packetId, DropReason.TTL_EXHAUSTED)
        }

        val forwardedPacket = MessageForwarder.prepareForwardedPacket(
            packet = packet,
            localNodeId = localNodeId,
            localDisplayName = localDisplayName
        )
        val excludedPeers = setOf(
            localNodeId,
            fromPeerNodeId,
            packet.senderNodeId,
            packet.lastHopNodeId
        )

        val targetPeers = MessageForwarder.selectTargetPeers(
            localNodeId = localNodeId,
            packet = forwardedPacket,
            connectedPeerNodeIds = connectedPeerNodeIds,
            excludedNodeIds = excludedPeers,
            neighborFilter = neighborFilter
        )

        if (targetPeers.isEmpty()) {
            forwardingQueueStore.upsert(
                QueuedRelayEntry(
                    packet = forwardedPacket,
                    excludedNodeIds = excludedPeers,
                    sentToNodeIds = emptySet(),
                    queuedAtMs = nowMs
                )
            )
            return RouteDecision.StoredForLaterForwarding(forwardedPacket)
        }

        if (forwardedPacket.recipientNodeId !in targetPeers) {
            forwardingQueueStore.upsert(
                QueuedRelayEntry(
                    packet = forwardedPacket,
                    excludedNodeIds = excludedPeers,
                    sentToNodeIds = targetPeers,
                    queuedAtMs = nowMs
                )
            )
        }

        relayedCount++

        val isRelayableUserMsg = packet.type == PacketType.TEXT || packet.type == PacketType.SOS
        val relayNoticeCommand = if (
            isRelayableUserMsg &&
            fromPeerNodeId == packet.senderNodeId &&
            fromPeerNodeId in connectedPeerNodeIds &&
            neighborFilter.canCommunicate(localNodeId, fromPeerNodeId)
        ) {
            val noticePacket = MeshPacket(
                packetId = packetIdGenerator.nextId(),
                type = PacketType.RELAYED,
                senderNodeId = localNodeId,
                recipientNodeId = packet.senderNodeId,
                payload = "",
                ackForPacketId = packet.packetId,
                createdAtMs = nowMs,
                expiresAtMs = minOf(packet.expiresAtMs, nowMs + 60_000L),
                ttl = 1,
                hopCount = 0,
                lastHopNodeId = localNodeId
            )
            seenPacketStore.markSeen(noticePacket.packetId, noticePacket.expiresAtMs)
            TransmitCommand(targetPeerNodeId = fromPeerNodeId, packet = noticePacket)
        } else {
            null
        }

        val commands = targetPeers.map { peerId -> TransmitCommand(peerId, forwardedPacket) }
        return RouteDecision.Forwarded(
            forwardedPacket = forwardedPacket,
            commands = commands,
            relayNoticeCommand = relayNoticeCommand
        )
    }

    private fun handlePeerAnnounce(
        fromPeerNodeId: String,
        packet: MeshPacket,
        connectedPeerNodeIds: Set<String>,
        nowMs: Long
    ): RouteDecision.PeerAnnounced {
        seenPacketStore.markSeen(packet.packetId, packet.expiresAtMs)

        if (!MessageForwarder.canForward(packet)) {
            return RouteDecision.PeerAnnounced(
                receivedPacket = packet,
                forwardCommands = emptyList()
            )
        }

        val forwarded = MessageForwarder.prepareForwardedPacket(packet, localNodeId)
        val excludedPeers = setOf(
            localNodeId,
            fromPeerNodeId,
            packet.senderNodeId,
            packet.lastHopNodeId
        )
        val targetPeers = MessageForwarder.selectTargetPeers(
            localNodeId = localNodeId,
            packet = forwarded,
            connectedPeerNodeIds = connectedPeerNodeIds,
            excludedNodeIds = excludedPeers,
            neighborFilter = neighborFilter
        )

        forwardingQueueStore.upsert(
            QueuedRelayEntry(
                packet = forwarded,
                excludedNodeIds = excludedPeers,
                sentToNodeIds = targetPeers,
                queuedAtMs = nowMs
            )
        )

        if (targetPeers.isNotEmpty()) {
            relayedCount++
        }

        val forwardCommands = targetPeers.map { peerId -> TransmitCommand(peerId, forwarded) }
        return RouteDecision.PeerAnnounced(
            receivedPacket = packet,
            forwardCommands = forwardCommands
        )
    }

    private fun handleLocalTextDelivery(
        fromPeerNodeId: String?,
        incomingText: MeshPacket,
        connectedPeerNodeIds: Set<String>,
        nowMs: Long
    ): RouteDecision.DeliveredText {
        val ackPacket = MeshPacket(
            packetId = packetIdGenerator.nextId(),
            type = PacketType.ACK,
            senderNodeId = localNodeId,
            recipientNodeId = incomingText.senderNodeId,
            payload = "",
            ackForPacketId = incomingText.packetId,
            createdAtMs = nowMs,
            expiresAtMs = nowMs + defaultExpiryWindowMs,
            ttl = defaultTtl,
            hopCount = 0,
            lastHopNodeId = localNodeId
        )
        ackGeneratedCount++
        seenPacketStore.markSeen(ackPacket.packetId, ackPacket.expiresAtMs)

        val baseTargets = MessageForwarder.selectTargetPeers(
            localNodeId = localNodeId,
            packet = ackPacket,
            connectedPeerNodeIds = connectedPeerNodeIds,
            excludedNodeIds = setOf(localNodeId),
            neighborFilter = neighborFilter
        )
        // Always include the proven live incoming neighbor so ACKs still return over
        // healthy multi-hop paths even if the sender still appears as a zombie direct peer.
        val ackTargets = if (
            !fromPeerNodeId.isNullOrBlank() &&
            fromPeerNodeId != localNodeId &&
            fromPeerNodeId in connectedPeerNodeIds &&
            neighborFilter.canCommunicate(localNodeId, fromPeerNodeId)
        ) {
            baseTargets + fromPeerNodeId
        } else {
            baseTargets
        }

        if (ackTargets.isEmpty() || ackPacket.recipientNodeId !in ackTargets) {
            forwardingQueueStore.upsert(
                QueuedRelayEntry(
                    packet = ackPacket,
                    excludedNodeIds = setOf(localNodeId),
                    sentToNodeIds = ackTargets,
                    queuedAtMs = nowMs
                )
            )
        }

        val ackCommands = ackTargets.map { peerId -> TransmitCommand(peerId, ackPacket) }
        return RouteDecision.DeliveredText(
            packet = incomingText,
            generatedAck = ackPacket,
            ackCommands = ackCommands
        )
    }

    private fun handleLocalAckDelivery(
        ackPacket: MeshPacket,
        nowMs: Long
    ): RouteDecision {
        val originalPacketId = ackPacket.ackForPacketId
            ?: return RouteDecision.DroppedInvalid(
                ValidationFailure.MISSING_ACK_REFERENCE,
                packetId = ackPacket.packetId
            )

        val updatedRecord = outboundMessageStore.markDelivered(
            packetId = originalPacketId,
            ackPacket = ackPacket,
            nowMs = nowMs
        ) ?: return RouteDecision.Dropped(
            packetId = ackPacket.packetId,
            reason = DropReason.UNMATCHED_OR_SPOOFED_ACK
        )

        ackReturnedCount++
        seenPacketStore.markSeen(ackPacket.packetId, ackPacket.expiresAtMs)
        forwardingQueueStore.remove(originalPacketId)

        return RouteDecision.DeliveredAck(
            ackPacket = ackPacket,
            updatedOutbound = updatedRecord
        )
    }

    private fun handleLocalRelayNotice(
        fromPeerNodeId: String,
        noticePacket: MeshPacket
    ): RouteDecision {
        val originalPacketId = noticePacket.ackForPacketId
            ?: return RouteDecision.DroppedInvalid(
                ValidationFailure.MISSING_ACK_REFERENCE,
                packetId = noticePacket.packetId
            )

        if (fromPeerNodeId != noticePacket.senderNodeId) {
            return RouteDecision.Dropped(
                packetId = noticePacket.packetId,
                reason = DropReason.UNMATCHED_OR_SPOOFED_ACK
            )
        }

        val existing = outboundMessageStore.get(originalPacketId)
            ?: return RouteDecision.Dropped(
                packetId = noticePacket.packetId,
                reason = DropReason.UNMATCHED_OR_SPOOFED_ACK
            )

        seenPacketStore.markSeen(noticePacket.packetId, noticePacket.expiresAtMs)
        val updated = outboundMessageStore.markRelayed(originalPacketId) ?: existing
        return RouteDecision.DeliveredRelayNotice(
            noticePacket = noticePacket,
            updatedOutbound = updated
        )
    }

    @Synchronized
    fun onPeerConnected(
        peerNodeId: String,
        connectedPeerNodeIds: Set<String>
    ): List<TransmitCommand> {
        val now = clock.nowMs()
        purgeExpired()

        if (peerNodeId.isBlank() || peerNodeId == localNodeId) {
            return emptyList()
        }
        if (!neighborFilter.canCommunicate(localNodeId, peerNodeId)) {
            return emptyList()
        }

        val commands = LinkedHashMap<Pair<String, String>, TransmitCommand>()

        for (record in outboundMessageStore.getAll()) {
            if (record.status == MessageStatus.SENDING && now < record.packet.expiresAtMs) {
                val targets = MessageForwarder.selectTargetPeers(
                    localNodeId = localNodeId,
                    packet = record.packet,
                    connectedPeerNodeIds = connectedPeerNodeIds,
                    excludedNodeIds = setOf(localNodeId),
                    neighborFilter = neighborFilter
                )
                if (targets.isNotEmpty()) {
                    outboundMessageStore.markTransmitted(record.packet.packetId, targets, now)
                    if (record.packet.recipientNodeId !in targets) {
                        forwardingQueueStore.upsert(
                            QueuedRelayEntry(
                                packet = record.packet,
                                excludedNodeIds = setOf(localNodeId),
                                sentToNodeIds = targets,
                                queuedAtMs = now
                            )
                        )
                    }
                    for (target in targets) {
                        commands[target to record.packet.packetId] =
                            TransmitCommand(target, record.packet)
                    }
                }
            }
        }

        val pendingRelays = forwardingQueueStore.getPendingForPeer(peerNodeId, now)
        for (entry in pendingRelays) {
            commands[peerNodeId to entry.packet.packetId] =
                TransmitCommand(peerNodeId, entry.packet)

            if (entry.packet.recipientNodeId == peerNodeId) {
                forwardingQueueStore.remove(entry.packet.packetId)
            } else {
                forwardingQueueStore.recordSentToPeers(entry.packet.packetId, setOf(peerNodeId))
            }
        }

        return commands.values.toList()
    }

    @Synchronized
    fun processRetriesAndExpiry(connectedPeerNodeIds: Set<String>): RetrySweepResult {
        val now = clock.nowMs()
        val cleanup = purgeExpired()

        val retryCommands = mutableListOf<TransmitCommand>()
        val newlyFailed = mutableListOf<OutboundMessageRecord>()

        for (record in outboundMessageStore.getAll()) {
            if (record.isTerminal) continue

            val lastAttempt = record.lastAttemptAtMs
            val requiredDelayMs = record.nextRetryDelayMs()
            val intervalElapsed = lastAttempt == null || (now - lastAttempt) >= requiredDelayMs
            if (!intervalElapsed) continue

            if (record.attemptCount >= record.maxRetries) {
                val failed = outboundMessageStore.markFailed(record.packet.packetId)
                if (failed != null) {
                    newlyFailed.add(failed)
                }
                forwardingQueueStore.remove(record.packet.packetId)
                continue
            }

            // Direct-Link Failover: on any retry (attemptCount >= 1), flood to ALL connected
            // neighbors so alternate relays route around unstable medium-range direct links.
            val isFailoverRetry = record.attemptCount >= 1
            val targets = MessageForwarder.selectTargetPeers(
                localNodeId = localNodeId,
                packet = record.packet,
                connectedPeerNodeIds = connectedPeerNodeIds,
                excludedNodeIds = setOf(localNodeId),
                neighborFilter = neighborFilter,
                floodAllEligible = isFailoverRetry
            )
            if (targets.isNotEmpty()) {
                outboundMessageStore.markTransmitted(record.packet.packetId, targets, now)
                for (target in targets) {
                    retryCommands.add(TransmitCommand(target, record.packet))
                }
            }
        }

        return RetrySweepResult(
            retryCommands = retryCommands,
            newlyFailedMessages = newlyFailed,
            newlyExpiredMessages = cleanup.expiredOutboundMessages
        )
    }

    @Synchronized
    fun onTransmissionFailed(
        packetId: String,
        failedPeerNodeId: String
    ): OutboundMessageRecord? {
        forwardingQueueStore.removeSentToPeer(packetId, failedPeerNodeId)
        val updated = outboundMessageStore.revertPeerTransmissionFailure(packetId, failedPeerNodeId)
        if (updated?.status == MessageStatus.FAILED) {
            forwardingQueueStore.remove(packetId)
        }
        return updated
    }

    @Synchronized
    fun purgeExpired(): ExpiryCleanupSummary {
        val now = clock.nowMs()
        val expiredOutbound = outboundMessageStore.markExpiredSweep(now)
        for (expired in expiredOutbound) {
            forwardingQueueStore.remove(expired.packet.packetId)
        }
        val purgedSeen = seenPacketStore.purgeExpired(now)
        val purgedForward = forwardingQueueStore.purgeExpired(now)
        return ExpiryCleanupSummary(
            expiredOutboundMessages = expiredOutbound,
            purgedSeenPacketCount = purgedSeen,
            purgedForwardQueueCount = purgedForward
        )
    }

    private fun sanitizeDisplayName(raw: String): String {
        return raw
            .filter { ch -> ch >= ' ' && ch != '\u007f' }
            .trim()
            .take(HopLinkConstants.MAX_DISPLAY_NAME_LENGTH)
            .ifEmpty { localNodeId.take(8) }
    }
}
