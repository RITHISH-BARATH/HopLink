package com.hoplink.data.local.store

import com.hoplink.data.local.db.MessageDao
import com.hoplink.data.local.db.MessageEntity
import com.hoplink.data.local.db.PeerProfileDao
import com.hoplink.data.local.db.PeerProfileEntity
import com.hoplink.domain.messaging.ChatMessage
import com.hoplink.domain.messaging.ConversationSummary
import com.hoplink.domain.messaging.InMemoryMessageRepository
import com.hoplink.domain.messaging.MessageRepository
import com.hoplink.domain.model.MessageStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Startup-hydrated, write-through Room implementation of [MessageRepository].
 *
 * - Reads and UI `StateFlow` updates are served immediately from the in-memory cache.
 * - Every write is queued onto [dbWriteScope] (serialized `Dispatchers.IO`) so SQLite
 *   never touches the main thread and preserves strict write ordering.
 */
class RoomMessageRepository(
    private val messageDao: MessageDao,
    private val peerProfileDao: PeerProfileDao,
    private val dbWriteScope: CoroutineScope
) : MessageRepository {

    private val cache = InMemoryMessageRepository()

    override val conversations: StateFlow<List<ConversationSummary>>
        get() = cache.conversations

    override fun observeMessages(peerNodeId: String): Flow<List<ChatMessage>> =
        cache.observeMessages(peerNodeId)

    override fun getMessage(packetId: String): ChatMessage? = cache.getMessage(packetId)

    override fun getPeerDisplayName(peerNodeId: String): String? =
        cache.getPeerDisplayName(peerNodeId)

    /**
     * Hydrates persisted conversations, messages, and peer display names from Room.
     * Must be invoked on an IO dispatcher at app startup.
     */
    suspend fun hydrateFromDatabase() {
        val profiles = peerProfileDao.getAll().associate { it.nodeId to it.displayName }
        val messages = messageDao.getAll().map { it.toDomain() }
        cache.hydrateSnapshot(peerNames = profiles, messages = messages)
    }

    override fun upsertPeerDisplayName(peerNodeId: String, displayName: String) {
        val cleaned = displayName.trim()
        if (peerNodeId.isBlank() || cleaned.isEmpty()) return
        cache.upsertPeerDisplayName(peerNodeId, cleaned)
        dbWriteScope.launch {
            peerProfileDao.upsert(
                PeerProfileEntity(
                    nodeId = peerNodeId,
                    displayName = cleaned,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    override fun saveOutgoingMessage(message: ChatMessage) {
        cache.saveOutgoingMessage(message)
        dbWriteScope.launch {
            messageDao.insertIgnore(message.toEntity())
        }
    }

    override fun saveIncomingMessage(message: ChatMessage): Boolean {
        val inserted = cache.saveIncomingMessage(message)
        if (inserted) {
            dbWriteScope.launch {
                messageDao.insertIgnore(message.toEntity())
            }
        }
        return inserted
    }

    override fun promoteToSentToPeer(packetId: String): ChatMessage? {
        val updated = cache.promoteToSentToPeer(packetId) ?: return null
        if (updated.status == MessageStatus.SENT_TO_PEER) {
            dbWriteScope.launch {
                messageDao.updateStatusIfNotDelivered(packetId, MessageStatus.SENT_TO_PEER.name)
            }
        }
        return updated
    }

    override fun promoteToRelayed(packetId: String): ChatMessage? {
        val updated = cache.promoteToRelayed(packetId) ?: return null
        if (updated.status == MessageStatus.RELAYED) {
            dbWriteScope.launch {
                messageDao.updateStatusIfNotDelivered(packetId, MessageStatus.RELAYED.name)
            }
        }
        return updated
    }

    override fun markDelivered(
        packetId: String,
        deliveredAtMs: Long,
        ackHopCount: Int?
    ): ChatMessage? {
        val updated = cache.markDelivered(packetId, deliveredAtMs, ackHopCount) ?: return null
        dbWriteScope.launch {
            messageDao.markDelivered(
                packetId = packetId,
                deliveredAtMs = updated.deliveredAtMs ?: deliveredAtMs,
                ackHopCount = updated.ackHopCount
            )
        }
        return updated
    }

    override fun updateStatus(packetId: String, newStatus: MessageStatus): ChatMessage? {
        val updated = cache.updateStatus(packetId, newStatus) ?: return null
        if (updated.status != MessageStatus.DELIVERED) {
            dbWriteScope.launch {
                messageDao.updateStatusIfNotDelivered(packetId, updated.status.name)
            }
        }
        return updated
    }

    override fun deleteMessagesByIds(ids: List<String>) {
        if (ids.isEmpty()) return
        cache.deleteMessagesByIds(ids)
        dbWriteScope.launch { messageDao.deleteMessagesByIds(ids) }
    }

    override fun deleteConversationMessages(peerNodeId: String) {
        cache.deleteConversationMessages(peerNodeId)
        dbWriteScope.launch { messageDao.deleteConversationMessages(peerNodeId) }
    }

    private fun ChatMessage.toEntity(): MessageEntity = MessageEntity(
        packetId = packetId,
        conversationPeerNodeId = conversationPeerNodeId,
        senderNodeId = senderNodeId,
        recipientNodeId = recipientNodeId,
        text = text,
        createdAtMs = createdAtMs,
        expiresAtMs = expiresAtMs,
        isOutgoing = isOutgoing,
        status = status.name,
        ttl = ttl,
        hopCount = hopCount,
        ackHopCount = ackHopCount,
        deliveredAtMs = deliveredAtMs
    )

    private fun MessageEntity.toDomain(): ChatMessage = ChatMessage(
        packetId = packetId,
        conversationPeerNodeId = conversationPeerNodeId,
        senderNodeId = senderNodeId,
        recipientNodeId = recipientNodeId,
        text = text,
        createdAtMs = createdAtMs,
        expiresAtMs = expiresAtMs,
        isOutgoing = isOutgoing,
        status = runCatching { MessageStatus.valueOf(status) }.getOrDefault(MessageStatus.SENDING),
        ttl = ttl,
        hopCount = hopCount,
        ackHopCount = ackHopCount,
        deliveredAtMs = deliveredAtMs
    )
}
