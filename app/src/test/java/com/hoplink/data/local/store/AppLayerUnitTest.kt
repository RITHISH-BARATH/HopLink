package com.hoplink.data.local.store

import com.hoplink.data.local.GatewayConfigStore
import com.hoplink.network.NearbyPermissionSpec
import com.hoplink.network.PermissionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun gatewayConfigStore_validatesHttpAndHttpsUrls() {
        assertTrue(GatewayConfigStore.isValidHttpUrl("https://example.com/api/sos"))
        assertTrue(GatewayConfigStore.isValidHttpUrl("http://192.168.1.10:8080/api/sos"))
        assertFalse(GatewayConfigStore.isValidHttpUrl("ftp://example.com"))
        assertFalse(GatewayConfigStore.isValidHttpUrl("https://has spaces/api/sos"))
        assertFalse(GatewayConfigStore.isValidHttpUrl(""))
    }
}
