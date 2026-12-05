package com.hoplink.domain.routing

import com.hoplink.domain.model.MessageStatus

/**
 * Instruction from [MessageRouter] telling the network transport layer to send [packet]
 * to a specific directly connected peer (`targetPeerNodeId`).
 */
data class TransmitCommand(
    val targetPeerNodeId: String,
    val packet: MeshPacket
)

/**
 * Snapshot of live multi-hop routing counters for status UI and test verification.
 */
data class RoutingMetrics(
    val relayedCount: Int = 0,
    val droppedDuplicatesCount: Int = 0,
    val ttlExhaustedCount: Int = 0,
    val ackGeneratedCount: Int = 0,
    val ackReturnedCount: Int = 0,
    val blockedByFilterCount: Int = 0
)

/**
 * Reason a structurally valid packet was intentionally dropped by routing rules.
 */
enum class DropReason {
    INVALID_SOURCE_PEER,
    BLOCKED_BY_NEIGHBOR_FILTER,
    LOOP_OWN_PACKET,
    DUPLICATE,
    TTL_EXHAUSTED,
    UNMATCHED_OR_SPOOFED_ACK
}

/**
 * Outcome of creating a new outbound packet (`TEXT` or `PEER_ANNOUNCE`) on the local node.
 */
sealed interface OutboundSendResult {
    data class Dispatched(
        val packet: MeshPacket,
        val status: MessageStatus,
        val commands: List<TransmitCommand>
    ) : OutboundSendResult

    data class QueuedOffline(
        val packet: MeshPacket,
        val status: MessageStatus
    ) : OutboundSendResult

    data class Invalid(val reason: ValidationFailure) : OutboundSendResult
}

/**
 * Outcome of processing an incoming packet at [MessageRouter].
 */
sealed interface RouteDecision {
    /**
     * Incoming `TEXT` packet was addressed to this node (`recipientNodeId == localNodeId`).
     * A genuine end-to-end [generatedAck] has been created to route back to the original sender.
     */
    data class DeliveredText(
        val packet: MeshPacket,
        val generatedAck: MeshPacket,
        val ackCommands: List<TransmitCommand>
    ) : RouteDecision

    /**
     * Incoming duplicate `TEXT` packet addressed to this node (`packetId` already seen).
     * Local message storage is skipped, while a fresh [generatedAck] is emitted so
     * lost return `ACK`s recover cleanly.
     */
    data class DuplicateTextReAcked(
        val packet: MeshPacket,
        val generatedAck: MeshPacket,
        val ackCommands: List<TransmitCommand>
    ) : RouteDecision

    /**
     * Incoming duplicate `SOS` packet on an online gateway that already uploaded it (`HTTP 2xx`).
     * Re-uploading is skipped, while a fresh [generatedAck] is returned to the sender.
     */
    data class DuplicateServiceReAcked(
        val packet: MeshPacket,
        val generatedAck: MeshPacket,
        val ackCommands: List<TransmitCommand>
    ) : RouteDecision

    /**
     * Incoming `ACK` packet was addressed to this node and matched an outbound message
     * originally sent to the ACK's sender, transitioning it to [MessageStatus.DELIVERED].
     */
    data class DeliveredAck(
        val ackPacket: MeshPacket,
        val updatedOutbound: OutboundMessageRecord
    ) : RouteDecision

    /**
     * Incoming 1-hop `RELAYED` receipt from the adjacent relay node confirming that our
     * `TEXT` packet was forwarded onward across the mesh (transitions `SENT_TO_PEER` -> `RELAYED`,
     * never `DELIVERED`).
     */
    data class DeliveredRelayNotice(
        val noticePacket: MeshPacket,
        val updatedOutbound: OutboundMessageRecord
    ) : RouteDecision

    /**
     * Incoming `PEER_ANNOUNCE` presence packet observed at `receivedPacket.hopCount` relay hops
     * (and optionally forwarded onward via [forwardCommands] if `ttl > 1`).
     */
    data class PeerAnnounced(
        val receivedPacket: MeshPacket,
        val forwardCommands: List<TransmitCommand>
    ) : RouteDecision

    /**
     * Incoming `SOS` (`service:`) packet validated and marked seen so the engine can
     * attempt online internet-gateway upload first, or delegate to offline mesh relay.
     */
    data class ServicePacketReceived(
        val packet: MeshPacket,
        val fromPeerNodeId: String
    ) : RouteDecision

    /**
     * Packet is addressed to another node and has been decremented/incremented and
     * scheduled for immediate forwarding to one or more eligible neighbors.
     *
     * If this node is the first relay forwarding a `TEXT` packet received directly from
     * its original sender, [relayNoticeCommand] carries an optional 1-hop `RELAYED` receipt
     * back to the sender so the sender UI can honestly display `Relayed`.
     */
    data class Forwarded(
        val forwardedPacket: MeshPacket,
        val commands: List<TransmitCommand>,
        val relayNoticeCommand: TransmitCommand? = null
    ) : RouteDecision

    /**
     * Packet is addressed to another node with remaining TTL (`ttl > 1`), but no
     * eligible onward peer is connected right now; stored for store-and-forward.
     */
    data class StoredForLaterForwarding(
        val preparedPacket: MeshPacket
    ) : RouteDecision

    /**
     * Packet failed wire or semantic validation (malformed, oversized, expired, ttl <= 0, etc.).
     */
    data class DroppedInvalid(
        val reason: ValidationFailure,
        val packetId: String? = null
    ) : RouteDecision

    /**
     * Packet was dropped by routing policy (duplicate, loop, TTL exhausted on relay, neighbor filter, spoofed ACK).
     */
    data class Dropped(
        val packetId: String,
        val reason: DropReason
    ) : RouteDecision
}

data class ExpiryCleanupSummary(
    val expiredOutboundMessages: List<OutboundMessageRecord>,
    val purgedSeenPacketCount: Int,
    val purgedForwardQueueCount: Int
)

data class RetrySweepResult(
    val retryCommands: List<TransmitCommand>,
    val newlyFailedMessages: List<OutboundMessageRecord>,
    val newlyExpiredMessages: List<OutboundMessageRecord>
)
