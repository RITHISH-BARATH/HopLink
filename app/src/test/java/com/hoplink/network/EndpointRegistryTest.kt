package com.hoplink.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EndpointRegistryTest {

    @Test
    fun bind_mapsEndpointAndNodeBidirectionally() {
        val registry = EndpointRegistry()

        registry.bind(endpointId = "ep-1", nodeId = "node-A")

        assertEquals("node-A", registry.getNodeId("ep-1"))
        assertEquals("ep-1", registry.getEndpointId("node-A"))
        assertEquals(setOf("node-A"), registry.connectedNodeIds())
    }

    @Test
    fun bind_replacesStaleEndpointWhenNodeReconnectsWithNewEndpointId() {
        val registry = EndpointRegistry()

        registry.bind(endpointId = "ep-old", nodeId = "node-A")
        registry.bind(endpointId = "ep-new", nodeId = "node-A")

        assertNull(registry.getNodeId("ep-old"))
        assertEquals("node-A", registry.getNodeId("ep-new"))
        assertEquals("ep-new", registry.getEndpointId("node-A"))
    }

    @Test
    fun unbindByEndpoint_clearsBothDirections() {
        val registry = EndpointRegistry()
        registry.bind(endpointId = "ep-1", nodeId = "node-A")

        val removedNodeId = registry.unbindByEndpoint("ep-1")

        assertEquals("node-A", removedNodeId)
        assertNull(registry.getNodeId("ep-1"))
        assertNull(registry.getEndpointId("node-A"))
    }
}
