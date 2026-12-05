package com.hoplink.network

import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.routing.MeshPacket
import com.hoplink.domain.routing.PacketSerializer
import com.hoplink.domain.routing.PacketType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkHandshakeAndRegistryTest {

    @Test
    fun endpointRegistry_unbindRemovesEndpointMappingWhilePreservingNodeHistory() {
        val registry = EndpointRegistry()

        val connectedPeer = registry.bind(
            endpointId = "ep-101",
            nodeId = "node-alpha-12345678",
            displayName = "Alpha Phone",
            nowMs = 1_000L
        )
        assertTrue(connectedPeer.isDirectlyConnected)
        assertEquals("node-alpha-12345678", registry.getNodeId("ep-101"))
        assertEquals("ep-101", registry.getEndpointId("node-alpha-12345678"))
        assertEquals(1, registry.connectedPeers().size)
        assertTrue(registry.disconnectedKnownPeers().isEmpty())

        // Simulate Nearby onDisconnected("ep-101")
        val removedNodeId = registry.unbindByEndpoint("ep-101", nowMs = 2_000L)
        assertEquals("node-alpha-12345678", removedNodeId)
        assertNull(registry.getNodeId("ep-101"))
        assertNull(registry.getEndpointId("node-alpha-12345678"))
        assertTrue(registry.connectedPeers().isEmpty())

        // Persistent nodeId history is preserved as disconnected
        val disconnected = registry.disconnectedKnownPeers().single()
        assertEquals("node-alpha-12345678", disconnected.nodeId)
        assertEquals("Alpha Phone", disconnected.displayName)
        assertFalse(disconnected.isDirectlyConnected)
        assertEquals(2_000L, disconnected.lastSeenAtMs)

        // Reconnect later with a brand-new Nearby endpointId -> maps to the SAME nodeId
        registry.bind(
            endpointId = "ep-999",
            nodeId = "node-alpha-12345678",
            displayName = "Alpha Phone",
            nowMs = 3_000L
        )
        assertEquals("ep-999", registry.getEndpointId("node-alpha-12345678"))
        assertEquals(1, registry.connectedPeers().size)
        assertTrue(registry.disconnectedKnownPeers().isEmpty())
    }

    @Test
    fun advertisedEndpointCodec_formatsAndParsesCompactDisplayNameAndShortNodeTag() {
        val encoded = AdvertisedEndpointCodec.encode(
            displayName = "Shreeyansh",
            nodeId = "8f4b2c19-1111-2222-3333-444455556666"
        )
        assertEquals("Shreeyansh #8f4b2c19", encoded)

        val decoded = AdvertisedEndpointCodec.decode(encoded)
        assertEquals("Shreeyansh", decoded.displayName)
        assertEquals("8f4b2c19", decoded.shortNodeTag)

        // Deterministic collision-free tie-breaker symmetry: exactly ONE side gets `true`
        assertEquals(
            true,
            AdvertisedEndpointCodec.shouldInitiateAutoConnect(
                localNodeId = "11223344-aaaa-bbbb-cccc-ddddeeeeffff",
                remoteShortNodeTag = "8f4b2c19"
            )
        )
        assertEquals(
            false,
            AdvertisedEndpointCodec.shouldInitiateAutoConnect(
                localNodeId = "8f4b2c19-1111-2222-3333-444455556666",
                remoteShortNodeTag = "11223344"
            )
        )
        assertNull(
            AdvertisedEndpointCodec.shouldInitiateAutoConnect(
                localNodeId = "8f4b2c19-1111-2222-3333-444455556666",
                remoteShortNodeTag = null
            )
        )
    }

    @Test
    fun transportFrameCodec_multiplexesHelloAndMeshPacketBytesCleanly() {
        // 0. 1-byte PING keep-alive frame round-trip
        val pingFrame = TransportFrameCodec.encodePing()
        assertEquals(1, pingFrame.size)
        assertEquals(DecodedTransportFrame.Ping, TransportFrameCodec.decode(pingFrame))

        // 1. HELLO control frame round-trip
        val hello = HelloHandshake(
            nodeId = "node-B-uuid",
            displayName = "Phone B"
        )
        val helloFrame = TransportFrameCodec.encodeHello(hello)
        val decodedHello = TransportFrameCodec.decode(helloFrame)
        assertTrue(decodedHello is DecodedTransportFrame.Hello)
        assertEquals(hello, (decodedHello as DecodedTransportFrame.Hello).handshake)

        // 2. APP_DATA frame carrying serialized MeshPacket bytes
        val meshPacket = MeshPacket(
            packetId = "pkt-42",
            type = PacketType.TEXT,
            senderNodeId = "node-A-uuid",
            recipientNodeId = "node-B-uuid",
            payload = "Direct wire check",
            createdAtMs = 10_000L,
            expiresAtMs = 90_000L,
            ttl = 5,
            hopCount = 0,
            lastHopNodeId = "node-A-uuid"
        )
        val rawPacketBytes = PacketSerializer.encode(meshPacket)
        val appFrame = TransportFrameCodec.encodeAppData(rawPacketBytes)
        val decodedApp = TransportFrameCodec.decode(appFrame)
        assertTrue(decodedApp is DecodedTransportFrame.AppData)
        assertArrayEquals(rawPacketBytes, (decodedApp as DecodedTransportFrame.AppData).payload)

        // 3. Rejects malformed / unknown / oversized frames
        assertTrue(TransportFrameCodec.decode(byteArrayOf(0x01)) is DecodedTransportFrame.Invalid)
        assertTrue(
            TransportFrameCodec.decode(byteArrayOf(0x7F, 0x01, 0x02)) is DecodedTransportFrame.Invalid
        )
        val oversizedRaw = ByteArray(HopLinkConstants.MAX_WIRE_PACKET_BYTES + 10) { 1 }
        rawOversizedFrameRejected(oversizedRaw)
    }

    private fun rawOversizedFrameRejected(oversizedBody: ByteArray) {
        val frame = ByteArray(1 + oversizedBody.size)
        frame[0] = TransportFrameCodec.FRAME_APP_DATA
        oversizedBody.copyInto(frame, destinationOffset = 1)
        assertTrue(TransportFrameCodec.decode(frame) is DecodedTransportFrame.Invalid)
    }

    @Test
    fun nearbyPermissionSpec_matchesExactAndroidApiBrackets() {
        // Android 8–9 (API 26–28)
        assertEquals(
            listOf(
                NearbyPermissionSpec.ACCESS_COARSE_LOCATION,
                NearbyPermissionSpec.ACCESS_FINE_LOCATION
            ),
            NearbyPermissionSpec.requiredPermissionsForSdk(26)
        )
        assertTrue(NearbyPermissionSpec.requiresSystemLocationToggle(28))

        // Android 10–11 (API 29–30)
        assertTrue(
            NearbyPermissionSpec.requiredPermissionsForSdk(30)
                .contains(NearbyPermissionSpec.ACCESS_FINE_LOCATION)
        )
        assertTrue(NearbyPermissionSpec.requiresSystemLocationToggle(30))

        // Android 12–12L (API 31–32)
        val api31 = NearbyPermissionSpec.requiredPermissionsForSdk(31)
        assertTrue(api31.contains(NearbyPermissionSpec.BLUETOOTH_ADVERTISE))
        assertTrue(api31.contains(NearbyPermissionSpec.BLUETOOTH_SCAN))
        assertTrue(api31.contains(NearbyPermissionSpec.BLUETOOTH_CONNECT))
        assertTrue(api31.contains(NearbyPermissionSpec.ACCESS_FINE_LOCATION))
        assertFalse(api31.contains(NearbyPermissionSpec.NEARBY_WIFI_DEVICES))
        assertTrue(NearbyPermissionSpec.requiresSystemLocationToggle(32))

        // Android 13–15 (API 33–35)
        val api35 = NearbyPermissionSpec.requiredPermissionsForSdk(35)
        assertEquals(
            listOf(
                NearbyPermissionSpec.BLUETOOTH_ADVERTISE,
                NearbyPermissionSpec.BLUETOOTH_SCAN,
                NearbyPermissionSpec.BLUETOOTH_CONNECT,
                NearbyPermissionSpec.NEARBY_WIFI_DEVICES
            ),
            api35
        )
        assertFalse(NearbyPermissionSpec.requiresSystemLocationToggle(33))
        assertFalse(NearbyPermissionSpec.requiresSystemLocationToggle(35))
    }
}
