package com.hoplink.network

import java.util.concurrent.ConcurrentHashMap

/**
 * Network-layer-only bidirectional registry mapping Google Nearby Connections'
 * temporary session `endpointId` to HopLink's persistent `nodeId`.
 *
 * Why this exists:
 * Nearby Connections assigns a short-lived random `endpointId` (e.g. "AB12") every
 * time discovery or a connection happens. The routing engine, Room database, and UI
 * operate exclusively on persistent `nodeId`s so chat history, multi-hop forwarding,
 * and ACKs stay consistent even if a phone disconnects and reconnects with a new
 * `endpointId`.
 */
class EndpointRegistry {
    private val endpointToNode = ConcurrentHashMap<String, String>()
    private val nodeToEndpoint = ConcurrentHashMap<String, String>()

    @Synchronized
    fun bind(endpointId: String, nodeId: String) {
        require(endpointId.isNotBlank()) { "endpointId must not be blank" }
        require(nodeId.isNotBlank()) { "nodeId must not be blank" }

        // Clean up any stale mapping if either side was previously bound.
        endpointToNode.remove(endpointId)?.let { oldNodeId ->
            nodeToEndpoint.remove(oldNodeId)
        }
        nodeToEndpoint.remove(nodeId)?.let { oldEndpointId ->
            endpointToNode.remove(oldEndpointId)
        }

        endpointToNode[endpointId] = nodeId
        nodeToEndpoint[nodeId] = endpointId
    }

    @Synchronized
    fun unbindByEndpoint(endpointId: String): String? {
        val nodeId = endpointToNode.remove(endpointId)
        if (nodeId != null) {
            nodeToEndpoint.remove(nodeId)
        }
        return nodeId
    }

    @Synchronized
    fun unbindByNode(nodeId: String): String? {
        val endpointId = nodeToEndpoint.remove(nodeId)
        if (endpointId != null) {
            endpointToNode.remove(endpointId)
        }
        return endpointId
    }

    fun getNodeId(endpointId: String): String? = endpointToNode[endpointId]

    fun getEndpointId(nodeId: String): String? = nodeToEndpoint[nodeId]

    fun connectedNodeIds(): Set<String> = nodeToEndpoint.keys.toSet()

    fun connectedEndpointIds(): Set<String> = endpointToNode.keys.toSet()

    @Synchronized
    fun clear() {
        endpointToNode.clear()
        nodeToEndpoint.clear()
    }
}
