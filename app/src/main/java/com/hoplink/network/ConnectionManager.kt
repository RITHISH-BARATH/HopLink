package com.hoplink.network

import android.content.Context
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.hoplink.domain.identity.NodeIdentityRepository
import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.PeerNode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates Google Nearby Connections lifecycle, collision-free peer connection
 * requests, 4-digit authenticated user approval, the post-`STATUS_OK` `HELLO`
 * (`endpointId <-> nodeId`) handshake, and raw byte delivery for Phase 4+ routing.
 *
 * Strict honesty rules enforced here:
 * 1. Advertising and discovery NEVER start unless [PermissionManager] confirms all
 *    required runtime permissions are granted.
 * 2. Discovered peers NEVER auto-connect on `onEndpointFound` (preventing simultaneous
 *    request collisions). Connections begin only on explicit user tap.
 * 3. Every connection requires explicit user approval via [acceptConnection] after
 *    reviewing `authenticationDigits`.
 * 4. A peer NEVER appears in `connectedPeers` until `onConnectionResult` returns
 *    `STATUS_OK` AND a valid `HELLO` handshake binds its persistent `nodeId`.
 */
class ConnectionManager(
    context: Context,
    private val identityRepository: NodeIdentityRepository,
    val endpointRegistry: EndpointRegistry,
    val permissionManager: PermissionManager
) : MeshTransportPort {

    private val lock = Any()

    private var isAdvertising = false
    private var isDiscovering = false
    private var statusMessage = "Radios idle — tap Start Advertising & Discovery"
    private var lastError: String? = null

    private val discoveredByEndpoint = LinkedHashMap<String, DiscoveredPeerUi>()
    private val inFlightRequests = LinkedHashSet<String>()
    private val pendingApprovalsByEndpoint = LinkedHashMap<String, PendingConnectionApproval>()
    private val awaitingHelloEndpoints = LinkedHashSet<String>()
    private val preHelloAppFrameBuffer = LinkedHashMap<String, ArrayDeque<ByteArray>>()

    private val _uiState = MutableStateFlow(ConnectionUiState())
    val uiState: StateFlow<ConnectionUiState> = _uiState.asStateFlow()

    private val _incomingBytes = MutableSharedFlow<IncomingBytes>(extraBufferCapacity = 64)
    override val incomingBytes: SharedFlow<IncomingBytes> = _incomingBytes.asSharedFlow()

    private val _peerConnectedEvents = MutableSharedFlow<PeerNode>(extraBufferCapacity = 32)
    override val peerConnectedEvents: SharedFlow<PeerNode> = _peerConnectedEvents.asSharedFlow()

    private val transportListener = object : NearbyConnectionsTransport.Listener {
        override fun onAdvertisingStarted() {
            synchronized(lock) {
                isAdvertising = true
                lastError = null
                refreshStatusMessageLocked()
                publishStateLocked()
            }
        }

        override fun onAdvertisingFailed(statusCode: Int, message: String) {
            synchronized(lock) {
                isAdvertising = false
                lastError = "Advertising failed: $message"
                refreshStatusMessageLocked()
                publishStateLocked()
            }
        }

        override fun onDiscoveryStarted() {
            synchronized(lock) {
                isDiscovering = true
                lastError = null
                refreshStatusMessageLocked()
                publishStateLocked()
            }
        }

        override fun onDiscoveryFailed(statusCode: Int, message: String) {
            synchronized(lock) {
                isDiscovering = false
                lastError = "Discovery failed: $message"
                refreshStatusMessageLocked()
                publishStateLocked()
            }
        }

        override fun onEndpointFound(endpointId: String, endpointName: String, serviceId: String) {
            if (serviceId != HopLinkConstants.SERVICE_ID) return
            val parsed = AdvertisedEndpointCodec.decode(endpointName)
            val localShortTag = identityRepository.identity.value.nodeId.take(8)
            if (parsed.shortNodeTag != null && parsed.shortNodeTag == localShortTag) {
                // Ignore accidental self-observation.
                return
            }

            synchronized(lock) {
                // Do not re-list endpoints already connected or mid-approval.
                if (endpointRegistry.getNodeId(endpointId) != null) return
                if (pendingApprovalsByEndpoint.containsKey(endpointId)) return
                if (awaitingHelloEndpoints.contains(endpointId)) return

                discoveredByEndpoint[endpointId] = DiscoveredPeerUi(
                    endpointId = endpointId,
                    advertisedName = endpointName,
                    displayName = parsed.displayName,
                    shortNodeTag = parsed.shortNodeTag,
                    requestInFlight = inFlightRequests.contains(endpointId),
                    discoveredAtMs = System.currentTimeMillis()
                )
                publishStateLocked()
            }
        }

        override fun onEndpointLost(endpointId: String) {
            synchronized(lock) {
                inFlightRequests.remove(endpointId)
                discoveredByEndpoint.remove(endpointId)
                publishStateLocked()
            }
        }

        override fun onConnectionInitiated(
            endpointId: String,
            endpointName: String,
            authenticationDigits: String,
            isIncomingConnection: Boolean
        ) {
            val parsed = AdvertisedEndpointCodec.decode(endpointName)
            synchronized(lock) {
                inFlightRequests.remove(endpointId)
                discoveredByEndpoint[endpointId]?.let { existing ->
                    discoveredByEndpoint[endpointId] = existing.copy(requestInFlight = false)
                }

                pendingApprovalsByEndpoint[endpointId] = PendingConnectionApproval(
                    endpointId = endpointId,
                    advertisedName = endpointName,
                    displayName = parsed.displayName,
                    shortNodeTag = parsed.shortNodeTag,
                    authenticationDigits = authenticationDigits,
                    isIncoming = isIncomingConnection,
                    acceptedLocally = false
                )
                lastError = null
                statusMessage = "Connection request with ${parsed.displayName} — verify 4-digit code"
                publishStateLocked()
            }
        }

        override fun onConnectionResult(endpointId: String, statusCode: Int, statusMessage: String) {
            var shouldSendHello = false
            synchronized(lock) {
                inFlightRequests.remove(endpointId)
                val approval = pendingApprovalsByEndpoint.remove(endpointId)

                when (statusCode) {
                    ConnectionsStatusCodes.STATUS_OK -> {
                        discoveredByEndpoint.remove(endpointId)
                        lastError = null
                        if (endpointRegistry.getNodeId(endpointId) == null) {
                            awaitingHelloEndpoints.add(endpointId)
                            this@ConnectionManager.statusMessage =
                                "Link established with ${approval?.displayName ?: endpointId} — exchanging nodeId..."
                        } else {
                            refreshStatusMessageLocked()
                        }
                        shouldSendHello = true
                    }

                    ConnectionsStatusCodes.STATUS_CONNECTION_REJECTED -> {
                        discoveredByEndpoint[endpointId]?.let { existing ->
                            discoveredByEndpoint[endpointId] = existing.copy(requestInFlight = false)
                        }
                        lastError = "Connection rejected by ${approval?.displayName ?: "peer"}"
                        refreshStatusMessageLocked()
                    }

                    else -> {
                        discoveredByEndpoint[endpointId]?.let { existing ->
                            discoveredByEndpoint[endpointId] = existing.copy(requestInFlight = false)
                        }
                        lastError = "Connection failed: $statusMessage ($statusCode)"
                        refreshStatusMessageLocked()
                    }
                }
                publishStateLocked()
            }

            if (shouldSendHello) {
                sendLocalHelloHandshake(endpointId)
            }
        }

        override fun onDisconnected(endpointId: String) {
            synchronized(lock) {
                inFlightRequests.remove(endpointId)
                pendingApprovalsByEndpoint.remove(endpointId)
                awaitingHelloEndpoints.remove(endpointId)
                preHelloAppFrameBuffer.remove(endpointId)

                // Unbind ONLY the temporary endpointId; PeerNode history for nodeId is preserved!
                val disconnectedNodeId = endpointRegistry.unbindByEndpoint(endpointId)
                val peerName = disconnectedNodeId?.let { endpointRegistry.getPeer(it)?.displayName }
                statusMessage = if (peerName != null) {
                    "$peerName disconnected"
                } else {
                    "Endpoint $endpointId disconnected"
                }
                publishStateLocked()
            }
        }

        override fun onBytesReceived(endpointId: String, bytes: ByteArray) {
            when (val frame = TransportFrameCodec.decode(bytes)) {
                is DecodedTransportFrame.Hello -> handleIncomingHello(endpointId, frame.handshake)
                is DecodedTransportFrame.AppData -> handleIncomingAppData(endpointId, frame.payload)
                is DecodedTransportFrame.Invalid -> {
                    // Drop malformed or oversized frames silently without logging private data.
                }
            }
        }
    }

    private val transport = NearbyConnectionsTransport(context, transportListener)

    /**
     * Starts simultaneous Nearby advertising and discovery using `Strategy.P2P_CLUSTER`
     * after verifying all required runtime permissions.
     */
    fun startMeshRadios() {
        val snapshot = permissionManager.evaluate()
        if (!snapshot.allGranted) {
            synchronized(lock) {
                lastError = snapshot.summaryMessage
                statusMessage = "Grant Nearby permissions to start offline radios"
                publishStateLocked()
            }
            return
        }

        val localAdvertisedName = currentAdvertisedName()
        synchronized(lock) {
            lastError = if (snapshot.locationToggleRequiredAndOff) {
                snapshot.summaryMessage
            } else {
                null
            }
            statusMessage = "Starting Nearby advertising & discovery..."
            publishStateLocked()
        }

        transport.startAdvertising(localAdvertisedName)
        transport.startDiscovery()
    }

    /**
     * Stops advertising, discovery, and all active Nearby connections cleanly.
     */
    fun stopMeshRadios() {
        transport.stopAll()
        synchronized(lock) {
            isAdvertising = false
            isDiscovering = false
            inFlightRequests.clear()
            discoveredByEndpoint.clear()
            pendingApprovalsByEndpoint.clear()
            awaitingHelloEndpoints.clear()
            preHelloAppFrameBuffer.clear()
            endpointRegistry.clearActiveEndpoints()
            lastError = null
            statusMessage = "Radios stopped"
            publishStateLocked()
        }
    }

    /**
     * Restarts discovery cleanly while preserving any active peer connections.
     */
    fun restartDiscovery() {
        val snapshot = permissionManager.evaluate()
        if (!snapshot.allGranted) {
            synchronized(lock) {
                lastError = snapshot.summaryMessage
                publishStateLocked()
            }
            return
        }
        transport.stopDiscovery()
        synchronized(lock) {
            isDiscovering = false
            discoveredByEndpoint.clear()
            inFlightRequests.clear()
            statusMessage = "Restarting discovery..."
            publishStateLocked()
        }
        transport.startDiscovery()
    }

    /**
     * User-initiated connection request to a discovered endpoint.
     * Guards against duplicate in-flight requests and simultaneous connection collisions.
     */
    fun requestConnectionToDiscoveredPeer(endpointId: String) {
        val localAdvertisedName = currentAdvertisedName()
        synchronized(lock) {
            if (endpointId.isBlank()) return
            if (inFlightRequests.contains(endpointId)) return
            if (pendingApprovalsByEndpoint.containsKey(endpointId)) return
            if (awaitingHelloEndpoints.contains(endpointId)) return
            if (endpointRegistry.getNodeId(endpointId) != null) return

            inFlightRequests.add(endpointId)
            discoveredByEndpoint[endpointId]?.let { peer ->
                discoveredByEndpoint[endpointId] = peer.copy(requestInFlight = true)
            }
            lastError = null
            statusMessage = "Requesting connection..."
            publishStateLocked()
        }

        transport.requestConnection(
            localEndpointName = localAdvertisedName,
            endpointId = endpointId,
            onFailure = { code, msg ->
                synchronized(lock) {
                    inFlightRequests.remove(endpointId)
                    discoveredByEndpoint[endpointId]?.let { peer ->
                        discoveredByEndpoint[endpointId] = peer.copy(requestInFlight = false)
                    }
                    lastError = when (code) {
                        ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT ->
                            "Already connected to this peer."
                        ConnectionsStatusCodes.STATUS_ENDPOINT_IO_ERROR,
                        ConnectionsStatusCodes.STATUS_OUT_OF_ORDER_API_CALL ->
                            "Connection collision ($msg) — tap Connect on only ONE phone and retry."
                        else -> "Connection request failed: $msg"
                    }
                    refreshStatusMessageLocked()
                    publishStateLocked()
                }
            }
        )
    }

    /**
     * User tapped **Accept** after verifying the 4-digit authentication code.
     */
    fun acceptConnection(endpointId: String) {
        synchronized(lock) {
            val current = pendingApprovalsByEndpoint[endpointId] ?: return
            if (current.acceptedLocally) return
            pendingApprovalsByEndpoint[endpointId] = current.copy(acceptedLocally = true)
            statusMessage = "Accepted ${current.displayName} — waiting for peer confirmation..."
            publishStateLocked()
        }

        transport.acceptConnection(
            endpointId = endpointId,
            onFailure = { _, msg ->
                synchronized(lock) {
                    pendingApprovalsByEndpoint.remove(endpointId)
                    lastError = "Failed to accept connection: $msg"
                    refreshStatusMessageLocked()
                    publishStateLocked()
                }
            }
        )
    }

    /**
     * User tapped **Reject** on the connection approval dialog.
     */
    fun rejectConnection(endpointId: String) {
        synchronized(lock) {
            pendingApprovalsByEndpoint.remove(endpointId)
            refreshStatusMessageLocked()
            publishStateLocked()
        }

        transport.rejectConnection(
            endpointId = endpointId,
            onFailure = { _, msg ->
                synchronized(lock) {
                    lastError = "Reject failed: $msg"
                    publishStateLocked()
                }
            }
        )
    }

    /**
     * Disconnects a currently connected peer by its persistent `nodeId`.
     */
    fun disconnectPeer(nodeId: String) {
        val endpointId = endpointRegistry.getEndpointId(nodeId) ?: return
        transport.disconnect(endpointId)
        synchronized(lock) {
            endpointRegistry.unbindByEndpoint(endpointId)
            refreshStatusMessageLocked()
            publishStateLocked()
        }
    }

    fun clearError() {
        synchronized(lock) {
            lastError = null
            publishStateLocked()
        }
    }

    override fun connectedNodeIds(): Set<String> = endpointRegistry.connectedNodeIds()

    override fun getPeer(nodeId: String): PeerNode? = endpointRegistry.getPeer(nodeId)

    /**
     * Raw application byte transmission hook for Phase 4+ (`MessageRouter` + `PacketSerializer`).
     *
     * Resolves persistent [targetNodeId] to Nearby's active `endpointId` via [EndpointRegistry]
     * and wraps [bytes] in a [TransportFrameCodec.FRAME_APP_DATA] frame.
     */
    override fun sendBytes(
        targetNodeId: String,
        bytes: ByteArray,
        onResult: ((Boolean) -> Unit)?
    ): Boolean {
        val endpointId = endpointRegistry.getEndpointId(targetNodeId)
        if (endpointId == null) {
            onResult?.invoke(false)
            return false
        }

        val frame = try {
            TransportFrameCodec.encodeAppData(bytes)
        } catch (_: IllegalArgumentException) {
            onResult?.invoke(false)
            return false
        }

        transport.sendBytes(
            endpointId = endpointId,
            bytes = frame,
            onSuccess = { onResult?.invoke(true) },
            onFailure = { _, _ -> onResult?.invoke(false) }
        )
        return true
    }

    private fun sendLocalHelloHandshake(endpointId: String) {
        val localIdentity = identityRepository.identity.value
        val frame = TransportFrameCodec.encodeHello(
            HelloHandshake(
                nodeId = localIdentity.nodeId,
                displayName = localIdentity.displayName
            )
        )
        transport.sendBytes(
            endpointId = endpointId,
            bytes = frame,
            onFailure = { _, msg ->
                synchronized(lock) {
                    awaitingHelloEndpoints.remove(endpointId)
                    preHelloAppFrameBuffer.remove(endpointId)
                    lastError = "Identity handshake send failed: $msg"
                    refreshStatusMessageLocked()
                    publishStateLocked()
                }
                transport.disconnect(endpointId)
            }
        )
    }

    private fun handleIncomingHello(endpointId: String, hello: HelloHandshake) {
        val localNodeId = identityRepository.identity.value.nodeId
        if (hello.nodeId == localNodeId) {
            // Never allow binding to our own nodeId.
            transport.disconnect(endpointId)
            return
        }

        val boundPeer: PeerNode
        val bufferedFrames: List<ByteArray>
        synchronized(lock) {
            awaitingHelloEndpoints.remove(endpointId)
            discoveredByEndpoint.remove(endpointId)

            boundPeer = endpointRegistry.bind(
                endpointId = endpointId,
                nodeId = hello.nodeId,
                displayName = hello.displayName,
                nowMs = System.currentTimeMillis()
            )
            bufferedFrames = preHelloAppFrameBuffer.remove(endpointId)?.toList().orEmpty()
            lastError = null
            refreshStatusMessageLocked()
            publishStateLocked()
        }

        _peerConnectedEvents.tryEmit(boundPeer)

        for (payload in bufferedFrames) {
            _incomingBytes.tryEmit(IncomingBytes(fromNodeId = hello.nodeId, bytes = payload))
        }
    }

    private fun handleIncomingAppData(endpointId: String, appBytes: ByteArray) {
        val resolvedNodeId: String?
        synchronized(lock) {
            resolvedNodeId = endpointRegistry.getNodeId(endpointId)
            if (resolvedNodeId == null && awaitingHelloEndpoints.contains(endpointId)) {
                val queue = preHelloAppFrameBuffer.getOrPut(endpointId) { ArrayDeque() }
                if (queue.size < MAX_PRE_HELLO_BUFFER_FRAMES) {
                    queue.addLast(appBytes)
                }
                return
            }
        }

        if (resolvedNodeId != null) {
            _incomingBytes.tryEmit(IncomingBytes(fromNodeId = resolvedNodeId, bytes = appBytes))
        }
    }

    private fun currentAdvertisedName(): String {
        val id = identityRepository.identity.value
        return AdvertisedEndpointCodec.encode(
            displayName = id.displayName,
            nodeId = id.nodeId
        )
    }

    private fun refreshStatusMessageLocked() {
        val connectedCount = endpointRegistry.connectedNodeIds().size
        statusMessage = when {
            connectedCount > 0 && (isAdvertising || isDiscovering) ->
                "Connected to $connectedCount peer(s) • Radios active"
            connectedCount > 0 ->
                "Connected to $connectedCount peer(s)"
            isAdvertising && isDiscovering ->
                "Advertising & discovering nearby HopLink phones..."
            isAdvertising ->
                "Advertising active (discovery off)"
            isDiscovering ->
                "Discovering nearby HopLink phones..."
            else ->
                "Radios idle — tap Start Advertising & Discovery"
        }
    }

    private fun publishStateLocked() {
        val connectedPeers = endpointRegistry.connectedPeers()
        val disconnectedPeers = endpointRegistry.disconnectedKnownPeers()

        _uiState.value = ConnectionUiState(
            radioStatus = MeshRadioStatus(
                isAdvertising = isAdvertising,
                isDiscovering = isDiscovering,
                connectedPeerCount = connectedPeers.size,
                awaitingHandshakeCount = awaitingHelloEndpoints.size,
                statusMessage = statusMessage,
                lastError = lastError
            ),
            discoveredEndpoints = discoveredByEndpoint.values.toList(),
            pendingApprovals = pendingApprovalsByEndpoint.values.toList(),
            connectedPeers = connectedPeers,
            disconnectedPeers = disconnectedPeers
        )
    }

    companion object {
        private const val MAX_PRE_HELLO_BUFFER_FRAMES = 8
    }
}
