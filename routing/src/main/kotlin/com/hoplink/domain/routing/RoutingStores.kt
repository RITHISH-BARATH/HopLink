package com.hoplink.domain.routing

import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.model.ServiceContacts

/**
 * Tracks recently processed `packetId`s until their expiry time to suppress
 * duplicate deliveries, replay attempts, and routing loops.
 *
 * Backed by [InMemorySeenPacketStore] in unit tests and by Room in Phase 6.
 */
interface SeenPacketStore {
    fun hasSeen(packetId: String, nowMs: Long): Boolean
    fun markSeen(packetId: String, expiresAtMs: Long)
    fun purgeExpired(nowMs: Long): Int
    fun size(): Int
}

/**
 * Entry buffered for store-and-forward relaying when further peers connect later.
 */
data class QueuedRelayEntry(
    val packet: MeshPacket,
    val excludedNodeIds: Set<String>,
    val sentToNodeIds: Set<String>,
    val queuedAtMs: Long
)

/**
 * Buffers unexpired packets (relayed packets and return ACKs) so they can be
 * forwarded automatically when a new eligible peer connects (store-and-forward).
 */
interface ForwardingQueueStore {
    fun upsert(entry: QueuedRelayEntry)
    fun getPendingForPeer(peerNodeId: String, nowMs: Long): List<QueuedRelayEntry>
    fun recordSentToPeers(packetId: String, peerNodeIds: Set<String>)
    fun removeSentToPeer(packetId: String, peerNodeId: String)
    fun remove(packetId: String)
    fun purgeExpired(nowMs: Long): Int
    fun allEntries(): List<QueuedRelayEntry>
}

/**
 * Tracks an outgoing `TEXT` message created by this device until it reaches a
 * terminal state ([MessageStatus.DELIVERED], [MessageStatus.FAILED], or [MessageStatus.EXPIRED]).
 */
data class OutboundMessageRecord(
    val packet: MeshPacket,
    val status: MessageStatus,
    val attemptCount: Int,
    val maxRetries: Int,
    val retryIntervalMs: Long,
    val lastAttemptAtMs: Long?,
    val sentToPeerNodeIds: Set<String>,
    val deliveredAtMs: Long? = null,
    val ackPacketId: String? = null,
    val ackHopCount: Int? = null,
    val useSteppedBackoff: Boolean = false
) {
    val isTerminal: Boolean
        get() = status == MessageStatus.DELIVERED ||
            status == MessageStatus.FAILED ||
            status == MessageStatus.EXPIRED

    /**
     * Computes required delay after [lastAttemptAtMs] before the next retry or terminal failure check.
     * When [useSteppedBackoff] is `true`, uses `+3s`, `+6s`, `+10s`.
     */
    fun nextRetryDelayMs(): Long {
        if (!useSteppedBackoff) return retryIntervalMs
        val schedule = HopLinkConstants.RETRY_BACKOFF_SCHEDULE_MS
        val index = (attemptCount - 1).coerceIn(0, schedule.lastIndex)
        return schedule[index]
    }
}

/**
 * Store for messages originated by the local node, supporting honest delivery states,
 * genuine recipient ACK verification, retries, and expiry transitions.
 */
interface OutboundMessageStore {
    fun saveNew(record: OutboundMessageRecord)
    fun get(packetId: String): OutboundMessageRecord?
    fun getAll(): List<OutboundMessageRecord>
    fun markTransmitted(packetId: String, peerNodeIds: Set<String>, nowMs: Long): OutboundMessageRecord?
    fun revertPeerTransmissionFailure(packetId: String, failedPeerNodeId: String): OutboundMessageRecord?
    fun markRelayed(packetId: String): OutboundMessageRecord?
    fun markDelivered(packetId: String, ackPacket: MeshPacket, nowMs: Long): OutboundMessageRecord?
    fun markDirectGatewayDelivered(packetId: String, nowMs: Long): OutboundMessageRecord?
    fun markFailed(packetId: String): OutboundMessageRecord?
    fun markExpiredSweep(nowMs: Long): List<OutboundMessageRecord>
}

