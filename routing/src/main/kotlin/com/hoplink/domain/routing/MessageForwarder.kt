package com.hoplink.domain.routing

/**
 * Stateless multi-hop forwarding helper responsible for:
 * 1. Checking whether a packet has remaining hop budget (`ttl > 1`).
 * 2. Decrementing `ttl`, incrementing `hopCount`, and updating `lastHopNodeId`.
 * 3. Selecting loop-free target peers while honoring [NeighborFilter] and avoiding
 *    unnecessary broadcast when the final recipient is an eligible direct neighbor.
 */
object MessageForwarder {

    /**
     * A packet that is NOT addressed to this node may only be forwarded when `ttl > 1`,
     * ensuring the forwarded copy still has `ttl >= 1`.
     */
    fun canForward(packet: MeshPacket): Boolean = packet.ttl > 1

    fun prepareForwardedPacket(packet: MeshPacket, localNodeId: String): MeshPacket {
        require(canForward(packet)) {
            "Cannot forward packet ${packet.packetId} with ttl=${packet.ttl}"
        }
        return packet.copy(
            ttl = packet.ttl - 1,
            hopCount = packet.hopCount + 1,
            lastHopNodeId = localNodeId
        )
    }

    /**
     * Selects eligible directly connected peer `nodeId`s to transmit [packet] to.
     *
     * Loop & broadcast controls:
     * - Never sends to [localNodeId], any peer in [excludedNodeIds] (such as the
     *   incoming peer we received the packet from), [MeshPacket.senderNodeId], or
     *   [MeshPacket.lastHopNodeId].
     * - Applies [neighborFilter].
     * - If [MeshPacket.recipientNodeId] itself is among the eligible direct peers,
     *   routes directly to that recipient instead of flooding unrelated peers.
     */
    fun selectTargetPeers(
        localNodeId: String,
        packet: MeshPacket,
        connectedPeerNodeIds: Set<String>,
        excludedNodeIds: Set<String>,
        neighborFilter: NeighborFilter
    ): Set<String> {
        val eligible = connectedPeerNodeIds.asSequence()
            .filter { peerId -> peerId.isNotBlank() }
            .filter { peerId -> peerId != localNodeId }
            .filter { peerId -> peerId !in excludedNodeIds }
            .filter { peerId -> peerId != packet.senderNodeId }
            .filter { peerId -> peerId != packet.lastHopNodeId }
            .filter { peerId -> neighborFilter.canCommunicate(localNodeId, peerId) }
            .toSet()

        if (packet.recipientNodeId in eligible) {
            return setOf(packet.recipientNodeId)
        }
        return eligible
    }
}
