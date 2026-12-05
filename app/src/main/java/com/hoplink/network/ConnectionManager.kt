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
 * Fully automatic Google Nearby Connections (`Strategy.P2P_CLUSTER`) mesh manager
 * with active zombie-link detection and eviction:
 *
 * - Sends a 1-byte `PING` keep-alive every 5 seconds to all connected endpoints.
 * - Updates `lastSeenMs` per endpoint on every incoming `PING`, `HELLO`, or `APP_DATA`.
 * - Evicts any connected endpoint silent for > 15 seconds via `disconnectFromEndpoint`.
 * - Evicts any endpoint immediately on 2 consecutive `PayloadTransferUpdate.Status.FAILURE`
 *   events (resetting the failure count on `SUCCESS` or any incoming payload).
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

    private val endpointLastSeenMs = HashMap<String, Long>()
    private val consecutiveTransferFailures = HashMap<String, Int>()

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

            override fun onConnectionResult(
                endpointId: String,
                statusCode: Int,
                statusMessage: String
            ) {
                var shouldSendHello = false
                synchronized(lock) {
                    cancelScheduledConnectLocked(endpointId)
                    inFlightRequests.remove(endpointId)
                    connectingEndpoints.remove(endpointId)

                    when (statusCode) {
                        ConnectionsStatusCodes.STATUS_OK -> {
                            discoveredByEndpoint.remove(endpointId)
                            endpointLastSeenMs[endpointId] = System.currentTimeMillis()
                            consecutiveTransferFailures[endpointId] = 0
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
                            endpointLastSeenMs.remove(endpointId)
                            consecutiveTransferFailures.remove(endpointId)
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
                    cleanupDisconnectedEndpointLocked(endpointId, reasonSuffix = "moved out of range")
                    publishStateLocked()
                }
                ensureAutoMeshRunning()
            }

            override fun onBytesReceived(endpointId: String, bytes: ByteArray) {
                val decoded = TransportFrameCodec.decode(bytes)
                if (decoded !is DecodedTransportFrame.Invalid) {
                    synchronized(lock) {
                        endpointLastSeenMs[endpointId] = System.currentTimeMillis()
                        consecutiveTransferFailures[endpointId] = 0
                    }
                }

                when (decoded) {
                    is DecodedTransportFrame.Ping -> {
                        // Heartbeat handled strictly at transport layer; bypasses MessageRouter.
                    }
                    is DecodedTransportFrame.Hello -> handleIncomingHello(endpointId, decoded.handshake)
                    is DecodedTransportFrame.AppData -> handleIncomingAppData(endpointId, decoded.payload)
                    is DecodedTransportFrame.Invalid -> Unit
                }
            }

            override fun onPayloadTransferSuccess(endpointId: String) {
                synchronized(lock) {
                    consecutiveTransferFailures[endpointId] = 0
                }
            }

            override fun onPayloadTransferFailure(endpointId: String) {
                recordTransferFailureAndMaybeEvict(endpointId)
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

        // 5-second PING keep-alive + 15-second zombie-link eviction loop
        scope.launch {
            while (isActive) {
                delay(PING_INTERVAL_MS)
                sendHeartbeatsAndEvictZombies()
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

    private fun sendHeartbeatsAndEvictZombies() {
        val now = System.currentTimeMillis()
        val staleEndpoints = mutableListOf<String>()
        val healthyEndpoints = mutableListOf<String>()

        synchronized(lock) {
            for (ep in endpointRegistry.connectedEndpointIds()) {
                val lastSeen = endpointLastSeenMs[ep] ?: now.also { endpointLastSeenMs[ep] = it }
                if (now - lastSeen > ZOMBIE_INACTIVITY_TIMEOUT_MS) {
                    staleEndpoints.add(ep)
                } else {
                    healthyEndpoints.add(ep)
                }
            }
            // Also evict stuck handshakes that never completed HELLO within 15s
            for (ep in awaitingHelloEndpoints.toList()) {
                val lastSeen = endpointLastSeenMs[ep] ?: now
                if (now - lastSeen > ZOMBIE_INACTIVITY_TIMEOUT_MS) {
                    staleEndpoints.add(ep)
                }
            }
        }

        for (zombieEp in staleEndpoints.distinct()) {
            evictZombieEndpoint(zombieEp, "link timeout")
        }

        if (healthyEndpoints.isNotEmpty()) {
            val pingBytes = TransportFrameCodec.encodePing()
            for (ep in healthyEndpoints) {
                transport.sendBytes(
                    endpointId = ep,
                    bytes = pingBytes,
                    onFailure = { _, _ ->
                        recordTransferFailureAndMaybeEvict(ep)
                    }
                )
            }
        }
    }

    private fun recordTransferFailureAndMaybeEvict(endpointId: String) {
        val shouldEvict = synchronized(lock) {
            val isTracked = endpointRegistry.getNodeId(endpointId) != null ||
                awaitingHelloEndpoints.contains(endpointId)
            if (!isTracked) {
                false
            } else {
                val updated = (consecutiveTransferFailures[endpointId] ?: 0) + 1
                consecutiveTransferFailures[endpointId] = updated
                updated >= MAX_CONSECUTIVE_TRANSFER_FAILURES
            }
        }

        if (shouldEvict) {
            evictZombieEndpoint(endpointId, "repeated transfer failure")
        }
    }

    private fun evictZombieEndpoint(endpointId: String, reason: String) {
        transport.disconnect(endpointId)
        synchronized(lock) {
            cleanupDisconnectedEndpointLocked(endpointId, reasonSuffix = reason)
            publishStateLocked()
        }
        ensureAutoMeshRunning()
    }

    private fun cleanupDisconnectedEndpointLocked(endpointId: String, reasonSuffix: String) {
        cancelScheduledConnectLocked(endpointId)
        inFlightRequests.remove(endpointId)
        connectingEndpoints.remove(endpointId)
        awaitingHelloEndpoints.remove(endpointId)
        preHelloAppFrameBuffer.remove(endpointId)
        discoveredByEndpoint.remove(endpointId)
        endpointLastSeenMs.remove(endpointId)
        consecutiveTransferFailures.remove(endpointId)

        val disconnectedNodeId = endpointRegistry.unbindByEndpoint(endpointId)
        val peerName = disconnectedNodeId?.let { endpointRegistry.getPeer(it)?.displayName }
        statusMessage = if (peerName != null) {
            "$peerName disconnected ($reasonSuffix) — auto-scanning"
        } else {
            "Peer disconnected ($reasonSuffix) — auto-scanning"
        }
        refreshStatusMessageLocked()
    }

    /**
     * Automatically starts simultaneous advertising and discovery whenever onboarding is
     * complete and all required Nearby permissions are granted.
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
            onFailure = { _, _ ->
                recordTransferFailureAndMaybeEvict(endpointId)
                onResult?.invoke(false)
            }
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
                    endpointLastSeenMs.remove(endpointId)
                    consecutiveTransferFailures.remove(endpointId)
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
            val now = System.currentTimeMillis()
            cancelScheduledConnectLocked(endpointId)
            inFlightRequests.remove(endpointId)
            connectingEndpoints.remove(endpointId)
            awaitingHelloEndpoints.remove(endpointId)
            discoveredByEndpoint.remove(endpointId)
            endpointLastSeenMs[endpointId] = now
            consecutiveTransferFailures[endpointId] = 0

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
                nowMs = now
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

        private const val PING_INTERVAL_MS = 5_000L
        private const val ZOMBIE_INACTIVITY_TIMEOUT_MS = 15_000L
        private const val MAX_CONSECUTIVE_TRANSFER_FAILURES = 2
    }
}
