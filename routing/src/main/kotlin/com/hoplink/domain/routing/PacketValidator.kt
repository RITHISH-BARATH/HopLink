package com.hoplink.domain.routing

import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.ServiceContacts

/**
 * Specific reason a [MeshPacket] or wire byte array failed validation.
 */
enum class ValidationFailure {
    EMPTY_WIRE_BYTES,
    WIRE_PACKET_TOO_LARGE,
    MALFORMED_WIRE_FORMAT,
    INVALID_PACKET_ID,
    INVALID_SENDER_ID,
    INVALID_RECIPIENT_ID,
    INVALID_LAST_HOP_ID,
    SELF_ADDRESSED,
    EMPTY_TEXT_PAYLOAD,
    TEXT_PAYLOAD_TOO_LARGE,
    UNEXPECTED_ACK_REFERENCE_ON_TEXT,
    MISSING_ACK_REFERENCE,
    INVALID_ACK_REFERENCE,
    NON_EMPTY_ACK_PAYLOAD,
    INVALID_PEER_ANNOUNCE,
    INVALID_HOP_PATH,
    INVALID_TIMESTAMPS,
    FUTURE_TIMESTAMP_SKEW,
    EXPIRY_WINDOW_TOO_LONG,
    EXPIRED,
    TTL_EXHAUSTED,
    TTL_EXCEEDS_MAX,
    INVALID_HOP_COUNT
}

sealed interface PacketValidationResult {
    data object Valid : PacketValidationResult
    data class Invalid(val reason: ValidationFailure) : PacketValidationResult
}

/**
 * Strict, stateless validator for [MeshPacket] fields, sizes, TTL, hop count, hopPath, and timestamps.
 */
object PacketValidator {

    private const val MAX_HOP_PATH_ENTRIES = HopLinkConstants.MAX_TTL + 2

