package com.hoplink.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.hoplink.data.local.GatewayConfigStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Android implementation of [InternetGatewayPort] using [ConnectivityManager]
 * (`NET_CAPABILITY_INTERNET` + `NET_CAPABILITY_VALIDATED`) and standard
 * [HttpURLConnection] on [Dispatchers.IO] with an 8-second timeout.
 */
class AndroidInternetGatewayPort(
    context: Context,
    private val gatewayConfigStore: GatewayConfigStore
) : InternetGatewayPort {

    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _onlineState = MutableStateFlow(checkValidatedInternet())
    val onlineState: StateFlow<Boolean> = _onlineState.asStateFlow()

    init {
        val cm = connectivityManager
        if (cm != null) {
            runCatching {
                cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        _onlineState.value = checkValidatedInternet()
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities
                    ) {
                        _onlineState.value = checkValidatedInternet()
                    }

                    override fun onLost(network: Network) {
                        _onlineState.value = checkValidatedInternet()
                    }
                })
            }
        }
    }

    override fun isOnline(): Boolean {
        val current = checkValidatedInternet()
        _onlineState.value = current
        return current
    }

    fun refreshOnlineState(): Boolean = isOnline()

    override suspend fun uploadServiceAlert(payload: GatewayAlertPayload): Boolean =
        withContext(Dispatchers.IO) {
            val endpointUrl = gatewayConfigStore.serverUrl.value.trim()
            if (!GatewayConfigStore.isValidHttpUrl(endpointUrl)) {
                return@withContext false
            }

            val jsonBodyBytes = GatewayAlertSerializer.encodeToJson(payload).encodeToByteArray()
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = HTTP_TIMEOUT_MS
                    readTimeout = HTTP_TIMEOUT_MS
                    doOutput = true
                    useCaches = false
                    setFixedLengthStreamingMode(jsonBodyBytes.size)
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                }

                connection.outputStream.use { out ->
                    out.write(jsonBodyBytes)
                    out.flush()
                }

                val responseCode = connection.responseCode
                responseCode in 200..299
            } catch (_: Exception) {
                false
            } finally {
                connection?.disconnect()
            }
        }

    private fun checkValidatedInternet(): Boolean {
        val cm = connectivityManager ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    companion object {
        private const val HTTP_TIMEOUT_MS = 8_000
    }
}
