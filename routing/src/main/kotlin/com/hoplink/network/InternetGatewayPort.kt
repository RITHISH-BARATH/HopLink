package com.hoplink.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Exact 10-field JSON payload contract uploaded by an online HopLink gateway node
 * when forwarding a `service:` (`PacketType.SOS`) packet to the backend endpoint.
 */
@Serializable
data class GatewayAlertPayload(
    val packetId: String,
    val senderNodeId: String,
    val senderName: String,
    val message: String,
    val hopCount: Int,
    val hopPath: List<String>,
    val gatewayNodeId: String,
    val gatewayName: String,
    val createdAtMs: Long,
    val uploadedAtMs: Long
)

object GatewayAlertSerializer {
    private val json = Json {
        encodeDefaults = true
        explicitNulls = false
    }

    fun encodeToJson(payload: GatewayAlertPayload): String = json.encodeToString(payload)

    fun decodeFromJson(rawJson: String): GatewayAlertPayload = json.decodeFromString(rawJson)
}

/**
 * Port abstraction allowing `MeshMessagingEngine` in `:routing` to check internet
 * connectivity and upload service packets without Android framework dependencies.
 */
interface InternetGatewayPort {
    fun isOnline(): Boolean

    suspend fun uploadServiceAlert(payload: GatewayAlertPayload): Boolean

    companion object {
        /** Default offline-only implementation used when no internet gateway is wired. */
        val OFFLINE_ONLY: InternetGatewayPort = object : InternetGatewayPort {
            override fun isOnline(): Boolean = false
            override suspend fun uploadServiceAlert(payload: GatewayAlertPayload): Boolean = false
        }
    }
}
