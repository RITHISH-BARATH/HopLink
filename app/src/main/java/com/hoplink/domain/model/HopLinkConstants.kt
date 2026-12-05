package com.hoplink.domain.model

/**
 * Protocol-wide constants for HopLink.
 *
 * All phones running HopLink must use the same [SERVICE_ID] so Google Nearby
 * Connections can discover peers belonging to this app.
 */
object HopLinkConstants {
    const val SERVICE_ID: String = "com.hoplink"

    /** Default maximum hops a packet may travel before being dropped. */
    const val DEFAULT_TTL: Int = 5

    /** Upper bound for packet TTL accepted by packet validation. */
    const val MAX_TTL: Int = 10

    /** Maximum UTF-8 byte size for a single text message payload. */
    const val MAX_PAYLOAD_BYTES: Int = 4 * 1024

    /** Default lifetime (24 hours) before an undelivered packet expires. */
    const val DEFAULT_EXPIRY_MS: Long = 24L * 60L * 60L * 1000L
}
