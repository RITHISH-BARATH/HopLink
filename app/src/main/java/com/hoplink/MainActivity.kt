package com.hoplink

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hoplink.ui.navigation.HopLinkNavHost
import com.hoplink.ui.theme.HopLinkTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as HopLinkApp
        val identityRepo = app.identityRepository
        val demoConfigStore = app.demoNeighborConfigStore
        val connectionManager = app.connectionManager
        val permissionManager = app.permissionManager
        val messageRepository = app.messageRepository
        val messagingEngine = app.messagingEngine

        setContent {
            val identity by identityRepo.identity.collectAsStateWithLifecycle()
            val demoConfig by demoConfigStore.config.collectAsStateWithLifecycle()
            val connectionUiState by connectionManager.uiState.collectAsStateWithLifecycle()
            val conversations by messageRepository.conversations.collectAsStateWithLifecycle()
            val meshPeers by messagingEngine.meshPeers.collectAsStateWithLifecycle()
            val routingMetrics by messagingEngine.routingMetrics.collectAsStateWithLifecycle()
            val storageQueues by messagingEngine.storageQueues.collectAsStateWithLifecycle()
            val recentDiagnostics by messagingEngine.recentDiagnostics.collectAsStateWithLifecycle()

            val activeFilter = remember(demoConfig) {
                demoConfigStore.buildFilter(demoConfig)
            }

            HopLinkTheme {
                HopLinkNavHost(
                    identity = identity,
                    connectionUiState = connectionUiState,
                    conversations = conversations,
                    meshPeers = meshPeers,
                    routingMetrics = routingMetrics,
                    storageQueues = storageQueues,
                    demoConfig = demoConfig,
                    neighborFilter = activeFilter,
                    recentDiagnostics = recentDiagnostics,
                    messageRepository = messageRepository,
                    permissionManager = permissionManager,
                    onCompleteOnboarding = { name -> identityRepo.completeOnboarding(name) },
                    onUpdateDisplayName = { name ->
                        identityRepo.updateDisplayName(name)
                        messagingEngine.announcePresence(name)
                    },
                    onUpdateDemoConfig = { enabled, allowedIds, roleHint ->
                        app.updateDemoNeighborConfig(enabled, allowedIds, roleHint)
                    },
                    onAnnouncePresence = { messagingEngine.announcePresence() },
                    onRunMaintenanceNow = { messagingEngine.runMaintenanceTick() },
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
