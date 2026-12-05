package com.hoplink.domain.routing

import com.hoplink.domain.model.HopLinkConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PacketSerializerAndValidatorTest {

    private val baseNowMs = 1_700_000_000_000L

    private fun validTextPacket(
        packetId: String = "pkt-1",
        senderNodeId: String = "node-A",
        recipientNodeId: String = "node-D",
        payload: String = "Hello across the mesh!",
        ackForPacketId: String? = null,
        createdAtMs: Long = baseNowMs,
        expiresAtMs: Long = baseNowMs + HopLinkConstants.DEFAULT_EXPIRY_MS,
        ttl: Int = 5,
        hopCount: Int = 0,
        lastHopNodeId: String = "node-A"
    ): MeshPacket = MeshPacket(
        packetId = packetId,
        type = PacketType.TEXT,
        senderNodeId = senderNodeId,
        recipientNodeId = recipientNodeId,
        payload = payload,
        ackForPacketId = ackForPacketId,
        createdAtMs = createdAtMs,
        expiresAtMs = expiresAtMs,
        ttl = ttl,
        hopCount = hopCount,
        lastHopNodeId = lastHopNodeId
    )

    @Test
    fun encodeAndDecode_roundTripsValidTextAndAckPackets() {
        val textPacket = validTextPacket()
        val textBytes = PacketSerializer.encode(textPacket)
        val decodedText = PacketSerializer.decodeAndValidate(textBytes, baseNowMs)
        assertTrue(decodedText is PacketDecodeResult.Success)
        assertEquals(textPacket, (decodedText as PacketDecodeResult.Success).packet)

        val ackPacket = MeshPacket(
            packetId = "ack-99",
            type = PacketType.ACK,
            senderNodeId = "node-D",
            recipientNodeId = "node-A",
            payload = "",
            ackForPacketId = "pkt-1",
            createdAtMs = baseNowMs,
            expiresAtMs = baseNowMs + 60_000L,
            ttl = 5,
            hopCount = 2,
            lastHopNodeId = "node-B"
        )
        val ackBytes = PacketSerializer.encode(ackPacket)
        val decodedAck = PacketSerializer.decodeAndValidate(ackBytes, baseNowMs)
        assertTrue(decodedAck is PacketDecodeResult.Success)
        assertEquals(ackPacket, (decodedAck as PacketDecodeResult.Success).packet)
    }

    @Test
    fun decodeAndValidate_rejectsEmptyMalformedInvalidUtf8AndOversizedWireBytes() {
        assertEquals(
            PacketDecodeResult.Failure(ValidationFailure.EMPTY_WIRE_BYTES),
            PacketSerializer.decodeAndValidate(ByteArray(0), baseNowMs)
        )

        val oversizedWire = ByteArray(HopLinkConstants.MAX_WIRE_PACKET_BYTES + 1) { 'a'.code.toByte() }
        assertEquals(
            PacketDecodeResult.Failure(ValidationFailure.WIRE_PACKET_TOO_LARGE),
            PacketSerializer.decodeAndValidate(oversizedWire, baseNowMs)
        )

        val invalidUtf8 = byteArrayOf(0xC3.toByte(), 0x28.toByte())
        assertEquals(
            PacketDecodeResult.Failure(ValidationFailure.MALFORMED_WIRE_FORMAT),
            PacketSerializer.decodeAndValidate(invalidUtf8, baseNowMs)
        )

        val unknownFieldJson = """{"unknownField":123}""".encodeToByteArray()
        assertEquals(
            PacketDecodeResult.Failure(ValidationFailure.MALFORMED_WIRE_FORMAT),
            PacketSerializer.decodeAndValidate(unknownFieldJson, baseNowMs)
        )
    }

    @Test
    fun validate_rejectsInvalidIdsSelfAddressedAndPayloadViolations() {
        assertEquals(
            PacketValidationResult.Invalid(ValidationFailure.INVALID_PACKET_ID),
            PacketValidator.validate(validTextPacket(packetId = "  "), baseNowMs)
        )
        assertEquals(
            PacketValidationResult.Invalid(ValidationFailure.SELF_ADDRESSED),
            PacketValidator.validate(
                validTextPacket(senderNodeId = "node-A", recipientNodeId = "node-A"),
                baseNowMs
            )
        )
        assertEquals(
            PacketValidationResult.Invalid(ValidationFailure.EMPTY_TEXT_PAYLOAD),
            PacketValidator.validate(validTextPacket(payload = "   "), baseNowMs)
        )

        val hugeText = "x".repeat(HopLinkConstants.MAX_PAYLOAD_BYTES + 1)
        assertEquals(
            PacketValidationResult.Invalid(ValidationFailure.TEXT_PAYLOAD_TOO_LARGE),
            PacketValidator.validate(validTextPacket(payload = hugeText), baseNowMs)
        )

        assertEquals(
            PacketValidationResult.Invalid(ValidationFailure.UNEXPECTED_ACK_REFERENCE_ON_TEXT),
            PacketValidator.validate(validTextPacket(ackForPacketId = "pkt-0"), baseNowMs)
        )
    }

    @Test
    fun validate_enforcesAckInvariants() {
        val missingRefAck = MeshPacket(
            packetId = "ack-1",
            type = PacketType.ACK,
            senderNodeId = "node-D",
            recipientNodeId = "node-A",
            payload = "",
            ackForPacketId = null,
            createdAtMs = baseNowMs,
            expiresAtMs = baseNowMs + 60_000L,
            ttl = 5,
            hopCount = 0,
            lastHopNodeId = "node-D"
        )
        assertEquals(
            PacketValidationResult.Invalid(ValidationFailure.MISSING_ACK_REFERENCE),
            PacketValidator.validate(missingRefAck, baseNowMs)
        )

        val nonEmptyAck = missingRefAck.copy(ackForPacketId = "pkt-1", payload = "unexpected")
        assertEquals(
            PacketValidationResult.Invalid(ValidationFailure.NON_EMPTY_ACK_PAYLOAD),
            PacketValidator.validate(nonEmptyAck, baseNowMs)
        )
    }

    @Test
    fun validate_enforcesTtlHopCountClockSkewAndExpiry() {
        assertEquals(
            PacketValidationResult.Invalid(ValidationFailure.TTL_EXHAUSTED),
            PacketValidator.validate(validTextPacket(ttl = 0), baseNowMs)
        )
        assertEquals(
            PacketValidationResult.Invalid(ValidationFailure.TTL_EXCEEDS_MAX),
            PacketValidator.validate(
                validTextPacket(ttl = HopLinkConstants.MAX_TTL + 1),
                baseNowMs
            )
        )
        assertEquals(
            PacketValidationResult.Invalid(ValidationFailure.INVALID_HOP_COUNT),
            PacketValidator.validate(validTextPacket(hopCount = -1), baseNowMs)
        )
        assertEquals(
            PacketValidationResult.Invalid(ValidationFailure.FUTURE_TIMESTAMP_SKEW),
            PacketValidator.validate(
                validTextPacket(
                    createdAtMs = baseNowMs + HopLinkConstants.MAX_CLOCK_SKEW_MS + 1_000L,
                    expiresAtMs = baseNowMs + HopLinkConstants.MAX_CLOCK_SKEW_MS + 60_000L
                ),
                baseNowMs
            )
        )
        assertEquals(
            PacketValidationResult.Invalid(ValidationFailure.EXPIRED),
            PacketValidator.validate(
                validTextPacket(
                    createdAtMs = baseNowMs - 10_000L,
                    expiresAtMs = baseNowMs
                ),
                baseNowMs
            )
        )
    }

    @Test
    fun meshPacketToString_redactsPrivateMessagePayload() {
        val secretText = "SuperSecretPrivateConversationContent42"
        val packet = validTextPacket(payload = secretText)
        val rendered = packet.toString()

        assertFalse(
            "MeshPacket.toString() must never expose private message text",
            rendered.contains(secretText)
        )
        assertTrue(rendered.contains("payloadBytes="))
    }
}
