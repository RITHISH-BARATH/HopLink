package com.hoplink.domain.routing

import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.MessageStatus

/**
 * UI- and transport-independent multi-hop mesh routing engine for HopLink.
 *
 * Responsibilities:
 * - Creates validated `TEXT` packets with unique `packetId`s.
 * - Validates all incoming packets (size, fields, timestamps, clock skew, expiry, TTL).
 * - Deduplicates packets via [SeenPacketStore] and prevents loops (never forwards back
 *   to the incoming peer, original sender, or previous hop).
 * - Delivers local `TEXT` messages and automatically generates genuine end-to-end `ACK`
 *   packets ONLY when `recipientNodeId == localNodeId`.
 * - Verifies incoming `ACK` packets against [OutboundMessageStore] before marking a
 *   message [MessageStatus.DELIVERED].
 * - Decrements `ttl` and increments `hopCount` on every intermediate relay hop.
 * - Supports store-and-forward via [ForwardingQueueStore] and [OutboundMessageStore]
 *   when peers connect later, plus deterministic retry and expiry sweeps.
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

        // Record our own packetId as seen so echoed copies are dropped immediately.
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

        // If we could not hand directly to the final recipient, also keep in forwarding queue
        // so any newly connecting neighbor before ACK/expiry can relay it too.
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
            is PacketDecodeResult.Failure -> RouteDecision.DroppedInvalid(decoded.reason)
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
            return RouteDecision.Dropped(packet.packetId, DropReason.BLOCKED_BY_NEIGHBOR_FILTER)
        }

        val validation = PacketValidator.validate(packet, now)
        if (validation is PacketValidationResult.Invalid) {
            return RouteDecision.DroppedInvalid(validation.reason, packetId = packet.packetId)
        }

        if (packet.senderNodeId == localNodeId) {
            return RouteDecision.Dropped(packet.packetId, DropReason.LOOP_OWN_PACKET)
        }

        if (seenPacketStore.hasSeen(packet.packetId, now)) {
            return RouteDecision.Dropped(packet.packetId, DropReason.DUPLICATE)
        }

        // If an ACK transits or arrives for an earlier TEXT packet, that TEXT packet no longer
        // needs to sit in any store-and-forward queue on this node.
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
            }
        }

        // Case 2: Addressed to ANOTHER node -> intermediate multi-hop forwarding
        seenPacketStore.markSeen(packet.packetId, packet.expiresAtMs)

        if (!MessageForwarder.canForward(packet)) {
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

        val commands = targetPeers.map { peerId -> TransmitCommand(peerId, forwardedPacket) }
        return RouteDecision.Forwarded(
            forwardedPacket = forwardedPacket,
            commands = commands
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
        seenPacketStore.markSeen(ackPacket.packetId, ackPacket.expiresAtMs)

        // Note: `fromPeerNodeId` is intentionally NOT excluded here because the brand-new
        // ACK packet needs to travel back along the reverse path toward `incomingText.senderNodeId`.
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

        seenPacketStore.markSeen(ackPacket.packetId, ackPacket.expiresAtMs)
        forwardingQueueStore.remove(originalPacketId)

        return RouteDecision.DeliveredAck(
            ackPacket = ackPacket,
            updatedOutbound = updatedRecord
        )
    }

    /**
     * Store-and-forward trigger called whenever a peer finishes connecting and authenticating.
     *
     * Flushes:
     * 1. Any locally originated messages still waiting in [MessageStatus.SENDING].
     * 2. Any buffered relay or ACK packets in [ForwardingQueueStore] not yet sent to [peerNodeId].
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

        // 2. Flush buffered relay / ACK packets eligible for this newly connected peer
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
