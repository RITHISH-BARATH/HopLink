package com.hoplink

import android.app.Application
import com.hoplink.data.local.DemoNeighborConfigStore
import com.hoplink.data.local.NodeIdentityStore
import com.hoplink.domain.identity.NodeIdentityRepository
import com.hoplink.domain.messaging.InMemoryMessageRepository
import com.hoplink.domain.messaging.MeshMessagingEngine
import com.hoplink.domain.messaging.MessageRepository
import com.hoplink.domain.routing.MessageRouter
import com.hoplink.network.ConnectionManager
import com.hoplink.network.EndpointRegistry
import com.hoplink.network.PermissionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Application entry point holding app-scoped dependencies.
 */
class HopLinkApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var identityRepository: NodeIdentityRepository
        private set

    lateinit var demoNeighborConfigStore: DemoNeighborConfigStore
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
        identityRepository = NodeIdentityStore(this)
        demoNeighborConfigStore = DemoNeighborConfigStore(this)
        endpointRegistry = EndpointRegistry()
        permissionManager = PermissionManager(this)
        connectionManager = ConnectionManager(
            context = this,
            identityRepository = identityRepository,
            endpointRegistry = endpointRegistry,
            permissionManager = permissionManager
        )
        messageRepository = InMemoryMessageRepository()
        messageRouter = MessageRouter(
            localNodeId = identityRepository.identity.value.nodeId,
            neighborFilter = demoNeighborConfigStore.buildFilter()
        )
        messagingEngine = MeshMessagingEngine(
            scope = appScope,
            router = messageRouter,
            messageRepository = messageRepository,
            transport = connectionManager,
            localDisplayNameProvider = { identityRepository.identity.value.displayName }
        )
    }

    fun updateDemoNeighborConfig(
        enabled: Boolean,
        allowedIdentifiers: Set<String>,
        roleHint: String?
    ) {
        demoNeighborConfigStore.update(
            enabled = enabled,
            allowedIdentifiers = allowedIdentifiers,
            roleHint = roleHint
        )
        messagingEngine.updateNeighborFilter(demoNeighborConfigStore.buildFilter())
    }
}
