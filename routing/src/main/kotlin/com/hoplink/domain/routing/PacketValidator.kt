package com.hoplink.domain.routing

import com.hoplink.domain.model.HopLinkConstants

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
 * Strict, stateless validator for [MeshPacket] fields, sizes, TTL, hop count, and timestamps.
 */
object PacketValidator {

    fun validate(packet: MeshPacket, nowMs: Long): PacketValidationResult {
        if (!isValidIdentifier(packet.packetId)) {
            return PacketValidationResult.Invalid(ValidationFailure.INVALID_PACKET_ID)
        }
        if (!isValidIdentifier(packet.senderNodeId)) {
            return PacketValidationResult.Invalid(ValidationFailure.INVALID_SENDER_ID)
        }
        if (!isValidIdentifier(packet.recipientNodeId)) {
            return PacketValidationResult.Invalid(ValidationFailure.INVALID_RECIPIENT_ID)
        }
        if (!isValidIdentifier(packet.lastHopNodeId)) {
            return PacketValidationResult.Invalid(ValidationFailure.INVALID_LAST_HOP_ID)
        }
        if (packet.senderNodeId == packet.recipientNodeId) {
            return PacketValidationResult.Invalid(ValidationFailure.SELF_ADDRESSED)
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
            PacketType.TEXT -> {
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

            PacketType.ACK -> {
                val ackRef = packet.ackForPacketId
                    ?: return PacketValidationResult.Invalid(ValidationFailure.MISSING_ACK_REFERENCE)
                if (!isValidIdentifier(ackRef)) {
                    return PacketValidationResult.Invalid(ValidationFailure.INVALID_ACK_REFERENCE)
                }
                if (packet.payload.isNotEmpty()) {
                    return PacketValidationResult.Invalid(ValidationFailure.NON_EMPTY_ACK_PAYLOAD)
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
