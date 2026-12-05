package com.hoplink.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface PeerProfileDao {
    @Query("SELECT * FROM peer_profiles")
    suspend fun getAll(): List<PeerProfileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: PeerProfileEntity)
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages ORDER BY createdAtMs ASC, packetId ASC")
    suspend fun getAll(): List<MessageEntity>

    /**
     * Uses [OnConflictStrategy.IGNORE] keyed by `packetId` to guarantee duplicate
     * messages are never stored even across restarts or retransmissions.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: MessageEntity): Long

    @Query("UPDATE messages SET status = :status WHERE packetId = :packetId AND status != 'DELIVERED'")
    suspend fun updateStatusIfNotDelivered(packetId: String, status: String)

    @Query(
        "UPDATE messages SET status = 'DELIVERED', deliveredAtMs = :deliveredAtMs, ackHopCount = :ackHopCount " +
            "WHERE packetId = :packetId"
    )
    suspend fun markDelivered(packetId: String, deliveredAtMs: Long, ackHopCount: Int?)

    @Query("DELETE FROM messages WHERE packetId IN (:ids)")
    suspend fun deleteMessagesByIds(ids: List<String>)

    @Query("DELETE FROM messages WHERE conversationPeerNodeId = :peerNodeId")
    suspend fun deleteConversationMessages(peerNodeId: String)
}

@Dao
interface SeenPacketDao {
    @Query("SELECT * FROM seen_packets WHERE expiresAtMs > :nowMs")
    suspend fun getActive(nowMs: Long): List<SeenPacketEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SeenPacketEntity)

    @Query("DELETE FROM seen_packets WHERE expiresAtMs <= :nowMs")
    suspend fun deleteExpired(nowMs: Long): Int
}

@Dao
interface PendingOutboundDao {
    @Query("SELECT * FROM pending_outbound")
    suspend fun getAll(): List<PendingOutboundEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PendingOutboundEntity)

    @Query("DELETE FROM pending_outbound WHERE packetId = :packetId")
    suspend fun deleteById(packetId: String)

    @Query("DELETE FROM pending_outbound WHERE status IN ('DELIVERED', 'FAILED', 'EXPIRED') AND expiresAtMs <= :nowMs")
    suspend fun deleteOldTerminal(nowMs: Long): Int
}

@Dao
interface ForwardingQueueDao {
    @Query("SELECT * FROM forwarding_queue WHERE expiresAtMs > :nowMs ORDER BY queuedAtMs ASC")
    suspend fun getActive(nowMs: Long): List<ForwardingQueueEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ForwardingQueueEntity)

    @Query("DELETE FROM forwarding_queue WHERE packetId = :packetId")
    suspend fun deleteById(packetId: String)

    @Query("DELETE FROM forwarding_queue WHERE expiresAtMs <= :nowMs")
    suspend fun deleteExpired(nowMs: Long): Int
}
