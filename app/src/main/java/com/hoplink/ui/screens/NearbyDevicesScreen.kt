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
import com.hoplink.data.local.DemoNeighborConfig
import com.hoplink.domain.model.PeerNode
import com.hoplink.domain.routing.NeighborFilter
import com.hoplink.network.ConnectionUiState
import com.hoplink.network.DiscoveredPeerUi
import com.hoplink.network.PermissionManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NearbyDevicesScreen(
    localNodeId: String,
    uiState: ConnectionUiState,
    demoConfig: DemoNeighborConfig,
    neighborFilter: NeighborFilter,
    permissionManager: PermissionManager,
    onStartRadios: () -> Unit,
    onStopRadios: () -> Unit,
    onRestartDiscovery: () -> Unit,
    onConnectEndpoint: (String) -> Unit,
    onDisconnectPeer: (String) -> Unit,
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
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionSnapshot = permissionManager.evaluate()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val radiosActive = uiState.radioStatus.isAdvertising || uiState.radioStatus.isDiscovering

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Nearby Devices") })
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
                                text = "Demo Neighbor Filter Active",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Radio links remain real, but packets only exchange with your ${demoConfig.allowedIdentifiers.size} selected neighbor(s) in Settings.",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }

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
                                text = "HopLink needs local Bluetooth / Wi-Fi permissions (${permissionSnapshot.missingFriendlyNames.joinToString()}) to discover and connect to nearby phones without internet.",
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
                            text = "Offline Radio Controls (P2P_CLUSTER)",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Advertising: ${if (uiState.radioStatus.isAdvertising) "Active" else "Off"} • " +
                                "Discovering: ${if (uiState.radioStatus.isDiscovering) "Active" else "Off"}",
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

                        Spacer(modifier = Modifier.height(12.dp))
                        if (!radiosActive) {
                            Button(
                                onClick = {
                                    permissionSnapshot = permissionManager.evaluate()
                                    onStartRadios()
                                },
                                enabled = permissionSnapshot.allGranted,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Start Advertising & Discovery")
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onRestartDiscovery,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Restart Scan")
                                }
                                OutlinedButton(
                                    onClick = onStopRadios,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Stop Radios")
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
                        text = if (uiState.radioStatus.awaitingHandshakeCount > 0) {
                            "Verifying peer nodeId handshake (${uiState.radioStatus.awaitingHandshakeCount})..."
                        } else {
                            "No verified peers connected yet."
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                items(
                    items = uiState.connectedPeers,
                    key = { peer -> "connected-${peer.nodeId}" }
                ) { peer ->
                    val allowedByFilter = neighborFilter.canCommunicate(localNodeId, peer.nodeId)
                    ConnectedPeerCard(
                        peer = peer,
                        allowedByDemoFilter = allowedByFilter,
                        onOpenChat = { onOpenChat(peer.nodeId) },
                        onDisconnect = { onDisconnectPeer(peer.nodeId) }
                    )
                }
            }

            item {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Discovered Nearby (${uiState.discoveredEndpoints.size})",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "Tip: To avoid collisions, tap Connect on only ONE of the two phones.",
                    style = MaterialTheme.typography.labelMedium
                )
            }

            if (uiState.discoveredEndpoints.isEmpty()) {
                item {
                    Text(
                        text = if (uiState.radioStatus.isDiscovering) {
                            "Scanning for nearby phones running HopLink..."
                        } else {
                            "Start Advertising & Discovery on two phones to find peers."
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                items(
                    items = uiState.discoveredEndpoints,
                    key = { item -> "disc-${item.endpointId}" }
                ) { endpoint ->
                    DiscoveredPeerCard(
                        peer = endpoint,
                        onConnect = { onConnectEndpoint(endpoint.endpointId) }
                    )
                }
            }

            if (uiState.disconnectedPeers.isNotEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Previously Connected (${uiState.disconnectedPeers.size})",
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
                                text = "Status: Disconnected (nodeId preserved for reconnection)",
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
    allowedByDemoFilter: Boolean,
    onOpenChat: () -> Unit,
    onDisconnect: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = peer.displayName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Verified Node ID: ${peer.nodeId}",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            if (!allowedByDemoFilter) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Direct packets blocked by Demo Neighbor Filter (multi-hop only)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpenChat) {
                    Text("Open Chat")
                }
                OutlinedButton(onClick = onDisconnect) {
                    Text("Disconnect")
                }
            }
        }
    }
}

@Composable
private fun DiscoveredPeerCard(
    peer: DiscoveredPeerUi,
    onConnect: () -> Unit
) {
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
                    text = buildString {
                        append("Advertised: ${peer.advertisedName}")
                        append(" • ep:${peer.endpointId}")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = onConnect,
                enabled = !peer.requestInFlight
            ) {
                Text(if (peer.requestInFlight) "Requesting..." else "Connect")
            }
        }
    }
}
