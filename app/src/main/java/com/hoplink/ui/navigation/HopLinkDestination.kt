package com.hoplink.ui.navigation

import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Navigation routes for HopLink.
 */
object HopLinkRoutes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val NEARBY = "nearby"
    const val STATUS = "status"
    const val SETTINGS = "settings"
    const val CHAT = "chat/{peerNodeId}"

    fun chatRoute(peerNodeId: String): String = "chat/${Uri.encode(peerNodeId)}"
}

enum class TopLevelTab(
    val route: String,
    val label: String,
    val icon: ImageVector
) {
    CHATS(HopLinkRoutes.HOME, "Chats", Icons.Default.ChatBubbleOutline),
    NEARBY(HopLinkRoutes.NEARBY, "Nearby", Icons.Default.Devices),
    STATUS(HopLinkRoutes.STATUS, "Status", Icons.Default.Hub),
    SETTINGS(HopLinkRoutes.SETTINGS, "Settings", Icons.Default.Settings)
}
