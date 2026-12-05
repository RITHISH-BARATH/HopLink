package com.hoplink.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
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
import com.hoplink.location.LocationPayloadParser
import com.hoplink.location.LocationProvider
import com.hoplink.location.LocationUnavailableException
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(
    peerNodeId: String,
    peerDisplayName: String,
    isPeerDirectlyConnected: Boolean,
    isInternetGatewayOnline: Boolean,
    meshPeerEntry: MeshPeerEntry?,
    messages: List<ChatMessage>,
    onSendMessage: (String) -> Unit,
    onDeleteMessages: (List<String>) -> Unit,
    onDeleteAllMessages: () -> Unit,
    onBack: () -> Unit
) {
    val selectedIds = remember(peerNodeId) { mutableStateListOf<String>() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var acquiringLocation by remember { mutableStateOf(false) }
    val locationProvider = remember(context) { LocationProvider(context) }
    fun acquireAndSendLocation() {
        scope.launch {
            acquiringLocation = true
            try {
                val fix = locationProvider.getCurrentOrCached()
                onSendMessage(LocationPayloadParser.encode(fix.latitude, fix.longitude, fix.isCached))
            } catch (error: LocationUnavailableException) {
                snackbarHostState.showSnackbar(error.message ?: "Unable to get a location fix.")
            } catch (_: SecurityException) {
                snackbarHostState.showSnackbar("Location permission is required to share your location.")
            } catch (_: Exception) {
                snackbarHostState.showSnackbar("Unable to get a location fix. Check Location settings and try again.")
            } finally {
                acquiringLocation = false
            }
        }
    }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.any { it }) acquireAndSendLocation()
        else scope.launch { snackbarHostState.showSnackbar("Location permission was denied.") }
    }
    var showDeleteAll by remember { mutableStateOf(false) }
    val inSelection = selectedIds.isNotEmpty()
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

    if (showDeleteAll) {
        AlertDialog(
            onDismissRequest = { showDeleteAll = false },
            title = { Text("Delete all messages in this chat?") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteAll = false
                    selectedIds.clear()
                    onDeleteAllMessages()
                }) { Text("Delete All") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAll = false }) { Text("Cancel") }
            }
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (inSelection) {
                TopAppBar(
                    title = { Text("${selectedIds.size} selected") },
                    navigationIcon = {
                        IconButton(onClick = { selectedIds.clear() }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear selection")
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            onDeleteMessages(selectedIds.toList())
                            selectedIds.clear()
                        }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete selected")
                        }
                    }
                )
            } else TopAppBar(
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
                },
                actions = {
                    if (messages.isNotEmpty()) {
                        IconButton(onClick = { showDeleteAll = true }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete all messages")
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.06f))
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
                        val selected = msg.packetId in selectedIds
                        ChatMessageBubble(
                            message = msg,
                            selected = selected,
                            onClick = {
                                if (inSelection) {
                                    if (selected) selectedIds.remove(msg.packetId) else selectedIds.add(msg.packetId)
                                }
                            },
                            onLongClick = { if (!selected) selectedIds.add(msg.packetId) }
                        )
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
                TextField(
                    value = draftMessage,
                    onValueChange = { draftMessage = it },
                    placeholder = { Text("Message $resolvedTitle...") },
                    maxLines = 4,
                    isError = exceedsMaxBytes,
                    shape = RoundedCornerShape(24.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        errorIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent
                    ),
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(
                    onClick = {
                        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        if (fine || coarse) acquireAndSendLocation()
                        else locationPermissionLauncher.launch(arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        ))
                    },
                    enabled = !acquiringLocation,
                    modifier = Modifier.size(48.dp)
                ) {
                    if (acquiringLocation) CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Filled.LocationOn, contentDescription = "Send current location")
                }
                Spacer(modifier = Modifier.width(2.dp))
                FilledIconButton(
                    onClick = {
                        val trimmed = draftMessage.trim()
                        if (trimmed.isNotEmpty()) {
                            onSendMessage(trimmed)
                            draftMessage = ""
                        }
                    },
                    enabled = draftMessage.isNotBlank() && !exceedsMaxBytes,
                    shape = CircleShape,
                    modifier = Modifier.size(52.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatMessageBubble(
    message: ChatMessage,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val context = LocalContext.current
    val outgoing = message.isOutgoing
    val containerColor = if (outgoing) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
    } else {
        MaterialTheme.colorScheme.surface
    }
    val contentColor = MaterialTheme.colorScheme.onSurface
    val alignment = if (outgoing) Alignment.CenterEnd else Alignment.CenterStart
    val shape = if (outgoing) {
        RoundedCornerShape(topStart = 16.dp, topEnd = 4.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
    } else {
        RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.Transparent
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 2.dp),
        contentAlignment = alignment
    ) {
        Surface(
            color = containerColor,
            contentColor = contentColor,
            shape = shape,
            shadowElevation = if (outgoing) 0.dp else 1.dp,
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Column(modifier = Modifier.padding(start = 12.dp, end = 10.dp, top = 8.dp, bottom = 5.dp)) {
                val location = LocationPayloadParser.parse(message.text)
                if (location == null) {
                    Text(text = message.text, style = MaterialTheme.typography.bodyMedium)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("📍 Shared location${if (location.isCached) " (cached)" else ""}", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${"%.6f".format(Locale.US, location.latitude)}, ${"%.6f".format(Locale.US, location.longitude)}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace
                        )
                        FilledTonalButton(onClick = {
                            val mapUri = Uri.parse("geo:0,0?q=${location.latitude},${location.longitude}(HopLink%20Location)")
                            context.startActivity(Intent(Intent.ACTION_VIEW, mapUri))
                        }) { Text("Open in Maps") }
                    }
                }
                Row(
                    modifier = Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (message.hopCount > 0) {
                        Text(
                            text = "${message.hopCount} hop",
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = contentColor.copy(alpha = 0.45f),
                            maxLines = 1,
                            overflow = TextOverflow.Clip
                        )
                    }
                    Text(
                        text = "${message.packetId.take(8)} • ttl ${message.ttl}",
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        color = contentColor.copy(alpha = 0.42f),
                        maxLines = 1
                    )
                    Text(
                        text = formatExactTime(message.createdAtMs),
                        fontSize = 10.sp,
                        color = contentColor.copy(alpha = 0.6f)
                    )
                    if (outgoing) {
                        val (label, color) = when (message.status) {
                            MessageStatus.DELIVERED ->
                                "✓✓" to MaterialTheme.colorScheme.primary
                            MessageStatus.FAILED, MessageStatus.EXPIRED ->
                                "!" to MaterialTheme.colorScheme.error
                            MessageStatus.SENDING ->
                                "🕓" to contentColor.copy(alpha = 0.6f)
                            else -> "✓" to contentColor.copy(alpha = 0.6f)
                        }
                        Text(text = label, fontSize = 11.sp, color = color)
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
