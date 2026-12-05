package com.hoplink.domain.messaging

import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.routing.PacketType

/**
 * Domain model representing a single user-facing chat message in a 1-to-1 conversation.
 *
 * Strictly uses persistent `nodeId`s — never temporary Nearby `endpointId`s.
 */
data class ChatMessage(
    val packetId: String,
    val conversationPeerNodeId: String,
    val senderNodeId: String,
    val recipientNodeId: String,
    val text: String,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val isOutgoing: Boolean,
    val status: MessageStatus,
    val ttl: Int,
    val hopCount: Int,
    val ackHopCount: Int? = null,
    val deliveredAtMs: Long? = null
)

/**
 * Summary item displayed in `HomeScreen`'s conversation list.
 */
data class ConversationSummary(
    val peerNodeId: String,
    val peerDisplayName: String,
    val lastMessagePreview: String,
    val lastMessageTimestampMs: Long,
    val lastMessageStatus: MessageStatus,
    val isLastMessageOutgoing: Boolean,
    val messageCount: Int
)

/**
 * Redacted diagnostic event for routing visibility during multi-phone tests.
 *
 * Security rule: NEVER include private message text/payloads in [summary].
 */
data class RoutingDiagnosticEvent(
    val timestampMs: Long,
    val packetId: String?,
    val packetType: PacketType?,
    val ttl: Int?,
    val hopCount: Int?,
    val peerNodeId: String?,
    val summary: String
)
