package com.hoplink.data.local

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.hoplink.domain.identity.NodeIdentityRepository
import com.hoplink.domain.model.NodeIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Persists this device's permanent [NodeIdentity.nodeId] and user-chosen display name
 * in private app SharedPreferences so identity survives app restarts.
 */
class NodeIdentityStore(context: Context) : NodeIdentityRepository {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _identity = MutableStateFlow(loadOrCreateIdentity())
    override val identity: StateFlow<NodeIdentity> = _identity.asStateFlow()

    private fun loadOrCreateIdentity(): NodeIdentity {
        val existingNodeId = prefs.getString(KEY_NODE_ID, null)
        val nodeId = if (!existingNodeId.isNullOrBlank()) {
            existingNodeId
        } else {
            UUID.randomUUID().toString().also { generated ->
                prefs.edit().putString(KEY_NODE_ID, generated).apply()
            }
        }

        val defaultName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "HopLink User"
        val displayName = prefs.getString(KEY_DISPLAY_NAME, null)?.takeIf { it.isNotBlank() }
            ?: defaultName
        val onboardingCompleted = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)

        return NodeIdentity(
            nodeId = nodeId,
            displayName = displayName,
            onboardingCompleted = onboardingCompleted
        )
    }

    override fun updateDisplayName(newDisplayName: String) {
        val sanitized = sanitizeDisplayName(newDisplayName) ?: return
        prefs.edit().putString(KEY_DISPLAY_NAME, sanitized).apply()
        _identity.value = _identity.value.copy(displayName = sanitized)
    }

    override fun completeOnboarding(displayName: String) {
        val sanitized = sanitizeDisplayName(displayName) ?: _identity.value.displayName
        prefs.edit()
            .putString(KEY_DISPLAY_NAME, sanitized)
            .putBoolean(KEY_ONBOARDING_COMPLETED, true)
            .apply()
        _identity.value = _identity.value.copy(
            displayName = sanitized,
            onboardingCompleted = true
        )
    }

    private fun sanitizeDisplayName(raw: String): String? {
        val trimmed = raw.trim().take(MAX_DISPLAY_NAME_LENGTH)
        return trimmed.takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val PREFS_NAME = "hoplink_identity_prefs"
        private const val KEY_NODE_ID = "persistent_node_id"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
        const val MAX_DISPLAY_NAME_LENGTH = 32
    }
}
