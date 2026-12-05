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
 * Raw application bytes received from a verified connected peer (`fromNodeId`).
 * Used by Phase 4+ to feed `MessageRouter.onRawPacketReceived(...)`.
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
 * Complete reactive UI state exposed by [ConnectionManager].
 */
data class ConnectionUiState(
    val radioStatus: MeshRadioStatus = MeshRadioStatus(),
    val discoveredEndpoints: List<DiscoveredPeerUi> = emptyList(),
    val pendingApprovals: List<PendingConnectionApproval> = emptyList(),
    val connectedPeers: List<PeerNode> = emptyList(),
    val disconnectedPeers: List<PeerNode> = emptyList()
)
