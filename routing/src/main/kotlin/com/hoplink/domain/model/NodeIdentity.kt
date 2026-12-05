package com.hoplink.domain.model

/**
 * Persistent application-level identity for a HopLink device.
 *
 * Architectural boundary:
 * - [nodeId] is a stable, locally persisted identifier (UUID) used across the
 *   domain, routing, ACK, and Room storage layers to identify senders and recipients.
 * - Google Nearby Connections' temporary `endpointId` changes across sessions and
 *   reconnections, so it MUST NEVER appear in domain models, routing packets, or
 *   persisted messages. Dynamic mapping between `endpointId` and `nodeId` lives
 *   strictly in `com.hoplink.network`.
 */
data class NodeIdentity(
    val nodeId: String,
    val displayName: String,
    val onboardingCompleted: Boolean = false
)
