package com.hoplink.domain.routing

import com.hoplink.domain.model.HopLinkConstants

/**
 * Stateless multi-hop forwarding helper responsible for:
 * 1. Checking whether a packet has remaining hop budget (`ttl > 1`).
 * 2. Decrementing `ttl`, incrementing `hopCount`, updating `lastHopNodeId`, and
 *    appending the relay's display name to `hopPath` on `PacketType.SOS` packets.
 * 3. Selecting loop-free target peers while honoring [NeighborFilter].
 */
object MessageForwarder {

    fun canForward(packet: MeshPacket): Boolean = packet.ttl > 1

    fun prepareForwardedPacket(
        packet: MeshPacket,
        localNodeId: String,
        localDisplayName: String? = null
    ): MeshPacket {
        require(canForward(packet)) {
            "Cannot forward packet ${packet.packetId} with ttl=${packet.ttl}"
        }

        val updatedHopPath = if (
            packet.type == PacketType.SOS &&
            !localDisplayName.isNullOrBlank() &&
            packet.hopPath.size < HopLinkConstants.MAX_TTL + 2
        ) {
            val cleanName = localDisplayName
                .filter { ch -> ch >= ' ' && ch != '\u007f' }
                .trim()
                .take(HopLinkConstants.MAX_DISPLAY_NAME_LENGTH)
                .ifEmpty { localNodeId.take(8) }
            packet.hopPath + cleanName
        } else {
            packet.hopPath
        }

        return packet.copy(
            ttl = packet.ttl - 1,
            hopCount = packet.hopCount + 1,
            lastHopNodeId = localNodeId,
            hopPath = updatedHopPath
        )
    }

    fun selectTargetPeers(
        localNodeId: String,
        packet: MeshPacket,
        connectedPeerNodeIds: Set<String>,
        excludedNodeIds: Set<String>,
        neighborFilter: NeighborFilter,
        floodAllEligible: Boolean = false
    ): Set<String> {
        val eligible = connectedPeerNodeIds.asSequence()
            .filter { peerId -> peerId.isNotBlank() }
            .filter { peerId -> peerId != localNodeId }
            .filter { peerId -> peerId !in excludedNodeIds }
            .filter { peerId -> peerId != packet.senderNodeId }
            .filter { peerId -> peerId != packet.lastHopNodeId }
            .filter { peerId -> neighborFilter.canCommunicate(localNodeId, peerId) }
            .toSet()

        if (!floodAllEligible && packet.recipientNodeId in eligible) {
            return setOf(packet.recipientNodeId)
        }
        return eligible
    }
}