class InMemorySeenPacketStore : SeenPacketStore {
    private val seenByExpiry = LinkedHashMap<String, Long>()

    @Synchronized
    override fun hasSeen(packetId: String, nowMs: Long): Boolean {
        val expiresAt = seenByExpiry[packetId] ?: return false
        if (nowMs >= expiresAt) {
            seenByExpiry.remove(packetId)
            return false
        }
        return true
    }

    @Synchronized
    override fun markSeen(packetId: String, expiresAtMs: Long) {
        val existing = seenByExpiry[packetId]
        if (existing == null || expiresAtMs > existing) {
            seenByExpiry[packetId] = expiresAtMs
        }
    }

    @Synchronized
    override fun purgeExpired(nowMs: Long): Int {
        var removed = 0
        val iterator = seenByExpiry.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMs >= entry.value) {
                iterator.remove()
                removed++
            }
        }
        return removed
    }

    @Synchronized
    override fun size(): Int = seenByExpiry.size
}

class InMemoryForwardingQueueStore(
    private val maxCapacity: Int = HopLinkConstants.MAX_FORWARD_QUEUE_SIZE
) : ForwardingQueueStore {

    private val entries = LinkedHashMap<String, QueuedRelayEntry>()

    @Synchronized
    override fun upsert(entry: QueuedRelayEntry) {
        val packetId = entry.packet.packetId
        val existing = entries[packetId]
        val merged = if (existing != null) {
            entry.copy(
                excludedNodeIds = existing.excludedNodeIds + entry.excludedNodeIds,
                sentToNodeIds = existing.sentToNodeIds + entry.sentToNodeIds,
                queuedAtMs = minOf(existing.queuedAtMs, entry.queuedAtMs)
            )
        } else {
            entry
        }

        if (existing == null && entries.size >= maxCapacity) {
            val oldestKey = entries.keys.firstOrNull()
            if (oldestKey != null) {
                entries.remove(oldestKey)
            }
        }
        entries[packetId] = merged
    }

    @Synchronized
    override fun getPendingForPeer(peerNodeId: String, nowMs: Long): List<QueuedRelayEntry> {
        return entries.values.filter { entry ->
            nowMs < entry.packet.expiresAtMs &&
                peerNodeId !in entry.excludedNodeIds &&
                peerNodeId !in entry.sentToNodeIds &&
                peerNodeId != entry.packet.senderNodeId &&
                peerNodeId != entry.packet.lastHopNodeId
        }
    }

    @Synchronized
    override fun recordSentToPeers(packetId: String, peerNodeIds: Set<String>) {
        val current = entries[packetId] ?: return
        entries[packetId] = current.copy(sentToNodeIds = current.sentToNodeIds + peerNodeIds)
    }

    @Synchronized
    override fun removeSentToPeer(packetId: String, peerNodeId: String) {
        val current = entries[packetId] ?: return
        entries[packetId] = current.copy(sentToNodeIds = current.sentToNodeIds - peerNodeId)
    }

    @Synchronized
    override fun remove(packetId: String) {
        entries.remove(packetId)
    }

    @Synchronized
    override fun purgeExpired(nowMs: Long): Int {
        var removed = 0
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            if (nowMs >= item.value.packet.expiresAtMs) {
                iterator.remove()
                removed++
            }
        }
        return removed
    }

    @Synchronized
    override fun allEntries(): List<QueuedRelayEntry> = entries.values.toList()
}

class InMemoryOutboundMessageStore : OutboundMessageStore {
    private val records = LinkedHashMap<String, OutboundMessageRecord>()

    @Synchronized
    override fun saveNew(record: OutboundMessageRecord) {
        records[record.packet.packetId] = record
    }

    @Synchronized
    override fun get(packetId: String): OutboundMessageRecord? = records[packetId]

    @Synchronized
    override fun getAll(): List<OutboundMessageRecord> = records.values.toList()

