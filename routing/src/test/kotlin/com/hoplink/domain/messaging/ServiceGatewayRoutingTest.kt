package com.hoplink.domain.messaging

import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.model.PeerNode
import com.hoplink.domain.model.ServiceContacts
import com.hoplink.domain.routing.AllowedPeersNeighborFilter
import com.hoplink.domain.routing.Clock
import com.hoplink.domain.routing.MessageRouter
import com.hoplink.network.DecodedTransportFrame
import com.hoplink.network.GatewayAlertPayload
import com.hoplink.network.GatewayAlertSerializer
import com.hoplink.network.IncomingBytes
import com.hoplink.network.InternetGatewayPort
import com.hoplink.network.MeshTransportPort
import com.hoplink.network.TransportFrameCodec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ServiceGatewayRoutingTest {

    private class FakeClock(var currentMs: Long = 1_705_000_000_000L) : Clock {
        override fun nowMs(): Long = currentMs
        fun advanceBy(ms: Long) {
            currentMs += ms
        }
    }

    private class FakeGatewayPort(
        var online: Boolean,
        var shouldSucceed: Boolean = true
    ) : InternetGatewayPort {
        val uploadedPayloads = mutableListOf<GatewayAlertPayload>()

        override fun isOnline(): Boolean = online

        override suspend fun uploadServiceAlert(payload: GatewayAlertPayload): Boolean {
            if (!online || !shouldSucceed) return false
            uploadedPayloads.add(payload)
            return true
        }
    }

    private class WireBus {
        data class Tx(
            val fromNodeId: String,
            val toNodeId: String,
            val rawFrame: ByteArray,
            val onResult: ((Boolean) -> Unit)?
        )

        val ports = LinkedHashMap<String, BusPort>()
        val queue = ArrayDeque<Tx>()

        fun addNode(nodeId: String, name: String): BusPort =
            BusPort(nodeId, name, this).also { ports[nodeId] = it }

        fun connectAll(nowMs: Long) {
            val all = ports.values.toList()
            for (a in all) {
                for (b in all) {
                    if (a.nodeId != b.nodeId) {
                        a.connectedPeers[b.nodeId] = PeerNode(b.nodeId, b.name, true, nowMs)
                    }
                }
            }
        }

        fun stepWave(): List<Tx> {
            val batch = queue.toList()
            queue.clear()
            for (tx in batch) {
                tx.onResult?.invoke(true)
            }
            for (tx in batch) {
                val decoded = TransportFrameCodec.decode(tx.rawFrame)
                if (decoded is DecodedTransportFrame.AppData) {
                    ports[tx.toNodeId]?.incomingBytes?.tryEmit(
                        IncomingBytes(fromNodeId = tx.fromNodeId, bytes = decoded.payload)
                    )
                }
            }
            return batch
        }

        fun drainAll(maxWaves: Int = 16) {
            var waves = 0
            while (queue.isNotEmpty() && waves < maxWaves) {
                stepWave()
                waves++
            }
        }
    }

    private class BusPort(
        val nodeId: String,
        val name: String,
        private val bus: WireBus
    ) : MeshTransportPort {
        val connectedPeers = LinkedHashMap<String, PeerNode>()
        override val incomingBytes = MutableSharedFlow<IncomingBytes>(extraBufferCapacity = 64)
        override val peerConnectedEvents = MutableSharedFlow<PeerNode>(extraBufferCapacity = 16)

        override fun connectedNodeIds(): Set<String> = connectedPeers.keys.toSet()
        override fun getPeer(nodeId: String): PeerNode? = connectedPeers[nodeId]

        override fun sendBytes(
            targetNodeId: String,
            bytes: ByteArray,
            onResult: ((Boolean) -> Unit)?
        ): Boolean {
            if (!connectedPeers.containsKey(targetNodeId)) {
                onResult?.invoke(false)
                return false
            }
            bus.queue.addLast(
                WireBus.Tx(
                    fromNodeId = nodeId,
                    toNodeId = targetNodeId,
                    rawFrame = TransportFrameCodec.encodeAppData(bytes),
                    onResult = onResult
                )
            )
            return true
        }
    }

    @Test
    fun stage1_directOnlineSend_uploadsImmediatelyAtHopZeroWithoutBluetoothFlooding() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = FakeClock()
            val bus = WireBus()
            val nodeA = "aaaa1111-0000-0000-0000-000000000001"
            val nodeB = "bbbb2222-0000-0000-0000-000000000002"
            val portA = bus.addNode(nodeA, "Phone A")
            bus.addNode(nodeB, "Phone B")
            bus.connectAll(clock.nowMs())

            val gatewayA = FakeGatewayPort(online = true, shouldSucceed = true)
            val repoA = InMemoryMessageRepository()
            val engineA = MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeA, clock = clock),
                messageRepository = repoA,
                transport = portA,
                gatewayPort = gatewayA,
                localDisplayNameProvider = { "Phone A" },
                clock = clock,
                enableBackgroundMaintenance = false
            )

            engineA.sendMessage(ServiceContacts.POLICE_NODE_ID, ServiceContacts.QUICK_HELP_TEXT)

            // Zero Bluetooth mesh transmissions because direct internet upload succeeded!
            assertTrue(bus.queue.isEmpty())
            assertEquals(1, gatewayA.uploadedPayloads.size)

            val uploaded = gatewayA.uploadedPayloads.single()
            assertEquals(nodeA, uploaded.senderNodeId)
            assertEquals("Phone A", uploaded.senderName)
            assertEquals("[Police] Help needed immediately", uploaded.message)
            assertEquals(0, uploaded.hopCount)
            assertEquals(listOf("Phone A"), uploaded.hopPath)
            assertEquals(nodeA, uploaded.gatewayNodeId)
            assertEquals("Phone A", uploaded.gatewayName)

            // Verify exact 10-field JSON contract keys
            val jsonObj = Json.parseToJsonElement(GatewayAlertSerializer.encodeToJson(uploaded)).jsonObject
            assertEquals(
                setOf(
                    "packetId",
                    "senderNodeId",
                    "senderName",
                    "message",
                    "hopCount",
                    "hopPath",
                    "gatewayNodeId",
                    "gatewayName",
                    "createdAtMs",
                    "uploadedAtMs"
                ),
                jsonObj.keys
            )

            val storedMsg = repoA.getMessage(uploaded.packetId)
            assertNotNull(storedMsg)
            assertEquals(MessageStatus.DELIVERED, storedMsg!!.status)
            assertEquals(0, storedMsg.ackHopCount)
        }

    @Test
    fun stage3_multiHopOfflineToOnlineGateway_buildsHopPathUploadsViaDAndReturnsAckToA() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = FakeClock()
            val bus = WireBus()

            val nodeA = "aaaa1111-0000-0000-0000-000000000001"
            val nodeB = "bbbb2222-0000-0000-0000-000000000002"
            val nodeC = "cccc3333-0000-0000-0000-000000000003"
            val nodeD = "dddd4444-0000-0000-0000-000000000004"

            val portA = bus.addNode(nodeA, "Phone A")
            val portB = bus.addNode(nodeB, "Phone B")
            val portC = bus.addNode(nodeC, "Phone C")
            val portD = bus.addNode(nodeD, "Phone D")
            bus.connectAll(clock.nowMs())

            // Linear chain A <-> B <-> C <-> D where A, B, C are OFFLINE and D is ONLINE
            val filterA = AllowedPeersNeighborFilter(setOf("#bbbb2222"))
            val filterB = AllowedPeersNeighborFilter(setOf("#aaaa1111", "#cccc3333"))
            val filterC = AllowedPeersNeighborFilter(setOf("#bbbb2222", "#dddd4444"))
            val filterD = AllowedPeersNeighborFilter(setOf("#cccc3333"))

            val gatewayA = FakeGatewayPort(online = false)
            val gatewayB = FakeGatewayPort(online = false)
            val gatewayC = FakeGatewayPort(online = false)
            val gatewayD = FakeGatewayPort(online = true, shouldSucceed = true)

            val repoA = InMemoryMessageRepository()
            val engineA = MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeA, clock = clock, neighborFilter = filterA),
                messageRepository = repoA,
                transport = portA,
                gatewayPort = gatewayA,
                localDisplayNameProvider = { "Phone A" },
                clock = clock,
                enableBackgroundMaintenance = false
            )
            MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeB, clock = clock, neighborFilter = filterB),
                messageRepository = InMemoryMessageRepository(),
                transport = portB,
                gatewayPort = gatewayB,
                localDisplayNameProvider = { "Phone B" },
                clock = clock,
                enableBackgroundMaintenance = false
            )
            MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeC, clock = clock, neighborFilter = filterC),
                messageRepository = InMemoryMessageRepository(),
                transport = portC,
                gatewayPort = gatewayC,
                localDisplayNameProvider = { "Phone C" },
                clock = clock,
                enableBackgroundMaintenance = false
            )
            MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeD, clock = clock, neighborFilter = filterD),
                messageRepository = InMemoryMessageRepository(),
                transport = portD,
                gatewayPort = gatewayD,
                localDisplayNameProvider = { "Phone D" },
                clock = clock,
                enableBackgroundMaintenance = false
            )

            // Offline Phone A sends to Ambulance ("service:ambulance")
            engineA.sendMessage(ServiceContacts.AMBULANCE_NODE_ID, "Injured hiker at trailhead")
            val sentMsg = repoA.conversations.value
                .find { it.peerNodeId == ServiceContacts.AMBULANCE_NODE_ID }
            assertNotNull(sentMsg)

            // Pump all Bluetooth waves: A -> B -> C -> D(uploads & emits ACK) -> C -> B -> A
            clock.advanceBy(100L)
            bus.drainAll()

            assertEquals(1, gatewayD.uploadedPayloads.size)
            val uploaded = gatewayD.uploadedPayloads.single()

            assertEquals(nodeA, uploaded.senderNodeId)
            assertEquals("Phone A", uploaded.senderName)
            assertEquals("[Ambulance] Injured hiker at trailhead", uploaded.message)
            assertEquals(3, uploaded.hopCount)
            assertEquals(listOf("Phone A", "Phone B", "Phone C", "Phone D"), uploaded.hopPath)
            assertEquals(nodeD, uploaded.gatewayNodeId)
            assertEquals("Phone D", uploaded.gatewayName)

            // Original offline sender A received D's return ACK across the mesh -> DELIVERED!
            val finalMsgOnA = repoA.getMessage(uploaded.packetId)
            assertNotNull(finalMsgOnA)
            assertEquals(MessageStatus.DELIVERED, finalMsgOnA!!.status)
            assertEquals(2, finalMsgOnA.ackHopCount)
        }
}
