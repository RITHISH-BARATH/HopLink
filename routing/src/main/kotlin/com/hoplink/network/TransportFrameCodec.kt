package com.hoplink.network

import com.hoplink.domain.model.HopLinkConstants
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Identity handshake exchanged immediately after Nearby Connections confirms
 * `ConnectionsStatusCodes.STATUS_OK` so both peers bind `endpointId <-> nodeId`.
 */
@Serializable
data class HelloHandshake(
    val protocolVersion: Int = CURRENT_PROTOCOL_VERSION,
    val nodeId: String,
    val displayName: String
) {
    companion object {
        const val CURRENT_PROTOCOL_VERSION: Int = 1
    }
}

sealed interface DecodedTransportFrame {
    data class Hello(val handshake: HelloHandshake) : DecodedTransportFrame
    data class AppData(val payload: ByteArray) : DecodedTransportFrame
    data object Ping : DecodedTransportFrame
    data class Invalid(val reason: String) : DecodedTransportFrame
}

/**
 * Multiplexes control handshakes ([FRAME_HELLO] = `0x01`), application routing
 * payloads ([FRAME_APP_DATA] = `0x02`), and lightweight link heartbeats
 * ([FRAME_PING] = `0x03`) over Nearby Connections `Payload.BYTES`.
 *
 * [FRAME_PING] is handled strictly at the transport/connection layer so keep-alives
 * never enter `MessageRouter` or pollute packet counters and activity logs.
 */
object TransportFrameCodec {
    const val FRAME_HELLO: Byte = 0x01
    const val FRAME_APP_DATA: Byte = 0x02
    const val FRAME_PING: Byte = 0x03

    private const val MAX_HELLO_BYTES: Int = 512
    private const val MAX_PING_BYTES: Int = 16
    private const val MAX_DISPLAY_NAME_CHARS: Int = 32

    private val helloJson = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        isLenient = false
    }

    fun encodePing(): ByteArray = byteArrayOf(FRAME_PING)

    fun encodeHello(handshake: HelloHandshake): ByteArray {
        require(isValidNodeId(handshake.nodeId)) { "Invalid nodeId in HelloHandshake" }
        val sanitized = handshake.copy(
            displayName = sanitizeDisplayName(handshake.displayName, handshake.nodeId)
        )
        val jsonBytes = helloJson.encodeToString(sanitized).encodeToByteArray()
        require(jsonBytes.size <= MAX_HELLO_BYTES) {
            "HelloHandshake exceeds maximum allowed size ($MAX_HELLO_BYTES bytes)"
        }
        return ByteArray(1 + jsonBytes.size).also { out ->
            out[0] = FRAME_HELLO
            jsonBytes.copyInto(out, destinationOffset = 1)
        }
    }

    fun encodeAppData(appBytes: ByteArray): ByteArray {
        require(appBytes.isNotEmpty()) { "Application payload bytes must not be empty" }
        require(appBytes.size <= HopLinkConstants.MAX_WIRE_PACKET_BYTES) {
            "Application payload (${appBytes.size} bytes) exceeds max ${HopLinkConstants.MAX_WIRE_PACKET_BYTES}"
        }
        return ByteArray(1 + appBytes.size).also { out ->
            out[0] = FRAME_APP_DATA
            appBytes.copyInto(out, destinationOffset = 1)
        }
    }

    fun decode(rawFrame: ByteArray): DecodedTransportFrame {
        if (rawFrame.isEmpty()) {
            return DecodedTransportFrame.Invalid("Empty transport frame")
        }

        if (rawFrame[0] == FRAME_PING) {
            return if (rawFrame.size <= MAX_PING_BYTES) {
                DecodedTransportFrame.Ping
            } else {
                DecodedTransportFrame.Invalid("Oversized PING frame")
            }
        }

        if (rawFrame.size < 2) {
            return DecodedTransportFrame.Invalid("Transport frame too short")
        }

        return when (rawFrame[0]) {
            FRAME_HELLO -> decodeHelloBody(rawFrame.copyOfRange(1, rawFrame.size))
            FRAME_APP_DATA -> decodeAppDataBody(rawFrame.copyOfRange(1, rawFrame.size))
            else -> DecodedTransportFrame.Invalid("Unknown transport frame tag: ${rawFrame[0]}")
        }
    }

    private fun decodeHelloBody(bodyBytes: ByteArray): DecodedTransportFrame {
        if (bodyBytes.size > MAX_HELLO_BYTES) {
            return DecodedTransportFrame.Invalid("HELLO frame exceeds $MAX_HELLO_BYTES bytes")
        }
        val jsonText = decodeStrictUtf8(bodyBytes)
            ?: return DecodedTransportFrame.Invalid("Malformed UTF-8 in HELLO frame")

        val parsed = try {
            helloJson.decodeFromString<HelloHandshake>(jsonText)
        } catch (_: SerializationException) {
            return DecodedTransportFrame.Invalid("Malformed JSON in HELLO frame")
        } catch (_: IllegalArgumentException) {
            return DecodedTransportFrame.Invalid("Invalid field in HELLO frame")
        }

        if (parsed.protocolVersion <= 0) {
            return DecodedTransportFrame.Invalid("Unsupported HELLO protocolVersion")
        }
        if (!isValidNodeId(parsed.nodeId)) {
            return DecodedTransportFrame.Invalid("Invalid nodeId in HELLO frame")
        }

        val cleanName = sanitizeDisplayName(parsed.displayName, parsed.nodeId)
        return DecodedTransportFrame.Hello(
            parsed.copy(displayName = cleanName)
        )
    }

    private fun decodeAppDataBody(bodyBytes: ByteArray): DecodedTransportFrame {
        if (bodyBytes.isEmpty()) {
            return DecodedTransportFrame.Invalid("Empty APP_DATA payload")
        }
        if (bodyBytes.size > HopLinkConstants.MAX_WIRE_PACKET_BYTES) {
            return DecodedTransportFrame.Invalid("APP_DATA exceeds wire packet size cap")
        }
        return DecodedTransportFrame.AppData(bodyBytes)
    }

    private fun isValidNodeId(nodeId: String): Boolean {
        if (nodeId.isBlank() || nodeId.length > HopLinkConstants.MAX_ID_LENGTH) return false
        return nodeId.all { ch -> ch >= ' ' && ch != '\u007f' }
    }

    private fun sanitizeDisplayName(raw: String, fallbackNodeId: String): String {
        val cleaned = raw
            .filter { ch -> ch >= ' ' && ch != '\u007f' }
            .trim()
            .take(MAX_DISPLAY_NAME_CHARS)
        return cleaned.ifEmpty { fallbackNodeId.take(8) }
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
