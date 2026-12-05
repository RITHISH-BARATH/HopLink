package com.hoplink.network

/**
 * Formats and parses the compact public name advertised over Nearby Connections.
 *
 * Format: `<DisplayName> #<8-char nodeId prefix>` (e.g. `"Aarav #4f91c2b8"`).
 * Kept compact (< 50 UTF-8 bytes) so it fits well within Bluetooth BLE / Classic
 * advertising name limits on all Android devices and never exposes private data.
 */
data class AdvertisedPeerSummary(
    val displayName: String,
    val shortNodeTag: String?
)

object AdvertisedEndpointCodec {
    private const val MAX_NAME_CHARS = 32
    private const val SHORT_TAG_CHARS = 8
    private const val SEPARATOR = " #"

    fun encode(displayName: String, nodeId: String): String {
        val cleanName = displayName
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
            .take(MAX_NAME_CHARS)
            .ifEmpty { "HopLink" }

        val shortTag = nodeId.trim().take(SHORT_TAG_CHARS)
        return if (shortTag.isNotEmpty()) {
            "$cleanName$SEPARATOR$shortTag"
        } else {
            cleanName
        }
    }

    fun decode(endpointName: String): AdvertisedPeerSummary {
        val trimmed = endpointName.trim()
        val sepIndex = trimmed.lastIndexOf(SEPARATOR)
        if (sepIndex > 0 && sepIndex + SEPARATOR.length < trimmed.length) {
            val namePart = trimmed.substring(0, sepIndex).trim()
            val tagPart = trimmed.substring(sepIndex + SEPARATOR.length).trim()
            if (namePart.isNotEmpty() && tagPart.length in 4..16 && tagPart.all { ch -> ch > ' ' }) {
                return AdvertisedPeerSummary(
                    displayName = namePart.take(MAX_NAME_CHARS),
                    shortNodeTag = tagPart
                )
            }
        }
        return AdvertisedPeerSummary(
            displayName = trimmed.take(MAX_NAME_CHARS).ifEmpty { "Unknown Peer" },
            shortNodeTag = null
        )
    }

    /**
     * Deterministic tie-breaker used by automatic peer connection to avoid simultaneous
     * `requestConnection()` collisions when two HopLink phones discover each other at once.
     *
     * Returns:
     * - `true` if `localShortTag < remoteShortTag` (this phone initiates immediately)
     * - `false` if `localShortTag > remoteShortTag` (this phone waits for peer to initiate,
     *   with a delayed fallback only if asymmetric discovery prevents the peer from connecting)
     * - `null` if [remoteShortNodeTag] could not be parsed or tags collided (use random jitter)
     */
    fun shouldInitiateAutoConnect(
        localNodeId: String,
        remoteShortNodeTag: String?
    ): Boolean? {
        val localTag = localNodeId.trim().take(SHORT_TAG_CHARS).lowercase()
        val remoteTag = remoteShortNodeTag?.trim()?.lowercase()
        if (localTag.isEmpty() || remoteTag.isNullOrEmpty()) return null
        val cmp = localTag.compareTo(remoteTag)
        return when {
            cmp < 0 -> true
            cmp > 0 -> false
            else -> null
        }
    }
}
