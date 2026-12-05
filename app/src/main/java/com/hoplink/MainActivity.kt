package com.hoplink

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hoplink.ui.navigation.HopLinkNavHost
import com.hoplink.ui.theme.HopLinkTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as HopLinkApp
        val identityRepo = app.identityRepository
        val connectionManager = app.connectionManager
        val permissionManager = app.permissionManager
        val messageRepository = app.messageRepository
        val messagingEngine = app.messagingEngine

        setContent {
            val identity by identityRepo.identity.collectAsStateWithLifecycle()
            val connectionUiState by connectionManager.uiState.collectAsStateWithLifecycle()
            val conversations by messageRepository.conversations.collectAsStateWithLifecycle()
            val recentDiagnostics by messagingEngine.recentDiagnostics.collectAsStateWithLifecycle()

            HopLinkTheme {
                HopLinkNavHost(
                    identity = identity,
                    connectionUiState = connectionUiState,
                    conversations = conversations,
                    recentDiagnostics = recentDiagnostics,
                    messageRepository = messageRepository,
                    permissionManager = permissionManager,
                    onCompleteOnboarding = { name -> identityRepo.completeOnboarding(name) },
                    onUpdateDisplayName = { name -> identityRepo.updateDisplayName(name) },
                    onStartRadios = { connectionManager.startMeshRadios() },
                    onStopRadios = { connectionManager.stopMeshRadios() },
                    onRestartDiscovery = { connectionManager.restartDiscovery() },
                    onConnectEndpoint = { endpointId ->
                        connectionManager.requestConnectionToDiscoveredPeer(endpointId)
                    },
                    onAcceptConnection = { endpointId ->
                        connectionManager.acceptConnection(endpointId)
                    },
                    onRejectConnection = { endpointId ->
                        connectionManager.rejectConnection(endpointId)
                    },
                    onDisconnectPeer = { nodeId ->
                        connectionManager.disconnectPeer(nodeId)
                    },
                    onDismissError = { connectionManager.clearError() },
                    onSendMessage = { recipientNodeId, text ->
                        messagingEngine.sendMessage(recipientNodeId, text)
                    }
                )
            }
        }
    }
}
