package com.hoplink.domain.messaging

import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.model.PeerNode
import com.hoplink.domain.routing.Clock
import com.hoplink.domain.routing.DropReason
import com.hoplink.domain.routing.InMemoryForwardingQueueStore
import com.hoplink.domain.routing.InMemoryOutboundMessageStore
import com.hoplink.domain.routing.InMemorySeenPacketStore
import com.hoplink.domain.routing.MeshPacket
import com.hoplink.domain.routing.MessageRouter
import com.hoplink.domain.routing.OutboundMessageRecord
import com.hoplink.domain.routing.PacketDecodeResult
import com.hoplink.domain.routing.PacketSerializer
import com.hoplink.domain.routing.PacketType
import com.hoplink.domain.routing.QueuedRelayEntry
import com.hoplink.domain.routing.RouteDecision
import com.hoplink.domain.routing.ValidationFailure
import com.hoplink.network.IncomingBytes
import com.hoplink.network.MeshTransportPort
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PersistenceHydrationAndMaintenanceTest {

    private class FakeClock(var currentMs: Long = 1_702_000_000_000L) : Clock {
        override fun nowMs(): Long = currentMs
        fun advanceBy(ms: Long) {
            currentMs += ms
        }
    }

    private class StubTransport : MeshTransportPort {
        val connected = LinkedHashMap<String, PeerNode>()
        val sentPackets = mutableListOf<Pair<String, MeshPacket>>()
        override val incomingBytes = MutableSharedFlow<IncomingBytes>(extraBufferCapacity = 16)
        override val peerConnectedEvents = MutableSharedFlow<PeerNode>(extraBufferCapacity = 16)

        override fun connectedNodeIds(): Set<String> = connected.keys.toSet()
        override fun getPeer(nodeId: String): PeerNode? = connected[nodeId]

        override fun sendBytes(
            targetNodeId: String,
            bytes: ByteArray,
            onResult: ((Boolean) -> Unit)?
        ): Boolean {
            if (targetNodeId !in connected) {
                onResult?.invoke(false)
                return false
            }
            val decoded = PacketSerializer.decodeStoredJson(bytes.decodeToString())
            if (decoded != null) {
                sentPackets.add(targetNodeId to decoded)
            }
            onResult?.invoke(true)
            return true
        }
    }

    @Test
    fun decodeStoredJson_decodesExpiredPersistedPacketWhileWireValidationRejectsIt() {
        val clock = FakeClock()
        val packet = MeshPacket(
            packetId = "pkt-stored-expired",
            type = PacketType.TEXT,
            senderNodeId = "node-A",
            recipientNodeId = "node-D",
            payload = "Sent yesterday",
            createdAtMs = clock.nowMs() - 100_000L,
            expiresAtMs = clock.nowMs() - 10_000L,
            ttl = 5,
            hopCount = 0,
            lastHopNodeId = "node-A"
        )
        val rawBytes = PacketSerializer.encode(packet)

        // Untrusted wire decoding MUST still reject expired packets
        assertEquals(
            PacketDecodeResult.Failure(ValidationFailure.EXPIRED),
            PacketSerializer.decodeAndValidate(rawBytes, clock.nowMs())
        )

        // Trusted local Room hydration MUST decode it so maintenance can transition status -> EXPIRED
        val hydrated = PacketSerializer.decodeStoredJson(rawBytes.decodeToString())
        assertEquals(packet, hydrated)
    }

    @Test
    fun startupHydrationAndMaintenanceTick_expiresOldMessagesPreservesDedupAndFlushesRelayQueue() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = FakeClock()
            val transport = StubTransport()

            val hydratedRepo = InMemoryMessageRepository()
            val hydratedSeen = InMemorySeenPacketStore()
            val hydratedOutbound = InMemoryOutboundMessageStore()
            val hydratedForward = InMemoryForwardingQueueStore()

            // 1. Persisted outbound message that expired while the app was closed
            val expiredOutboundPacket = MeshPacket(
                packetId = "pkt-expired-while-closed",
                type = PacketType.TEXT,
                senderNodeId = "node-B",
                recipientNodeId = "node-D",
                payload = "Expired offline message",
                createdAtMs = clock.nowMs() - 60_000L,
                expiresAtMs = clock.nowMs() - 1_000L,
                ttl = 5,
                hopCount = 0,
                lastHopNodeId = "node-B"
            )
            hydratedOutbound.saveNew(
                OutboundMessageRecord(
                    packet = expiredOutboundPacket,
                    status = MessageStatus.SENDING,
                    attemptCount = 0,
                    maxRetries = 3,
                    retryIntervalMs = 15_000L,
                    lastAttemptAtMs = null,
                    sentToPeerNodeIds = emptySet()
                )
            )

            // 2. Persisted active seen packet ID (must still block duplicates after restart!)
            hydratedSeen.markSeen("pkt-already-seen-before-restart", clock.nowMs() + 60_000L)

            // 3. Persisted unexpired relay packet waiting in forwarding queue for node-C
            val persistedRelayPacket = MeshPacket(
                packetId = "pkt-relay-survives-restart",
                type = PacketType.TEXT,
                senderNodeId = "node-A",
                recipientNodeId = "node-D",
                payload = "Held across restart",
                createdAtMs = clock.nowMs() - 5_000L,
                expiresAtMs = clock.nowMs() + 120_000L,
                ttl = 4,
                hopCount = 1,
                lastHopNodeId = "node-B"
            )
            hydratedForward.upsert(
                QueuedRelayEntry(
                    packet = persistedRelayPacket,
                    excludedNodeIds = setOf("node-A", "node-B"),
                    sentToNodeIds = emptySet(),
                    queuedAtMs = clock.nowMs() - 5_000L
                )
            )

            // Hydrate MessageRepository snapshot (like RoomMessageRepository.hydrateFromDatabase)
            hydratedRepo.hydrateSnapshot(
                peerNames = mapOf("node-D" to "Phone D"),
                messages = listOf(
                    ChatMessage(
                        packetId = expiredOutboundPacket.packetId,
                        conversationPeerNodeId = "node-D",
                        senderNodeId = "node-B",
                        recipientNodeId = "node-D",
                        text = expiredOutboundPacket.payload,
                        createdAtMs = expiredOutboundPacket.createdAtMs,
                        expiresAtMs = expiredOutboundPacket.expiresAtMs,
                        isOutgoing = true,
                        status = MessageStatus.SENDING,
                        ttl = 5,
                        hopCount = 0
                    )
                )
            )

            val router = MessageRouter(
                localNodeId = "node-B",
                clock = clock,
                seenPacketStore = hydratedSeen,
                forwardingQueueStore = hydratedForward,
                outboundMessageStore = hydratedOutbound
            )
            val engine = MeshMessagingEngine(
                scope = backgroundScope,
                router = router,
                messageRepository = hydratedRepo,
                transport = transport,
                clock = clock,
                enableBackgroundMaintenance = false,
                autoAnnounceOnPeerConnect = false
            )

            // Startup maintenance sweep transitions expired outbound message -> EXPIRED
            engine.runMaintenanceTick()
            assertEquals(
                MessageStatus.EXPIRED,
                hydratedRepo.getMessage(expiredOutboundPacket.packetId)?.status
            )
            assertEquals(
                "Phone D",
                hydratedRepo.conversations.value.single().peerDisplayName
            )

            // 1) Duplicate relay packet seen before restart is STILL dropped after restart
            val dupRelayPacket = MeshPacket(
                packetId = "pkt-already-seen-before-restart",
                type = PacketType.TEXT,
                senderNodeId = "node-A",
                recipientNodeId = "node-D",
                payload = "Replayed relay after restart",
                createdAtMs = clock.nowMs() - 2_000L,
                expiresAtMs = clock.nowMs() + 60_000L,
                ttl = 5,
                hopCount = 0,
                lastHopNodeId = "node-A"
            )
            assertEquals(
                RouteDecision.Dropped(dupRelayPacket.packetId, DropReason.DUPLICATE),
                router.onPacketReceived("node-A", dupRelayPacket, setOf("node-A"))
            )

            // 2) Duplicate destination TEXT seen before restart re-emits ACK without storing duplicate
            val dupDestPacket = dupRelayPacket.copy(recipientNodeId = "node-B")
            assertTrue(
                router.onPacketReceived("node-A", dupDestPacket, setOf("node-A"))
                    is RouteDecision.DuplicateTextReAcked
            )

            // Node C connects after restart -> persisted relay packet flushes automatically!
            val peerC = PeerNode("node-C", "Phone C", true, clock.nowMs())
            transport.connected["node-C"] = peerC
            transport.peerConnectedEvents.tryEmit(peerC)

            val flushed = transport.sentPackets.find { (target, pkt) ->
                target == "node-C" && pkt.packetId == persistedRelayPacket.packetId
            }
            assertNotNull("Expected persisted relay packet to flush to node-C after restart", flushed)
            assertTrue(hydratedRepo.saveIncomingMessage(
                ChatMessage(
                    packetId = "pkt-new-after-hydrate",
                    conversationPeerNodeId = "node-C",
                    senderNodeId = "node-C",
                    recipientNodeId = "node-B",
                    text = "Fresh message",
                    createdAtMs = clock.nowMs(),
                    expiresAtMs = clock.nowMs() + 60_000L,
                    isOutgoing = false,
                    status = MessageStatus.DELIVERED,
                    ttl = 5,
                    hopCount = 0
                )
            ))
        }
}
