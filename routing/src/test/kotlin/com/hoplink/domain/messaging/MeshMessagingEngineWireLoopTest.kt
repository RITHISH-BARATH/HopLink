package com.hoplink.domain.messaging

import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.model.PeerNode
import com.hoplink.domain.routing.Clock
import com.hoplink.domain.routing.MessageRouter
import com.hoplink.domain.routing.OutboundSendResult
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
class MeshMessagingEngineWireLoopTest {

    private class FakeClock(var currentMs: Long = 1_700_500_000_000L) : Clock {
        override fun nowMs(): Long = currentMs
        fun advanceBy(ms: Long) {
            currentMs += ms
        }
    }

    /**
     * Deterministic two-stage wire harness simulating Nearby Connections `Payload.BYTES`
     * with real [TransportFrameCodec] encoding/decoding and explicit step control over:
     * 1. Radio send completion (`confirmPendingRadioHandoffs`)
     * 2. Remote peer arrival (`deliverInFlightFrames`)
     */
    private class SteppedWireMesh {
        data class PendingHandoff(
            val fromNodeId: String,
            val toNodeId: String,
            val rawTransportFrame: ByteArray,
            val onResult: ((Boolean) -> Unit)?
        )

        data class InFlightFrame(
            val fromNodeId: String,
            val toNodeId: String,
            val rawTransportFrame: ByteArray
        )

        val ports = LinkedHashMap<String, NodePort>()
        val pendingHandoffs = ArrayDeque<PendingHandoff>()
        val inFlightFrames = ArrayDeque<InFlightFrame>()
        var failAllRadioSends: Boolean = false

        fun createPort(nodeId: String, displayName: String): NodePort {
            return NodePort(nodeId, displayName, this).also { ports[nodeId] = it }
        }

        fun connectBidirectional(nodeA: String, nodeB: String, nowMs: Long) {
            val portA = ports.getValue(nodeA)
            val portB = ports.getValue(nodeB)

            // Simulate exchange of real TransportFrameCodec HELLO frames!
            val helloFromA = TransportFrameCodec.decode(
                TransportFrameCodec.encodeHello(
                    com.hoplink.network.HelloHandshake(
                        nodeId = portA.nodeId,
                        displayName = portA.displayName
                    )
                )
            ) as DecodedTransportFrame.Hello

            val helloFromB = TransportFrameCodec.decode(
                TransportFrameCodec.encodeHello(
                    com.hoplink.network.HelloHandshake(
                        nodeId = portB.nodeId,
                        displayName = portB.displayName
                    )
                )
            ) as DecodedTransportFrame.Hello

            val peerBinA = PeerNode(
                nodeId = helloFromB.handshake.nodeId,
                displayName = helloFromB.handshake.displayName,
                isDirectlyConnected = true,
                lastSeenAtMs = nowMs
            )
            val peerAinB = PeerNode(
                nodeId = helloFromA.handshake.nodeId,
                displayName = helloFromA.handshake.displayName,
                isDirectlyConnected = true,
                lastSeenAtMs = nowMs
            )

            portA.connectedPeers[peerBinA.nodeId] = peerBinA
            portB.connectedPeers[peerAinB.nodeId] = peerAinB

            portA.peerConnectedEvents.tryEmit(peerBinA)
            portB.peerConnectedEvents.tryEmit(peerAinB)
        }

        fun confirmNextBatchOfRadioHandoffs() {
            val batch = pendingHandoffs.toList()
            pendingHandoffs.clear()
            for (item in batch) {
                val targetExists = ports[item.fromNodeId]?.connectedPeers?.containsKey(item.toNodeId) == true
                if (!failAllRadioSends && targetExists) {
                    inFlightFrames.addLast(
                        InFlightFrame(
                            fromNodeId = item.fromNodeId,
                            toNodeId = item.toNodeId,
                            rawTransportFrame = item.rawTransportFrame
                        )
                    )
                    item.onResult?.invoke(true)
                } else {
                    item.onResult?.invoke(false)
                }
            }
        }

