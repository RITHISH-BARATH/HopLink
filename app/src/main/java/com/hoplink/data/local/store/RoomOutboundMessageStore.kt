package com.hoplink.data.local.store

import com.hoplink.data.local.db.PendingOutboundDao
import com.hoplink.data.local.db.PendingOutboundEntity
import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.routing.InMemoryOutboundMessageStore
import com.hoplink.domain.routing.MeshPacket
import com.hoplink.domain.routing.OutboundMessageRecord
import com.hoplink.domain.routing.OutboundMessageStore
import com.hoplink.domain.routing.PacketSerializer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Startup-hydrated, write-through Room implementation of [OutboundMessageStore]
 * so pending outgoing messages, retry counters, and genuine ACK matching survive restarts.
 */
class RoomOutboundMessageStore(
    private val dao: PendingOutboundDao,
    private val dbWriteScope: CoroutineScope
) : OutboundMessageStore {

    private val cache = InMemoryOutboundMessageStore()

    suspend fun hydrateFromDatabase(nowMs: Long = System.currentTimeMillis()) {
        dao.deleteOldTerminal(nowMs)
        val rows = dao.getAll()
        for (row in rows) {
            val packet = PacketSerializer.decodeStoredJson(row.serializedPacketJson) ?: continue
            val status = runCatching { MessageStatus.valueOf(row.status) }
                .getOrDefault(MessageStatus.SENDING)
            val record = OutboundMessageRecord(
                packet = packet,
                status = status,
                attemptCount = row.attemptCount,
                maxRetries = row.maxRetries,
                retryIntervalMs = row.retryIntervalMs,
                lastAttemptAtMs = row.lastAttemptAtMs,
                sentToPeerNodeIds = decodeCsvSet(row.sentToPeerNodeIdsCsv),
                deliveredAtMs = row.deliveredAtMs,
                ackPacketId = row.ackPacketId,
                ackHopCount = row.ackHopCount
            )
            if (cache.get(packet.packetId) == null) {
                cache.saveNew(record)
            }
        }
    }

    override fun saveNew(record: OutboundMessageRecord) {
        cache.saveNew(record)
        persistRecord(record)
    }

    override fun get(packetId: String): OutboundMessageRecord? = cache.get(packetId)

    override fun getAll(): List<OutboundMessageRecord> = cache.getAll()

    override fun markTransmitted(
        packetId: String,
        peerNodeIds: Set<String>,
        nowMs: Long
    ): OutboundMessageRecord? {
        val updated = cache.markTransmitted(packetId, peerNodeIds, nowMs) ?: return null
        persistRecord(updated)
        return updated
    }

    override fun revertPeerTransmissionFailure(
        packetId: String,
        failedPeerNodeId: String
    ): OutboundMessageRecord? {
        val updated = cache.revertPeerTransmissionFailure(packetId, failedPeerNodeId) ?: return null
        persistRecord(updated)
        return updated
    }

    override fun markRelayed(packetId: String): OutboundMessageRecord? {
        val updated = cache.markRelayed(packetId) ?: return null
        persistRecord(updated)
        return updated
    }

    override fun markDelivered(
        packetId: String,
        ackPacket: MeshPacket,
        nowMs: Long
    ): OutboundMessageRecord? {
        val updated = cache.markDelivered(packetId, ackPacket, nowMs) ?: return null
        persistRecord(updated)
        return updated
    }

    override fun markDirectGatewayDelivered(
        packetId: String,
        nowMs: Long
    ): OutboundMessageRecord? {
        val updated = cache.markDirectGatewayDelivered(packetId, nowMs) ?: return null
        persistRecord(updated)
        return updated
    }

    override fun markFailed(packetId: String): OutboundMessageRecord? {
        val updated = cache.markFailed(packetId) ?: return null
        persistRecord(updated)
        return updated
    }

    override fun markExpiredSweep(nowMs: Long): List<OutboundMessageRecord> {
        val expiredNow = cache.markExpiredSweep(nowMs)
        if (expiredNow.isNotEmpty()) {
            for (record in expiredNow) {
                persistRecord(record)
            }
            dbWriteScope.launch {
                dao.deleteOldTerminal(nowMs)
            }
        }
        return expiredNow
    }

    private fun persistRecord(record: OutboundMessageRecord) {
        val json = runCatching {
            PacketSerializer.encode(record.packet).decodeToString()
        }.getOrNull() ?: return

        val baseTime = record.lastAttemptAtMs ?: record.packet.createdAtMs
        val nextDelay = record.nextRetryDelayMs()
        val entity = PendingOutboundEntity(
            packetId = record.packet.packetId,
            serializedPacketJson = json,
            status = record.status.name,
            attemptCount = record.attemptCount,
            maxRetries = record.maxRetries,
            retryIntervalMs = nextDelay,
            lastAttemptAtMs = record.lastAttemptAtMs,
            nextRetryAtMs = baseTime + nextDelay,
            expiresAtMs = record.packet.expiresAtMs,
            sentToPeerNodeIdsCsv = encodeCsvSet(record.sentToPeerNodeIds),
            deliveredAtMs = record.deliveredAtMs,
            ackPacketId = record.ackPacketId,
            ackHopCount = record.ackHopCount
        )
        dbWriteScope.launch {
            dao.upsert(entity)
        }
    }
}

internal fun encodeCsvSet(values: Set<String>): String =
    values.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",")

internal fun decodeCsvSet(csv: String): Set<String> =
    csv.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
