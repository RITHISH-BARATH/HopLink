package com.hoplink.data.local

import android.content.Context
import android.content.SharedPreferences
import com.hoplink.domain.routing.AllowedPeersNeighborFilter
import com.hoplink.domain.routing.NeighborFilter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class DemoNeighborConfig(
    val enabled: Boolean = false,
    val allowedIdentifiers: Set<String> = emptySet(),
    val roleHint: String? = null
)

/**
 * Persists the optional 4-Phone Demo Neighbor Restriction configuration locally.
 *
 * Default is `enabled = false` ([NeighborFilter.ALLOW_ALL]).
 * When enabled, packets are still transmitted strictly over real Google Nearby
 * Connections links, while [AllowedPeersNeighborFilter] restricts which adjacent
 * phones may exchange/relay packets with this phone.
 */
class DemoNeighborConfigStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(load())
    val config: StateFlow<DemoNeighborConfig> = _config.asStateFlow()

    private fun load(): DemoNeighborConfig {
        val enabled = prefs.getBoolean(KEY_ENABLED, false)
        val rawSet = prefs.getStringSet(KEY_ALLOWED_IDS, emptySet()).orEmpty()
        val cleaned = rawSet
            .map { it.trim().removePrefix("#") }
            .filter { it.isNotEmpty() }
            .toSet()
        val role = prefs.getString(KEY_ROLE_HINT, null)
        return DemoNeighborConfig(
            enabled = enabled,
            allowedIdentifiers = cleaned,
            roleHint = role
        )
    }

    fun update(
        enabled: Boolean = _config.value.enabled,
        allowedIdentifiers: Set<String> = _config.value.allowedIdentifiers,
        roleHint: String? = _config.value.roleHint
    ) {
        val cleaned = allowedIdentifiers
            .map { it.trim().removePrefix("#") }
            .filter { it.isNotEmpty() }
            .toSet()

        prefs.edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putStringSet(KEY_ALLOWED_IDS, cleaned)
            .putString(KEY_ROLE_HINT, roleHint)
            .apply()

        _config.value = DemoNeighborConfig(
            enabled = enabled,
            allowedIdentifiers = cleaned,
            roleHint = roleHint
        )
    }

    fun buildFilter(cfg: DemoNeighborConfig = _config.value): NeighborFilter {
        return if (cfg.enabled) {
            AllowedPeersNeighborFilter(cfg.allowedIdentifiers)
        } else {
            NeighborFilter.ALLOW_ALL
        }
    }

    companion object {
        private const val PREFS_NAME = "hoplink_demo_neighbor_prefs"
        private const val KEY_ENABLED = "demo_filter_enabled"
        private const val KEY_ALLOWED_IDS = "demo_allowed_ids"
        private const val KEY_ROLE_HINT = "demo_role_hint"
    }
}
