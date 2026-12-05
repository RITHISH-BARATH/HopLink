package com.hoplink.domain.routing

import java.util.UUID

/**
 * Deterministic time source injected into the routing engine and packet validator
 * so all expiry, clock-skew, and retry tests run instantly without `Thread.sleep`.
 */
fun interface Clock {
    fun nowMs(): Long

    companion object {
        val SYSTEM: Clock = Clock { System.currentTimeMillis() }
    }
}

/**
 * Generator for unique `MeshPacket.packetId` values.
 */
fun interface PacketIdGenerator {
    fun nextId(): String

    companion object {
        val UUID_V4: PacketIdGenerator = PacketIdGenerator { UUID.randomUUID().toString() }
    }
}
