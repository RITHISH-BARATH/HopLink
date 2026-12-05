package com.hoplink.domain.identity

import com.hoplink.domain.model.NodeIdentity
import kotlinx.coroutines.flow.StateFlow

/**
 * Abstraction for reading and updating this device's persistent [NodeIdentity].
 */
interface NodeIdentityRepository {
    val identity: StateFlow<NodeIdentity>

    fun updateDisplayName(newDisplayName: String)

    fun completeOnboarding(displayName: String)
}
