package com.hoplink.network

import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

data class PermissionSnapshot(
    val sdkInt: Int,
    val permissionsToRequest: List<String>,
    val missingPermissions: List<String>,
    val missingFriendlyNames: List<String>,
    val locationToggleRequiredAndOff: Boolean
) {
    val allGranted: Boolean
        get() = missingPermissions.isEmpty()

    val summaryMessage: String
        get() = when {
            !allGranted -> "Missing required permissions: ${missingFriendlyNames.joinToString(", ")}"
            locationToggleRequiredAndOff ->
                "System Location switch is OFF. Android ${Build.VERSION.RELEASE} requires Location turned ON in Quick Settings for Nearby discovery."
            else -> "All Nearby permissions granted"
        }
}

/**
 * Evaluates Android 8–15 runtime permissions and system Location toggle requirements
 * for Google Nearby Connections (`Strategy.P2P_CLUSTER`).
 *
 * OEM fallback note (Android 13+):
 * HopLink declares `NEARBY_WIFI_DEVICES` and `BLUETOOTH_SCAN` with `neverForLocation`,
 * requests the GPS location permissions separately from Nearby permissions when a user
 * chooses to share their location. Nearby discovery itself does not request GPS access
 * on Android 13–15.
 */
class PermissionManager(private val context: Context) {

    private val appContext: Context = context.applicationContext

    fun permissionsToRequest(): Array<String> =
        NearbyPermissionSpec.requiredPermissionsForSdk(Build.VERSION.SDK_INT).toTypedArray()

    fun evaluate(): PermissionSnapshot {
        val sdk = Build.VERSION.SDK_INT
        val requestList = NearbyPermissionSpec.requiredPermissionsForSdk(sdk)

        val missing = when {
            sdk >= 33 -> requestList.filterNot { isGranted(it) }
            sdk >= 31 -> {
                // On API 31–32, Bluetooth permissions + Fine Location must be granted.
                listOf(
                    NearbyPermissionSpec.BLUETOOTH_ADVERTISE,
                    NearbyPermissionSpec.BLUETOOTH_SCAN,
                    NearbyPermissionSpec.BLUETOOTH_CONNECT,
                    NearbyPermissionSpec.ACCESS_FINE_LOCATION
                ).filterNot { isGranted(it) }
            }
            sdk >= 29 -> {
                listOf(NearbyPermissionSpec.ACCESS_FINE_LOCATION).filterNot { isGranted(it) }
            }
            else -> {
                // On API 26–28, either Coarse or Fine Location satisfies Nearby Connections.
                val hasLocation = isGranted(NearbyPermissionSpec.ACCESS_COARSE_LOCATION) ||
                    isGranted(NearbyPermissionSpec.ACCESS_FINE_LOCATION)
                if (hasLocation) emptyList() else listOf(NearbyPermissionSpec.ACCESS_COARSE_LOCATION)
            }
        }

        val locationToggleNeededAndOff =
            NearbyPermissionSpec.requiresSystemLocationToggle(sdk) && !isSystemLocationEnabled()

        return PermissionSnapshot(
            sdkInt = sdk,
            permissionsToRequest = requestList,
            missingPermissions = missing,
            missingFriendlyNames = missing.map { friendlyName(it) }.distinct(),
            locationToggleRequiredAndOff = locationToggleNeededAndOff
        )
    }

    fun hasAllRequiredPermissions(): Boolean = evaluate().allGranted

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    private fun isSystemLocationEnabled(): Boolean {
        val locationManager =
            appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                ?: return true
        return LocationManagerCompat.isLocationEnabled(locationManager)
    }

    companion object {
        fun friendlyName(permission: String): String = when (permission) {
            NearbyPermissionSpec.BLUETOOTH_ADVERTISE -> "Bluetooth Advertise"
            NearbyPermissionSpec.BLUETOOTH_SCAN -> "Bluetooth Scan"
            NearbyPermissionSpec.BLUETOOTH_CONNECT -> "Bluetooth Connect"
            NearbyPermissionSpec.NEARBY_WIFI_DEVICES -> "Nearby Wi-Fi Devices"
            NearbyPermissionSpec.ACCESS_FINE_LOCATION -> "Precise Location"
            NearbyPermissionSpec.ACCESS_COARSE_LOCATION -> "Location"
            else -> permission.substringAfterLast('.')
        }
    }
}
