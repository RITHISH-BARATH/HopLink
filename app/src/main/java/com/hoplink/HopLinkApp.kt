package com.hoplink

import android.app.Application
import com.hoplink.data.local.NodeIdentityStore
import com.hoplink.domain.identity.NodeIdentityRepository
import com.hoplink.network.ConnectionManager
import com.hoplink.network.EndpointRegistry
import com.hoplink.network.PermissionManager

/**
 * Application entry point holding app-scoped dependencies.
 */
class HopLinkApp : Application() {

    lateinit var identityRepository: NodeIdentityRepository
        private set

    lateinit var endpointRegistry: EndpointRegistry
        private set

    lateinit var permissionManager: PermissionManager
        private set

    lateinit var connectionManager: ConnectionManager
        private set

    override fun onCreate() {
        super.onCreate()
        identityRepository = NodeIdentityStore(this)
        endpointRegistry = EndpointRegistry()
        permissionManager = PermissionManager(this)
        connectionManager = ConnectionManager(
            context = this,
            identityRepository = identityRepository,
            endpointRegistry = endpointRegistry,
            permissionManager = permissionManager
        )
    }
}
