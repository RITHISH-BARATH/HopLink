package com.hoplink.domain.messaging

import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.model.PeerNode
import com.hoplink.domain.routing.AllowedPeersNeighborFilter
import com.hoplink.domain.routing.Clock
import com.hoplink.domain.routing.MeshPacket
import com.hoplink.domain.routing.MessageRouter
import com.hoplink.domain.routing.OutboundSendResult
import com.hoplink.domain.routing.PacketSerializer
import com.hoplink.domain.routing.PacketType
import com.hoplink.network.DecodedTransportFrame
import com.hoplink.network.IncomingBytes
import com.hoplink.network.MeshTransportPort
import com.hoplink.network.TransportFrameCodec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FourNodeMultiHopEngineTest {

    private class FakeClock(var currentMs: Long = 1_701_000_000_000L) : Clock {
        override fun nowMs(): Long = currentMs
        fun advanceBy(ms: Long) {
            currentMs += ms
        }
    }

    /**
     * Simulates 4 physical phones sitting on the same table (full Bluetooth/Wi-Fi mesh
     * where every phone has a direct Nearby endpoint to every other phone), exchanging
     * real [TransportFrameCodec] + [PacketSerializer] wire frames hop by hop.
     */
    private class FourPhoneTableWireBus {
        data class WireTransmission(
            val fromNodeId: String,
            val toNodeId: String,
            val rawFrame: ByteArray,
            val onResult: ((Boolean) -> Unit)?
        )

        val ports = LinkedHashMap<String, TableNodePort>()
        val wireQueue = ArrayDeque<WireTransmission>()

        fun addPhone(nodeId: String, displayName: String): TableNodePort {
            return TableNodePort(nodeId, displayName, this).also { ports[nodeId] = it }
        }

        fun connectFullTableMesh(nowMs: Long) {
            val allNodes = ports.values.toList()
            for (a in allNodes) {
                for (b in allNodes) {
                    if (a.nodeId != b.nodeId) {
                        a.connectedPeers[b.nodeId] = PeerNode(
                            nodeId = b.nodeId,
                            displayName = b.displayName,
                            isDirectlyConnected = true,
                            lastSeenAtMs = nowMs
                        )
                    }
                }
            }
        }

        /**
         * Executes exactly ONE hop wave of queued radio transmissions:
         * 1. Confirms `onResult(true)` on every currently queued transmission.
         * 2. Decodes [TransportFrameCodec] at the target phone and delivers `IncomingBytes`
         *    (which may enqueue next-hop relay or ACK frames into [wireQueue] for the next wave).
         */
        fun stepOneHopWave(): List<WireTransmission> {
            val currentWave = wireQueue.toList()
            wireQueue.clear()

            for (tx in currentWave) {
                tx.onResult?.invoke(true)
            }
            for (tx in currentWave) {
                val decoded = TransportFrameCodec.decode(tx.rawFrame)
                if (decoded is DecodedTransportFrame.AppData) {
                    ports[tx.toNodeId]?.incomingBytes?.tryEmit(
                        IncomingBytes(fromNodeId = tx.fromNodeId, bytes = decoded.payload)
                    )
                }
            }
            return currentWave
        }

        fun drainAllWaves(maxWaves: Int = 16) {
            var count = 0
            while (wireQueue.isNotEmpty() && count < maxWaves) {
                stepOneHopWave()
                count++
            }
        }
    }

    private class TableNodePort(
        val nodeId: String,
        val displayName: String,
        private val bus: FourPhoneTableWireBus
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
            val rawFrame = TransportFrameCodec.encodeAppData(bytes)
            bus.wireQueue.addLast(
                FourPhoneTableWireBus.WireTransmission(
                    fromNodeId = nodeId,
                    toNodeId = targetNodeId,
                    rawFrame = rawFrame,
                    onResult = onResult
                )
            )
            return true
        }
    }

    @Test
    fun fourPhonesOnOneTable_announcesMultiHopPeerRelaysTextAndReturnsAckAcrossThreeHops() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = FakeClock()
            val bus = FourPhoneTableWireBus()

            val nodeA = "aaaa1111-0000-0000-0000-000000000001"
            val nodeB = "bbbb2222-0000-0000-0000-000000000002"
            val nodeC = "cccc3333-0000-0000-0000-000000000003"
            val nodeD = "dddd4444-0000-0000-0000-000000000004"

            val portA = bus.addPhone(nodeA, "Phone A")
            val portB = bus.addPhone(nodeB, "Phone B")
            val portC = bus.addPhone(nodeC, "Phone C")
            val portD = bus.addPhone(nodeD, "Phone D")
            bus.connectFullTableMesh(clock.nowMs())

            // Configure Demo Neighbor Restriction using 8-char short tags (just like Settings UI!)
            val filterA = AllowedPeersNeighborFilter(setOf("#bbbb2222"))
            val filterB = AllowedPeersNeighborFilter(setOf("#aaaa1111", "#cccc3333"))
            val filterC = AllowedPeersNeighborFilter(setOf("#bbbb2222", "#dddd4444"))
            val filterD = AllowedPeersNeighborFilter(setOf("#cccc3333"))

            val repoA = InMemoryMessageRepository()
            val repoB = InMemoryMessageRepository()
            val repoC = InMemoryMessageRepository()
            val repoD = InMemoryMessageRepository()

            val engineA = MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeA, clock = clock, neighborFilter = filterA),
                messageRepository = repoA,
                transport = portA,
                localDisplayNameProvider = { "Phone A" },
                clock = clock,
                enableBackgroundMaintenance = false
            )
            val engineB = MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeB, clock = clock, neighborFilter = filterB),
                messageRepository = repoB,
                transport = portB,
                localDisplayNameProvider = { "Phone B" },
                clock = clock,
                enableBackgroundMaintenance = false
            )
            val engineC = MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeC, clock = clock, neighborFilter = filterC),
                messageRepository = repoC,
                transport = portC,
                localDisplayNameProvider = { "Phone C" },
                clock = clock,
                enableBackgroundMaintenance = false
            )
            val engineD = MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeD, clock = clock, neighborFilter = filterD),
                messageRepository = repoD,
                transport = portD,
                localDisplayNameProvider = { "Phone D" },
                clock = clock,
                enableBackgroundMaintenance = false
            )

            // 1. Phone D announces presence -> propagates D -> C (hop 0) -> B (hop 1) -> A (hop 2)
            engineD.announcePresence("Phone D")
            bus.drainAllWaves()

            val dSeenOnC = engineC.meshPeers.value.find { it.nodeId == nodeD }
            val dSeenOnB = engineB.meshPeers.value.find { it.nodeId == nodeD }
            val dSeenOnA = engineA.meshPeers.value.find { it.nodeId == nodeD }

            assertNotNull(dSeenOnC)
            assertEquals(0, dSeenOnC!!.hopCount)
            assertNotNull(dSeenOnB)
            assertEquals(1, dSeenOnB!!.hopCount)
            assertNotNull(dSeenOnA)
            assertEquals("Phone D", dSeenOnA!!.displayName)
            assertEquals(2, dSeenOnA.hopCount)
            assertEquals(3, dSeenOnA.linkCount)
            assertEquals(nodeB, dSeenOnA.viaPeerNodeId)

            // 2. Phone A sends ordinary message to Phone D across A -> B -> C -> D
            val secretText = "Hello Phone D across 3 real hops without internet!"
            val sendOut = engineA.sendMessage(nodeD, secretText) as OutboundSendResult.Dispatched
            val msgId = sendOut.packet.packetId

            // Before Wave 1 confirms radio send: SENDING
            assertEquals(MessageStatus.SENDING, repoA.getMessage(msgId)?.status)

            // Wave 1: A -> B (B receives TEXT, queues forward B -> C AND queues 1-hop RELAYED receipt B -> A)
            clock.advanceBy(50L)
            val wave1 = bus.stepOneHopWave()
            assertEquals(listOf(nodeB), wave1.map { it.toNodeId })

            // Wave 2: B -> C (TEXT hop=1, ttl=4) AND B -> A (1-hop RELAYED receipt!)
            clock.advanceBy(50L)
            bus.stepOneHopWave()

            // A has now received B's genuine 1-hop RELAYED receipt, while D has NOT received the message yet!
            assertEquals(MessageStatus.RELAYED, repoA.getMessage(msgId)?.status)
            assertTrue(repoD.getMessage(msgId) == null)

            // Wave 3: C -> D (TEXT hop=2, ttl=3 arrives at D; D saves message & generates genuine ACK -> C)
            clock.advanceBy(50L)
            bus.stepOneHopWave()

            val deliveredAtD = repoD.getMessage(msgId)
            assertNotNull(deliveredAtD)
            assertEquals(secretText, deliveredAtD!!.text)
            assertEquals(2, deliveredAtD.hopCount)
            assertEquals(3, deliveredAtD.ttl)
            // Still RELAYED on A because ACK has only just been queued by D!
            assertEquals(MessageStatus.RELAYED, repoA.getMessage(msgId)?.status)

            // Waves 4, 5, 6: Genuine ACK travels D -> C -> B -> A!
            clock.advanceBy(50L)
            bus.stepOneHopWave() // D -> C
            assertEquals(MessageStatus.RELAYED, repoA.getMessage(msgId)?.status)

            clock.advanceBy(50L)
            bus.stepOneHopWave() // C -> B
            assertEquals(MessageStatus.RELAYED, repoA.getMessage(msgId)?.status)

            clock.advanceBy(50L)
            bus.stepOneHopWave() // B -> A (ACK arrives at A!)

            val finalOnA = repoA.getMessage(msgId)
            assertNotNull(finalOnA)
            assertEquals(MessageStatus.DELIVERED, finalOnA!!.status)
            assertEquals(2, finalOnA.ackHopCount)

            // 3. Verify intermediate relay nodes B and C did NOT store A->D private chat bubbles
            assertTrue(repoB.conversations.value.isEmpty())
            assertTrue(repoC.conversations.value.isEmpty())

            // 4. Inject duplicate, TTL-exhausted, and filter-blocked frames to verify live counters
            val rawSentPacketBytes = PacketSerializer.encode(sendOut.packet)

            // 4a. Duplicate injection at B (from A) -> increments droppedDuplicatesCount
            portB.incomingBytes.tryEmit(IncomingBytes(fromNodeId = nodeA, bytes = rawSentPacketBytes))
            assertEquals(1, engineB.routingMetrics.value.droppedDuplicatesCount)

            // 4b. TTL=1 non-recipient packet at B -> increments ttlExhaustedCount
            val ttlOnePacket = MeshPacket(
                packetId = "pkt-ttl-exhaust-test",
                type = PacketType.TEXT,
                senderNodeId = nodeA,
                recipientNodeId = nodeD,
                payload = "Too short TTL",
                createdAtMs = clock.nowMs(),
                expiresAtMs = clock.nowMs() + 60_000L,
                ttl = 1,
                hopCount = 0,
                lastHopNodeId = nodeA
            )
            portB.incomingBytes.tryEmit(
                IncomingBytes(fromNodeId = nodeA, bytes = PacketSerializer.encode(ttlOnePacket))
            )
            assertEquals(1, engineB.routingMetrics.value.ttlExhaustedCount)

            // 4c. Direct A -> D shortcut attempt -> blocked by D's Demo Neighbor Filter
            portD.incomingBytes.tryEmit(IncomingBytes(fromNodeId = nodeA, bytes = rawSentPacketBytes))
            assertEquals(1, engineD.routingMetrics.value.blockedByFilterCount)

            // 4d. Check relayed & ACK counters across the 4 phones:
            // B relayed: D's PEER_ANNOUNCE (1) + A's TEXT (1) + D's ACK (1) = 3
            // C relayed: D's PEER_ANNOUNCE (1) + A's TEXT (1) + D's ACK (1) = 3
            assertEquals(3, engineB.routingMetrics.value.relayedCount)
            assertEquals(3, engineC.routingMetrics.value.relayedCount)
            assertEquals(1, engineD.routingMetrics.value.ackGeneratedCount)
            assertEquals(1, engineA.routingMetrics.value.ackReturnedCount)

            // 5. Ensure private text never leaked into any diagnostic summary on any of the 4 phones
            val allLogs = engineA.recentDiagnostics.value +
                engineB.recentDiagnostics.value +
                engineC.recentDiagnostics.value +
                engineD.recentDiagnostics.value
            for (entry in allLogs) {
                assertFalse(entry.summary.contains(secretText))
            }
        }
}