        fun deliverNextBatchOfInFlightFrames() {
            val batch = inFlightFrames.toList()
            inFlightFrames.clear()
            for (frame in batch) {
                val decoded = TransportFrameCodec.decode(frame.rawTransportFrame)
                if (decoded is DecodedTransportFrame.AppData) {
                    ports[frame.toNodeId]?.incomingBytes?.tryEmit(
                        IncomingBytes(fromNodeId = frame.fromNodeId, bytes = decoded.payload)
                    )
                }
            }
        }
    }

    private class NodePort(
        val nodeId: String,
        val displayName: String,
        private val mesh: SteppedWireMesh
    ) : MeshTransportPort {
        val connectedPeers = LinkedHashMap<String, PeerNode>()
        override val incomingBytes = MutableSharedFlow<IncomingBytes>(extraBufferCapacity = 32)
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
            val transportFrame = TransportFrameCodec.encodeAppData(bytes)
            mesh.pendingHandoffs.addLast(
                SteppedWireMesh.PendingHandoff(
                    fromNodeId = nodeId,
                    toNodeId = targetNodeId,
                    rawTransportFrame = transportFrame,
                    onResult = onResult
                )
            )
            return true
        }
    }

    @Test
    fun directWireLoop_transitionsSendingToSentToPeerToDeliveredAndRedactsDiagnostics() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = FakeClock()
            val mesh = SteppedWireMesh()
            val portA = mesh.createPort("node-A-11111111", "Alice")
            val portB = mesh.createPort("node-B-22222222", "Bob")

            val repoA = InMemoryMessageRepository()
            val repoB = InMemoryMessageRepository()

            val engineA = MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = portA.nodeId, clock = clock),
                messageRepository = repoA,
                transport = portA,
                clock = clock,
                enableBackgroundMaintenance = false
            )
            val engineB = MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = portB.nodeId, clock = clock),
                messageRepository = repoB,
                transport = portB,
                clock = clock,
                enableBackgroundMaintenance = false
            )

            mesh.connectBidirectional(portA.nodeId, portB.nodeId, clock.nowMs())

            val privateMessage = "Meet at library gate 3 at 4pm (no internet!)"
            val sendResult = engineA.sendMessage(portB.nodeId, privateMessage) as OutboundSendResult.Dispatched
            val packetId = sendResult.packet.packetId

            // Stage 1: Created locally, awaiting radio send callback -> MUST be SENDING
            assertEquals(MessageStatus.SENDING, repoA.getMessage(packetId)?.status)

            // Stage 2: Radio confirms handoff to Peer B, but ACK has NOT arrived yet -> SENT_TO_PEER
            clock.advanceBy(25L)
            mesh.confirmNextBatchOfRadioHandoffs()
            assertEquals(MessageStatus.SENT_TO_PEER, repoA.getMessage(packetId)?.status)

            // Stage 3: Peer B receives wire frame, saves incoming chat bubble, and queues ACK
            clock.advanceBy(30L)
            mesh.deliverNextBatchOfInFlightFrames()

            val receivedOnB = repoB.getMessage(packetId)
            assertNotNull(receivedOnB)
            assertEquals(privateMessage, receivedOnB?.text)
            assertFalse(receivedOnB!!.isOutgoing)
            assertEquals("Alice", repoB.conversations.value.single().peerDisplayName)

            // Before ACK reaches A, A must STILL show SENT_TO_PEER (never prematurely DELIVERED!)
            assertEquals(MessageStatus.SENT_TO_PEER, repoA.getMessage(packetId)?.status)

            // Stage 4: B's ACK completes radio handoff and arrives at A -> DELIVERED!
            clock.advanceBy(25L)
            mesh.confirmNextBatchOfRadioHandoffs()
            clock.advanceBy(25L)
            mesh.deliverNextBatchOfInFlightFrames()

            val deliveredOnA = repoA.getMessage(packetId)
            assertEquals(MessageStatus.DELIVERED, deliveredOnA?.status)
            assertEquals(0, deliveredOnA?.ackHopCount)
            assertEquals(MessageStatus.DELIVERED, repoA.conversations.value.single().lastMessageStatus)

            // Stage 5: Verify zero private message text leaked into diagnostic events
            val allDiagnostics = engineA.recentDiagnostics.value + engineB.recentDiagnostics.value
            assertTrue(allDiagnostics.isNotEmpty())
            for (diag in allDiagnostics) {
                assertFalse(
                    "Diagnostic event leaked private message text: ${diag.summary}",
                    diag.summary.contains(privateMessage)
                )
            }
        }

    @Test
    fun offlineQueuedMessage_autoFlushesOnPeerConnectAndDeliversAfterAck() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = FakeClock()
            val mesh = SteppedWireMesh()
            val portA = mesh.createPort("node-A-11111111", "Alice")
            val portB = mesh.createPort("node-B-22222222", "Bob")

            val repoA = InMemoryMessageRepository()
            val repoB = InMemoryMessageRepository()

            val engineA = MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = portA.nodeId, clock = clock),
                messageRepository = repoA,
                transport = portA,
                clock = clock,
                enableBackgroundMaintenance = false
            )
            MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(localNodeId = portB.nodeId, clock = clock),
                messageRepository = repoB,
                transport = portB,
                clock = clock,
                enableBackgroundMaintenance = false
            )

            // Send while completely offline
            val queued = engineA.sendMessage(portB.nodeId, "Sent before connecting") as OutboundSendResult.QueuedOffline
            assertEquals(MessageStatus.SENDING, repoA.getMessage(queued.packet.packetId)?.status)

            // Connect later -> peerConnectedEvents triggers store-and-forward flush automatically!
            clock.advanceBy(10_000L)
            mesh.connectBidirectional(portA.nodeId, portB.nodeId, clock.nowMs())

            mesh.confirmNextBatchOfRadioHandoffs()
            assertEquals(MessageStatus.SENT_TO_PEER, repoA.getMessage(queued.packet.packetId)?.status)

            // Deliver TEXT to B, then confirm & deliver B's ACK back to A
            mesh.deliverNextBatchOfInFlightFrames()
            mesh.confirmNextBatchOfRadioHandoffs()
            mesh.deliverNextBatchOfInFlightFrames()

            assertEquals("Sent before connecting", repoB.getMessage(queued.packet.packetId)?.text)
            assertEquals(MessageStatus.DELIVERED, repoA.getMessage(queued.packet.packetId)?.status)
        }

    @Test
    fun radioSendFailure_neverMarksSentToPeerAndMarksFailedWhenRetriesExhausted() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = FakeClock()
            val mesh = SteppedWireMesh().apply { failAllRadioSends = true }
            val portA = mesh.createPort("node-A-11111111", "Alice")
            val portB = mesh.createPort("node-B-22222222", "Bob")

            val repoA = InMemoryMessageRepository()
            val engineA = MeshMessagingEngine(
                scope = backgroundScope,
                router = MessageRouter(
                    localNodeId = portA.nodeId,
                    clock = clock,
                    defaultMaxRetries = 1
                ),
                messageRepository = repoA,
                transport = portA,
                clock = clock,
                enableBackgroundMaintenance = false
            )

            mesh.connectBidirectional(portA.nodeId, portB.nodeId, clock.nowMs())

            val dispatched = engineA.sendMessage(portB.nodeId, "Radio drops this") as OutboundSendResult.Dispatched
            assertEquals(MessageStatus.SENDING, repoA.getMessage(dispatched.packet.packetId)?.status)

            // Radio send fails and maxRetries == 1 -> transitions directly to FAILED (never SENT_TO_PEER)
            mesh.confirmNextBatchOfRadioHandoffs()
            assertEquals(MessageStatus.FAILED, repoA.getMessage(dispatched.packet.packetId)?.status)
        }
}
