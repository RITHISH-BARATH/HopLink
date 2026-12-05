package com.hoplink.domain.routing

import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.MessageStatus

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
        retryIntervalMs: Long = defaultRetryIntervalMs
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
            retryIntervalMs = retryIntervalMs,
            lastAttemptAtMs = null,
            sentToPeerNodeIds = emptySet()
        )
        outboundMessageStore.saveNew(initialRecord)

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

        val updated = outboundMessageStore.markTransmitted(packet.packetId, targetPeers, now)
        val status = updated?.status ?: MessageStatus.SENT_TO_PEER

        if (recipientNodeId !in targetPeers) {
            forwardingQueueStore.upsert(
                QueuedRelayEntry(
                    packet = packet,
                    excludedNodeIds = setOf(localNodeId),
                    sentToNodeIds = targetPeers,
                    queuedAtMs = now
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
     * Originates a TTL-bounded, deduplicated [PacketType.PEER_ANNOUNCE] packet so peers
     * multiple hops away learn this node's `nodeId`, `displayName`, and hop distance.
     */
    @Synchronized
    fun createPeerAnnounce(
        displayName: String,
        connectedPeerNodeIds: Set<String>,
        ttl: Int = defaultTtl,
        expiryWindowMs: Long = HopLinkConstants.DEFAULT_ANNOUNCE_EXPIRY_MS
    ): OutboundSendResult {
        val now = clock.nowMs()
        val sanitizedName = displayName
            .filter { ch -> ch >= ' ' && ch != '\u007f' }
            .trim()
            .take(HopLinkConstants.MAX_DISPLAY_NAME_LENGTH)
            .ifEmpty { localNodeId.take(8) }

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
            droppedDuplicatesCount++
            return RouteDecision.Dropped(packet.packetId, DropReason.DUPLICATE)
        }

        // Case 0: Multi-hop PEER_ANNOUNCE discovery packet
        if (packet.type == PacketType.PEER_ANNOUNCE) {
            return handlePeerAnnounce(fromPeerNodeId, packet, connectedPeerNodeIds, now)
        }

        if (packet.type == PacketType.ACK && packet.ackForPacketId != null) {
            forwardingQueueStore.remove(packet.ackForPacketId)
        }

        // Case 1: Addressed to THIS node
        if (packet.recipientNodeId == localNodeId) {
            return when (packet.type) {
                PacketType.TEXT -> {
                    seenPacketStore.markSeen(packet.packetId, packet.expiresAtMs)
                    handleLocalTextDelivery(packet, connectedPeerNodeIds, now)
                }

                PacketType.ACK -> {
                    handleLocalAckDelivery(packet, now)
                }

                PacketType.RELAYED -> {
                    handleLocalRelayNotice(fromPeerNodeId, packet)
                }

                PacketType.PEER_ANNOUNCE -> {
                    // Unreachable because PEER_ANNOUNCE is handled in Case 0 above.
                    handlePeerAnnounce(fromPeerNodeId, packet, connectedPeerNodeIds, now)
                }
            }
        }

        // 1-hop RELAYED notices must never be forwarded across multiple hops.
        if (packet.type == PacketType.RELAYED) {
            ttlExhaustedCount++
            return RouteDecision.Dropped(packet.packetId, DropReason.TTL_EXHAUSTED)
        }

        // Case 2: Addressed to ANOTHER node -> intermediate multi-hop forwarding
        seenPacketStore.markSeen(packet.packetId, packet.expiresAtMs)

        if (!MessageForwarder.canForward(packet)) {
            ttlExhaustedCount++
            return RouteDecision.Dropped(packet.packetId, DropReason.TTL_EXHAUSTED)
        }

        val forwardedPacket = MessageForwarder.prepareForwardedPacket(packet, localNodeId)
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
                    queuedAtMs = now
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
                    queuedAtMs = now
                )
            )
        }

        relayedCount++

        // If we are relaying a TEXT packet received directly from its original sender,
        // prepare a lightweight 1-hop RELAYED receipt back to the sender so its UI can
        // honestly transition from SENT_TO_PEER -> RELAYED (still awaiting final recipient ACK).
        val relayNoticeCommand = if (
            packet.type == PacketType.TEXT &&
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
                createdAtMs = now,
                expiresAtMs = minOf(packet.expiresAtMs, now + 60_000L),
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

        // Cache active announce in store-and-forward so late-joining neighbors learn mesh peers too.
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

        val ackTargets = MessageForwarder.selectTargetPeers(
            localNodeId = localNodeId,
            packet = ackPacket,
            connectedPeerNodeIds = connectedPeerNodeIds,
            excludedNodeIds = setOf(localNodeId),
            neighborFilter = neighborFilter
        )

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

    /**
     * Store-and-forward trigger called whenever a peer finishes connecting and authenticating.
     */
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

        // 1. Flush offline-queued outbound messages (status == SENDING)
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

        // 2. Flush buffered relay / ACK / PEER_ANNOUNCE packets eligible for this newly connected peer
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

    /**
     * Periodic maintenance sweep for outbound message retries and packet expiry transitions.
     */
    @Synchronized
    fun processRetriesAndExpiry(connectedPeerNodeIds: Set<String>): RetrySweepResult {
        val now = clock.nowMs()
        val cleanup = purgeExpired()

        val retryCommands = mutableListOf<TransmitCommand>()
        val newlyFailed = mutableListOf<OutboundMessageRecord>()

        for (record in outboundMessageStore.getAll()) {
            if (record.isTerminal) continue

            val lastAttempt = record.lastAttemptAtMs
            val intervalElapsed = lastAttempt == null || (now - lastAttempt) >= record.retryIntervalMs
            if (!intervalElapsed) continue

            if (record.attemptCount >= record.maxRetries) {
                val failed = outboundMessageStore.markFailed(record.packet.packetId)
                if (failed != null) {
                    newlyFailed.add(failed)
                }
                forwardingQueueStore.remove(record.packet.packetId)
                continue
            }

            val targets = MessageForwarder.selectTargetPeers(
                localNodeId = localNodeId,
                packet = record.packet,
                connectedPeerNodeIds = connectedPeerNodeIds,
                excludedNodeIds = setOf(localNodeId),
                neighborFilter = neighborFilter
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

    /**
     * Records that a radio-level `sendBytes` attempt for [packetId] to [failedPeerNodeId]
     * failed before delivery to that neighbor, allowing store-and-forward / retries to
     * re-attempt or marking [MessageStatus.FAILED] if retries are exhausted.
     */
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

    /**
     * Purges expired entries across seen-packet history, store-and-forward queue, and
     * active outbound messages.
     */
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
}
