package com.hoplink.domain.model

/**
 * Built-in service destinations integrated into HopLink's unified conversation UI.
 *
 * Messages addressed to a `service:` node ID attempt direct HTTPS gateway upload if
 * the sender is online, or automatically route hop-by-hop over the offline mesh until
 * reaching any online HopLink peer acting as an internet gateway.
 */
data class ServiceContact(
    val nodeId: String,
    val displayName: String,
    val subtitle: String
)

object ServiceContacts {
    const val SERVICE_PREFIX: String = "service:"

    const val POLICE_NODE_ID: String = "service:police"
    const val AMBULANCE_NODE_ID: String = "service:ambulance"
    const val FIRE_NODE_ID: String = "service:fire"

    const val QUICK_HELP_TEXT: String = "Help needed immediately"
    const val DEFAULT_GATEWAY_URL: String = "https://example.com/api/sos"

    val ALL: List<ServiceContact> = listOf(
        ServiceContact(
            nodeId = POLICE_NODE_ID,
            displayName = "Police",
            subtitle = "Law enforcement assistance"
        ),
        ServiceContact(
            nodeId = AMBULANCE_NODE_ID,
            displayName = "Ambulance",
            subtitle = "Medical assistance"
        ),
        ServiceContact(
            nodeId = FIRE_NODE_ID,
            displayName = "Fire",
            subtitle = "Fire & hazard assistance"
        )
    )

    private val byNodeId: Map<String, ServiceContact> = ALL.associateBy { it.nodeId }

    fun isServiceNodeId(nodeId: String): Boolean =
        nodeId.startsWith(SERVICE_PREFIX) && nodeId.length > SERVICE_PREFIX.length

    fun findByNodeId(nodeId: String): ServiceContact? = byNodeId[nodeId]

    fun displayNameFor(nodeId: String): String? {
        if (!isServiceNodeId(nodeId)) return null
        byNodeId[nodeId]?.let { return it.displayName }
        val rawName = nodeId.removePrefix(SERVICE_PREFIX).trim()
        return rawName.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase() else ch.toString()
        }.ifEmpty { "Service" }
    }

    /**
     * Formats the `message` field for the internet gateway JSON contract:
     * `"[<ServiceName>] <message text>"`
     */
    fun formatGatewayMessage(serviceNodeId: String, rawMessageText: String): String {
        val serviceName = displayNameFor(serviceNodeId) ?: "Service"
        return "[$serviceName] ${rawMessageText.trim()}"
    }
}
