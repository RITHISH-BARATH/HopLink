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
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hoplink.domain.messaging.ConversationSummary
import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.model.NodeIdentity
import com.hoplink.domain.model.PeerNode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    identity: NodeIdentity,
    conversations: List<ConversationSummary>,
    connectedPeers: List<PeerNode>,
    onOpenChat: (String) -> Unit,
    onOpenNearby: () -> Unit
) {
    val connectedIds = connectedPeers.map { it.nodeId }.toSet()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("HopLink", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${identity.displayName} • ${connectedPeers.size} peer(s) connected",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        if (conversations.isEmpty() && connectedPeers.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "No conversations yet",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Connect to a nearby HopLink phone on the Nearby tab to start offline messaging.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(onClick = onOpenNearby) {
                    Text("Find Nearby Devices")
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (connectedPeers.isNotEmpty()) {
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text(
                                    text = "Connected Now — Tap to Message",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    connectedPeers.forEach { peer ->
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

                if (conversations.isEmpty()) {
                    item {
                        Text(
                            text = "Tap a connected peer above to send your first offline message.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                } else {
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
                        ConversationRowCard(
                            summary = conv,
                            isOnline = conv.peerNodeId in connectedIds,
                            onClick = { onOpenChat(conv.peerNodeId) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationRowCard(
    summary: ConversationSummary,
    isOnline: Boolean,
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
                text = "#${summary.peerNodeId.take(8)} • ${if (isOnline) "Connected" else "Offline"}",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = if (isOnline) {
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
