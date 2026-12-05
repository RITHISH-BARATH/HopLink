package com.hoplink.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hoplink.domain.messaging.RoutingDiagnosticEvent
import com.hoplink.domain.messaging.StorageQueueSnapshot
import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.NodeIdentity
import com.hoplink.domain.routing.RoutingMetrics
import com.hoplink.network.AdvertisedEndpointCodec
import com.hoplink.network.ConnectionUiState
import com.hoplink.network.PermissionManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionStatusScreen(
    identity: NodeIdentity,
    uiState: ConnectionUiState,
    permissionManager: PermissionManager,
    isInternetGatewayOnline: Boolean,
    gatewayServerUrl: String,
    routingMetrics: RoutingMetrics,
    storageQueues: StorageQueueSnapshot,
    recentDiagnostics: List<RoutingDiagnosticEvent>,
    onRefreshGatewayStatus: () -> Unit,
    onRunMaintenanceNow: () -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var permSnapshot by remember { mutableStateOf(permissionManager.evaluate()) }
    var lastManualSweepText by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permSnapshot = permissionManager.evaluate()
                onRefreshGatewayStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val advertisedTag = AdvertisedEndpointCodec.encode(identity.displayName, identity.nodeId)
    val radio = uiState.radioStatus

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Mesh Status") })
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Local Node Identity", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Display Name: ${identity.displayName}", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "Advertised Tag: $advertisedTag",
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "Persistent Node ID: ${identity.nodeId}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "Service ID: ${HopLinkConstants.SERVICE_ID} (P2P_CLUSTER)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Internet Gateway Bridge", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (isInternetGatewayOnline) {
                            "Internet Gateway: Online (acting as service bridge)"
                        } else {
                            "Internet Gateway: Offline (relaying via Bluetooth/Wi-Fi mesh)"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isInternetGatewayOnline) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Endpoint: $gatewayServerUrl",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Multi-Hop Routing Counters", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Packets Relayed: ${routingMetrics.relayedCount}")
                    Text("Duplicates Suppressed: ${routingMetrics.droppedDuplicatesCount}")
                    Text("TTL Exhausted Drops: ${routingMetrics.ttlExhaustedCount}")
                    Text("Recipient / Gateway ACKs Generated: ${routingMetrics.ackGeneratedCount}")
                    Text("Verified ACKs Returned: ${routingMetrics.ackReturnedCount}")
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Local Storage & Store-and-Forward Queues", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Pending Outbound Messages (awaiting ACK): ${storageQueues.pendingOutboundCount}")
                    Text("Buffered Relay Queue (store-and-forward): ${storageQueues.bufferedRelayCount}")
                    Text("Active Seen Packet IDs (dedup cache): ${storageQueues.activeSeenIdsCount}")
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            onRunMaintenanceNow()
                            lastManualSweepText = "Retry & expiry cleanup executed."
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Run Retry / Cleanup Now")
                    }
                    lastManualSweepText?.let { feedback ->
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = feedback,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Nearby Radio & Permissions", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Permissions: ${if (permSnapshot.allGranted) "Granted" else "Missing (${permSnapshot.missingFriendlyNames.joinToString()})"}")
                    if (permSnapshot.locationToggleRequiredAndOff) {
                        Text(
                            text = "Location Switch: OFF (Required on Android 12 and lower)",
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Text("Advertising: ${if (radio.isAdvertising) "Active" else "Inactive"}")
                    Text("Discovering: ${if (radio.isDiscovering) "Active" else "Inactive"}")
                    Text("Connected Peers: ${radio.connectedPeerCount}")
                    Text("Linking / Handshaking Peers: ${radio.connectingPeerCount}")
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Status: ${radio.statusMessage}", style = MaterialTheme.typography.labelMedium)
                    radio.lastError?.let { err ->
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Last Error: $err",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Packet Activity (Payload-Redacted)",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    if (recentDiagnostics.isEmpty()) {
                        Text(
                            text = "No packets sent or received yet in this session.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    } else {
                        recentDiagnostics.take(20).forEach { event ->
                            Text(
                                text = "• ${event.summary}",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Security & Limitations", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "• Regular peer-to-peer chats stay 100% offline across Google Nearby Connections; only built-in service contacts (Police, Ambulance, Fire) upload to the configured internet gateway when an online peer is reached.\n" +
                            "• Nearby Connections encrypts direct peer-to-peer radio links, while HopLink does NOT implement application-level end-to-end encryption yet.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}
