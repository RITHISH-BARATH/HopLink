package com.hoplink.domain.routing

import com.hoplink.domain.model.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageRouterTest {

    private class FakeClock(var currentMs: Long = 1_700_000_000_000L) : Clock {
        override fun nowMs(): Long = currentMs
        fun advanceBy(deltaMs: Long) {
            currentMs += deltaMs
        }
    }

    private class SequentialIdGenerator(private val prefix: String) : PacketIdGenerator {
        private var counter = 0
        override fun nextId(): String = "$prefix-${++counter}"
    }

    private fun newRouter(
        nodeId: String,
        clock: FakeClock,
        neighborFilter: NeighborFilter = NeighborFilter.ALLOW_ALL,
        defaultTtl: Int = 5
    ): MessageRouter = MessageRouter(
        localNodeId = nodeId,
        clock = clock,
        packetIdGenerator = SequentialIdGenerator("pkt-$nodeId"),
        neighborFilter = neighborFilter,
        defaultTtl = defaultTtl
    )

    @Test
    fun sendTextMessage_generatesUniquePacketIds() {
        val clock = FakeClock()
        val routerA = MessageRouter(localNodeId = "node-A", clock = clock)

        val ids = (1..25).map { idx ->
            val result = routerA.sendTextMessage(
                recipientNodeId = "node-B",
                text = "Message #$idx",
                connectedPeerNodeIds = setOf("node-B")
            ) as OutboundSendResult.Dispatched
            result.packet.packetId
        }.toSet()

        assertEquals(25, ids.size)
    }

    @Test
    fun directTwoNodeDelivery_transitionsToDeliveredOnlyAfterGenuineRecipientAck() {
        val clock = FakeClock()
        val routerA = newRouter("node-A", clock)
        val routerB = newRouter("node-B", clock)

        val sendResult = routerA.sendTextMessage(
            recipientNodeId = "node-B",
            text = "Hey B, offline test!",
            connectedPeerNodeIds = setOf("node-B")
        ) as OutboundSendResult.Dispatched

        // Honest status check: before B's ACK returns, status is SENT_TO_PEER, NOT DELIVERED.
        assertEquals(MessageStatus.SENT_TO_PEER, sendResult.status)
        assertEquals(
            MessageStatus.SENT_TO_PEER,
            routerA.outboundMessageStore.get(sendResult.packet.packetId)?.status
        )

        val wireBytesToB = PacketSerializer.encode(sendResult.commands.single().packet)
        val decisionAtB = routerB.onRawPacketReceived(
            fromPeerNodeId = "node-A",
            rawBytes = wireBytesToB,
            connectedPeerNodeIds = setOf("node-A")
        ) as RouteDecision.DeliveredText

        assertEquals("Hey B, offline test!", decisionAtB.packet.payload)
        assertEquals(0, decisionAtB.packet.hopCount)
        assertNotEquals(decisionAtB.packet.packetId, decisionAtB.generatedAck.packetId)
        assertEquals(PacketType.ACK, decisionAtB.generatedAck.type)
        assertEquals(decisionAtB.packet.packetId, decisionAtB.generatedAck.ackForPacketId)

        // Transmit B's ACK back to A over wire bytes
        val ackWireBytes = PacketSerializer.encode(decisionAtB.ackCommands.single().packet)
        val decisionAtA = routerA.onRawPacketReceived(
            fromPeerNodeId = "node-B",
            rawBytes = ackWireBytes,
            connectedPeerNodeIds = setOf("node-B")
        ) as RouteDecision.DeliveredAck

        assertEquals(MessageStatus.DELIVERED, decisionAtA.updatedOutbound.status)
        assertEquals(0, decisionAtA.updatedOutbound.ackHopCount)
    }

    @Test
    fun spoofedAckFromWrongNode_isRejectedAndNeverMarksMessageDelivered() {
        val clock = FakeClock()
        val routerA = newRouter("node-A", clock)

        val sent = routerA.sendTextMessage(
            recipientNodeId = "node-D",
            text = "Only D can ACK this",
            connectedPeerNodeIds = setOf("node-B")
        ) as OutboundSendResult.Dispatched

        // Malicious or buggy intermediate node-B tries to forge an ACK for node-D's message
        val forgedAck = MeshPacket(
            packetId = "forged-ack-1",
            type = PacketType.ACK,
            senderNodeId = "node-B",
            recipientNodeId = "node-A",
            payload = "",
            ackForPacketId = sent.packet.packetId,
            createdAtMs = clock.nowMs(),
            expiresAtMs = clock.nowMs() + 60_000L,
            ttl = 5,
            hopCount = 0,
            lastHopNodeId = "node-B"
        )

        val decision = routerA.onPacketReceived(
            fromPeerNodeId = "node-B",
            packet = forgedAck,
            connectedPeerNodeIds = setOf("node-B")
        )

        assertEquals(
            RouteDecision.Dropped("forged-ack-1", DropReason.UNMATCHED_OR_SPOOFED_ACK),
            decision
        )
        assertEquals(
            MessageStatus.SENT_TO_PEER,
            routerA.outboundMessageStore.get(sent.packet.packetId)?.status
        )
    }

    @Test
    fun duplicateAndEchoedPackets_areSuppressedWithoutForwardingLoops() {
        val clock = FakeClock()
        val routerA = newRouter("node-A", clock)
        val routerB = newRouter("node-B", clock)

        val sent = routerA.sendTextMessage(
            recipientNodeId = "node-D",
            text = "No loops allowed",
            connectedPeerNodeIds = setOf("node-B")
        ) as OutboundSendResult.Dispatched

        // 1. B forwards to C, and NEVER includes incoming peer A in target commands
        val firstAtB = routerB.onPacketReceived(
            fromPeerNodeId = "node-A",
            packet = sent.packet,
            connectedPeerNodeIds = setOf("node-A", "node-C")
        ) as RouteDecision.Forwarded

        assertEquals(listOf("node-C"), firstAtB.commands.map { it.targetPeerNodeId })
        assertFalse(firstAtB.commands.any { it.targetPeerNodeId == "node-A" })

        // 2. Same packetId arriving at B a second time (e.g. from another neighbor X) is dropped
        val duplicateAtB = routerB.onPacketReceived(
            fromPeerNodeId = "node-X",
            packet = sent.packet,
            connectedPeerNodeIds = setOf("node-A", "node-C", "node-X")
        )
        assertEquals(
            RouteDecision.Dropped(sent.packet.packetId, DropReason.DUPLICATE),
            duplicateAtB
        )

        // 3. Own packet echoed back to sender A is dropped as LOOP_OWN_PACKET
        val echoedAtA = routerA.onPacketReceived(
            fromPeerNodeId = "node-B",
            packet = firstAtB.forwardedPacket,
            connectedPeerNodeIds = setOf("node-B")
        )
        assertEquals(
            RouteDecision.Dropped(sent.packet.packetId, DropReason.LOOP_OWN_PACKET),
            echoedAtA
        )
    }

    @Test
    fun ttlDecrementAndExhaustion_dropsPacketWhenHopsExceedInitialTtl() {
        val clock = FakeClock()
        val routerA = newRouter("node-A", clock)
        val routerB = newRouter("node-B", clock)
        val routerC = newRouter("node-C", clock)

        // TTL = 2 allows at most 2 links (A -> B -> C), so trying to reach D (3 links) must drop at C!
        val sent = routerA.sendTextMessage(
            recipientNodeId = "node-D",
            text = "Short TTL test",
            connectedPeerNodeIds = setOf("node-B"),
            ttl = 2
        ) as OutboundSendResult.Dispatched

        val atB = routerB.onPacketReceived(
            fromPeerNodeId = "node-A",
            packet = sent.packet,
            connectedPeerNodeIds = setOf("node-A", "node-C")
        ) as RouteDecision.Forwarded

        assertEquals(1, atB.forwardedPacket.ttl)
        assertEquals(1, atB.forwardedPacket.hopCount)
        assertEquals("node-B", atB.forwardedPacket.lastHopNodeId)

        // At C, ttl is now 1 and recipient is D (!= C), so C must NOT forward (ttl > 1 is false)
        val atC = routerC.onPacketReceived(
            fromPeerNodeId = "node-B",
            packet = atB.forwardedPacket,
            connectedPeerNodeIds = setOf("node-B", "node-D")
        )
        assertEquals(
            RouteDecision.Dropped(sent.packet.packetId, DropReason.TTL_EXHAUSTED),
            atC
        )
    }

    @Test
    fun fourNodeMultiHopSimulation_deliversAtoDAndRoutesAckBackDtoA() {
        val clock = FakeClock()
        // Simulate 4 phones sitting on the same table (all 4 physically in range of each other),
        // restricted to a linear chain A <-> B <-> C <-> D via TopologyNeighborFilter!
        val linearChainFilter = TopologyNeighborFilter(
            mapOf(
                "node-A" to setOf("node-B"),
                "node-B" to setOf("node-A", "node-C"),
                "node-C" to setOf("node-B", "node-D"),
                "node-D" to setOf("node-C")
            )
        )
        val allPhonesInRoom = setOf("node-A", "node-B", "node-C", "node-D")

        val routerA = newRouter("node-A", clock, neighborFilter = linearChainFilter, defaultTtl = 5)
        val routerB = newRouter("node-B", clock, neighborFilter = linearChainFilter, defaultTtl = 5)
        val routerC = newRouter("node-C", clock, neighborFilter = linearChainFilter, defaultTtl = 5)
        val routerD = newRouter("node-D", clock, neighborFilter = linearChainFilter, defaultTtl = 5)

        // Step 1: A sends to D. Even though D is in `allPhonesInRoom`, NeighborFilter ensures A sends ONLY to B.
        val sendAtA = routerA.sendTextMessage(
            recipientNodeId = "node-D",
            text = "Hello D from A across 3 hops!",
            connectedPeerNodeIds = allPhonesInRoom
        ) as OutboundSendResult.Dispatched

        assertEquals(listOf("node-B"), sendAtA.commands.map { it.targetPeerNodeId })
        assertEquals(5, sendAtA.packet.ttl)
        assertEquals(0, sendAtA.packet.hopCount)

        // Verify D would also reject a direct frame from A under NeighborFilter
        val directAttempt = routerD.onRawPacketReceived(
            fromPeerNodeId = "node-A",
            rawBytes = PacketSerializer.encode(sendAtA.packet),
            connectedPeerNodeIds = allPhonesInRoom
        )
        assertEquals(
            RouteDecision.Dropped(sendAtA.packet.packetId, DropReason.BLOCKED_BY_NEIGHBOR_FILTER),
            directAttempt
        )

        // Step 2: A -> B (B relays to C)
        clock.advanceBy(120L)
        val decisionAtB = routerB.onRawPacketReceived(
            fromPeerNodeId = "node-A",
            rawBytes = PacketSerializer.encode(sendAtA.commands.single().packet),
            connectedPeerNodeIds = allPhonesInRoom
        ) as RouteDecision.Forwarded

        assertEquals(listOf("node-C"), decisionAtB.commands.map { it.targetPeerNodeId })
        assertEquals(4, decisionAtB.forwardedPacket.ttl)
        assertEquals(1, decisionAtB.forwardedPacket.hopCount)
        assertEquals("node-B", decisionAtB.forwardedPacket.lastHopNodeId)

        // Step 3: B -> C (C relays to D)
        clock.advanceBy(120L)
        val decisionAtC = routerC.onRawPacketReceived(
            fromPeerNodeId = "node-B",
            rawBytes = PacketSerializer.encode(decisionAtB.commands.single().packet),
            connectedPeerNodeIds = allPhonesInRoom
        ) as RouteDecision.Forwarded

        assertEquals(listOf("node-D"), decisionAtC.commands.map { it.targetPeerNodeId })
        assertEquals(3, decisionAtC.forwardedPacket.ttl)
        assertEquals(2, decisionAtC.forwardedPacket.hopCount)
        assertEquals("node-C", decisionAtC.forwardedPacket.lastHopNodeId)

        // Step 4: C -> D (D delivers locally and emits ACK back toward A via C)
        clock.advanceBy(120L)
        val decisionAtD = routerD.onRawPacketReceived(
            fromPeerNodeId = "node-C",
            rawBytes = PacketSerializer.encode(decisionAtC.commands.single().packet),
            connectedPeerNodeIds = allPhonesInRoom
        ) as RouteDecision.DeliveredText

        assertEquals("Hello D from A across 3 hops!", decisionAtD.packet.payload)
        assertEquals(3, decisionAtD.packet.ttl)
        assertEquals(2, decisionAtD.packet.hopCount)
        assertEquals(listOf("node-C"), decisionAtD.ackCommands.map { it.targetPeerNodeId })
        assertEquals("node-D", decisionAtD.generatedAck.senderNodeId)
        assertEquals("node-A", decisionAtD.generatedAck.recipientNodeId)
        assertEquals(5, decisionAtD.generatedAck.ttl)
        assertEquals(0, decisionAtD.generatedAck.hopCount)

        // Step 5: ACK returns D -> C -> B -> A
        clock.advanceBy(100L)
        val ackAtC = routerC.onRawPacketReceived(
            fromPeerNodeId = "node-D",
            rawBytes = PacketSerializer.encode(decisionAtD.ackCommands.single().packet),
            connectedPeerNodeIds = allPhonesInRoom
        ) as RouteDecision.Forwarded
        assertEquals(listOf("node-B"), ackAtC.commands.map { it.targetPeerNodeId })
        assertEquals(4, ackAtC.forwardedPacket.ttl)
        assertEquals(1, ackAtC.forwardedPacket.hopCount)

        clock.advanceBy(100L)
        val ackAtB = routerB.onRawPacketReceived(
            fromPeerNodeId = "node-C",
            rawBytes = PacketSerializer.encode(ackAtC.commands.single().packet),
            connectedPeerNodeIds = allPhonesInRoom
        ) as RouteDecision.Forwarded
        assertEquals(listOf("node-A"), ackAtB.commands.map { it.targetPeerNodeId })
        assertEquals(3, ackAtB.forwardedPacket.ttl)
        assertEquals(2, ackAtB.forwardedPacket.hopCount)

        clock.advanceBy(100L)
        val ackAtA = routerA.onRawPacketReceived(
            fromPeerNodeId = "node-B",
            rawBytes = PacketSerializer.encode(ackAtB.commands.single().packet),
            connectedPeerNodeIds = allPhonesInRoom
        ) as RouteDecision.DeliveredAck

        assertEquals(MessageStatus.DELIVERED, ackAtA.updatedOutbound.status)
        assertEquals(2, ackAtA.updatedOutbound.ackHopCount)
        assertEquals(decisionAtD.generatedAck.packetId, ackAtA.updatedOutbound.ackPacketId)
    }

    @Test
    fun storeAndForward_flushesQueuedOutboundAndRelayPacketsWhenPeersConnectLater() {
        val clock = FakeClock()
        val routerA = newRouter("node-A", clock)
        val routerB = newRouter("node-B", clock)
        val routerC = newRouter("node-C", clock)

        // 1. A composes a message to C while completely disconnected
        val queuedAtA = routerA.sendTextMessage(
            recipientNodeId = "node-C",
            text = "Store and forward works!",
            connectedPeerNodeIds = emptySet()
        ) as OutboundSendResult.QueuedOffline

        assertEquals(MessageStatus.SENDING, queuedAtA.status)

        // 2. 20 seconds later, B walks into range of A
        clock.advanceBy(20_000L)
        val flushAtA = routerA.onPeerConnected(
            peerNodeId = "node-B",
            connectedPeerNodeIds = setOf("node-B")
        )
        assertEquals(1, flushAtA.size)
        assertEquals("node-B", flushAtA.single().targetPeerNodeId)
        assertEquals(
            MessageStatus.SENT_TO_PEER,
            routerA.outboundMessageStore.get(queuedAtA.packet.packetId)?.status
        )

        // 3. B receives from A while C is NOT yet in range of B -> B stores for later forwarding
        val atB = routerB.onPacketReceived(
            fromPeerNodeId = "node-A",
            packet = flushAtA.single().packet,
            connectedPeerNodeIds = setOf("node-A")
        )
        assertTrue(atB is RouteDecision.StoredForLaterForwarding)

        // 4. 45 seconds later, B walks into range of C -> B automatically flushes to C!
        clock.advanceBy(45_000L)
        val flushAtB = routerB.onPeerConnected(
            peerNodeId = "node-C",
            connectedPeerNodeIds = setOf("node-C")
        )
        assertEquals(1, flushAtB.size)
        assertEquals("node-C", flushAtB.single().targetPeerNodeId)
        assertEquals(1, flushAtB.single().packet.hopCount)
        assertEquals(4, flushAtB.single().packet.ttl)

        // 5. C receives and delivers locally
        val atC = routerC.onPacketReceived(
            fromPeerNodeId = "node-B",
            packet = flushAtB.single().packet,
            connectedPeerNodeIds = setOf("node-B")
        ) as RouteDecision.DeliveredText

        assertEquals("Store and forward works!", atC.packet.payload)
    }

    @Test
    fun retriesAndExpiry_respectIntervalsExhaustToFailedAndExpireStaleMessages() {
        val clock = FakeClock()
        val routerA = newRouter("node-A", clock)

        // Message 1: test retry interval (10s) and exhaustion after 2 total attempts
        val sentRetryTest = routerA.sendTextMessage(
            recipientNodeId = "node-D",
            text = "Retry me",
            connectedPeerNodeIds = setOf("node-B"),
            maxRetries = 2,
            retryIntervalMs = 10_000L,
            expiryWindowMs = 120_000L
        ) as OutboundSendResult.Dispatched
        assertEquals(
            1,
            routerA.outboundMessageStore.get(sentRetryTest.packet.packetId)?.attemptCount
        )

        // After 5s (< 10s interval): should NOT retry yet
        clock.advanceBy(5_000L)
        val earlySweep = routerA.processRetriesAndExpiry(setOf("node-B"))
        assertTrue(earlySweep.retryCommands.isEmpty())
        assertTrue(earlySweep.newlyFailedMessages.isEmpty())

        // After another 5s (total 10s >= interval): attempt #2 fires
        clock.advanceBy(5_000L)
        val secondAttemptSweep = routerA.processRetriesAndExpiry(setOf("node-B"))
        assertEquals(1, secondAttemptSweep.retryCommands.size)
        assertEquals(
            2,
            routerA.outboundMessageStore.get(sentRetryTest.packet.packetId)?.attemptCount
        )

        // After another 10s with still no ACK: maxRetries (2) reached -> marks FAILED
        clock.advanceBy(10_000L)
        val exhaustionSweep = routerA.processRetriesAndExpiry(setOf("node-B"))
        assertTrue(exhaustionSweep.retryCommands.isEmpty())
        assertEquals(1, exhaustionSweep.newlyFailedMessages.size)
        assertEquals(
            MessageStatus.FAILED,
            routerA.outboundMessageStore.get(sentRetryTest.packet.packetId)?.status
        )

        // Message 2: test expiry transition before retries exhaust
        val shortLived = routerA.sendTextMessage(
            recipientNodeId = "node-D",
            text = "Expires soon",
            connectedPeerNodeIds = emptySet(),
            maxRetries = 5,
            retryIntervalMs = 30_000L,
            expiryWindowMs = 15_000L
        ) as OutboundSendResult.QueuedOffline
        assertNotNull(routerA.outboundMessageStore.get(shortLived.packet.packetId))

        clock.advanceBy(16_000L)
        val expirySweep = routerA.processRetriesAndExpiry(emptySet())
        assertEquals(1, expirySweep.newlyExpiredMessages.size)
        assertEquals(
            MessageStatus.EXPIRED,
            routerA.outboundMessageStore.get(shortLived.packet.packetId)?.status
        )
    }
}
