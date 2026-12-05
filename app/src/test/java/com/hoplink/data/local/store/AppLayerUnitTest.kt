package com.hoplink.data.local.store

import com.hoplink.network.NearbyPermissionSpec
import com.hoplink.network.PermissionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLayerUnitTest {

    @Test
    fun csvSetCodec_roundTripsNodeIdsAndHandlesEmptyStrings() {
        assertTrue(decodeCsvSet("").isEmpty())
        assertEquals("", encodeCsvSet(emptySet()))

        val original = setOf("node-a-1111", "node-b-2222", "node-c-3333")
        val encoded = encodeCsvSet(original)
        val decoded = decodeCsvSet(encoded)

        assertEquals(original, decoded)
    }

    @Test
    fun permissionFriendlyNames_provideReadableLabels() {
        assertEquals(
            "Nearby Wi-Fi Devices",
            PermissionManager.friendlyName(NearbyPermissionSpec.NEARBY_WIFI_DEVICES)
        )
        assertEquals(
            "Bluetooth Advertise",
            PermissionManager.friendlyName(NearbyPermissionSpec.BLUETOOTH_ADVERTISE)
        )
        assertEquals(
            "Precise Location",
            PermissionManager.friendlyName(NearbyPermissionSpec.ACCESS_FINE_LOCATION)
        )
    }
}
