package com.hoplink.location

import java.util.Locale

data class ParsedLocation(
    val latitude: Double,
    val longitude: Double,
    val isCached: Boolean
)

/** Encodes and parses the small, backwards-compatible location text payload. */
object LocationPayloadParser {
    private val pattern = Regex("^LOC:([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)),([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+))(\\|cached)?$")

    fun encode(latitude: Double, longitude: Double, isCached: Boolean): String {
        require(latitude.isFinite() && latitude in -90.0..90.0) { "Invalid latitude" }
        require(longitude.isFinite() && longitude in -180.0..180.0) { "Invalid longitude" }
        val cachedSuffix = if (isCached) "|cached" else ""
        return "LOC:${String.format(Locale.US, "%.6f", latitude)},${String.format(Locale.US, "%.6f", longitude)}$cachedSuffix"
    }

    /** Returns null for ordinary text and malformed or out-of-range location payloads. */
    fun parse(text: String): ParsedLocation? {
        val match = pattern.matchEntire(text) ?: return null
        val latitude = match.groupValues[1].toDoubleOrNull() ?: return null
        val longitude = match.groupValues[2].toDoubleOrNull() ?: return null
        if (!latitude.isFinite() || latitude !in -90.0..90.0) return null
        if (!longitude.isFinite() || longitude !in -180.0..180.0) return null
        return ParsedLocation(latitude, longitude, match.groupValues[3].isNotEmpty())
    }
}
