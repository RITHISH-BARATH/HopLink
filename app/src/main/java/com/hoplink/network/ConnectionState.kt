package com.hoplink.network

import com.hoplink.domain.model.PeerNode

/**
 * Snapshot of the local device's Nearby Connections radio state.
 */
data class MeshRadioStatus(
    val isAdvertising: Boolean = false,
    val isDiscovering: Boolean = false,
    val connectedPeerCount: Int = 0,
    val connectingPeerCount: Int = 0,
    val statusMessage: String = "Waiting for permissions to start offline mesh...",
    val lastError: String? = null
)

/**
 * A nearby endpoint found via `onEndpointFound` while automatic connection setup proceeds.
 */
data class DiscoveredPeerUi(
    val endpointId: String,
    val advertisedName: String,
    val displayName: String,
    val shortNodeTag: String?,
    val connectionPhase: String = "Discovered",
    val discoveredAtMs: Long
)

/**
 * Complete reactive UI state exposed by [ConnectionManager].
 */
data class ConnectionUiState(
    val radioStatus: MeshRadioStatus = MeshRadioStatus(),
    val discoveredEndpoints: List<DiscoveredPeerUi> = emptyList(),
    val connectedPeers: List<PeerNode> = emptyList(),
    val disconnectedPeers: List<PeerNode> = emptyList()
)
