package com.hoplink.domain.messaging

import com.hoplink.domain.model.MessageStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

/**
 * Thread-safe reactive in-memory [MessageRepository] for Phase 4–5 and JVM tests.
 */
class InMemoryMessageRepository : MessageRepository {

    private val lock = Any()

    private val messagesByPacketId = LinkedHashMap<String, ChatMessage>()
    private val peerNamesByNodeId = LinkedHashMap<String, String>()

    private val allMessagesFlow = MutableStateFlow<List<ChatMessage>>(emptyList())
    private val _conversations = MutableStateFlow<List<ConversationSummary>>(emptyList())
    override val conversations: StateFlow<List<ConversationSummary>> = _conversations.asStateFlow()

    override fun observeMessages(peerNodeId: String): Flow<List<ChatMessage>> {
        return allMessagesFlow.map { all ->
            all.filter { it.conversationPeerNodeId == peerNodeId }
                .sortedWith(compareBy<ChatMessage> { it.createdAtMs }.thenBy { it.packetId })
        }
    }

    override fun getMessage(packetId: String): ChatMessage? = synchronized(lock) {
        messagesByPacketId[packetId]
    }

    override fun getPeerDisplayName(peerNodeId: String): String? = synchronized(lock) {
        peerNamesByNodeId[peerNodeId]
    }

    override fun upsertPeerDisplayName(peerNodeId: String, displayName: String) {
        val cleaned = displayName.trim()
        if (peerNodeId.isBlank() || cleaned.isEmpty()) return
        synchronized(lock) {
            if (peerNamesByNodeId[peerNodeId] == cleaned) return
            peerNamesByNodeId[peerNodeId] = cleaned
            publishSnapshotsLocked()
        }
    }

    override fun saveOutgoingMessage(message: ChatMessage) {
        synchronized(lock) {
            messagesByPacketId[message.packetId] = message
            publishSnapshotsLocked()
        }
    }

    override fun saveIncomingMessage(message: ChatMessage): Boolean {
        synchronized(lock) {
            if (messagesByPacketId.containsKey(message.packetId)) {
                return false
            }
            messagesByPacketId[message.packetId] = message
            publishSnapshotsLocked()
            return true
        }
    }

    /**
     * Atomically hydrates persisted peer names and messages on app startup without
     * overwriting any newer live messages already in memory.
     */
    fun hydrateSnapshot(peerNames: Map<String, String>, messages: List<ChatMessage>) {
        synchronized(lock) {
            for ((nodeId, name) in peerNames) {
                val cleaned = name.trim()
                if (nodeId.isNotBlank() && cleaned.isNotEmpty() && !peerNamesByNodeId.containsKey(nodeId)) {
                    peerNamesByNodeId[nodeId] = cleaned
                }
            }
            for (msg in messages) {
                if (!messagesByPacketId.containsKey(msg.packetId)) {
                    messagesByPacketId[msg.packetId] = msg
                }
            }
            publishSnapshotsLocked()
        }
    }

    override fun promoteToSentToPeer(packetId: String): ChatMessage? = synchronized(lock) {
        val existing = messagesByPacketId[packetId] ?: return null
        if (existing.status != MessageStatus.SENDING) {
            return existing
        }
        val updated = existing.copy(status = MessageStatus.SENT_TO_PEER)
        messagesByPacketId[packetId] = updated
        publishSnapshotsLocked()
        updated
    }

    override fun promoteToRelayed(packetId: String): ChatMessage? = synchronized(lock) {
        val existing = messagesByPacketId[packetId] ?: return null
        if (existing.status != MessageStatus.SENDING &&
            existing.status != MessageStatus.SENT_TO_PEER
        ) {
            return existing
        }
        val updated = existing.copy(status = MessageStatus.RELAYED)
        messagesByPacketId[packetId] = updated
        publishSnapshotsLocked()
        updated
    }

    override fun markDelivered(
        packetId: String,
        deliveredAtMs: Long,
        ackHopCount: Int?
    ): ChatMessage? = synchronized(lock) {
        val existing = messagesByPacketId[packetId] ?: return null
        if (existing.status == MessageStatus.DELIVERED) {
            return existing
        }
        val updated = existing.copy(
            status = MessageStatus.DELIVERED,
            deliveredAtMs = deliveredAtMs,
            ackHopCount = ackHopCount
        )
        messagesByPacketId[packetId] = updated
        publishSnapshotsLocked()
        updated
    }

    override fun updateStatus(packetId: String, newStatus: MessageStatus): ChatMessage? =
        synchronized(lock) {
            val existing = messagesByPacketId[packetId] ?: return null
            if (existing.status == MessageStatus.DELIVERED) {
                return existing
            }
            val updated = existing.copy(status = newStatus)
            messagesByPacketId[packetId] = updated
            publishSnapshotsLocked()
            updated
        }

    override fun deleteMessagesByIds(ids: List<String>) {
        if (ids.isEmpty()) return
        synchronized(lock) {
            var changed = false
            for (id in ids) if (messagesByPacketId.remove(id) != null) changed = true
            if (changed) publishSnapshotsLocked()
        }
    }

    override fun deleteConversationMessages(peerNodeId: String) {
        synchronized(lock) {
            val removed = messagesByPacketId.values.removeAll { it.conversationPeerNodeId == peerNodeId }
            if (removed) publishSnapshotsLocked()
        }
    }

    private fun publishSnapshotsLocked() {
        val snapshot = messagesByPacketId.values.toList()
        allMessagesFlow.value = snapshot

        val grouped = snapshot.groupBy { it.conversationPeerNodeId }
        val summaries = grouped.map { (peerId, peerMessages) ->
            val sorted = peerMessages.sortedWith(
                compareBy<ChatMessage> { it.createdAtMs }.thenBy { it.packetId }
            )
            val latest = sorted.last()
            val resolvedName = peerNamesByNodeId[peerId]
                ?.takeIf { it.isNotBlank() }
                ?: "Peer #${peerId.take(8)}"

            ConversationSummary(
                peerNodeId = peerId,
                peerDisplayName = resolvedName,
                lastMessagePreview = latest.text,
                lastMessageTimestampMs = latest.createdAtMs,
                lastMessageStatus = latest.status,
                isLastMessageOutgoing = latest.isOutgoing,
                messageCount = sorted.size
            )
        }.sortedByDescending { it.lastMessageTimestampMs }

        _conversations.value = summaries
    }
}
