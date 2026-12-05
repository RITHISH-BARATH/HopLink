package com.hoplink.data.local.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "peer_profiles")
data class PeerProfileEntity(
    @PrimaryKey val nodeId: String,
    val displayName: String,
    val updatedAtMs: Long
)

@Entity(
    tableName = "messages",
    indices = [
        Index(value = ["conversationPeerNodeId", "createdAtMs"])
    ]
)
data class MessageEntity(
    @PrimaryKey val packetId: String,
    val conversationPeerNodeId: String,
    val senderNodeId: String,
    val recipientNodeId: String,
    val text: String,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val isOutgoing: Boolean,
    val status: String,
    val ttl: Int,
    val hopCount: Int,
    val ackHopCount: Int?,
    val deliveredAtMs: Long?
)

@Entity(
    tableName = "seen_packets",
    indices = [
        Index(value = ["expiresAtMs"])
    ]
)
data class SeenPacketEntity(
    @PrimaryKey val packetId: String,
    val expiresAtMs: Long
)

@Entity(
    tableName = "pending_outbound",
    indices = [
        Index(value = ["expiresAtMs"]),
        Index(value = ["nextRetryAtMs"])
    ]
)
data class PendingOutboundEntity(
    @PrimaryKey val packetId: String,
    val serializedPacketJson: String,
    val status: String,
    val attemptCount: Int,
    val maxRetries: Int,
    val retryIntervalMs: Long,
    val lastAttemptAtMs: Long?,
    val nextRetryAtMs: Long,
    val expiresAtMs: Long,
    val sentToPeerNodeIdsCsv: String,
    val deliveredAtMs: Long?,
    val ackPacketId: String?,
    val ackHopCount: Int?
)

@Entity(
    tableName = "forwarding_queue",
    indices = [
        Index(value = ["expiresAtMs"])
    ]
)
data class ForwardingQueueEntity(
    @PrimaryKey val packetId: String,
    val serializedPacketJson: String,
    val receivedFromNodeId: String,
    val excludedNodeIdsCsv: String,
    val sentToNodeIdsCsv: String,
    val queuedAtMs: Long,
    val expiresAtMs: Long
)