    @Synchronized
    override fun markTransmitted(
        packetId: String,
        peerNodeIds: Set<String>,
        nowMs: Long
    ): OutboundMessageRecord? {
        val current = records[packetId] ?: return null
        if (current.isTerminal || peerNodeIds.isEmpty()) return current

        val nextStatus = when (current.status) {
            MessageStatus.SENDING -> MessageStatus.SENT_TO_PEER
            else -> current.status
        }
        val updated = current.copy(
            status = nextStatus,
            attemptCount = current.attemptCount + 1,
            lastAttemptAtMs = nowMs,
            sentToPeerNodeIds = current.sentToPeerNodeIds + peerNodeIds
        )
        records[packetId] = updated
        return updated
    }

    @Synchronized
    override fun revertPeerTransmissionFailure(
        packetId: String,
        failedPeerNodeId: String
    ): OutboundMessageRecord? {
        val current = records[packetId] ?: return null
        if (current.isTerminal) return current

        val remainingPeers = current.sentToPeerNodeIds - failedPeerNodeId
        val nextStatus = when {
            remainingPeers.isNotEmpty() -> current.status
            current.attemptCount >= current.maxRetries -> MessageStatus.FAILED
            else -> MessageStatus.SENDING
        }
        val updated = current.copy(
            status = nextStatus,
            sentToPeerNodeIds = remainingPeers
        )
        records[packetId] = updated
        return updated
    }

    @Synchronized
    override fun markRelayed(packetId: String): OutboundMessageRecord? {
        val current = records[packetId] ?: return null
        if (current.isTerminal) return current
        val updated = current.copy(status = MessageStatus.RELAYED)
        records[packetId] = updated
        return updated
    }

    @Synchronized
    override fun markDelivered(
        packetId: String,
        ackPacket: MeshPacket,
        nowMs: Long
    ): OutboundMessageRecord? {
        val current = records[packetId] ?: return null
        if (ackPacket.type != PacketType.ACK || ackPacket.ackForPacketId != packetId) {
            return null
        }
        val isServicePacket = current.packet.type == PacketType.SOS ||
            ServiceContacts.isServiceNodeId(current.packet.recipientNodeId)
        if (isServicePacket) {
            // Any genuine online gateway peer (other than the sender itself) may return an ACK after HTTP 2xx upload.
            if (ackPacket.senderNodeId.isBlank() ||
                ackPacket.senderNodeId == current.packet.senderNodeId ||
                ServiceContacts.isServiceNodeId(ackPacket.senderNodeId)
            ) {
                return null
            }
        } else if (ackPacket.senderNodeId != current.packet.recipientNodeId) {
            // Security check for P2P chats: only the intended final recipient can acknowledge delivery.
            return null
        }
        if (current.status == MessageStatus.DELIVERED) {
            return current
        }
        val updated = current.copy(
            status = MessageStatus.DELIVERED,
            deliveredAtMs = nowMs,
            ackPacketId = ackPacket.packetId,
            ackHopCount = ackPacket.hopCount
        )
        records[packetId] = updated
        return updated
    }

    @Synchronized
    override fun markDirectGatewayDelivered(
        packetId: String,
        nowMs: Long
    ): OutboundMessageRecord? {
        val current = records[packetId] ?: return null
        if (current.status == MessageStatus.DELIVERED) return current
        val updated = current.copy(
            status = MessageStatus.DELIVERED,
            deliveredAtMs = nowMs,
            ackPacketId = "direct-gateway",
            ackHopCount = 0
        )
        records[packetId] = updated
        return updated
    }

    @Synchronized
    override fun markFailed(packetId: String): OutboundMessageRecord? {
        val current = records[packetId] ?: return null
        if (current.isTerminal) return current
        val updated = current.copy(status = MessageStatus.FAILED)
        records[packetId] = updated
        return updated
    }

    @Synchronized
    override fun markExpiredSweep(nowMs: Long): List<OutboundMessageRecord> {
        val expiredNow = mutableListOf<OutboundMessageRecord>()
        for ((packetId, record) in records.entries) {
            if (!record.isTerminal && nowMs >= record.packet.expiresAtMs) {
                val updated = record.copy(status = MessageStatus.EXPIRED)
                records[packetId] = updated
                expiredNow.add(updated)
            }
        }
        return expiredNow
    }
}
