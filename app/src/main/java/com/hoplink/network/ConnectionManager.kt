package com.hoplink.network

import android.content.Context
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.hoplink.domain.identity.NodeIdentityRepository
import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.PeerNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Fully automatic Google Nearby Connections (`Strategy.P2P_CLUSTER`) mesh manager.
 *
 * Automatic mesh behavior:
 * 1. Automatically starts simultaneous advertising and discovery once onboarding is
 *    completed and runtime permissions are granted.
 * 2. On `onEndpointFound`, automatically initiates connections using a deterministic
 *    `nodeId` tie-breaker (`localShortTag < remoteShortTag` initiates immediately;
 *    `localShortTag > remoteShortTag` waits passively with an asymmetric-discovery
 *    fallback; unparseable tags use random jitter) to prevent connection collisions.
 * 3. On `onConnectionInitiated`, immediately auto-accepts HopLink peer connections.
 * 4. Marks a peer connected ONLY after `STATUS_OK` AND a verified `HELLO` handshake
 *    bind its persistent `nodeId` in [EndpointRegistry].
 */
class ConnectionManager(
    context: Context,
    private val scope: CoroutineScope,
    private val identityRepository: NodeIdentityRepository,
    val endpointRegistry: EndpointRegistry,
    val permissionManager: PermissionManager
) : MeshTransportPort {

    private val lock = Any()

    private var isAdvertising = false
    private var isDiscovering = false
    private var startingAdvertising = false
    private var startingDiscovery = false
    private var lastAdvertisedName: String? = null
    private var statusMessage = "Waiting for permissions to start offline mesh..."
    private var lastError: String? = null

    private val discoveredByEndpoint = LinkedHashMap<String, DiscoveredPeerUi>()
    private val inFlightRequests = LinkedHashSet<String>()
    private val connectingEndpoints = LinkedHashSet<String>()
    private val awaitingHelloEndpoints = LinkedHashSet<String>()
    private val scheduledConnectJobs = HashMap<String, Job>()
    private val preHelloAppFrameBuffer = LinkedHashMap<String, ArrayDeque<ByteArray>>()

    private val _uiState = MutableStateFlow(ConnectionUiState())
    val uiState: StateFlow<ConnectionUiState> = _uiState.asStateFlow()

    private val _incomingBytes = MutableSharedFlow<IncomingBytes>(extraBufferCapacity = 64)
    override val incomingBytes: SharedFlow<IncomingBytes> = _incomingBytes.asSharedFlow()

    private val _peerConnectedEvents = MutableSharedFlow<PeerNode>(extraBufferCapacity = 32)
    override val peerConnectedEvents: SharedFlow<PeerNode> = _peerConnectedEvents.asSharedFlow()

    private lateinit var transport: NearbyConnectionsTransport

    private val transportListener: NearbyConnectionsTransport.Listener =
        object : NearbyConnectionsTransport.Listener {
        override fun onAdvertisingStarted() {
            synchronized(lock) {
                startingAdvertising = false
                isAdvertising = true
                lastError = null
                refreshStatusMessageLocked()
                publishStateLocked()
            }
        }

        override fun onAdvertisingFailed(statusCode: Int, message: String) {
            synchronized(lock) {
                startingAdvertising = false
                isAdvertising = false
                lastError = "Advertising error: $message"
                refreshStatusMessageLocked()
                publishStateLocked()
            }
        }

        override fun onDiscoveryStarted() {
            synchronized(lock) {
                startingDiscovery = false
                isDiscovering = true
                lastError = null
                refreshStatusMessageLocked()
                publishStateLocked()
            }
        }

        override fun onDiscoveryFailed(statusCode: Int, message: String) {
            synchronized(lock) {
                startingDiscovery = false
                isDiscovering = false
                lastError = "Discovery error: $message"
                refreshStatusMessageLocked()
                publishStateLocked()
            }
        }

        override fun onEndpointFound(endpointId: String, endpointName: String, serviceId: String) {
            if (serviceId != HopLinkConstants.SERVICE_ID) return
            val parsed = AdvertisedEndpointCodec.decode(endpointName)
            val localNodeId = identityRepository.identity.value.nodeId
            val localShortTag = localNodeId.take(8).lowercase()
            val remoteShortTag = parsed.shortNodeTag?.lowercase()

            if (remoteShortTag != null && remoteShortTag == localShortTag) {
                return
            }

            synchronized(lock) {
                // Skip if this endpoint or persistent nodeId is already connected or connecting.
                if (endpointRegistry.getNodeId(endpointId) != null) return
                if (connectingEndpoints.contains(endpointId)) return
                if (awaitingHelloEndpoints.contains(endpointId)) return
                if (remoteShortTag != null && isShortTagAlreadyConnectedLocked(remoteShortTag)) {
                    return
                }

                val tieDecision = AdvertisedEndpointCodec.shouldInitiateAutoConnect(
                    localNodeId = localNodeId,
                    remoteShortNodeTag = remoteShortTag
                )
                val phaseLabel = when (tieDecision) {
                    true -> "Auto-connecting..."
                    false -> "Awaiting peer link..."
                    null -> "Auto-connecting..."
                }

                discoveredByEndpoint[endpointId] = DiscoveredPeerUi(
                    endpointId = endpointId,
                    advertisedName = endpointName,
                    displayName = parsed.displayName,
                    shortNodeTag = parsed.shortNodeTag,
                    connectionPhase = phaseLabel,
                    discoveredAtMs = System.currentTimeMillis()
                )
                publishStateLocked()

                scheduleTieBrokenAutoConnectLocked(endpointId, remoteShortTag, tieDecision)
            }
        }

        override fun onEndpointLost(endpointId: String) {
            synchronized(lock) {
                cancelScheduledConnectLocked(endpointId)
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
                cancelScheduledConnectLocked(endpointId)
                inFlightRequests.remove(endpointId)
                connectingEndpoints.add(endpointId)

                discoveredByEndpoint[endpointId]?.let { existing ->
                    discoveredByEndpoint[endpointId] = existing.copy(
                        connectionPhase = "Accepting link..."
                    )
                }
                lastError = null
                statusMessage = "Establishing mesh link with ${parsed.displayName}..."
                publishStateLocked()
            }

            // Immediately auto-accept incoming & outgoing HopLink connections
            transport.acceptConnection(
                endpointId = endpointId,
                onFailure = { _, msg ->
                    synchronized(lock) {
                        connectingEndpoints.remove(endpointId)
                        lastError = "Auto-accept failed: $msg"
                        refreshStatusMessageLocked()
                        publishStateLocked()
                        scheduleRetryIfStillDiscoveredLocked(endpointId)
                    }
                }
            )
        }

        override fun onConnectionResult(endpointId: String, statusCode: Int, statusMessage: String) {
            var shouldSendHello = false
            synchronized(lock) {
                cancelScheduledConnectLocked(endpointId)
                inFlightRequests.remove(endpointId)
                connectingEndpoints.remove(endpointId)

                when (statusCode) {
                    ConnectionsStatusCodes.STATUS_OK -> {
                        discoveredByEndpoint.remove(endpointId)
                        lastError = null
                        if (endpointRegistry.getNodeId(endpointId) == null) {
                            awaitingHelloEndpoints.add(endpointId)
                            this@ConnectionManager.statusMessage =
                                "Verifying peer node identity..."
                        } else {
                            refreshStatusMessageLocked()
                        }
                        shouldSendHello = true
                    }

                    else -> {
                        discoveredByEndpoint[endpointId]?.let { existing ->
                            discoveredByEndpoint[endpointId] = existing.copy(
                                connectionPhase = "Retrying..."
                            )
                        }
                        refreshStatusMessageLocked()
                        scheduleRetryIfStillDiscoveredLocked(endpointId)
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
                cancelScheduledConnectLocked(endpointId)
                inFlightRequests.remove(endpointId)
                connectingEndpoints.remove(endpointId)
                awaitingHelloEndpoints.remove(endpointId)
                preHelloAppFrameBuffer.remove(endpointId)

                val disconnectedNodeId = endpointRegistry.unbindByEndpoint(endpointId)
                val peerName = disconnectedNodeId?.let { endpointRegistry.getPeer(it)?.displayName }
                statusMessage = if (peerName != null) {
                    "$peerName moved out of range — auto-scanning"
                } else {
                    "Peer disconnected — auto-scanning"
                }
                refreshStatusMessageLocked()
                publishStateLocked()
            }

            // Ensure advertising & discovery continue running for automatic reconnection
            ensureAutoMeshRunning()
        }

        override fun onBytesReceived(endpointId: String, bytes: ByteArray) {
            when (val frame = TransportFrameCodec.decode(bytes)) {
                is DecodedTransportFrame.Hello -> handleIncomingHello(endpointId, frame.handshake)
                is DecodedTransportFrame.AppData -> handleIncomingAppData(endpointId, frame.payload)
                is DecodedTransportFrame.Invalid -> {
                    // Drop malformed or oversized frames silently.
                }
            }
        }
    }

    init {
        transport = NearbyConnectionsTransport(context, transportListener)

        // Reactively start radios as soon as onboarding completes and update advertised name if edited
        scope.launch {
            identityRepository.identity.collect { identity ->
                if (identity.onboardingCompleted) {
                    val desiredName = AdvertisedEndpointCodec.encode(
                        displayName = identity.displayName,
                        nodeId = identity.nodeId
                    )
                    val shouldRestartAdvertising = synchronized(lock) {
                        isAdvertising && lastAdvertisedName != null && lastAdvertisedName != desiredName
                    }
                    if (shouldRestartAdvertising) {
                        restartAdvertisingWithLatestName()
                    } else {
                        ensureAutoMeshRunning()
                    }
                }
            }
        }

        // Periodic self-healing watchdog for radios and pending discovered peers
        scope.launch {
            while (isActive) {
                delay(AUTO_HEAL_INTERVAL_MS)
                if (identityRepository.identity.value.onboardingCompleted) {
                    ensureAutoMeshRunning()
                    retryUnconnectedDiscoveredPeers()
                }
            }
        }
    }

    /**
     * Automatically starts simultaneous advertising and discovery whenever onboarding is
     * complete and all required Nearby permissions are granted. Safe to call repeatedly.
     */
    fun ensureAutoMeshRunning() {
        if (!identityRepository.identity.value.onboardingCompleted) return

        val snapshot = permissionManager.evaluate()
        if (!snapshot.allGranted) {
            synchronized(lock) {
                statusMessage = "Nearby permissions needed for automatic offline mesh"
                publishStateLocked()
            }
            return
        }

        val advertisedName = currentAdvertisedName()
        var needAdvertise = false
        var needDiscover = false

        synchronized(lock) {
            lastError = if (snapshot.locationToggleRequiredAndOff) {
                snapshot.summaryMessage
            } else {
                lastError
            }
            if (!isAdvertising && !startingAdvertising) {
                startingAdvertising = true
                lastAdvertisedName = advertisedName
                needAdvertise = true
            }
            if (!isDiscovering && !startingDiscovery) {
                startingDiscovery = true
                needDiscover = true
            }
            if (needAdvertise || needDiscover) {
                refreshStatusMessageLocked()
                publishStateLocked()
            }
        }

        if (needAdvertise) {
            transport.startAdvertising(advertisedName)
        }
        if (needDiscover) {
            transport.startDiscovery()
        }
    }

    /**
     * Refreshes Nearby discovery scan while keeping active mesh connections alive.
     */
    fun refreshDiscovery() {
        val snapshot = permissionManager.evaluate()
        if (!snapshot.allGranted) {
            ensureAutoMeshRunning()
            return
        }
        transport.stopDiscovery()
        synchronized(lock) {
            isDiscovering = false
            startingDiscovery = true
            for (ep in discoveredByEndpoint.keys.toList()) {
                cancelScheduledConnectLocked(ep)
            }
            discoveredByEndpoint.clear()
            inFlightRequests.clear()
            statusMessage = "Refreshing nearby peer scan..."
            publishStateLocked()
        }
        transport.startDiscovery()
        ensureAutoMeshRunning()
    }

    private fun restartAdvertisingWithLatestName() {
        if (!permissionManager.hasAllRequiredPermissions()) return
        val newName = currentAdvertisedName()
        transport.stopAdvertising()
        synchronized(lock) {
            isAdvertising = false
            startingAdvertising = true
            lastAdvertisedName = newName
            publishStateLocked()
        }
        transport.startAdvertising(newName)
    }

    private fun scheduleTieBrokenAutoConnectLocked(
        endpointId: String,
        remoteShortTag: String?,
        tieDecision: Boolean?
    ) {
        if (scheduledConnectJobs.containsKey(endpointId)) return
        if (inFlightRequests.contains(endpointId)) return
        if (connectingEndpoints.contains(endpointId)) return
        if (awaitingHelloEndpoints.contains(endpointId)) return
        if (endpointRegistry.getNodeId(endpointId) != null) return

        val delayMs = when (tieDecision) {
            true -> INITIATOR_SETTLE_DELAY_MS
            null -> Random.nextLong(FALLBACK_JITTER_MIN_MS, FALLBACK_JITTER_MAX_MS)
            false -> PASSIVE_ASYMMETRIC_FALLBACK_MS + Random.nextLong(0L, 800L)
        }

        scheduledConnectJobs[endpointId] = scope.launch {
            delay(delayMs)
            attemptAutoRequestConnection(endpointId, remoteShortTag)
        }
    }

    private fun scheduleRetryIfStillDiscoveredLocked(endpointId: String) {
        if (!discoveredByEndpoint.containsKey(endpointId)) return
        if (scheduledConnectJobs.containsKey(endpointId)) return

        val remoteShortTag = discoveredByEndpoint[endpointId]?.shortNodeTag?.lowercase()
        val retryDelay = Random.nextLong(RETRY_JITTER_MIN_MS, RETRY_JITTER_MAX_MS)
        scheduledConnectJobs[endpointId] = scope.launch {
            delay(retryDelay)
            attemptAutoRequestConnection(endpointId, remoteShortTag)
        }
    }

    private fun retryUnconnectedDiscoveredPeers() {
        val localNodeId = identityRepository.identity.value.nodeId
        synchronized(lock) {
            val staleTags = mutableListOf<String>()
            for ((endpointId, item) in discoveredByEndpoint.entries) {
                val remoteTag = item.shortNodeTag?.lowercase()
                if (remoteTag != null && isShortTagAlreadyConnectedLocked(remoteTag)) {
                    staleTags.add(endpointId)
                    continue
                }
                val tieDecision = AdvertisedEndpointCodec.shouldInitiateAutoConnect(
                    localNodeId = localNodeId,
                    remoteShortNodeTag = remoteTag
                )
                scheduleTieBrokenAutoConnectLocked(endpointId, remoteTag, tieDecision)
            }
            for (ep in staleTags) {
                cancelScheduledConnectLocked(ep)
                discoveredByEndpoint.remove(ep)
            }
            if (staleTags.isNotEmpty()) {
                publishStateLocked()
            }
        }
    }

    private fun attemptAutoRequestConnection(endpointId: String, remoteShortTag: String?) {
        val localAdvertisedName = currentAdvertisedName()
        synchronized(lock) {
            scheduledConnectJobs.remove(endpointId)
            if (!discoveredByEndpoint.containsKey(endpointId)) return
            if (inFlightRequests.contains(endpointId)) return
            if (connectingEndpoints.contains(endpointId)) return
            if (awaitingHelloEndpoints.contains(endpointId)) return
            if (endpointRegistry.getNodeId(endpointId) != null) return
            if (remoteShortTag != null && isShortTagAlreadyConnectedLocked(remoteShortTag)) {
                discoveredByEndpoint.remove(endpointId)
                publishStateLocked()
                return
            }

            inFlightRequests.add(endpointId)
            discoveredByEndpoint[endpointId]?.let { peer ->
                discoveredByEndpoint[endpointId] = peer.copy(
                    connectionPhase = "Requesting link..."
                )
            }
            publishStateLocked()
        }

        transport.requestConnection(
            localEndpointName = localAdvertisedName,
            endpointId = endpointId,
            onFailure = { code, _ ->
                synchronized(lock) {
                    inFlightRequests.remove(endpointId)
                    when (code) {
                        ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT -> {
                            discoveredByEndpoint.remove(endpointId)
                        }
                        ConnectionsStatusCodes.STATUS_ENDPOINT_UNKNOWN -> {
                            // Endpoint rotated or moved away; wait for fresh discovery
                            discoveredByEndpoint.remove(endpointId)
                        }
                        else -> {
                            discoveredByEndpoint[endpointId]?.let { peer ->
                                discoveredByEndpoint[endpointId] = peer.copy(
                                    connectionPhase = "Retrying..."
                                )
                            }
                            scheduleRetryIfStillDiscoveredLocked(endpointId)
                        }
                    }
                    refreshStatusMessageLocked()
                    publishStateLocked()
                }
            }
        )
    }

    private fun cancelScheduledConnectLocked(endpointId: String) {
        scheduledConnectJobs.remove(endpointId)?.cancel()
    }

    private fun isShortTagAlreadyConnectedLocked(shortTagLower: String): Boolean {
        return endpointRegistry.connectedNodeIds().any { connectedId ->
            connectedId.lowercase().startsWith(shortTagLower)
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
                    lastError = "Identity handshake failed: $msg"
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
            transport.disconnect(endpointId)
            return
        }

        val boundPeer: PeerNode
        val bufferedFrames: List<ByteArray>
        synchronized(lock) {
            cancelScheduledConnectLocked(endpointId)
            inFlightRequests.remove(endpointId)
            connectingEndpoints.remove(endpointId)
            awaitingHelloEndpoints.remove(endpointId)
            discoveredByEndpoint.remove(endpointId)

            // Also remove any stale discovered entries matching this peer's short tag
            val remoteShort = hello.nodeId.take(8).lowercase()
            val matchingDiscovered = discoveredByEndpoint.entries
                .filter { it.value.shortNodeTag?.lowercase() == remoteShort }
                .map { it.key }
            for (ep in matchingDiscovered) {
                cancelScheduledConnectLocked(ep)
                discoveredByEndpoint.remove(ep)
            }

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
        val connectingCount = connectingEndpoints.size + awaitingHelloEndpoints.size
        statusMessage = when {
            connectedCount > 0 ->
                "Mesh active • $connectedCount peer(s) connected"
            connectingCount > 0 ->
                "Establishing automatic link ($connectingCount)..."
            isAdvertising && isDiscovering ->
                "Mesh active • Automatically discovering & connecting nearby phones"
            startingAdvertising || startingDiscovery || isAdvertising || isDiscovering ->
                "Starting automatic offline mesh radios..."
            else ->
                "Waiting for Nearby permissions..."
        }
    }

    private fun publishStateLocked() {
        val connectedPeers = endpointRegistry.connectedPeers()
        val disconnectedPeers = endpointRegistry.disconnectedKnownPeers()
        val activeConnecting =
            inFlightRequests.size + connectingEndpoints.size + awaitingHelloEndpoints.size

        _uiState.value = ConnectionUiState(
            radioStatus = MeshRadioStatus(
                isAdvertising = isAdvertising,
                isDiscovering = isDiscovering,
                connectedPeerCount = connectedPeers.size,
                connectingPeerCount = activeConnecting,
                statusMessage = statusMessage,
                lastError = lastError
            ),
            discoveredEndpoints = discoveredByEndpoint.values.toList(),
            connectedPeers = connectedPeers,
            disconnectedPeers = disconnectedPeers
        )
    }

    companion object {
        private const val MAX_PRE_HELLO_BUFFER_FRAMES = 8
        private const val INITIATOR_SETTLE_DELAY_MS = 150L
        private const val PASSIVE_ASYMMETRIC_FALLBACK_MS = 4_800L
        private const val FALLBACK_JITTER_MIN_MS = 450L
        private const val FALLBACK_JITTER_MAX_MS = 1_550L
        private const val RETRY_JITTER_MIN_MS = 2_200L
        private const val RETRY_JITTER_MAX_MS = 3_600L
        private const val AUTO_HEAL_INTERVAL_MS = 8_000L
    }
}
