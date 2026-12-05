package com.hoplink.domain.messaging

import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.model.PeerNode
import com.hoplink.domain.model.ServiceContacts
import com.hoplink.domain.routing.Clock
import com.hoplink.domain.routing.MessageRouter
import com.hoplink.domain.routing.OutboundSendResult
import com.hoplink.network.DecodedTransportFrame
import com.hoplink.network.GatewayAlertPayload
import com.hoplink.network.IncomingBytes
import com.hoplink.network.InternetGatewayPort
import com.hoplink.network.MeshTransportPort
import com.hoplink.network.TransportFrameCodec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LinkFailoverAndDuplicateAckTest {

    private class FakeClock(var currentMs: Long = 1_708_000_000_000L) : Clock {
        override fun nowMs(): Long = currentMs
        fun advanceBy(ms: Long) {
            currentMs += ms
        }
    }

    private class SelectiveDropBus {
        data class Tx(
            val fromNodeId: String,
            val toNodeId: String,
            val rawFrame: ByteArray,
            val onResult: ((Boolean) -> Unit)?
        )

        val ports = LinkedHashMap<String, Port>()
        val queue = ArrayDeque<Tx>()
        val brokenLinks = HashSet<Pair<String, String>>()
        var dropNextMatching: ((Tx) -> Boolean)? = null

        fun addNode(nodeId: String, name: String): Port =
            Port(nodeId, name, this).also { ports[nodeId] = it }

        fun connect(a: String, b: String, nowMs: Long) {
            val pA = ports.getValue(a)
            val pB = ports.getValue(b)
            pA.connectedPeers[b] = PeerNode(b, pB.name, true, nowMs)
            pB.connectedPeers[a] = PeerNode(a, pA.name, true, nowMs)
        }

        fun stepWave(): List<Tx> {
            val batch = queue.toList()
            queue.clear()
            for (tx in batch) {
                tx.onResult?.invoke(true)
            }
            for (tx in batch) {
                if ((tx.fromNodeId to tx.toNodeId) in brokenLinks ||
                    (tx.toNodeId to tx.fromNodeId) in brokenLinks
                ) {
                    // Simulate zombie fringe radio link silently losing air frames
                    continue
                }
                val dropper = dropNextMatching
                if (dropper != null && dropper(tx)) {
                    dropNextMatching = null
                    continue
                }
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
            var count = 0
            while (queue.isNotEmpty() && count < maxWaves) {
                stepWave()
                count++
            }
        }
    }

    private class Port(
        val nodeId: String,
        val name: String,
        private val bus: SelectiveDropBus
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
                SelectiveDropBus.Tx(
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
    fun directLinkFailover_at3SecondsFloodsAlternateRelaysAndDeliversAroundZombieDirectLink() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = FakeClock()
            val bus = SelectiveDropBus()

            val nodeA = "node-A-11111111"
            val nodeB = "node-B-22222222"
            val nodeD = "node-D-44444444"

            val portA = bus.addNode(nodeA, "Phone A")
            val portB = bus.addNode(nodeB, "Phone B")
            val portD = bus.addNode(nodeD, "Phone D")

            // A has a zombie direct link to D (listed as connected, but drops all frames!),
            // AND a healthy multi-hop path A <-> B <-> D!
            bus.connect(nodeA, nodeD, clock.nowMs())
            bus.connect(nodeA, nodeB, clock.nowMs())
            bus.connect(nodeB, nodeD, clock.nowMs())
            bus.brokenLinks.add(nodeA to nodeD)

            val repoA = InMemoryMessageRepository()
            val repoD = InMemoryMessageRepository()

            val engineA = MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeA, clock = clock),
                messageRepository = repoA,
                transport = portA,
                clock = clock,
                enableBackgroundMaintenance = false
            )
            MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeB, clock = clock),
                messageRepository = InMemoryMessageRepository(),
                transport = portB,
                clock = clock,
                enableBackgroundMaintenance = false
            )
            MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeD, clock = clock),
                messageRepository = repoD,
                transport = portD,
                clock = clock,
                enableBackgroundMaintenance = false
            )

            // Attempt 1 (t = 0s): sends ONLY to direct neighbor D (which silently drops!)
            val initial = engineA.sendMessage(nodeD, "Route around weak link!") as OutboundSendResult.Dispatched
            val msgId = initial.packet.packetId
            assertEquals(listOf(nodeD), initial.commands.map { it.targetPeerNodeId })

            bus.drainAll()
            assertEquals(MessageStatus.SENT_TO_PEER, repoA.getMessage(msgId)?.status)
            assertTrue(repoD.getMessage(msgId) == null)

            // At t = 2s (< 3s threshold): should NOT retry yet
            clock.advanceBy(2_000L)
            engineA.runMaintenanceTick()
            assertTrue(bus.queue.isEmpty())

            // At t = 3s (>= 3s failover threshold): Retry 1 floods to ALL neighbors (including B!)
            clock.advanceBy(1_000L)
            engineA.runMaintenanceTick()
            val targetsOnFailover = bus.queue.map { it.toNodeId }.toSet()
            assertEquals(setOf(nodeB, nodeD), targetsOnFailover)

            // Drain waves: A -> B -> D (delivers!) and D -> B -> A (ACK returns!)
            bus.drainAll()

            assertEquals("Route around weak link!", repoD.getMessage(msgId)?.text)
            assertEquals(MessageStatus.DELIVERED, repoA.getMessage(msgId)?.status)
        }

    @Test
    fun steppedBackoffSchedule_uses3sThen6sThen10sIntervals() {
        val clock = FakeClock()
        val routerA = MessageRouter(localNodeId = "node-A", clock = clock)
        val peers = setOf("node-B", "node-D")

        // Attempt 1 at 0s -> direct to node-D only
        val initial = routerA.sendTextMessage("node-D", "Backoff check", peers) as OutboundSendResult.Dispatched
        assertEquals(listOf("node-D"), initial.commands.map { it.targetPeerNodeId })

        // Retry 1 at +3s -> floods {node-B, node-D}
        clock.advanceBy(3_000L)
        val retry1 = routerA.processRetriesAndExpiry(peers)
        assertEquals(setOf("node-B", "node-D"), retry1.retryCommands.map { it.targetPeerNodeId }.toSet())

        // Retry 2 not due at +5s, fires at +6s
        clock.advanceBy(5_000L)
        assertTrue(routerA.processRetriesAndExpiry(peers).retryCommands.isEmpty())
        clock.advanceBy(1_000L)
        val retry2 = routerA.processRetriesAndExpiry(peers)
        assertEquals(2, retry2.retryCommands.size)

        // Retry 3 not due at +9s, fires at +10s
        clock.advanceBy(9_000L)
        assertTrue(routerA.processRetriesAndExpiry(peers).retryCommands.isEmpty())
        clock.advanceBy(1_000L)
        val retry3 = routerA.processRetriesAndExpiry(peers)
        assertEquals(2, retry3.retryCommands.size)

        // Final +10s headroom -> transitions to FAILED
        clock.advanceBy(10_000L)
        val terminal = routerA.processRetriesAndExpiry(peers)
        assertEquals(1, terminal.newlyFailedMessages.size)
        assertEquals(
            MessageStatus.FAILED,
            routerA.outboundMessageStore.get(initial.packet.packetId)?.status
        )
    }

    @Test
    fun duplicateTextAndSosAtDestinationOrGateway_reEmitAckWithoutDuplicateSaveOrReUpload() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = FakeClock()
            val bus = SelectiveDropBus()
            val nodeA = "node-A-11111111"
            val nodeB = "node-B-22222222"
            val portA = bus.addNode(nodeA, "Phone A")
            val portB = bus.addNode(nodeB, "Phone B")
            bus.connect(nodeA, nodeB, clock.nowMs())

            val uploadedAlerts = mutableListOf<GatewayAlertPayload>()
            val gatewayB = object : InternetGatewayPort {
                override fun isOnline(): Boolean = true
                override suspend fun uploadServiceAlert(payload: GatewayAlertPayload): Boolean {
                    uploadedAlerts.add(payload)
                    return true
                }
            }

            val repoA = InMemoryMessageRepository()
            val repoB = InMemoryMessageRepository()
            val routerB = MessageRouter(localNodeId = nodeB, clock = clock)

            val engineA = MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = nodeA, clock = clock),
                messageRepository = repoA,
                transport = portA,
                clock = clock,
                enableBackgroundMaintenance = false
            )
            MeshMessagingEngine(
                scope = backgroundScope,
                router = routerB,
                messageRepository = repoB,
                transport = portB,
                gatewayPort = gatewayB,
                localDisplayNameProvider = { "Phone B" },
                clock = clock,
                enableBackgroundMaintenance = false
            )

            // --- Part 1: Duplicate TEXT re-emits ACK without duplicating stored chat message ---
            val sentText = engineA.sendMessage(nodeB, "Important P2P text") as OutboundSendResult.Dispatched
            val textId = sentText.packet.packetId

            // Deliver A -> B, then DROP B's first ACK!
            bus.stepWave() // A -> B delivered; B queues ACK #1
            assertEquals(1, repoB.observeMessages(nodeA).first().size)
            val firstAckFrame = bus.queue.single()
            bus.dropNextMatching = { it.fromNodeId == nodeB && it.toNodeId == nodeA }
            bus.stepWave() // ACK #1 lost in air!
            assertEquals(MessageStatus.SENT_TO_PEER, repoA.getMessage(textId)?.status)

            // 3s later, A retries the same TEXT packet -> B re-emits a fresh ACK without saving a 2nd message!
            clock.advanceBy(3_000L)
            engineA.runMaintenanceTick()
            bus.stepWave() // Retry arrives at B -> B queues fresh ACK #2
            val secondAckFrame = bus.queue.single()
            assertNotEquals(
                firstAckFrame.rawFrame.decodeToString(),
                secondAckFrame.rawFrame.decodeToString()
            )
            bus.drainAll() // ACK #2 arrives at A!

            assertEquals(MessageStatus.DELIVERED, repoA.getMessage(textId)?.status)
            assertEquals(1, repoB.observeMessages(nodeA).first().size)

            // --- Part 2: Duplicate SOS at online gateway re-emits ACK without re-uploading ---
            val sosSent = engineA.sendMessage(ServiceContacts.FIRE_NODE_ID, "Smoke spotted") as OutboundSendResult.Dispatched
            val sosId = sosSent.packet.packetId

            bus.stepWave() // A -> B; B uploads to HTTP server (#1) and queues gateway ACK #1
            assertEquals(1, uploadedAlerts.size)
            bus.dropNextMatching = { it.fromNodeId == nodeB && it.toNodeId == nodeA }
            bus.stepWave() // Gateway ACK #1 lost in air!
            assertEquals(MessageStatus.SENT_TO_PEER, repoA.getMessage(sosId)?.status)

            // 3s later, A retries SOS -> B does NOT re-upload, and re-emits gateway ACK #2!
            clock.advanceBy(3_000L)
            engineA.runMaintenanceTick()
            bus.drainAll()

            assertEquals(1, uploadedAlerts.size)
            assertEquals(MessageStatus.DELIVERED, repoA.getMessage(sosId)?.status)
        }
}
