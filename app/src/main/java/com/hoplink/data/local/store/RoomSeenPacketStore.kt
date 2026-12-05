package com.hoplink.data.local.store

import com.hoplink.data.local.db.SeenPacketDao
import com.hoplink.data.local.db.SeenPacketEntity
import com.hoplink.domain.routing.InMemorySeenPacketStore
import com.hoplink.domain.routing.SeenPacketStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Startup-hydrated, write-through Room implementation of [SeenPacketStore]
 * so duplicate/replay suppression survives app restarts.
 */
class RoomSeenPacketStore(
    private val dao: SeenPacketDao,
    private val dbWriteScope: CoroutineScope
) : SeenPacketStore {

    private val cache = InMemorySeenPacketStore()

    suspend fun hydrateFromDatabase(nowMs: Long = System.currentTimeMillis()) {
        dao.deleteExpired(nowMs)
        val activeRows = dao.getActive(nowMs)
        for (row in activeRows) {
            cache.markSeen(row.packetId, row.expiresAtMs)
        }
    }

    override fun hasSeen(packetId: String, nowMs: Long): Boolean =
        cache.hasSeen(packetId, nowMs)

    override fun markSeen(packetId: String, expiresAtMs: Long) {
        cache.markSeen(packetId, expiresAtMs)
        dbWriteScope.launch {
            dao.upsert(SeenPacketEntity(packetId = packetId, expiresAtMs = expiresAtMs))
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

    override fun size(): Int = cache.size()
}
