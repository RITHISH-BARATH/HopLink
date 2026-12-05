package com.hoplink.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hoplink.network.PendingConnectionApproval

@Composable
fun ConnectionApprovalDialog(
    approval: PendingConnectionApproval,
    onAccept: (String) -> Unit,
    onReject: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = { /* Require explicit Accept or Reject */ },
        title = {
            Text(
                text = if (approval.isIncoming) {
                    "Incoming Peer Request"
                } else {
                    "Confirm Peer Connection"
                }
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Peer: ${approval.advertisedName}",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "Verify that this 4-digit authentication code matches on BOTH phones before accepting:",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp, horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = approval.authenticationDigits.ifBlank { "----" },
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 28.sp,
                            color = MaterialTheme.colorScheme.primary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                if (approval.acceptedLocally) {
                    Text(
                        text = "Accepted on this phone — waiting for ${approval.displayName} to accept...",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onAccept(approval.endpointId) },
                enabled = !approval.acceptedLocally
            ) {
                Text(if (approval.acceptedLocally) "Waiting..." else "Accept")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = { onReject(approval.endpointId) }) {
                Text(if (approval.acceptedLocally) "Cancel" else "Reject")
            }
        }
    )
}
