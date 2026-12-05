package com.hoplink.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.hoplink.domain.model.HopLinkConstants
import com.hoplink.domain.model.NodeIdentity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    identity: NodeIdentity,
    onSaveDisplayName: (String) -> Unit
) {
    var editedName by rememberSaveable(identity.displayName) {
        mutableStateOf(identity.displayName)
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Settings") })
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            OutlinedTextField(
                value = editedName,
                onValueChange = { editedName = it },
                label = { Text("Display Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = { onSaveDisplayName(editedName) },
                enabled = editedName.isNotBlank() && editedName.trim() != identity.displayName
            ) {
                Text("Save Name")
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Node Identity & Protocol", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Node ID: ${identity.nodeId}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Nearby Service ID: ${HopLinkConstants.SERVICE_ID}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Default TTL: ${HopLinkConstants.DEFAULT_TTL} hops (Max ${HopLinkConstants.MAX_TTL})",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}
