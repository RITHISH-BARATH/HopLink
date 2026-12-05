package com.hoplink.domain.model

/**
 * Protocol-wide constants for HopLink.
 *
 * Shared across the pure-JVM `:routing` engine and the Android `:app` module.
 * All phones running HopLink must use the same [SERVICE_ID] so Google Nearby
 * Connections can discover peers belonging to this app.
 */
object HopLinkConstants {
    const val SERVICE_ID: String = "com.hoplink"

    /** Sentinel `recipientNodeId` allowed ONLY on TTL-bounded `PEER_ANNOUNCE` packets. */
    const val BROADCAST_NODE_ID: String = "*"

    /** Maximum UTF-8 character length for a peer display name. */
    const val MAX_DISPLAY_NAME_LENGTH: Int = 32

    /** Default maximum radio links (hops) a packet may traverse before being dropped. */
    const val DEFAULT_TTL: Int = 5

    /** Upper bound for packet TTL accepted by packet validation. */
    const val MAX_TTL: Int = 10

    /** Maximum UTF-8 byte size for a single text message payload. */
    const val MAX_PAYLOAD_BYTES: Int = 4 * 1024

    /** Maximum total UTF-8 JSON wire size accepted from Nearby Connections `Payload.BYTES`. */
    const val MAX_WIRE_PACKET_BYTES: Int = 8 * 1024

    /** Maximum character length for `packetId`, `nodeId`, and `ackForPacketId`. */
    const val MAX_ID_LENGTH: Int = 128

    /** Default lifetime (24 hours) before an undelivered packet expires. */
    const val DEFAULT_EXPIRY_MS: Long = 24L * 60L * 60L * 1000L

    /** Default lifetime (15 minutes) for a multi-hop `PEER_ANNOUNCE` presence packet. */
    const val DEFAULT_ANNOUNCE_EXPIRY_MS: Long = 15L * 60L * 1000L

    /** Maximum allowed packet lifetime (7 days) to reject absurd expiry timestamps. */
    const val MAX_EXPIRY_WINDOW_MS: Long = 7L * 24L * 60L * 60L * 1000L

    /** Allowed future clock skew (5 minutes) between offline phones without NTP sync. */
    const val MAX_CLOCK_SKEW_MS: Long = 5L * 60L * 1000L

    /**
     * Stepped retry backoff schedule for unacknowledged `TEXT` / `SOS` packets:
     * - Attempt 1 at `0s` (direct send if connected, else flood)
     * - Retry 1 at `+3s` (Direct-Link Failover: flood all connected neighbors)
     * - Retry 2 at `+6s` (flood all connected neighbors)
     * - Retry 3 at `+10s` (flood all connected neighbors, then +10s wait before FAILED)
     */
    val RETRY_BACKOFF_SCHEDULE_MS: List<Long> = listOf(3_000L, 6_000L, 10_000L)

    const val FIRST_FAILOVER_RETRY_MS: Long = 3_000L

    /** Legacy fallback retry spacing when a fixed custom interval is specified. */
    const val DEFAULT_RETRY_INTERVAL_MS: Long = 3_000L

    /** Default maximum transmission attempts (1 initial + 3 stepped retries). */
    const val DEFAULT_MAX_RETRIES: Int = 4

    /** Upper bound on buffered packets in the store-and-forward queue. */
    const val MAX_FORWARD_QUEUE_SIZE: Int = 256
}
