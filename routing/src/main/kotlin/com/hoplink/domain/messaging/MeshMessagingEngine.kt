package com.hoplink.domain.messaging

import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.model.ServiceContacts
import com.hoplink.domain.routing.Clock
import com.hoplink.domain.routing.MeshPacket
import com.hoplink.domain.routing.MessageRouter
import com.hoplink.domain.routing.NeighborFilter
import com.hoplink.domain.routing.OutboundSendResult
import com.hoplink.domain.routing.PacketSerializer
import com.hoplink.domain.routing.PacketType
import com.hoplink.domain.routing.RouteDecision
import com.hoplink.domain.routing.RoutingMetrics
import com.hoplink.domain.routing.ServicePacketCreationResult
import com.hoplink.domain.routing.TransmitCommand
import com.hoplink.network.GatewayAlertPayload
import com.hoplink.network.InternetGatewayPort
import com.hoplink.network.MeshTransportPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates end-to-end mesh messaging, multi-hop peer discovery, and offline-to-online
 * service contact gateway bridging (`service:police`, `service:ambulance`, `service:fire`).
 */
class MeshMessagingEngine(
    private val scope: CoroutineScope,
    val router: MessageRouter,
    val messageRepository: MessageRepository,
    private val transport: MeshTransportPort,
    private val gatewayPort: InternetGatewayPort = InternetGatewayPort.OFFLINE_ONLY,
    private val localDisplayNameProvider: () -> String = { router.localNodeId.take(8) },
    private val clock: Clock = Clock.SYSTEM,
    enableBackgroundMaintenance: Boolean = true,
    private val autoAnnounceOnPeerConnect: Boolean = true,
    private val maintenanceIntervalMs: Long = 1_000L,
    private val presenceAnnounceIntervalMs: Long = 30_000L
) {

    private val stateLock = Any()
    private val diagnosticsDeque = ArrayDeque<RoutingDiagnosticEvent>()
    private val meshPeersMap = LinkedHashMap<String, MeshPeerEntry>()

    private val _recentDiagnostics = MutableStateFlow<List<RoutingDiagnosticEvent>>(emptyList())
    val recentDiagnostics: StateFlow<List<RoutingDiagnosticEvent>> = _recentDiagnostics.asStateFlow()

    private val _meshPeers = MutableStateFlow<List<MeshPeerEntry>>(emptyList())
    val meshPeers: StateFlow<List<MeshPeerEntry>> = _meshPeers.asStateFlow()

    private val _routingMetrics = MutableStateFlow(router.metrics())
    val routingMetrics: StateFlow<RoutingMetrics> = _routingMetrics.asStateFlow()

    private val _storageQueues = MutableStateFlow(computeStorageQueues())
    val storageQueues: StateFlow<StorageQueueSnapshot> = _storageQueues.asStateFlow()

    init {
        // Pre-seed built-in service contact display names in repository
        for (service in ServiceContacts.ALL) {
            messageRepository.upsertPeerDisplayName(service.nodeId, service.displayName)
        }

        // 1. Incoming raw wire packets from verified peers
        scope.launch {
            transport.incomingBytes.collect { incoming ->
                handleIncomingWireBytes(incoming.fromNodeId, incoming.bytes)
            }
        }

        // 2. Store-and-forward flush + presence announcement when a peer connects
        scope.launch {
            transport.peerConnectedEvents.collect { peer ->
                messageRepository.upsertPeerDisplayName(peer.nodeId, peer.displayName)

                if (router.neighborFilter.canCommunicate(router.localNodeId, peer.nodeId)) {
                    val now = clock.nowMs()
                    recordMeshPeer(
                        MeshPeerEntry(
                            nodeId = peer.nodeId,
                            displayName = peer.displayName,
                            hopCount = 0,
                            viaPeerNodeId = peer.nodeId,
                            observedAtMs = now,
                            expiresAtMs = now + HopLinkConstants.DEFAULT_ANNOUNCE_EXPIRY_MS
                        )
                    )
                }

                val flushCommands = router.onPeerConnected(
                    peerNodeId = peer.nodeId,
                    connectedPeerNodeIds = transport.connectedNodeIds()
                )
                refreshMetrics()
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

                if (autoAnnounceOnPeerConnect &&
                    router.neighborFilter.canCommunicate(router.localNodeId, peer.nodeId)
                ) {
                    announcePresence()
                }
            }
        }

        // 3. Periodic retry & expiry maintenance loop + 30s multi-hop presence re-announce
        if (enableBackgroundMaintenance) {
            scope.launch {
                while (isActive) {
                    delay(maintenanceIntervalMs)
                    runMaintenanceTick()
                }
            }
            scope.launch {
                while (isActive) {
                    delay(presenceAnnounceIntervalMs)
                    if (transport.connectedNodeIds().isNotEmpty()) {
                        announcePresence()
                    }
                }
            }
        }
    }

    /**
     * Broadcasts a TTL-bounded, deduplicated `PEER_ANNOUNCE` packet.
     */
    fun announcePresence(
        displayName: String = localDisplayNameProvider(),
        ttl: Int = HopLinkConstants.DEFAULT_TTL
    ): OutboundSendResult {
        val result = router.createPeerAnnounce(
            displayName = displayName,
            connectedPeerNodeIds = transport.connectedNodeIds(),
            ttl = ttl
        )
        refreshMetrics()
        if (result is OutboundSendResult.Dispatched) {
            dispatchCommands(result.commands)
        }
        return result
    }

    fun updateNeighborFilter(newFilter: NeighborFilter) {
        router.neighborFilter = newFilter
        synchronized(stateLock) {
            val iterator = meshPeersMap.entries.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                if (!newFilter.canCommunicate(router.localNodeId, item.value.viaPeerNodeId)) {
                    iterator.remove()
                }
            }
            publishMeshPeersLocked()
        }
    }

    fun isDirectLinkAllowedAndConnected(peerNodeId: String): Boolean {
        return peerNodeId in transport.connectedNodeIds() &&
            router.neighborFilter.canCommunicate(router.localNodeId, peerNodeId)
    }

    /**
     * Sends an ordinary P2P text message OR a built-in `service:` message (`Police`,
     * `Ambulance`, `Fire`).
     */
    fun sendMessage(
        recipientNodeId: String,
        text: String,
        ttl: Int = HopLinkConstants.DEFAULT_TTL
    ): OutboundSendResult {
        if (ServiceContacts.isServiceNodeId(recipientNodeId)) {
            return sendServiceMessage(recipientNodeId, text, ttl)
        }

        transport.getPeer(recipientNodeId)?.let { peer ->
            messageRepository.upsertPeerDisplayName(peer.nodeId, peer.displayName)
        }

        val result = router.sendTextMessage(
            recipientNodeId = recipientNodeId,
            text = text,
            connectedPeerNodeIds = transport.connectedNodeIds(),
            ttl = ttl
        )
        refreshMetrics()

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
                saveInitialOutgoingChatMessage(result.packet, recipientNodeId)
                recordDiagnostic(
                    packetId = result.packet.packetId,
                    packetType = PacketType.TEXT,
                    ttl = result.packet.ttl,
                    hopCount = result.packet.hopCount,
                    peerNodeId = recipientNodeId,
                    summary = "Queued offline TEXT pkt=${result.packet.packetId.take(8)} (SENDING)"
                )
            }

            is OutboundSendResult.Dispatched -> {
                saveInitialOutgoingChatMessage(result.packet, recipientNodeId)
                dispatchCommands(result.commands)
            }
        }

        return result
    }

    private fun sendServiceMessage(
        serviceNodeId: String,
        text: String,
        ttl: Int
    ): OutboundSendResult {
        ServiceContacts.displayNameFor(serviceNodeId)?.let { serviceName ->
            messageRepository.upsertPeerDisplayName(serviceNodeId, serviceName)
        }

        val localName = sanitizeLocalName()
        val creation = router.createServicePacket(
            recipientServiceId = serviceNodeId,
            text = text,
            senderDisplayName = localName,
            ttl = ttl
        )
        if (creation is ServicePacketCreationResult.Invalid) {
            recordDiagnostic(
                packetId = null,
                packetType = PacketType.SOS,
                ttl = ttl,
                hopCount = 0,
                peerNodeId = serviceNodeId,
                summary = "Rejected invalid service message: ${creation.reason}"
            )
            return OutboundSendResult.Invalid(creation.reason)
        }

        val pkt = (creation as ServicePacketCreationResult.Created).packet
        saveInitialOutgoingChatMessage(pkt, serviceNodeId)
        refreshMetrics()

        // Stage 1: Direct Online Send if this device currently has validated internet
        if (gatewayPort.isOnline()) {
            recordDiagnostic(
                packetId = pkt.packetId,
                packetType = PacketType.SOS,
                ttl = pkt.ttl,
                hopCount = 0,
                peerNodeId = serviceNodeId,
                summary = "Gateway online locally: uploading ${serviceNodeId} pkt=${pkt.packetId.take(8)} directly..."
            )
            scope.launch {
                val payload = GatewayAlertPayload(
                    packetId = pkt.packetId,
                    senderNodeId = pkt.senderNodeId,
                    senderName = localName,
                    message = ServiceContacts.formatGatewayMessage(serviceNodeId, pkt.payload),
                    hopCount = 0,
                    hopPath = pkt.hopPath,
                    gatewayNodeId = router.localNodeId,
                    gatewayName = localName,
                    createdAtMs = pkt.createdAtMs,
                    uploadedAtMs = clock.nowMs()
                )
                val uploaded = runCatching { gatewayPort.uploadServiceAlert(payload) }
                    .getOrDefault(false)

                if (uploaded) {
                    val updated = router.markDirectGatewayDelivered(pkt.packetId)
                    messageRepository.markDelivered(
                        packetId = pkt.packetId,
                        deliveredAtMs = updated?.deliveredAtMs ?: clock.nowMs(),
                        ackHopCount = 0
                    )
                    refreshMetrics()
                    recordDiagnostic(
                        packetId = pkt.packetId,
                        packetType = PacketType.SOS,
                        ttl = pkt.ttl,
                        hopCount = 0,
                        peerNodeId = serviceNodeId,
                        summary = "Direct internet gateway upload HTTP 2xx for pkt=${pkt.packetId.take(8)} -> DELIVERED"
                    )
                } else {
                    recordDiagnostic(
                        packetId = pkt.packetId,
                        packetType = PacketType.SOS,
                        ttl = pkt.ttl,
                        hopCount = 0,
                        peerNodeId = serviceNodeId,
                        summary = "Direct gateway upload failed for pkt=${pkt.packetId.take(8)} — falling back to offline mesh"
                    )
                    val fallback = router.dispatchServicePacketToMesh(
                        packetId = pkt.packetId,
                        connectedPeerNodeIds = transport.connectedNodeIds()
                    )
                    refreshMetrics()
                    if (fallback is OutboundSendResult.Dispatched) {
                        dispatchCommands(fallback.commands)
                    }
                }
            }
            return OutboundSendResult.QueuedOffline(
                packet = pkt,
                status = MessageStatus.SENDING
            )
        }

        // Offline sender -> flood across Bluetooth/Wi-Fi mesh toward an online gateway peer
        val meshResult = router.dispatchServicePacketToMesh(
            packetId = pkt.packetId,
            connectedPeerNodeIds = transport.connectedNodeIds()
        )
        refreshMetrics()
        when (meshResult) {
            is OutboundSendResult.Dispatched -> dispatchCommands(meshResult.commands)
            is OutboundSendResult.QueuedOffline -> {
                recordDiagnostic(
                    packetId = pkt.packetId,
                    packetType = PacketType.SOS,
                    ttl = pkt.ttl,
                    hopCount = 0,
                    peerNodeId = serviceNodeId,
                    summary = "Queued offline SOS pkt=${pkt.packetId.take(8)} (SENDING, awaiting peer or internet)"
                )
            }
            is OutboundSendResult.Invalid -> Unit
        }
        return meshResult
    }

    private fun saveInitialOutgoingChatMessage(pkt: MeshPacket, conversationPeerId: String) {
        messageRepository.saveOutgoingMessage(
            ChatMessage(
                packetId = pkt.packetId,
                conversationPeerNodeId = conversationPeerId,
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
    }

    /**
     * Runs one retry & expiry sweep synchronously (and promotes buffered `SOS` packets
     * to internet gateway upload if this device came online).
     */
    fun runMaintenanceTick() {
        val now = clock.nowMs()
        pruneExpiredMeshPeers(now)

        val sweep = router.processRetriesAndExpiry(transport.connectedNodeIds())
        refreshMetrics()

        for (expired in sweep.newlyExpiredMessages) {
            messageRepository.updateStatus(expired.packet.packetId, MessageStatus.EXPIRED)
            recordDiagnostic(
                packetId = expired.packet.packetId,
                packetType = expired.packet.type,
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
                packetType = failed.packet.type,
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
        refreshMetrics()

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

            is RouteDecision.DuplicateTextReAcked -> {
                val pkt = decision.packet
                recordDiagnostic(
                    packetId = pkt.packetId,
                    packetType = PacketType.TEXT,
                    ttl = pkt.ttl,
                    hopCount = pkt.hopCount,
                    peerNodeId = pkt.senderNodeId,
                    summary = "Duplicate TEXT pkt=${pkt.packetId.take(8)} at destination — re-emitting ACK ${decision.generatedAck.packetId.take(8)}"
                )
                dispatchCommands(decision.ackCommands)
            }

            is RouteDecision.DuplicateServiceReAcked -> {
                val pkt = decision.packet
                recordDiagnostic(
                    packetId = pkt.packetId,
                    packetType = PacketType.SOS,
                    ttl = pkt.ttl,
                    hopCount = pkt.hopCount,
                    peerNodeId = pkt.senderNodeId,
                    summary = "Already-uploaded SOS pkt=${pkt.packetId.take(8)} — re-emitting gateway ACK ${decision.generatedAck.packetId.take(8)}"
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

            is RouteDecision.DeliveredRelayNotice -> {
                val notice = decision.noticePacket
                val originalId = decision.updatedOutbound.packet.packetId
                messageRepository.promoteToRelayed(originalId)
                recordDiagnostic(
                    packetId = notice.packetId,
                    packetType = PacketType.RELAYED,
                    ttl = notice.ttl,
                    hopCount = notice.hopCount,
                    peerNodeId = notice.senderNodeId,
                    summary = "Relay receipt for=${originalId.take(8)} from #${notice.senderNodeId.take(8)} -> RELAYED"
                )
            }

            is RouteDecision.PeerAnnounced -> {
                val pkt = decision.receivedPacket
                val announcedName = pkt.payload.trim()
                messageRepository.upsertPeerDisplayName(pkt.senderNodeId, announcedName)
                recordMeshPeer(
                    MeshPeerEntry(
                        nodeId = pkt.senderNodeId,
                        displayName = announcedName,
                        hopCount = pkt.hopCount,
                        viaPeerNodeId = fromNodeId,
                        observedAtMs = clock.nowMs(),
                        expiresAtMs = pkt.expiresAtMs
                    )
                )
                recordDiagnostic(
                    packetId = pkt.packetId,
                    packetType = PacketType.PEER_ANNOUNCE,
                    ttl = pkt.ttl,
                    hopCount = pkt.hopCount,
                    peerNodeId = pkt.senderNodeId,
                    summary = "Peer announce #${pkt.senderNodeId.take(8)} ($announcedName) at hop=${pkt.hopCount}, ttl=${pkt.ttl}"
                )
                if (decision.forwardCommands.isNotEmpty()) {
                    dispatchCommands(decision.forwardCommands)
                }
            }

            is RouteDecision.ServicePacketReceived -> {
                handleIncomingServicePacket(decision.fromPeerNodeId, decision.packet)
            }

            is RouteDecision.Forwarded -> {
                handleForwardedDecision(fromNodeId, decision)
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

    private fun handleIncomingServicePacket(fromNodeId: String, packet: MeshPacket) {
        val localName = sanitizeLocalName()

        // Stages 2 & 3: If this peer is online, intercept & upload to the internet gateway!
        if (gatewayPort.isOnline()) {
            val fullHopPath = if (packet.hopPath.isNotEmpty()) {
                packet.hopPath + localName
            } else {
                val fallbackOrigin = messageRepository.getPeerDisplayName(packet.senderNodeId)
                    ?: packet.senderNodeId.take(8)
                listOf(fallbackOrigin, localName)
            }
            val totalRadioHops = packet.hopCount + 1
            val originName = fullHopPath.first()

            recordDiagnostic(
                packetId = packet.packetId,
                packetType = PacketType.SOS,
                ttl = packet.ttl,
                hopCount = totalRadioHops,
                peerNodeId = packet.senderNodeId,
                summary = "Gateway intercept: uploading ${packet.recipientNodeId} pkt=${packet.packetId.take(8)} (hops=$totalRadioHops)..."
            )

            scope.launch {
                val payload = GatewayAlertPayload(
                    packetId = packet.packetId,
                    senderNodeId = packet.senderNodeId,
                    senderName = originName,
                    message = ServiceContacts.formatGatewayMessage(
                        packet.recipientNodeId,
                        packet.payload
                    ),
                    hopCount = totalRadioHops,
                    hopPath = fullHopPath,
                    gatewayNodeId = router.localNodeId,
                    gatewayName = localName,
                    createdAtMs = packet.createdAtMs,
                    uploadedAtMs = clock.nowMs()
                )

                val uploaded = runCatching { gatewayPort.uploadServiceAlert(payload) }
                    .getOrDefault(false)

                if (uploaded) {
                    val ackDecision = router.createGatewayAckForServicePacket(
                        servicePacket = packet,
                        connectedPeerNodeIds = transport.connectedNodeIds()
                    )
                    refreshMetrics()
                    recordDiagnostic(
                        packetId = packet.packetId,
                        packetType = PacketType.SOS,
                        ttl = packet.ttl,
                        hopCount = totalRadioHops,
                        peerNodeId = packet.senderNodeId,
                        summary = "Gateway HTTP 2xx for pkt=${packet.packetId.take(8)}; returning ACK ${ackDecision.generatedAck.packetId.take(8)} to #${packet.senderNodeId.take(8)}"
                    )
                    dispatchCommands(ackDecision.ackCommands)
                } else {
                    recordDiagnostic(
                        packetId = packet.packetId,
                        packetType = PacketType.SOS,
                        ttl = packet.ttl,
                        hopCount = packet.hopCount,
                        peerNodeId = fromNodeId,
                        summary = "Gateway upload failed for pkt=${packet.packetId.take(8)} — relaying across Bluetooth mesh"
                    )
                    relayServicePacketAcrossMesh(fromNodeId, packet, localName)
                }
            }
            return
        }

        // Offline node -> append localDisplayName to hopPath and relay across Bluetooth mesh
        relayServicePacketAcrossMesh(fromNodeId, packet, localName)
    }

    private fun relayServicePacketAcrossMesh(
        fromNodeId: String,
        packet: MeshPacket,
        localName: String
    ) {
        val relayDecision = router.forwardServicePacketOffline(
            fromPeerNodeId = fromNodeId,
            packet = packet,
            localDisplayName = localName,
            connectedPeerNodeIds = transport.connectedNodeIds()
        )
        refreshMetrics()
        when (relayDecision) {
            is RouteDecision.Forwarded -> handleForwardedDecision(fromNodeId, relayDecision)
            is RouteDecision.StoredForLaterForwarding -> {
                val buffered = relayDecision.preparedPacket
                recordDiagnostic(
                    packetId = buffered.packetId,
                    packetType = buffered.type,
                    ttl = buffered.ttl,
                    hopCount = buffered.hopCount,
                    peerNodeId = fromNodeId,
                    summary = "Buffered SOS pkt=${buffered.packetId.take(8)} for store-and-forward (hop=${buffered.hopCount}, ttl=${buffered.ttl})"
                )
            }
            is RouteDecision.Dropped -> {
                recordDiagnostic(
                    packetId = relayDecision.packetId,
                    packetType = PacketType.SOS,
                    ttl = packet.ttl,
                    hopCount = packet.hopCount,
                    peerNodeId = fromNodeId,
                    summary = "Dropped SOS pkt=${relayDecision.packetId.take(8)}: ${relayDecision.reason}"
                )
            }
            else -> Unit
        }
    }

    private fun handleForwardedDecision(
        fromNodeId: String,
        decision: RouteDecision.Forwarded
    ) {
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
        decision.relayNoticeCommand?.let { noticeCmd ->
            dispatchCommands(listOf(noticeCmd))
        }
    }

    private fun dispatchCommands(commands: List<TransmitCommand>) {
        for (command in commands) {
            val pkt = command.packet
            val wireBytes = try {
                PacketSerializer.encode(pkt)
            } catch (_: IllegalArgumentException) {
                if (pkt.senderNodeId == router.localNodeId &&
                    (pkt.type == PacketType.TEXT || pkt.type == PacketType.SOS)
                ) {
                    messageRepository.updateStatus(pkt.packetId, MessageStatus.FAILED)
                }
                continue
            }

            val isOwnUserMsg = pkt.senderNodeId == router.localNodeId &&
                (pkt.type == PacketType.TEXT || pkt.type == PacketType.SOS)

            transport.sendBytes(
                targetNodeId = command.targetPeerNodeId,
                bytes = wireBytes,
                onResult = { succeeded ->
                    if (succeeded) {
                        if (isOwnUserMsg) {
                            messageRepository.promoteToSentToPeer(pkt.packetId)
                        }
                        if (pkt.type != PacketType.RELAYED) {
                            recordDiagnostic(
                                packetId = pkt.packetId,
                                packetType = pkt.type,
                                ttl = pkt.ttl,
                                hopCount = pkt.hopCount,
                                peerNodeId = command.targetPeerNodeId,
                                summary = "Sent ${pkt.type} pkt=${pkt.packetId.take(8)} to #${command.targetPeerNodeId.take(8)} (hop=${pkt.hopCount}, ttl=${pkt.ttl})"
                            )
                        }
                    } else {
                        if (isOwnUserMsg) {
                            val updated = router.onTransmissionFailed(
                                packetId = pkt.packetId,
                                failedPeerNodeId = command.targetPeerNodeId
                            )
                            if (updated?.status == MessageStatus.FAILED) {
                                messageRepository.updateStatus(pkt.packetId, MessageStatus.FAILED)
                            }
                        } else if (pkt.type != PacketType.RELAYED) {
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

    private fun sanitizeLocalName(): String {
        return localDisplayNameProvider()
            .filter { ch -> ch >= ' ' && ch != '\u007f' }
            .trim()
            .take(HopLinkConstants.MAX_DISPLAY_NAME_LENGTH)
            .ifEmpty { router.localNodeId.take(8) }
    }

    private fun recordMeshPeer(candidate: MeshPeerEntry) {
        if (candidate.nodeId == router.localNodeId) return
        synchronized(stateLock) {
            val existing = meshPeersMap[candidate.nodeId]
            val shouldReplace = existing == null ||
                clock.nowMs() >= existing.expiresAtMs ||
                candidate.hopCount <= existing.hopCount ||
                candidate.observedAtMs - existing.observedAtMs >= 10_000L
            if (shouldReplace) {
                meshPeersMap[candidate.nodeId] = candidate
                publishMeshPeersLocked()
            }
        }
    }

    private fun pruneExpiredMeshPeers(nowMs: Long) {
        synchronized(stateLock) {
            var removedAny = false
            val iterator = meshPeersMap.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (nowMs >= entry.value.expiresAtMs) {
                    iterator.remove()
                    removedAny = true
                }
            }
            if (removedAny) {
                publishMeshPeersLocked()
            }
        }
    }

    private fun publishMeshPeersLocked() {
        _meshPeers.value = meshPeersMap.values
            .sortedWith(compareBy<MeshPeerEntry> { it.hopCount }.thenBy { it.displayName })
    }

    private fun refreshMetrics() {
        _routingMetrics.value = router.metrics()
        _storageQueues.value = computeStorageQueues()
    }

    private fun computeStorageQueues(): StorageQueueSnapshot {
        val pendingOutbound = router.outboundMessageStore.getAll().count { !it.isTerminal }
        val bufferedRelay = router.forwardingQueueStore.allEntries().size
        val seenCount = router.seenPacketStore.size()
        return StorageQueueSnapshot(
            pendingOutboundCount = pendingOutbound,
            bufferedRelayCount = bufferedRelay,
            activeSeenIdsCount = seenCount
        )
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
        synchronized(stateLock) {
            if (diagnosticsDeque.size >= MAX_DIAGNOSTIC_EVENTS) {
                diagnosticsDeque.removeFirst()
            }
            diagnosticsDeque.addLast(event)
            _recentDiagnostics.value = diagnosticsDeque.toList().asReversed()
        }
    }

    companion object {
        private const val MAX_DIAGNOSTIC_EVENTS = 80
    }
}