    fun validate(packet: MeshPacket, nowMs: Long): PacketValidationResult {
        if (!isValidIdentifier(packet.packetId)) {
            return PacketValidationResult.Invalid(ValidationFailure.INVALID_PACKET_ID)
        }
        if (!isValidIdentifier(packet.senderNodeId) ||
            packet.senderNodeId == HopLinkConstants.BROADCAST_NODE_ID ||
            ServiceContacts.isServiceNodeId(packet.senderNodeId)
        ) {
            return PacketValidationResult.Invalid(ValidationFailure.INVALID_SENDER_ID)
        }
        if (!isValidIdentifier(packet.lastHopNodeId) ||
            packet.lastHopNodeId == HopLinkConstants.BROADCAST_NODE_ID
        ) {
            return PacketValidationResult.Invalid(ValidationFailure.INVALID_LAST_HOP_ID)
        }

        when (packet.type) {
            PacketType.PEER_ANNOUNCE -> {
                if (packet.recipientNodeId != HopLinkConstants.BROADCAST_NODE_ID) {
                    return PacketValidationResult.Invalid(ValidationFailure.INVALID_RECIPIENT_ID)
                }
            }
            PacketType.SOS -> {
                if (!isValidIdentifier(packet.recipientNodeId) ||
                    !ServiceContacts.isServiceNodeId(packet.recipientNodeId)
                ) {
                    return PacketValidationResult.Invalid(ValidationFailure.INVALID_RECIPIENT_ID)
                }
            }
            else -> {
                if (!isValidIdentifier(packet.recipientNodeId) ||
                    packet.recipientNodeId == HopLinkConstants.BROADCAST_NODE_ID
                ) {
                    return PacketValidationResult.Invalid(ValidationFailure.INVALID_RECIPIENT_ID)
                }
                if (packet.senderNodeId == packet.recipientNodeId) {
                    return PacketValidationResult.Invalid(ValidationFailure.SELF_ADDRESSED)
                }
            }
        }

        // HopPath bounds check
        if (packet.hopPath.size > MAX_HOP_PATH_ENTRIES ||
            packet.hopPath.any { entry ->
                entry.isBlank() ||
                    entry.length > HopLinkConstants.MAX_DISPLAY_NAME_LENGTH ||
                    !entry.valueHasNoControlChars()
            }
        ) {
            return PacketValidationResult.Invalid(ValidationFailure.INVALID_HOP_PATH)
        }

        // TTL & hop count checks
        if (packet.ttl <= 0) {
            return PacketValidationResult.Invalid(ValidationFailure.TTL_EXHAUSTED)
        }
        if (packet.ttl > HopLinkConstants.MAX_TTL) {
            return PacketValidationResult.Invalid(ValidationFailure.TTL_EXCEEDS_MAX)
        }
        if (packet.hopCount < 0 || packet.hopCount > HopLinkConstants.MAX_TTL) {
            return PacketValidationResult.Invalid(ValidationFailure.INVALID_HOP_COUNT)
        }

        // Timestamp & expiry checks
        if (packet.createdAtMs <= 0L || packet.expiresAtMs <= packet.createdAtMs) {
            return PacketValidationResult.Invalid(ValidationFailure.INVALID_TIMESTAMPS)
        }
        if (packet.createdAtMs > nowMs + HopLinkConstants.MAX_CLOCK_SKEW_MS) {
            return PacketValidationResult.Invalid(ValidationFailure.FUTURE_TIMESTAMP_SKEW)
        }
        if (packet.expiresAtMs - packet.createdAtMs > HopLinkConstants.MAX_EXPIRY_WINDOW_MS) {
            return PacketValidationResult.Invalid(ValidationFailure.EXPIRY_WINDOW_TOO_LONG)
        }
        if (nowMs >= packet.expiresAtMs) {
            return PacketValidationResult.Invalid(ValidationFailure.EXPIRED)
        }

        // Packet-type-specific invariants
        when (packet.type) {
            PacketType.TEXT, PacketType.SOS -> {
                if (packet.payload.isBlank()) {
                    return PacketValidationResult.Invalid(ValidationFailure.EMPTY_TEXT_PAYLOAD)
                }
                val payloadBytes = packet.payload.encodeToByteArray().size
                if (payloadBytes > HopLinkConstants.MAX_PAYLOAD_BYTES) {
                    return PacketValidationResult.Invalid(ValidationFailure.TEXT_PAYLOAD_TOO_LARGE)
                }
                if (packet.ackForPacketId != null) {
                    return PacketValidationResult.Invalid(ValidationFailure.UNEXPECTED_ACK_REFERENCE_ON_TEXT)
                }
            }

            PacketType.ACK, PacketType.RELAYED -> {
                val ackRef = packet.ackForPacketId
                    ?: return PacketValidationResult.Invalid(ValidationFailure.MISSING_ACK_REFERENCE)
                if (!isValidIdentifier(ackRef) || ackRef == HopLinkConstants.BROADCAST_NODE_ID) {
                    return PacketValidationResult.Invalid(ValidationFailure.INVALID_ACK_REFERENCE)
                }
                if (packet.payload.isNotEmpty()) {
                    return PacketValidationResult.Invalid(ValidationFailure.NON_EMPTY_ACK_PAYLOAD)
                }
                if (packet.type == PacketType.RELAYED && packet.ttl != 1) {
                    return PacketValidationResult.Invalid(ValidationFailure.TTL_EXCEEDS_MAX)
                }
            }

            PacketType.PEER_ANNOUNCE -> {
                if (packet.payload.isBlank() ||
                    packet.payload.length > HopLinkConstants.MAX_DISPLAY_NAME_LENGTH ||
                    !packet.payload.valueHasNoControlChars() ||
                    packet.ackForPacketId != null
                ) {
                    return PacketValidationResult.Invalid(ValidationFailure.INVALID_PEER_ANNOUNCE)
                }
            }
        }

        return PacketValidationResult.Valid
    }

    private fun isValidIdentifier(value: String): Boolean {
        if (value.isBlank() || value.length > HopLinkConstants.MAX_ID_LENGTH) return false
        return value.valueHasNoControlChars()
    }

    private fun String.valueHasNoControlChars(): Boolean =
        all { ch -> ch >= ' ' && ch != '\u007f' }
}
