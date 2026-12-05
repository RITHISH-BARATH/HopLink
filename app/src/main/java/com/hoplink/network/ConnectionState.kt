package com.hoplink.network

/**
 * Snapshot of the local device's Nearby Connections radio state.
 * Wired to real Google Nearby Connections callbacks in Phase 3.
 */
data class MeshRadioStatus(
    val isAdvertising: Boolean = false,
    val isDiscovering: Boolean = false,
    val connectedPeerCount: Int = 0,
    val statusMessage: String = "Offline transport not started yet (Phase 3)"
)
