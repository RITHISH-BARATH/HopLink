package com.hoplink.network

import com.hoplink.domain.model.PeerNode

/**
 * Snapshot of the local device's Nearby Connections radio state.
 */
data class MeshRadioStatus(
    val isAdvertising: Boolean = false,
    val isDiscovering: Boolean = false,
    val connectedPeerCount: Int = 0,
    val awaitingHandshakeCount: Int = 0,
    val statusMessage: String = "Radios idle — tap Start Advertising & Discovery",
    val lastError: String? = null
)

/**
 * A nearby endpoint found via `onEndpointFound` before connection/authentication.
 */
data class DiscoveredPeerUi(
    val endpointId: String,
    val advertisedName: String,
    val displayName: String,
    val shortNodeTag: String?,
    val requestInFlight: Boolean = false,
    val discoveredAtMs: Long
)

/**
 * An initiated connection waiting for explicit user verification of the 4-digit
 * authentication code (`ConnectionInfo.authenticationDigits`) and mutual acceptance.
 */
data class PendingConnectionApproval(
    val endpointId: String,
    val advertisedName: String,
    val displayName: String,
    val shortNodeTag: String?,
    val authenticationDigits: String,
    val isIncoming: Boolean,
    val acceptedLocally: Boolean = false
)

/**
 * Complete reactive UI state exposed by [ConnectionManager].
 */
data class ConnectionUiState(
    val radioStatus: MeshRadioStatus = MeshRadioStatus(),
    val discoveredEndpoints: List<DiscoveredPeerUi> = emptyList(),
    val pendingApprovals: List<PendingConnectionApproval> = emptyList(),
    val connectedPeers: List<PeerNode> = emptyList(),
    val disconnectedPeers: List<PeerNode> = emptyList()
)
