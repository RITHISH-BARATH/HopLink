package com.hoplink.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.hoplink.data.local.GatewayConfigStore
import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.NodeIdentity
import com.hoplink.domain.model.ServiceContacts

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    identity: NodeIdentity,
    gatewayServerUrl: String,
    onSaveDisplayName: (String) -> Unit,
    onSaveGatewayUrl: (String) -> Boolean,
    onResetGatewayUrl: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var editedName by rememberSaveable(identity.displayName) {
        mutableStateOf(identity.displayName)
    }
    var editedGatewayUrl by rememberSaveable(gatewayServerUrl) {
        mutableStateOf(gatewayServerUrl)
    }
    var feedbackBanner by rememberSaveable { mutableStateOf<String?>(null) }
    var gatewayFeedback by rememberSaveable { mutableStateOf<String?>(null) }

    val urlIsValid = GatewayConfigStore.isValidHttpUrl(editedGatewayUrl)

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
                        text = "Default Hop Budget (TTL): ${HopLinkConstants.DEFAULT_TTL} hops (Max ${HopLinkConstants.MAX_TTL})",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Internet Gateway Server", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Used when an online HopLink phone bridges messages sent to Police, Ambulance, or Fire. Regular peer-to-peer chats always remain offline.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = editedGatewayUrl,
                        onValueChange = {
                            editedGatewayUrl = it
                            gatewayFeedback = null
                        },
                        label = { Text("Gateway Server URL") },
                        placeholder = { Text(ServiceContacts.DEFAULT_GATEWAY_URL) },
                        isError = editedGatewayUrl.isNotBlank() && !urlIsValid,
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
                                val saved = onSaveGatewayUrl(editedGatewayUrl)
                                gatewayFeedback = if (saved) {
                                    "Gateway URL saved."
                                } else {
                                    "Enter a valid http:// or https:// URL."
                                }
                            },
                            enabled = urlIsValid && editedGatewayUrl.trim() != gatewayServerUrl
                        ) {
                            Text("Save URL")
                        }
                        OutlinedButton(
                            onClick = {
                                onResetGatewayUrl()
                                editedGatewayUrl = ServiceContacts.DEFAULT_GATEWAY_URL
                                gatewayFeedback = "Reset to default URL."
                            },
                            enabled = gatewayServerUrl != ServiceContacts.DEFAULT_GATEWAY_URL
                        ) {
                            Text("Reset Default")
                        }
                    }
                    gatewayFeedback?.let { msg ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Automatic Mesh Networking", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "• Radios start automatically once Nearby permissions are granted.\n" +
                            "• Nearby HopLink phones connect automatically using collision-free nodeId tie-breaking.\n" +
                            "• Multi-hop presence announcements refresh automatically on link setup and every 30 seconds.\n" +
                            "• Unreachable messages queue locally in Room SQLite and forward automatically when paths appear.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("About HopLink", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "HopLink v0.2.0 • Native Android offline multi-hop & service-gateway messaging\n" +
                            "Transport: Google Nearby Connections (P2P_CLUSTER) + HTTPS Service Bridge\n" +
                            "Persistence: Local Room SQLite (hoplink.db)",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}
