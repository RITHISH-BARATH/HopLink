package com.hoplink.domain.model

/**
 * Domain representation of another HopLink user/device.
 *
 * Identified strictly by persistent [nodeId] — never by Nearby Connections'
 * temporary `endpointId`.
 */
data class PeerNode(
    val nodeId: String,
    val displayName: String,
    val isDirectlyConnected: Boolean,
    val lastSeenAtMs: Long
)
