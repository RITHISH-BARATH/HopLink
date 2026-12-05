package com.hoplink.network

/**
 * Pure API-level specification of runtime permissions required by Google Nearby
 * Connections (`Strategy.P2P_CLUSTER`) across Android 8.0 (API 26) through Android 15 (API 35).
 *
 * Kept pure-Kotlin in `:routing` so the exact per-SDK permission matrix is unit-tested.
 */
object NearbyPermissionSpec {
    const val ACCESS_COARSE_LOCATION = "android.permission.ACCESS_COARSE_LOCATION"
    const val ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
    const val BLUETOOTH_ADVERTISE = "android.permission.BLUETOOTH_ADVERTISE"
    const val BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
    const val BLUETOOTH_SCAN = "android.permission.BLUETOOTH_SCAN"
    const val NEARBY_WIFI_DEVICES = "android.permission.NEARBY_WIFI_DEVICES"

    /**
     * Returns the exact runtime permissions that must be requested and granted on [sdkInt]:
     * - API 26..28 (Android 8.0–9): `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`
     * - API 29..30 (Android 10–11): `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`
     * - API 31..32 (Android 12–12L): `BLUETOOTH_ADVERTISE`, `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`,
     *   `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` (Android 12+ requires requesting COARSE
     *   alongside FINE when `targetSdk >= 31`)
     * - API 33+ (Android 13–15): `BLUETOOTH_ADVERTISE`, `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`,
     *   `NEARBY_WIFI_DEVICES` (`neverForLocation` avoids requesting GPS Location on Android 13+)
     */
    fun requiredPermissionsForSdk(sdkInt: Int): List<String> = when {
        sdkInt >= 33 -> listOf(
            BLUETOOTH_ADVERTISE,
            BLUETOOTH_SCAN,
            BLUETOOTH_CONNECT,
            NEARBY_WIFI_DEVICES
        )

        sdkInt >= 31 -> listOf(
            BLUETOOTH_ADVERTISE,
            BLUETOOTH_SCAN,
            BLUETOOTH_CONNECT,
            ACCESS_FINE_LOCATION,
            ACCESS_COARSE_LOCATION
        )

        sdkInt >= 29 -> listOf(
            ACCESS_FINE_LOCATION,
            ACCESS_COARSE_LOCATION
        )

        else -> listOf(
            ACCESS_COARSE_LOCATION,
            ACCESS_FINE_LOCATION
        )
    }

    /**
     * On Android 12L (API 32) and lower, Nearby Connections discovery requires the
     * system-wide Location toggle (Quick Settings -> Location) to be turned ON.
     */
    fun requiresSystemLocationToggle(sdkInt: Int): Boolean = sdkInt <= 32
}
