package com.hoplink

import android.app.Application
import com.hoplink.data.local.NodeIdentityStore
import com.hoplink.domain.identity.NodeIdentityRepository
import com.hoplink.network.EndpointRegistry

/**
 * Application entry point holding app-scoped dependencies.
 *
 * Kept intentionally simple (manual dependency container) so the whole team can
 * trace every dependency without Hilt/Dagger boilerplate.
 */
class HopLinkApp : Application() {

    lateinit var identityRepository: NodeIdentityRepository
        private set

    lateinit var endpointRegistry: EndpointRegistry
        private set

    override fun onCreate() {
        super.onCreate()
        identityRepository = NodeIdentityStore(this)
        endpointRegistry = EndpointRegistry()
    }
}
