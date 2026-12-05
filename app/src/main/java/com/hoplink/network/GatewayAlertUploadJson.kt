package com.hoplink.network

import com.hoplink.location.LocationPayloadParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/** App-layer extension of the routing module's fixed ten-field gateway contract. */
object GatewayAlertUploadJson {
    fun encodeToJson(payload: GatewayAlertPayload): String {
        val requiredFields = Json.parseToJsonElement(
            GatewayAlertSerializer.encodeToJson(payload)
        ).jsonObject
        val location = LocationPayloadParser.parse(payload.message)

        return buildJsonObject {
            requiredFields.forEach { (key, value) -> put(key, value) }
            put("latitude", location?.let { JsonPrimitive(it.latitude) } ?: JsonNull)
            put("longitude", location?.let { JsonPrimitive(it.longitude) } ?: JsonNull)
            put("accuracyMeters", JsonNull)
        }.toString()
    }
}
