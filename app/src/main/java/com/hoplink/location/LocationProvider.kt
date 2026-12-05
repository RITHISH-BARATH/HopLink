package com.hoplink.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

data class LocationFix(val latitude: Double, val longitude: Double, val isCached: Boolean)

class LocationUnavailableException(message: String) : Exception(message)

/** GPS-first location acquisition with a bounded wait and an honest cached-fix fallback. */
class LocationProvider(context: Context) {
    private val appContext = context.applicationContext
    private val locationManager =
        appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    suspend fun getCurrentOrCached(timeoutMs: Long = 5_000L): LocationFix {
        val fineGranted = ContextCompat.checkSelfPermission(
            appContext, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            appContext, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted && !coarseGranted) {
            throw LocationUnavailableException("Location permission is required to share your location.")
        }
        if (!LocationManagerCompat.isLocationEnabled(locationManager)) {
            throw LocationUnavailableException("Turn on Location to share your current position.")
        }

        val currentProvider = when {
            fineGranted && runCatching { locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) ->
                LocationManager.GPS_PROVIDER
            coarseGranted && runCatching { locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) ->
                LocationManager.NETWORK_PROVIDER
            else -> null
        }
        val current = currentProvider?.let { provider ->
            runCatching { withTimeoutOrNull(timeoutMs) { requestSingleFix(provider) } }.getOrNull()
        }
        current?.let { return it.toFix(isCached = false) }

        val cached = runCatching {
            locationManager.getProviders(false)
                .mapNotNull { provider -> locationManager.getLastKnownLocation(provider) }
                .maxByOrNull { it.time }
        }.getOrNull()
        return cached?.toFix(isCached = true)
            ?: throw LocationUnavailableException("No GPS fix is available yet. Move to an open area and try again.")
    }

    @Suppress("MissingPermission")
    private suspend fun requestSingleFix(provider: String): Location? =
        suspendCancellableCoroutine { continuation ->
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (continuation.isActive) continuation.resume(location)
                    runCatching { locationManager.removeUpdates(this) }
                }
                @Deprecated("Deprecated by Android")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit
            }
            try {
                locationManager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                continuation.invokeOnCancellation { runCatching { locationManager.removeUpdates(listener) } }
            } catch (error: SecurityException) {
                continuation.resume(null)
            } catch (error: IllegalArgumentException) {
                continuation.resume(null)
            }
        }

    private fun Location.toFix(isCached: Boolean) =
        LocationFix(latitude = latitude, longitude = longitude, isCached = isCached)
}
