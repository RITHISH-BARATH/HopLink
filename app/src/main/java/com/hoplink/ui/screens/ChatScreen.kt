package com.hoplink.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hoplink.domain.messaging.ChatMessage
import com.hoplink.domain.messaging.MeshPeerEntry
import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.MessageStatus
import com.hoplink.domain.model.ServiceContacts
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    peerNodeId: String,
    peerDisplayName: String,
    isPeerDirectlyConnected: Boolean,
    isInternetGatewayOnline: Boolean,
    meshPeerEntry: MeshPeerEntry?,
    messages: List<ChatMessage>,
    onSendMessage: (String) -> Unit,
    onBack: () -> Unit
) {
    var draftMessage by rememberSaveable(peerNodeId) { mutableStateOf("") }
    val listState = rememberLazyListState()

    val isServiceContact = ServiceContacts.isServiceNodeId(peerNodeId)
    val resolvedTitle = ServiceContacts.displayNameFor(peerNodeId) ?: peerDisplayName

    val draftBytes = draftMessage.encodeToByteArray().size
    val exceedsMaxBytes = draftBytes > HopLinkConstants.MAX_PAYLOAD_BYTES

    val routeSubtitle = when {
        isServiceContact && isInternetGatewayOnline ->
            "Service • Direct internet gateway active"
        isServiceContact ->
            "Service • Routes across offline mesh to internet gateway"
        isPeerDirectlyConnected ->
            "#${peerNodeId.take(8)} • Direct peer (1 link)"
        meshPeerEntry != null && meshPeerEntry.hopCount >= 1 ->
            "#${peerNodeId.take(8)} • Multi-hop (${meshPeerEntry.hopCount} relay hop(s) / ${meshPeerEntry.linkCount} links)"
        else ->
            "#${peerNodeId.take(8)} • Store & forward / mesh relay"
    }
    val isReachableNow = isServiceContact || isPeerDirectlyConnected || meshPeerEntry != null

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(resolvedTitle, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = routeSubtitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isReachableNow) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            if (isServiceContact) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                ) {
                    Text(
                        text = if (isInternetGatewayOnline) {
                            "Internet available on this phone — messages upload directly to the $resolvedTitle gateway."
                        } else {
                            "Offline mode — messages hop across nearby HopLink phones until an online gateway uploads them and returns an ACK."
                        },
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            } else if (!isPeerDirectlyConnected) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                ) {
                    Text(
                        text = if (meshPeerEntry != null && meshPeerEntry.hopCount >= 1) {
                            "Multi-hop path active via #${meshPeerEntry.viaPeerNodeId.take(8)} (${meshPeerEntry.hopCount} relay hop(s))."
                        } else {
                            "Peer not directly connected — messages will queue offline (Sending) and forward automatically when a path connects."
                        },
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            if (messages.isEmpty()) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "No messages yet",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (isServiceContact) {
                            "Tap 'Send Help' for one-tap assistance or type a custom message to $resolvedTitle below."
                        } else {
                            "Send an offline text message below. Status updates to Delivered ✓ only after a genuine recipient ACK returns."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(
                        items = messages,
                        key = { msg -> msg.packetId }
                    ) { msg ->
                        ChatMessageBubble(message = msg)
                    }
                }
            }

            if (exceedsMaxBytes) {
                Text(
                    text = "Message exceeds ${HopLinkConstants.MAX_PAYLOAD_BYTES} byte limit ($draftBytes bytes)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }

            if (isServiceContact) {
                FilledTonalButton(
                    onClick = { onSendMessage(ServiceContacts.QUICK_HELP_TEXT) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                ) {
                    Text("Send Help (\"${ServiceContacts.QUICK_HELP_TEXT}\")")
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                OutlinedTextField(
                    value = draftMessage,
                    onValueChange = { draftMessage = it },
                    placeholder = { Text("Message $resolvedTitle...") },
                    maxLines = 4,
                    isError = exceedsMaxBytes,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        val trimmed = draftMessage.trim()
                        if (trimmed.isNotEmpty()) {
                            onSendMessage(trimmed)
                            draftMessage = ""
                        }
                    },
                    enabled = draftMessage.isNotBlank() && !exceedsMaxBytes
                ) {
                    Text("Send")
                }
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(message: ChatMessage) {
    val containerColor = if (message.isOutgoing) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (message.isOutgoing) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    val alignment = if (message.isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    val shape = if (message.isOutgoing) {
        RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = 14.dp, bottomEnd = 4.dp)
    } else {
        RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = 4.dp, bottomEnd = 14.dp)
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = alignment
    ) {
        Surface(
            color = containerColor,
            contentColor = contentColor,
            shape = shape,
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = buildString {
                        append("id:${message.packetId.take(8)}")
                        append(" • hop:${message.hopCount}")
                        append(" • ttl:${message.ttl}")
                        message.ackHopCount?.let { ackHops ->
                            append(" • ackHop:$ackHops")
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = formatExactTime(message.createdAtMs),
                        style = MaterialTheme.typography.labelMedium
                    )
                    if (message.isOutgoing) {
                        val statusColor = when (message.status) {
                            MessageStatus.DELIVERED -> MaterialTheme.colorScheme.primary
                            MessageStatus.FAILED, MessageStatus.EXPIRED -> MaterialTheme.colorScheme.error
                            else -> contentColor
                        }
                        Text(
                            text = statusBadgeLabel(message.status),
                            style = MaterialTheme.typography.labelMedium,
                            color = statusColor
                        )
                    }
                }
            }
        }
    }
}

private fun formatExactTime(timestampMs: Long): String {
    val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    return formatter.format(Date(timestampMs))
}
