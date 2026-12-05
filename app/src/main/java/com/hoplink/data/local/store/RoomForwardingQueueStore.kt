package com.hoplink.data.local.store

import com.hoplink.data.local.db.ForwardingQueueDao
import com.hoplink.data.local.db.ForwardingQueueEntity
import com.hoplink.domain.routing.ForwardingQueueStore
import com.hoplink.domain.routing.InMemoryForwardingQueueStore
import com.hoplink.domain.routing.PacketSerializer
import com.hoplink.domain.routing.QueuedRelayEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Startup-hydrated, write-through Room implementation of [ForwardingQueueStore]
 * so relay phones preserve store-and-forward packets across app restarts.
 */
class RoomForwardingQueueStore(
    private val dao: ForwardingQueueDao,
    private val dbWriteScope: CoroutineScope
) : ForwardingQueueStore {

    private val cache = InMemoryForwardingQueueStore()

    suspend fun hydrateFromDatabase(nowMs: Long = System.currentTimeMillis()) {
        dao.deleteExpired(nowMs)
        val activeRows = dao.getActive(nowMs)
        for (row in activeRows) {
            val packet = PacketSerializer.decodeStoredJson(row.serializedPacketJson) ?: continue
            val excluded = decodeCsvSet(row.excludedNodeIdsCsv) +
                setOfNotNull(row.receivedFromNodeId.takeIf { it.isNotBlank() })
            cache.upsert(
                QueuedRelayEntry(
                    packet = packet,
                    excludedNodeIds = excluded,
                    sentToNodeIds = decodeCsvSet(row.sentToNodeIdsCsv),
                    queuedAtMs = row.queuedAtMs
                )
            )
        }
    }

    override fun upsert(entry: QueuedRelayEntry) {
        cache.upsert(entry)
        persistEntry(entry.packet.packetId)
    }

    override fun getPendingForPeer(peerNodeId: String, nowMs: Long): List<QueuedRelayEntry> =
        cache.getPendingForPeer(peerNodeId, nowMs)

    override fun recordSentToPeers(packetId: String, peerNodeIds: Set<String>) {
        cache.recordSentToPeers(packetId, peerNodeIds)
        persistEntry(packetId)
    }

    override fun removeSentToPeer(packetId: String, peerNodeId: String) {
        cache.removeSentToPeer(packetId, peerNodeId)
        persistEntry(packetId)
    }

    override fun remove(packetId: String) {
        cache.remove(packetId)
        dbWriteScope.launch {
            dao.deleteById(packetId)
        }
    }

    override fun purgeExpired(nowMs: Long): Int {
        val removed = cache.purgeExpired(nowMs)
        if (removed > 0) {
            dbWriteScope.launch {
                dao.deleteExpired(nowMs)
            }
        }
        return removed
    }

    override fun allEntries(): List<QueuedRelayEntry> = cache.allEntries()

    private fun persistEntry(packetId: String) {
        val current = cache.allEntries().find { it.packet.packetId == packetId } ?: return
        val json = runCatching {
            PacketSerializer.encode(current.packet).decodeToString()
        }.getOrNull() ?: return

        val receivedFrom = current.excludedNodeIds.firstOrNull {
            it != current.packet.lastHopNodeId
        } ?: current.packet.lastHopNodeId

        val entity = ForwardingQueueEntity(
            packetId = packetId,
            serializedPacketJson = json,
            receivedFromNodeId = receivedFrom,
            excludedNodeIdsCsv = encodeCsvSet(current.excludedNodeIds),
            sentToNodeIdsCsv = encodeCsvSet(current.sentToNodeIds),
            queuedAtMs = current.queuedAtMs,
            expiresAtMs = current.packet.expiresAtMs
        )
        dbWriteScope.launch {
            dao.upsert(entity)
        }
    }
}
