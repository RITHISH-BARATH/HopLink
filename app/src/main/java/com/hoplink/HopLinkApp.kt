package com.hoplink

import android.app.Application
import com.hoplink.data.local.GatewayConfigStore
import com.hoplink.data.local.NodeIdentityStore
import com.hoplink.data.local.db.HopLinkDatabase
import com.hoplink.data.local.store.RoomForwardingQueueStore
import com.hoplink.data.local.store.RoomMessageRepository
import com.hoplink.data.local.store.RoomOutboundMessageStore
import com.hoplink.data.local.store.RoomSeenPacketStore
import com.hoplink.domain.identity.NodeIdentityRepository
import com.hoplink.domain.messaging.MeshMessagingEngine
import com.hoplink.domain.messaging.MessageRepository
import com.hoplink.domain.routing.MessageRouter
import com.hoplink.domain.routing.NeighborFilter
import com.hoplink.network.AndroidInternetGatewayPort
import com.hoplink.network.ConnectionManager
import com.hoplink.network.EndpointRegistry
import com.hoplink.network.PermissionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application entry point holding app-scoped dependencies.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HopLinkApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dbWriteScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    lateinit var database: HopLinkDatabase
        private set

    lateinit var identityRepository: NodeIdentityRepository
        private set

    lateinit var gatewayConfigStore: GatewayConfigStore
        private set

    lateinit var internetGatewayPort: AndroidInternetGatewayPort
        private set

    lateinit var endpointRegistry: EndpointRegistry
        private set

    lateinit var permissionManager: PermissionManager
        private set

    lateinit var connectionManager: ConnectionManager
        private set

    lateinit var messageRepository: MessageRepository
        private set

    lateinit var messageRouter: MessageRouter
        private set

    lateinit var messagingEngine: MeshMessagingEngine
        private set

    override fun onCreate() {
        super.onCreate()
        database = HopLinkDatabase.create(this)
        identityRepository = NodeIdentityStore(this)
        gatewayConfigStore = GatewayConfigStore(this)
        internetGatewayPort = AndroidInternetGatewayPort(this, gatewayConfigStore)
        endpointRegistry = EndpointRegistry()
        permissionManager = PermissionManager(this)
        connectionManager = ConnectionManager(
            context = this,
            scope = appScope,
            identityRepository = identityRepository,
            endpointRegistry = endpointRegistry,
            permissionManager = permissionManager
        )

        val roomMessageRepo = RoomMessageRepository(
            messageDao = database.messageDao(),
            peerProfileDao = database.peerProfileDao(),
            dbWriteScope = dbWriteScope
        )
        val roomSeenStore = RoomSeenPacketStore(
            dao = database.seenPacketDao(),
            dbWriteScope = dbWriteScope
        )
        val roomOutboundStore = RoomOutboundMessageStore(
            dao = database.pendingOutboundDao(),
            dbWriteScope = dbWriteScope
        )
        val roomForwardingStore = RoomForwardingQueueStore(
            dao = database.forwardingQueueDao(),
            dbWriteScope = dbWriteScope
        )

        messageRepository = roomMessageRepo
        messageRouter = MessageRouter(
            localNodeId = identityRepository.identity.value.nodeId,
            seenPacketStore = roomSeenStore,
            forwardingQueueStore = roomForwardingStore,
            outboundMessageStore = roomOutboundStore,
            neighborFilter = NeighborFilter.ALLOW_ALL
        )
        messagingEngine = MeshMessagingEngine(
            scope = appScope,
            router = messageRouter,
            messageRepository = roomMessageRepo,
            transport = connectionManager,
            gatewayPort = internetGatewayPort,
            localDisplayNameProvider = { identityRepository.identity.value.displayName },
            enableBackgroundMaintenance = true,
            autoAnnounceOnPeerConnect = true,
            maintenanceIntervalMs = 15_000L,
            presenceAnnounceIntervalMs = 30_000L
        )

        dbWriteScope.launch {
            val nowMs = System.currentTimeMillis()
            roomSeenStore.hydrateFromDatabase(nowMs)
            roomOutboundStore.hydrateFromDatabase(nowMs)
            roomForwardingStore.hydrateFromDatabase(nowMs)
            roomMessageRepo.hydrateFromDatabase()
            messagingEngine.runMaintenanceTick()
        }
    }
}
