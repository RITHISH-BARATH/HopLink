package com.hoplink.domain.routing

import kotlinx.serialization.Serializable

/**
 * Kind of application-level mesh packet carried over Nearby Connections `Payload.BYTES`.
 */
@Serializable
enum class PacketType {
    /** Ordinary user-to-user text message. */
    TEXT,

    /** End-to-end delivery acknowledgement generated ONLY by the final recipient. */
    ACK,

    /**
     * 1-hop relay receipt sent by an intermediate node back to the adjacent sender
     * when a `TEXT` packet is genuinely forwarded onward toward another hop.
     */
    RELAYED,

    /**
     * Lightweight TTL-bounded, deduplicated presence announcement (`recipientNodeId = "*"`)
     * allowing nodes to discover multi-hop peers (e.g. `D → C → B → A`) without internet.
     */
    PEER_ANNOUNCE
}

/**
 * Application-level multi-hop packet routed across HopLink nodes.
 *
 * Security / privacy note:
 * [toString] intentionally redacts [payload] (reporting byte length only) so
 * accidental logging of a packet never leaks private message text.
 */
@Serializable
data class MeshPacket(
    val packetId: String,
    val type: PacketType,
    val senderNodeId: String,
    val recipientNodeId: String,
    val payload: String = "",
    val ackForPacketId: String? = null,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val ttl: Int,
    val hopCount: Int = 0,
    val lastHopNodeId: String
) {
    override fun toString(): String {
        val payloadBytes = payload.encodeToByteArray().size
        return "MeshPacket(" +
            "packetId=$packetId, " +
            "type=$type, " +
            "senderNodeId=$senderNodeId, " +
            "recipientNodeId=$recipientNodeId, " +
            "payloadBytes=$payloadBytes, " +
            "ackForPacketId=$ackForPacketId, " +
            "createdAtMs=$createdAtMs, " +
            "expiresAtMs=$expiresAtMs, " +
            "ttl=$ttl, " +
            "hopCount=$hopCount, " +
            "lastHopNodeId=$lastHopNodeId" +
            ")"
    }
}
