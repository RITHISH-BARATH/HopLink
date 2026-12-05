package com.hoplink.domain.messaging

import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.routing.Clock
import com.hoplink.domain.routing.MessageRouter
import com.hoplink.domain.routing.OutboundSendResult
import com.hoplink.domain.routing.PacketSerializer
import com.hoplink.domain.routing.PacketType
import com.hoplink.domain.routing.RouteDecision
import com.hoplink.domain.routing.TransmitCommand
import com.hoplink.network.MeshTransportPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates end-to-end mesh messaging between:
 * - [MeshTransportPort] (`ConnectionManager` over Google Nearby Connections `P2P_CLUSTER`)
 * - [MessageRouter] & [PacketSerializer] (multi-hop routing, dedup, store-and-forward, ACKs)
 * - [MessageRepository] (conversations, chat bubbles, honest delivery state machine)
 *
 * Security & privacy guarantee:
 * Diagnostic events recorded in [recentDiagnostics] NEVER include private message text;
 * only redacted packet metadata (`packetId`, `type`, `ttl`, `hopCount`, peer tag) is logged.
 */
class MeshMessagingEngine(
    scope: CoroutineScope,
    val router: MessageRouter,
    val messageRepository: MessageRepository,
    private val transport: MeshTransportPort,
    private val clock: Clock = Clock.SYSTEM,
    enableBackgroundMaintenance: Boolean = true,
    private val maintenanceIntervalMs: Long = 5_000L
) {

    private val diagnosticsLock = Any()
    private val diagnosticsDeque = ArrayDeque<RoutingDiagnosticEvent>()

    private val _recentDiagnostics = MutableStateFlow<List<RoutingDiagnosticEvent>>(emptyList())
    val recentDiagnostics: StateFlow<List<RoutingDiagnosticEvent>> = _recentDiagnostics.asStateFlow()

    init {
        // 1. Incoming raw wire packets from verified peers
        scope.launch {
            transport.incomingBytes.collect { incoming ->
                handleIncomingWireBytes(incoming.fromNodeId, incoming.bytes)
            }
        }

        // 2. Store-and-forward flush whenever a peer completes STATUS_OK + HELLO handshake
        scope.launch {
            transport.peerConnectedEvents.collect { peer ->
                messageRepository.upsertPeerDisplayName(peer.nodeId, peer.displayName)
                val flushCommands = router.onPeerConnected(
                    peerNodeId = peer.nodeId,
                    connectedPeerNodeIds = transport.connectedNodeIds()
                )
                if (flushCommands.isNotEmpty()) {
                    recordDiagnostic(
                        packetId = null,
                        packetType = null,
                        ttl = null,
                        hopCount = null,
                        peerNodeId = peer.nodeId,
                        summary = "Flushing ${flushCommands.size} queued packet(s) to #${peer.nodeId.take(8)}"
                    )
                    dispatchCommands(flushCommands)
                }
            }
        }

        // 3. Periodic retry & expiry maintenance loop
        if (enableBackgroundMaintenance) {
            scope.launch {
                while (isActive) {
                    delay(maintenanceIntervalMs)
                    runMaintenanceTick()
                }
            }
        }
    }

    /**
     * Creates and sends an ordinary text message to [recipientNodeId].
     *
     * Status honesty:
     * - Immediately persisted in [MessageRepository] as [MessageStatus.SENDING].
     * - Transitions to [MessageStatus.SENT_TO_PEER] ONLY inside the `sendBytes` callback
     *   when `ConnectionManager` confirms radio payload transmission succeeded.
     * - Transitions to [MessageStatus.DELIVERED] ONLY when a genuine `ACK` packet from
     *   [recipientNodeId] returns and passes `MessageRouter` verification.
     */
    fun sendMessage(
        recipientNodeId: String,
        text: String,
        ttl: Int = HopLinkConstants.DEFAULT_TTL
    ): OutboundSendResult {
        transport.getPeer(recipientNodeId)?.let { peer ->
            messageRepository.upsertPeerDisplayName(peer.nodeId, peer.displayName)
        }

        val result = router.sendTextMessage(
            recipientNodeId = recipientNodeId,
            text = text,
            connectedPeerNodeIds = transport.connectedNodeIds(),
            ttl = ttl
        )

        when (result) {
            is OutboundSendResult.Invalid -> {
                recordDiagnostic(
                    packetId = null,
                    packetType = PacketType.TEXT,
                    ttl = ttl,
                    hopCount = 0,
                    peerNodeId = recipientNodeId,
                    summary = "Rejected invalid outbound message: ${result.reason}"
                )
            }

            is OutboundSendResult.QueuedOffline -> {
                val pkt = result.packet
                messageRepository.saveOutgoingMessage(
                    ChatMessage(
                        packetId = pkt.packetId,
                        conversationPeerNodeId = recipientNodeId,
                        senderNodeId = pkt.senderNodeId,
                        recipientNodeId = pkt.recipientNodeId,
                        text = pkt.payload,
                        createdAtMs = pkt.createdAtMs,
                        expiresAtMs = pkt.expiresAtMs,
                        isOutgoing = true,
                        status = MessageStatus.SENDING,
                        ttl = pkt.ttl,
                        hopCount = pkt.hopCount
                    )
                )
                recordDiagnostic(
                    packetId = pkt.packetId,
                    packetType = PacketType.TEXT,
                    ttl = pkt.ttl,
                    hopCount = pkt.hopCount,
                    peerNodeId = recipientNodeId,
                    summary = "Queued offline TEXT pkt=${pkt.packetId.take(8)} (SENDING, awaiting peer)"
                )
            }

            is OutboundSendResult.Dispatched -> {
                val pkt = result.packet
                // Always start in SENDING until transport.sendBytes confirms success!
                messageRepository.saveOutgoingMessage(
                    ChatMessage(
                        packetId = pkt.packetId,
                        conversationPeerNodeId = recipientNodeId,
                        senderNodeId = pkt.senderNodeId,
                        recipientNodeId = pkt.recipientNodeId,
                        text = pkt.payload,
                        createdAtMs = pkt.createdAtMs,
                        expiresAtMs = pkt.expiresAtMs,
                        isOutgoing = true,
                        status = MessageStatus.SENDING,
                        ttl = pkt.ttl,
                        hopCount = pkt.hopCount
                    )
                )
                dispatchCommands(result.commands)
            }
        }

        return result
    }

    /**
     * Runs one retry & expiry sweep synchronously (used by background timer and unit tests).
     */
    fun runMaintenanceTick() {
        val sweep = router.processRetriesAndExpiry(transport.connectedNodeIds())

        for (expired in sweep.newlyExpiredMessages) {
            messageRepository.updateStatus(expired.packet.packetId, MessageStatus.EXPIRED)
            recordDiagnostic(
                packetId = expired.packet.packetId,
                packetType = PacketType.TEXT,
                ttl = expired.packet.ttl,
                hopCount = expired.packet.hopCount,
                peerNodeId = expired.packet.recipientNodeId,
                summary = "Expired outbound pkt=${expired.packet.packetId.take(8)}"
            )
        }

        for (failed in sweep.newlyFailedMessages) {
            messageRepository.updateStatus(failed.packet.packetId, MessageStatus.FAILED)
            recordDiagnostic(
                packetId = failed.packet.packetId,
                packetType = PacketType.TEXT,
                ttl = failed.packet.ttl,
                hopCount = failed.packet.hopCount,
                peerNodeId = failed.packet.recipientNodeId,
                summary = "Failed outbound pkt=${failed.packet.packetId.take(8)} after max retries"
            )
        }

        if (sweep.retryCommands.isNotEmpty()) {
            dispatchCommands(sweep.retryCommands)
        }
    }

    private fun handleIncomingWireBytes(fromNodeId: String, rawBytes: ByteArray) {
        transport.getPeer(fromNodeId)?.let { peer ->
            messageRepository.upsertPeerDisplayName(peer.nodeId, peer.displayName)
        }

        val decision = router.onRawPacketReceived(
            fromPeerNodeId = fromNodeId,
            rawBytes = rawBytes,
            connectedPeerNodeIds = transport.connectedNodeIds()
        )

        when (decision) {
            is RouteDecision.DeliveredText -> {
                val pkt = decision.packet
                transport.getPeer(pkt.senderNodeId)?.let { senderPeer ->
                    messageRepository.upsertPeerDisplayName(
                        senderPeer.nodeId,
                        senderPeer.displayName
                    )
                }

                messageRepository.saveIncomingMessage(
                    ChatMessage(
                        packetId = pkt.packetId,
                        conversationPeerNodeId = pkt.senderNodeId,
                        senderNodeId = pkt.senderNodeId,
                        recipientNodeId = pkt.recipientNodeId,
                        text = pkt.payload,
                        createdAtMs = pkt.createdAtMs,
                        expiresAtMs = pkt.expiresAtMs,
                        isOutgoing = false,
                        status = MessageStatus.DELIVERED,
                        ttl = pkt.ttl,
                        hopCount = pkt.hopCount,
                        deliveredAtMs = clock.nowMs()
                    )
                )

                recordDiagnostic(
                    packetId = pkt.packetId,
                    packetType = PacketType.TEXT,
                    ttl = pkt.ttl,
                    hopCount = pkt.hopCount,
                    peerNodeId = pkt.senderNodeId,
                    summary = "Delivered TEXT pkt=${pkt.packetId.take(8)} from #${pkt.senderNodeId.take(8)} (hop=${pkt.hopCount}, ttl=${pkt.ttl}); emitting ACK ${decision.generatedAck.packetId.take(8)}"
                )

                dispatchCommands(decision.ackCommands)
            }

            is RouteDecision.DeliveredAck -> {
                val ack = decision.ackPacket
                val originalId = decision.updatedOutbound.packet.packetId
                messageRepository.markDelivered(
                    packetId = originalId,
                    deliveredAtMs = decision.updatedOutbound.deliveredAtMs ?: clock.nowMs(),
                    ackHopCount = ack.hopCount
                )
                recordDiagnostic(
                    packetId = ack.packetId,
                    packetType = PacketType.ACK,
                    ttl = ack.ttl,
                    hopCount = ack.hopCount,
                    peerNodeId = ack.senderNodeId,
                    summary = "Verified ACK pkt=${ack.packetId.take(8)} for=${originalId.take(8)} from #${ack.senderNodeId.take(8)} (ackHop=${ack.hopCount}) -> DELIVERED"
                )
            }

            is RouteDecision.Forwarded -> {
                val fwd = decision.forwardedPacket
                recordDiagnostic(
                    packetId = fwd.packetId,
                    packetType = fwd.type,
                    ttl = fwd.ttl,
                    hopCount = fwd.hopCount,
                    peerNodeId = fromNodeId,
                    summary = "Relaying ${fwd.type} pkt=${fwd.packetId.take(8)} -> ${decision.commands.size} peer(s) (hop=${fwd.hopCount}, ttl=${fwd.ttl})"
                )
                dispatchCommands(decision.commands)
            }

            is RouteDecision.StoredForLaterForwarding -> {
                val buffered = decision.preparedPacket
                recordDiagnostic(
                    packetId = buffered.packetId,
                    packetType = buffered.type,
                    ttl = buffered.ttl,
                    hopCount = buffered.hopCount,
                    peerNodeId = fromNodeId,
                    summary = "Buffered ${buffered.type} pkt=${buffered.packetId.take(8)} for store-and-forward (hop=${buffered.hopCount}, ttl=${buffered.ttl})"
                )
            }

            is RouteDecision.Dropped -> {
                recordDiagnostic(
                    packetId = decision.packetId,
                    packetType = null,
                    ttl = null,
                    hopCount = null,
                    peerNodeId = fromNodeId,
                    summary = "Dropped pkt=${decision.packetId.take(8)} from #${fromNodeId.take(8)}: ${decision.reason}"
                )
            }

            is RouteDecision.DroppedInvalid -> {
                recordDiagnostic(
                    packetId = decision.packetId,
                    packetType = null,
                    ttl = null,
                    hopCount = null,
                    peerNodeId = fromNodeId,
                    summary = "Rejected invalid packet from #${fromNodeId.take(8)}: ${decision.reason}"
                )
            }
        }
    }

    private fun dispatchCommands(commands: List<TransmitCommand>) {
        for (command in commands) {
            val pkt = command.packet
            val wireBytes = try {
                PacketSerializer.encode(pkt)
            } catch (_: IllegalArgumentException) {
                if (pkt.senderNodeId == router.localNodeId && pkt.type == PacketType.TEXT) {
                    messageRepository.updateStatus(pkt.packetId, MessageStatus.FAILED)
                }
                continue
            }

            val isOwnText = pkt.senderNodeId == router.localNodeId && pkt.type == PacketType.TEXT

            transport.sendBytes(
                targetNodeId = command.targetPeerNodeId,
                bytes = wireBytes,
                onResult = { succeeded ->
                    if (succeeded) {
                        if (isOwnText) {
                            messageRepository.promoteToSentToPeer(pkt.packetId)
                        }
                        recordDiagnostic(
                            packetId = pkt.packetId,
                            packetType = pkt.type,
                            ttl = pkt.ttl,
                            hopCount = pkt.hopCount,
                            peerNodeId = command.targetPeerNodeId,
                            summary = "Sent ${pkt.type} pkt=${pkt.packetId.take(8)} to #${command.targetPeerNodeId.take(8)} (hop=${pkt.hopCount}, ttl=${pkt.ttl})"
                        )
                    } else {
                        if (isOwnText) {
                            val updated = router.onTransmissionFailed(
                                packetId = pkt.packetId,
                                failedPeerNodeId = command.targetPeerNodeId
                            )
                            if (updated?.status == MessageStatus.FAILED) {
                                messageRepository.updateStatus(pkt.packetId, MessageStatus.FAILED)
                            }
                        } else {
                            router.forwardingQueueStore.removeSentToPeer(
                                pkt.packetId,
                                command.targetPeerNodeId
                            )
                        }
                        recordDiagnostic(
                            packetId = pkt.packetId,
                            packetType = pkt.type,
                            ttl = pkt.ttl,
                            hopCount = pkt.hopCount,
                            peerNodeId = command.targetPeerNodeId,
                            summary = "Radio send failed for ${pkt.type} pkt=${pkt.packetId.take(8)} to #${command.targetPeerNodeId.take(8)}"
                        )
                    }
                }
            )
        }
    }

    private fun recordDiagnostic(
        packetId: String?,
        packetType: PacketType?,
        ttl: Int?,
        hopCount: Int?,
        peerNodeId: String?,
        summary: String
    ) {
        val event = RoutingDiagnosticEvent(
            timestampMs = clock.nowMs(),
            packetId = packetId,
            packetType = packetType,
            ttl = ttl,
            hopCount = hopCount,
            peerNodeId = peerNodeId,
            summary = summary
        )
        synchronized(diagnosticsLock) {
            if (diagnosticsDeque.size >= MAX_DIAGNOSTIC_EVENTS) {
                diagnosticsDeque.removeFirst()
            }
            diagnosticsDeque.addLast(event)
            _recentDiagnostics.value = diagnosticsDeque.toList().asReversed()
        }
    }

    companion object {
        private const val MAX_DIAGNOSTIC_EVENTS = 60
    }
}
