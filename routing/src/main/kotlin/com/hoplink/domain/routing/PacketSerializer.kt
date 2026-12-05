package com.hoplink.domain.routing

import com.hoplink.domain.model.HopLinkConstants
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

sealed interface PacketDecodeResult {
    data class Success(val packet: MeshPacket) : PacketDecodeResult
    data class Failure(val reason: ValidationFailure) : PacketDecodeResult
}

/**
 * Deterministic UTF-8 JSON serializer for [MeshPacket], ready to transmit directly
 * inside Google Nearby Connections `Payload.fromBytes(...)`.
 *
 * Enforces wire byte-size limits BEFORE parsing JSON, rejects malformed UTF-8 and
 * unknown JSON keys, and validates all semantic packet invariants via [PacketValidator].
 */
object PacketSerializer {

    private val wireJson = Json {
        encodeDefaults = true
        ignoreUnknownKeys = false
        isLenient = false
        allowSpecialFloatingPointValues = false
    }

    /**
     * Encodes a [MeshPacket] to UTF-8 JSON bytes.
     * Throws [IllegalArgumentException] if the resulting wire bytes exceed [HopLinkConstants.MAX_WIRE_PACKET_BYTES].
     */
    fun encode(packet: MeshPacket): ByteArray {
        val jsonString = wireJson.encodeToString(packet)
        val bytes = jsonString.encodeToByteArray()
        require(bytes.size <= HopLinkConstants.MAX_WIRE_PACKET_BYTES) {
            "Encoded packet wire size (${bytes.size} bytes) exceeds max ${HopLinkConstants.MAX_WIRE_PACKET_BYTES}"
        }
        return bytes
    }

    /**
     * Safely decodes untrusted wire bytes into a validated [MeshPacket].
     * Never throws on malformed or malicious peer input, and never includes payload contents in errors.
     */
    fun decodeAndValidate(bytes: ByteArray, nowMs: Long): PacketDecodeResult {
        if (bytes.isEmpty()) {
            return PacketDecodeResult.Failure(ValidationFailure.EMPTY_WIRE_BYTES)
        }
        if (bytes.size > HopLinkConstants.MAX_WIRE_PACKET_BYTES) {
            return PacketDecodeResult.Failure(ValidationFailure.WIRE_PACKET_TOO_LARGE)
        }

        val jsonText = decodeStrictUtf8(bytes)
            ?: return PacketDecodeResult.Failure(ValidationFailure.MALFORMED_WIRE_FORMAT)

        val packet = try {
            wireJson.decodeFromString<MeshPacket>(jsonText)
        } catch (_: SerializationException) {
            return PacketDecodeResult.Failure(ValidationFailure.MALFORMED_WIRE_FORMAT)
        } catch (_: IllegalArgumentException) {
            return PacketDecodeResult.Failure(ValidationFailure.MALFORMED_WIRE_FORMAT)
        }

        return when (val validation = PacketValidator.validate(packet, nowMs)) {
            PacketValidationResult.Valid -> PacketDecodeResult.Success(packet)
            is PacketValidationResult.Invalid -> PacketDecodeResult.Failure(validation.reason)
        }
    }

    /**
     * Decodes a locally persisted JSON packet from Room storage without rejecting
     * packets that expired while the app was closed (so startup maintenance can
     * transition them cleanly to `MessageStatus.EXPIRED`).
     *
     * NEVER use this for untrusted network bytes — always use [decodeAndValidate].
     */
    fun decodeStoredJson(jsonText: String): MeshPacket? {
        if (jsonText.isBlank()) return null
        return try {
            wireJson.decodeFromString<MeshPacket>(jsonText)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String? {
        return try {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }
}
