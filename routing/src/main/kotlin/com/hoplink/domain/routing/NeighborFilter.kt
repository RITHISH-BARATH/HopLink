package com.hoplink.domain.routing

/**
 * Policy hook controlling which directly connected peers this node is allowed to
 * exchange packets with.
 *
 * Production default: [ALLOW_ALL] (every authenticated Nearby peer can exchange/relay packets).
 *
 * Four-phone demo mode (Phase 5 / Phase 8):
 * When 4 test phones sit on the same table within Bluetooth/Wi-Fi range, Nearby Connections
 * may directly link Phone A to Phone D. Supplying an [AllowedPeersNeighborFilter] or
 * [TopologyNeighborFilter] restricts which neighbors are allowed to exchange packets so
 * packets genuinely traverse `A → B → C → D` over real phone-to-phone radio links.
 */
fun interface NeighborFilter {
    fun canCommunicate(localNodeId: String, peerNodeId: String): Boolean

    companion object {
        val ALLOW_ALL: NeighborFilter = NeighborFilter { _, _ -> true }
    }
}

/**
 * Per-device neighbor filter allowing communication only with explicitly listed `nodeId`s
 * (or unambiguous `>= 6`-character `nodeId` prefixes entered in Demo Settings).
 */
class AllowedPeersNeighborFilter(
    allowedIdentifiers: Set<String>
) : NeighborFilter {

    private val normalizedAllowed: Set<String> = allowedIdentifiers
        .map { it.trim().removePrefix("#").lowercase() }
        .filter { it.isNotEmpty() }
        .toSet()

    override fun canCommunicate(localNodeId: String, peerNodeId: String): Boolean {
        val candidate = peerNodeId.trim().lowercase()
        if (candidate.isEmpty()) return false
        if (candidate in normalizedAllowed) return true
        return normalizedAllowed.any { token ->
            token.length >= MIN_PREFIX_MATCH_LENGTH && candidate.startsWith(token)
        }
    }

    companion object {
        const val MIN_PREFIX_MATCH_LENGTH: Int = 6
    }
}

/**
 * Graph-based neighbor filter mapping each `nodeId` to its permitted neighbor `nodeId`s.
 */
class TopologyNeighborFilter(
    private val adjacency: Map<String, Set<String>>
) : NeighborFilter {
    override fun canCommunicate(localNodeId: String, peerNodeId: String): Boolean {
        return adjacency[localNodeId]?.contains(peerNodeId) == true
    }
}
