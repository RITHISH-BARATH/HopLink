package com.hoplink.network

import com.hoplink.domain.model.PeerNode
import kotlinx.coroutines.flow.Flow

/**
 * Raw application bytes received from a verified connected peer (`fromNodeId`).
 */
data class IncomingBytes(
    val fromNodeId: String,
    val bytes: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is IncomingBytes) return false
        return fromNodeId == other.fromNodeId && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = fromNodeId.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

/**
 * Pure transport abstraction implemented by Android's `ConnectionManager` (Google
 * Nearby Connections `P2P_CLUSTER`) and by deterministic wire harnesses in JVM tests.
 */
interface MeshTransportPort {
    val incomingBytes: Flow<IncomingBytes>

    /** Emits whenever a peer completes `STATUS_OK` + verified `HELLO` handshake. */
    val peerConnectedEvents: Flow<PeerNode>

    fun connectedNodeIds(): Set<String>

    fun getPeer(nodeId: String): PeerNode?

    /**
     * Transmits raw application bytes (`PacketSerializer.encode(packet)`) to [targetNodeId].
     * Invokes [onResult] with `true` ONLY when the underlying transport confirms handoff.
     */
    fun sendBytes(
        targetNodeId: String,
        bytes: ByteArray,
        onResult: ((Boolean) -> Unit)? = null
    ): Boolean
}
