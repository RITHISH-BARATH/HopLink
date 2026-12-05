package com.hoplink.network

import com.hoplink.domain.model.PeerNode

/**
 * Thread-safe network-layer registry mapping Google Nearby Connections' temporary
 * session `endpointId` to HopLink's persistent `nodeId`.
 *
 * Key guarantees:
 * 1. Only endpoints that have completed BOTH `ConnectionsStatusCodes.STATUS_OK` and
 *    a verified `HELLO` identity handshake are bound here.
 * 2. On `onDisconnected(endpointId)`, [unbindByEndpoint] removes ONLY the temporary
 *    `endpointId` mapping while preserving the peer's [PeerNode] history (marked
 *    `isDirectlyConnected = false`), so reconnecting later under a brand-new
 *    `endpointId` seamlessly restores the same `nodeId`.
 */
class EndpointRegistry {
    private val endpointToNode = LinkedHashMap<String, String>()
    private val nodeToEndpoint = LinkedHashMap<String, String>()
    private val peerDirectory = LinkedHashMap<String, PeerNode>()

    @Synchronized
    fun bind(
        endpointId: String,
        nodeId: String,
        displayName: String = nodeId.take(8),
        nowMs: Long = System.currentTimeMillis()
    ): PeerNode {
        require(endpointId.isNotBlank()) { "endpointId must not be blank" }
        require(nodeId.isNotBlank()) { "nodeId must not be blank" }

        // Clean up any stale mapping if either side was previously bound.
        endpointToNode.remove(endpointId)?.let { oldNodeId ->
            nodeToEndpoint.remove(oldNodeId)
            peerDirectory[oldNodeId]?.let { prev ->
                peerDirectory[oldNodeId] = prev.copy(
                    isDirectlyConnected = false,
                    lastSeenAtMs = nowMs
                )
            }
        }
        nodeToEndpoint.remove(nodeId)?.let { oldEndpointId ->
            endpointToNode.remove(oldEndpointId)
        }

        endpointToNode[endpointId] = nodeId
        nodeToEndpoint[nodeId] = endpointId

        val cleanName = displayName.trim().ifEmpty { nodeId.take(8) }
        val peer = PeerNode(
            nodeId = nodeId,
            displayName = cleanName,
            isDirectlyConnected = true,
            lastSeenAtMs = nowMs
        )
        peerDirectory[nodeId] = peer
        return peer
    }

    @Synchronized
    fun unbindByEndpoint(
        endpointId: String,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        val nodeId = endpointToNode.remove(endpointId) ?: return null
        nodeToEndpoint.remove(nodeId)
        peerDirectory[nodeId]?.let { existing ->
            peerDirectory[nodeId] = existing.copy(
                isDirectlyConnected = false,
                lastSeenAtMs = nowMs
            )
        }
        return nodeId
    }

    @Synchronized
    fun unbindByNode(
        nodeId: String,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        val endpointId = nodeToEndpoint.remove(nodeId) ?: return null
        endpointToNode.remove(endpointId)
        peerDirectory[nodeId]?.let { existing ->
            peerDirectory[nodeId] = existing.copy(
                isDirectlyConnected = false,
                lastSeenAtMs = nowMs
            )
        }
        return endpointId
    }

    @Synchronized
    fun getNodeId(endpointId: String): String? = endpointToNode[endpointId]

    @Synchronized
    fun getEndpointId(nodeId: String): String? = nodeToEndpoint[nodeId]

    @Synchronized
    fun connectedNodeIds(): Set<String> = nodeToEndpoint.keys.toSet()

    @Synchronized
    fun connectedEndpointIds(): Set<String> = endpointToNode.keys.toSet()

    @Synchronized
    fun connectedPeers(): List<PeerNode> =
        peerDirectory.values.filter { it.isDirectlyConnected }

    @Synchronized
    fun disconnectedKnownPeers(): List<PeerNode> =
        peerDirectory.values.filter { !it.isDirectlyConnected }

    @Synchronized
    fun getPeer(nodeId: String): PeerNode? = peerDirectory[nodeId]

    @Synchronized
    fun clearActiveEndpoints(nowMs: Long = System.currentTimeMillis()) {
        endpointToNode.clear()
        nodeToEndpoint.clear()
        for ((id, peer) in peerDirectory.entries) {
            if (peer.isDirectlyConnected) {
                peerDirectory[id] = peer.copy(
                    isDirectlyConnected = false,
                    lastSeenAtMs = nowMs
                )
            }
        }
    }

    @Synchronized
    fun clear() {
        endpointToNode.clear()
        nodeToEndpoint.clear()
        peerDirectory.clear()
    }
}
