package com.hoplink.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayAlertUploadJsonTest {
    private fun payload(message: String) = GatewayAlertPayload(
        packetId = "packet-1",
        senderNodeId = "sender-1",
        senderName = "Sender",
        message = message,
        hopCount = 0,
        hopPath = listOf("Sender"),
        gatewayNodeId = "gateway-1",
        gatewayName = "Gateway",
        createdAtMs = 1L,
        uploadedAtMs = 2L
    )

    @Test
    fun freshLocationSerializesNumericGpsAndNullAccuracy() {
        assertGpsFields("LOC:12.959200,77.574200")
    }

    @Test
    fun cachedLocationSerializesNumericGpsAndNullAccuracy() {
        assertGpsFields("LOC:12.959200,77.574200|cached")
    }

    @Test
    fun plainTextSerializesNullGpsFields() {
        val json = Json.parseToJsonElement(
            GatewayAlertUploadJson.encodeToJson(payload("Help needed at the north gate"))
        ).jsonObject

        assertEquals(JsonNull, json["latitude"])
        assertEquals(JsonNull, json["longitude"])
        assertEquals(JsonNull, json["accuracyMeters"])
    }

    private fun assertGpsFields(message: String) {
        val json = Json.parseToJsonElement(
            GatewayAlertUploadJson.encodeToJson(payload(message))
        ).jsonObject
        val baseFields = Json.parseToJsonElement(
            GatewayAlertSerializer.encodeToJson(payload(message))
        ).jsonObject

        assertEquals(12.9592, json.getValue("latitude").jsonPrimitive.double, 0.0000001)
        assertEquals(77.5742, json.getValue("longitude").jsonPrimitive.double, 0.0000001)
        assertFalse(json.getValue("latitude").jsonPrimitive.isString)
        assertFalse(json.getValue("longitude").jsonPrimitive.isString)
        assertEquals(JsonNull, json["accuracyMeters"])
        baseFields.forEach { (key, value) -> assertEquals(value, json[key]) }
        assertTrue(json.keys.containsAll(baseFields.keys))
    }
}
