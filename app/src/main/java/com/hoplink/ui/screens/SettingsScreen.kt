package com.hoplink.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.hoplink.data.local.DemoNeighborConfig
import com.hoplink.domain.messaging.MeshPeerEntry
import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.NodeIdentity
import com.hoplink.domain.model.PeerNode
import com.hoplink.domain.routing.AllowedPeersNeighborFilter

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    identity: NodeIdentity,
    demoConfig: DemoNeighborConfig,
    connectedPeers: List<PeerNode>,
    disconnectedPeers: List<PeerNode>,
    meshPeers: List<MeshPeerEntry>,
    onSaveDisplayName: (String) -> Unit,
    onUpdateDemoConfig: (Boolean, Set<String>, String?) -> Unit,
    onAnnouncePresence: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var editedName by rememberSaveable(identity.displayName) {
        mutableStateOf(identity.displayName)
    }
    var manualAllowedInput by rememberSaveable { mutableStateOf("") }
    var feedbackBanner by rememberSaveable { mutableStateOf<String?>(null) }

    // Combine known peers by persistent nodeId so checkboxes cover connected, disconnected, and mesh-announced peers
    val knownPeersByNodeId = linkedMapOf<String, String>()
    connectedPeers.forEach { knownPeersByNodeId[it.nodeId] = "${it.displayName} (Connected)" }
    disconnectedPeers.forEach {
        if (!knownPeersByNodeId.containsKey(it.nodeId)) {
            knownPeersByNodeId[it.nodeId] = "${it.displayName} (Disconnected)"
        }
    }
    meshPeers.forEach {
        if (!knownPeersByNodeId.containsKey(it.nodeId)) {
            knownPeersByNodeId[it.nodeId] = "${it.displayName} (Mesh hop=${it.hopCount})"
        }
    }

    val rolePresets = listOf(
        "Phone A (select B only)",
        "Phone B (select A & C)",
        "Phone C (select B & D)",
        "Phone D (select C only)"
    )

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Settings") })
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Profile & Node Identity", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = editedName,
                        onValueChange = { editedName = it },
                        label = { Text("Display Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = {
                                onSaveDisplayName(editedName)
                                feedbackBanner = "Display name saved."
                            },
                            enabled = editedName.isNotBlank() && editedName.trim() != identity.displayName
                        ) {
                            Text("Save Name")
                        }
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(identity.nodeId))
                                feedbackBanner = "Full Node ID copied to clipboard."
                            }
                        ) {
                            Text("Copy Full ID")
                        }
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString("#${identity.nodeId.take(8)}"))
                                feedbackBanner = "Short tag #${identity.nodeId.take(8)} copied."
                            }
                        ) {
                            Text("Copy #Tag")
                        }
                    }
                    feedbackBanner?.let { note ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = note,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Node ID: ${identity.nodeId}",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "Short Tag: #${identity.nodeId.take(8)} • Service ID: ${HopLinkConstants.SERVICE_ID}",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "Default TTL: ${HopLinkConstants.DEFAULT_TTL} hops (Max ${HopLinkConstants.MAX_TTL})",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "4-Phone Demo Neighbor Filter",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (demoConfig.enabled) {
                                    "ACTIVE — restricts real radio relaying to selected neighbors"
                                } else {
                                    "OFF — ALLOW_ALL (normal mesh mode)"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Switch(
                            checked = demoConfig.enabled,
                            onCheckedChange = { checked ->
                                onUpdateDemoConfig(
                                    checked,
                                    demoConfig.allowedIdentifiers,
                                    demoConfig.roleHint
                                )
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "When 4 phones sit on one table within Bluetooth range, enable this mode to restrict which immediate neighbors each phone may exchange packets with (e.g. A ↔ B ↔ C ↔ D) while still using 100% real Nearby Connections radio links.",
                        style = MaterialTheme.typography.bodyMedium
                    )

                    if (demoConfig.enabled) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Optional Linear Demo Role Tag (A ↔ B ↔ C ↔ D):",
                            style = MaterialTheme.typography.labelMedium
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            rolePresets.forEach { preset ->
                                FilterChip(
                                    selected = demoConfig.roleHint == preset,
                                    onClick = {
                                        val nextRole = if (demoConfig.roleHint == preset) null else preset
                                        onUpdateDemoConfig(
                                            demoConfig.enabled,
                                            demoConfig.allowedIdentifiers,
                                            nextRole
                                        )
                                    },
                                    label = { Text(preset) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Select Allowed Immediate Neighbors:",
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (knownPeersByNodeId.isEmpty()) {
                            Text(
                                text = "No peers connected yet — connect on the Nearby tab first, or add a neighbor's Node ID / 8-char prefix below.",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        } else {
                            knownPeersByNodeId.forEach { (peerId, label) ->
                                val isChecked = peerId in demoConfig.allowedIdentifiers
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = { checked ->
                                            val updated = if (checked) {
                                                demoConfig.allowedIdentifiers + peerId
                                            } else {
                                                demoConfig.allowedIdentifiers - peerId
                                            }
                                            onUpdateDemoConfig(
                                                demoConfig.enabled,
                                                updated,
                                                demoConfig.roleHint
                                            )
                                        }
                                    )
                                    Column {
                                        Text(label, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            text = "#${peerId.take(8)} ($peerId)",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = manualAllowedInput,
                                onValueChange = { manualAllowedInput = it },
                                label = { Text("Add Node ID or 8-char #tag") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            val cleanedToken = manualAllowedInput.trim().removePrefix("#")
                            Button(
                                onClick = {
                                    onUpdateDemoConfig(
                                        demoConfig.enabled,
                                        demoConfig.allowedIdentifiers + cleanedToken,
                                        demoConfig.roleHint
                                    )
                                    manualAllowedInput = ""
                                },
                                enabled = cleanedToken.length >= AllowedPeersNeighborFilter.MIN_PREFIX_MATCH_LENGTH
                            ) {
                                Text("Add")
                            }
                        }

                        if (demoConfig.allowedIdentifiers.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Active Allowed Identifiers (tap to remove):",
                                style = MaterialTheme.typography.labelMedium
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                demoConfig.allowedIdentifiers.forEach { token ->
                                    InputChip(
                                        selected = true,
                                        onClick = {
                                            onUpdateDemoConfig(
                                                demoConfig.enabled,
                                                demoConfig.allowedIdentifiers - token,
                                                demoConfig.roleHint
                                            )
                                        },
                                        label = { Text("#${token.take(12)}") }
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = {
                                onAnnouncePresence()
                                feedbackBanner = "Presence broadcast sent to allowed neighbors."
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Broadcast Presence Across Allowed Neighbors")
                        }
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("About HopLink", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "HopLink v0.1.0 • Native Android offline multi-hop messaging\n" +
                            "Transport: Google Nearby Connections (P2P_CLUSTER)\n" +
                            "Persistence: Local Room SQLite (hoplink.db, zero central server)",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}
