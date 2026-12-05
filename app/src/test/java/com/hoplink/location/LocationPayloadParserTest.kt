package com.hoplink.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationPayloadParserTest {
    @Test
    fun parsesValidCoordinates() {
        assertEquals(ParsedLocation(12.9592, 77.5742, false), LocationPayloadParser.parse("LOC:12.959200,77.574200"))
    }

    @Test
    fun parsesNegativeCoordinates() {
        assertEquals(ParsedLocation(-33.8688, -151.2093, false), LocationPayloadParser.parse("LOC:-33.868800,-151.209300"))
    }

    @Test
    fun parsesCachedMarker() {
        val parsed = LocationPayloadParser.parse("LOC:12.959200,77.574200|cached")
        assertTrue(parsed?.isCached == true)
    }

    @Test
    fun rejectsMalformedAndOutOfRangeValues() {
        listOf("LOC:", "LOC:abc,1", "LOC:91,0", "LOC:0,181", "LOC:1,2|cached|cached", "LOC:1 2").forEach {
            assertNull(it, LocationPayloadParser.parse(it))
        }
    }

    @Test
    fun normalTextIsNotLocation() {
        assertNull(LocationPayloadParser.parse("Meet me by the north gate"))
        assertFalse(LocationPayloadParser.parse("LOC:0,0")?.isCached ?: true)
    }

    @Test
    fun encodesSixDecimalPlaces() {
        assertEquals("LOC:12.959200,77.574200|cached", LocationPayloadParser.encode(12.9592, 77.5742, true))
    }
}
