package com.hoplink.domain.messaging

import com.hoplink.domain.model.MessageStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Repository contract for conversations, chat messages, delivery status transitions,
 * and peer display names.
 *
 * Phase 4 provides [InMemoryMessageRepository]; Phase 6 swaps in a Room-backed
 * implementation without changing `HomeScreen`, `ChatScreen`, or [MeshMessagingEngine].
 */
interface MessageRepository {
    val conversations: StateFlow<List<ConversationSummary>>

    fun observeMessages(peerNodeId: String): Flow<List<ChatMessage>>

    fun getMessage(packetId: String): ChatMessage?

    fun getPeerDisplayName(peerNodeId: String): String?

    fun upsertPeerDisplayName(peerNodeId: String, displayName: String)

    fun saveOutgoingMessage(message: ChatMessage)

    /**
     * Saves an incoming message if its `packetId` has not already been stored.
     * Returns `true` if newly inserted, `false` if duplicate.
     */
    fun saveIncomingMessage(message: ChatMessage): Boolean

    /**
     * Promotes a message from [MessageStatus.SENDING] to [MessageStatus.SENT_TO_PEER]
     * after at least one radio transmission succeeds, without ever downgrading
     * [MessageStatus.RELAYED] or [MessageStatus.DELIVERED].
     */
    fun promoteToSentToPeer(packetId: String): ChatMessage?

    /**
     * Marks an outgoing message [MessageStatus.DELIVERED] ONLY after a genuine
     * recipient `ACK` has been verified by `MessageRouter`.
     */
    fun markDelivered(
        packetId: String,
        deliveredAtMs: Long,
        ackHopCount: Int?
    ): ChatMessage?

    fun updateStatus(packetId: String, newStatus: MessageStatus): ChatMessage?
}
