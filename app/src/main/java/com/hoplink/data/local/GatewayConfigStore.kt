package com.hoplink.data.local

import android.content.Context
import android.content.SharedPreferences
import com.hoplink.domain.model.ServiceContacts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persists the configurable Internet Gateway Server URL in private SharedPreferences
 * so teams can point online gateway phones at any live `https://.../api/sos` endpoint
 * without recompiling the APK.
 */
class GatewayConfigStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _serverUrl = MutableStateFlow(loadUrl())
    val serverUrl: StateFlow<String> = _serverUrl.asStateFlow()

    private fun loadUrl(): String {
        return prefs.getString(KEY_SERVER_URL, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: ServiceContacts.DEFAULT_GATEWAY_URL
    }

    fun updateServerUrl(newUrl: String): Boolean {
        val trimmed = newUrl.trim()
        if (!isValidHttpUrl(trimmed)) return false
        prefs.edit().putString(KEY_SERVER_URL, trimmed).apply()
        _serverUrl.value = trimmed
        return true
    }

    fun resetToDefault() {
        prefs.edit().putString(KEY_SERVER_URL, ServiceContacts.DEFAULT_GATEWAY_URL).apply()
        _serverUrl.value = ServiceContacts.DEFAULT_GATEWAY_URL
    }

    companion object {
        private const val PREFS_NAME = "hoplink_gateway_prefs"
        private const val KEY_SERVER_URL = "gateway_server_url"

        fun isValidHttpUrl(candidate: String): Boolean {
            val lower = candidate.trim().lowercase()
            return (lower.startsWith("https://") || lower.startsWith("http://")) &&
                candidate.length in 10..512 &&
                candidate.none { it.isWhitespace() }
        }
    }
}
