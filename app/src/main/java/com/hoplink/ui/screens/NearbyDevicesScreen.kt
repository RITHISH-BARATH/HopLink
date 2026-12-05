package com.hoplink.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hoplink.domain.messaging.MeshPeerEntry
import com.hoplink.domain.model.PeerNode
import com.hoplink.network.ConnectionUiState
import com.hoplink.network.DiscoveredPeerUi
import com.hoplink.network.PermissionManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NearbyDevicesScreen(
    uiState: ConnectionUiState,
    meshPeers: List<MeshPeerEntry>,
    permissionManager: PermissionManager,
    onPermissionsGranted: () -> Unit,
    onRefreshScan: () -> Unit,
    onOpenChat: (String) -> Unit,
    onDismissError: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var permissionSnapshot by remember { mutableStateOf(permissionManager.evaluate()) }
    var askedAtLeastOnce by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        askedAtLeastOnce = true
        permissionSnapshot = permissionManager.evaluate()
        if (permissionSnapshot.allGranted) {
            onPermissionsGranted()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionSnapshot = permissionManager.evaluate()
                if (permissionSnapshot.allGranted) {
                    onPermissionsGranted()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val directIds = uiState.connectedPeers.map { it.nodeId }.toSet()
    val multiHopPeers = meshPeers.filter { it.nodeId !in directIds && it.hopCount >= 1 }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Nearby Mesh") },
                actions = {
                    if (permissionSnapshot.allGranted) {
                        TextButton(onClick = onRefreshScan) {
                            Text("Refresh")
                        }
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
            if (!permissionSnapshot.allGranted) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        )
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "Nearby Permissions Required",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Grant ${permissionSnapshot.missingFriendlyNames.joinToString()} so HopLink can automatically discover and connect to nearby phones without internet.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        permissionLauncher.launch(permissionManager.permissionsToRequest())
                                    }
                                ) {
                                    Text("Grant Permissions")
                                }
                                if (askedAtLeastOnce) {
                                    OutlinedButton(
                                        onClick = {
                                            val intent = Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                Uri.fromParts("package", context.packageName, null)
                                            )
                                            context.startActivity(intent)
                                        }
                                    ) {
                                        Text("App Settings")
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (permissionSnapshot.locationToggleRequiredAndOff) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        )
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "Turn On System Location Switch",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = permissionSnapshot.summaryMessage,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = {
                                    context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                                }
                            ) {
                                Text("Open Location Settings")
                            }
                        }
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Automatic Offline Mesh",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Advertising: ${if (uiState.radioStatus.isAdvertising) "Active" else "Starting"} • " +
                                "Discovering: ${if (uiState.radioStatus.isDiscovering) "Active" else "Starting"}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = uiState.radioStatus.statusMessage,
                            style = MaterialTheme.typography.labelMedium
                        )

                        uiState.radioStatus.lastError?.let { errorMsg ->
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = errorMsg,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = onDismissError) {
                                    Text("Dismiss")
                                }
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Connected Peers (${uiState.connectedPeers.size})",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            if (uiState.connectedPeers.isEmpty()) {
                item {
                    Text(
                        text = if (uiState.radioStatus.connectingPeerCount > 0) {
                            "Automatically linking with nearby HopLink node (${uiState.radioStatus.connectingPeerCount})..."
                        } else {
                            "Scanning automatically — nearby HopLink phones will connect on their own."
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                items(
                    items = uiState.connectedPeers,
                    key = { peer -> "connected-${peer.nodeId}" }
                ) { peer ->
                    ConnectedPeerCard(
                        peer = peer,
                        onOpenChat = { onOpenChat(peer.nodeId) }
                    )
                }
            }

            if (multiHopPeers.isNotEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Multi-Hop Mesh Nodes (${multiHopPeers.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                items(
                    items = multiHopPeers,
                    key = { entry -> "mesh-${entry.nodeId}" }
                ) { entry ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.displayName, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "#${entry.nodeId.take(8)} • ${entry.hopCount} relay hop(s) (${entry.linkCount} links)",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(onClick = { onOpenChat(entry.nodeId) }) {
                                Text("Chat")
                            }
                        }
                    }
                }
            }

            if (uiState.discoveredEndpoints.isNotEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Discovered & Linking (${uiState.discoveredEndpoints.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                items(
                    items = uiState.discoveredEndpoints,
                    key = { item -> "disc-${item.endpointId}" }
                ) { endpoint ->
                    DiscoveredPeerCard(peer = endpoint)
                }
            }

            if (uiState.disconnectedPeers.isNotEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Recently Seen (${uiState.disconnectedPeers.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                items(
                    items = uiState.disconnectedPeers,
                    key = { peer -> "hist-${peer.nodeId}" }
                ) { peer ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(peer.displayName, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Node ID: ${peer.nodeId}",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "Out of direct range — will reconnect automatically",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectedPeerCard(
    peer: PeerNode,
    onOpenChat: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = peer.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Node: #${peer.nodeId.take(8)} • Connected",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(onClick = onOpenChat) {
                Text("Chat")
            }
        }
    }
}

@Composable
private fun DiscoveredPeerCard(peer: DiscoveredPeerUi) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(peer.displayName, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "${peer.advertisedName} • ${peer.connectionPhase}",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
