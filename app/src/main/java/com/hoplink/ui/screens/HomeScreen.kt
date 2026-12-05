package com.hoplink.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hoplink.data.local.DemoNeighborConfig
import com.hoplink.domain.messaging.ConversationSummary
import com.hoplink.domain.messaging.MeshPeerEntry
import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.model.NodeIdentity
import com.hoplink.domain.model.PeerNode
import com.hoplink.domain.routing.NeighborFilter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    identity: NodeIdentity,
    conversations: List<ConversationSummary>,
    connectedPeers: List<PeerNode>,
    meshPeers: List<MeshPeerEntry>,
    demoConfig: DemoNeighborConfig,
    neighborFilter: NeighborFilter,
    onOpenChat: (String) -> Unit,
    onOpenNearby: () -> Unit,
    onAnnouncePresence: () -> Unit
) {
    var showManualDialog by rememberSaveable { mutableStateOf(false) }
    var manualNodeId by rememberSaveable { mutableStateOf("") }

    val allowedDirectPeers = connectedPeers.filter { peer ->
        neighborFilter.canCommunicate(identity.nodeId, peer.nodeId)
    }
    val allowedDirectIds = allowedDirectPeers.map { it.nodeId }.toSet()
    val multiHopPeers = meshPeers.filter { entry ->
        entry.nodeId !in allowedDirectIds && entry.hopCount >= 1
    }
    val meshHopByNodeId = meshPeers.associateBy { it.nodeId }

    if (showManualDialog) {
        AlertDialog(
            onDismissRequest = { showManualDialog = false },
            title = { Text("Start Chat by Node ID") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Paste or enter the destination phone's persistent Node ID (visible in its Status or Settings tab):",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = manualNodeId,
                        onValueChange = { manualNodeId = it },
                        label = { Text("Recipient Node ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                val trimmed = manualNodeId.trim()
                Button(
                    onClick = {
                        showManualDialog = false
                        manualNodeId = ""
                        onOpenChat(trimmed)
                    },
                    enabled = trimmed.isNotBlank() && trimmed != identity.nodeId
                ) {
                    Text("Open Chat")
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("HopLink", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${identity.displayName} • ${allowedDirectPeers.size} direct / ${multiHopPeers.size} multi-hop",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                },
                actions = {
                    TextButton(onClick = { showManualDialog = true }) {
                        Text("+ Node ID")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (demoConfig.enabled) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        )
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "Demo Neighbor Filter Active" +
                                    (demoConfig.roleHint?.let { " ($it)" } ?: ""),
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Real radio links restricted to ${demoConfig.allowedIdentifiers.size} allowed neighbor(s) for multi-hop testing.",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }

            if (allowedDirectPeers.isNotEmpty()) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Direct Peers (1 Link)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = onAnnouncePresence) {
                                    Text("Announce")
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                allowedDirectPeers.forEach { peer ->
                                    AssistChip(
                                        onClick = { onOpenChat(peer.nodeId) },
                                        label = {
                                            Text("${peer.displayName} (#${peer.nodeId.take(6)})")
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (multiHopPeers.isNotEmpty()) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Mesh Peers (Multi-Hop Reachable)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            multiHopPeers.forEach { entry ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenChat(entry.nodeId) }
                                        .padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.displayName,
                                            style = MaterialTheme.typography.titleMedium
                                        )
                                        Text(
                                            text = "#${entry.nodeId.take(8)} • ${entry.hopCount} relay hop(s) (${entry.linkCount} links) via #${entry.viaPeerNodeId.take(6)}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    OutlinedButton(onClick = { onOpenChat(entry.nodeId) }) {
                                        Text("Message")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (conversations.isEmpty() && allowedDirectPeers.isEmpty() && multiHopPeers.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp, horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "No conversations yet",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Connect to nearby HopLink phones on the Nearby tab (or tap '+ Node ID' above to queue a message by Node ID).",
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(onClick = onOpenNearby) {
                            Text("Find Nearby Devices")
                        }
                    }
                }
            } else if (conversations.isNotEmpty()) {
                item {
                    Text(
                        text = "Conversations",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                items(
                    items = conversations,
                    key = { conv -> conv.peerNodeId }
                ) { conv ->
                    val isDirect = conv.peerNodeId in allowedDirectIds
                    val meshEntry = meshHopByNodeId[conv.peerNodeId]
                    val routeBadge = when {
                        isDirect -> "Direct (1 link)"
                        meshEntry != null -> "Mesh (${meshEntry.hopCount} relay hops)"
                        else -> "Offline"
                    }
                    ConversationRowCard(
                        summary = conv,
                        routeBadge = routeBadge,
                        isReachable = isDirect || meshEntry != null,
                        onClick = { onOpenChat(conv.peerNodeId) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ConversationRowCard(
    summary: ConversationSummary,
    routeBadge: String,
    isReachable: Boolean,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = summary.peerDisplayName,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = formatShortTime(summary.lastMessageTimestampMs),
                    style = MaterialTheme.typography.labelMedium
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "#${summary.peerNodeId.take(8)} • $routeBadge",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = if (isReachable) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val prefix = if (summary.isLastMessageOutgoing) "You: " else ""
                Text(
                    text = "$prefix${summary.lastMessagePreview}",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (summary.isLastMessageOutgoing) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = statusBadgeLabel(summary.lastMessageStatus),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (
                            summary.lastMessageStatus == MessageStatus.FAILED ||
                            summary.lastMessageStatus == MessageStatus.EXPIRED
                        ) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }
            }
        }
    }
}

internal fun statusBadgeLabel(status: MessageStatus): String = when (status) {
    MessageStatus.SENDING -> "Sending..."
    MessageStatus.SENT_TO_PEER -> "Sent to peer"
    MessageStatus.RELAYED -> "Relayed"
    MessageStatus.DELIVERED -> "Delivered ✓"
    MessageStatus.FAILED -> "Failed"
    MessageStatus.EXPIRED -> "Expired"
}

internal fun formatShortTime(timestampMs: Long): String {
    val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
    return formatter.format(Date(timestampMs))
}
