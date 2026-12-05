package com.hoplink

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hoplink.ui.navigation.HopLinkNavHost
import com.hoplink.ui.theme.HopLinkTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as HopLinkApp
        val identityRepo = app.identityRepository
        val gatewayConfigStore = app.gatewayConfigStore
        val internetGatewayPort = app.internetGatewayPort
        val connectionManager = app.connectionManager
        val permissionManager = app.permissionManager
        val messageRepository = app.messageRepository
        val messagingEngine = app.messagingEngine

        setContent {
            val identity by identityRepo.identity.collectAsStateWithLifecycle()
            val gatewayServerUrl by gatewayConfigStore.serverUrl.collectAsStateWithLifecycle()
            val isGatewayOnline by internetGatewayPort.onlineState.collectAsStateWithLifecycle()
            val connectionUiState by connectionManager.uiState.collectAsStateWithLifecycle()
            val conversations by messageRepository.conversations.collectAsStateWithLifecycle()
            val meshPeers by messagingEngine.meshPeers.collectAsStateWithLifecycle()
            val routingMetrics by messagingEngine.routingMetrics.collectAsStateWithLifecycle()
            val storageQueues by messagingEngine.storageQueues.collectAsStateWithLifecycle()
            val recentDiagnostics by messagingEngine.recentDiagnostics.collectAsStateWithLifecycle()

            val lifecycleOwner = LocalLifecycleOwner.current
            var permissionsGranted by remember {
                mutableStateOf(permissionManager.hasAllRequiredPermissions())
            }
            var autoPromptedOnce by rememberSaveable { mutableStateOf(false) }

            val permissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions()
            ) {
                permissionsGranted = permissionManager.hasAllRequiredPermissions()
                if (permissionsGranted) {
                    connectionManager.ensureAutoMeshRunning()
                }
            }

            LaunchedEffect(identity.onboardingCompleted, permissionsGranted) {
                if (identity.onboardingCompleted) {
                    if (permissionsGranted) {
                        connectionManager.ensureAutoMeshRunning()
                    } else if (!autoPromptedOnce) {
                        autoPromptedOnce = true
                        permissionLauncher.launch(permissionManager.permissionsToRequest())
                    }
                }
            }

            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        permissionsGranted = permissionManager.hasAllRequiredPermissions()
                        internetGatewayPort.refreshOnlineState()
                        if (permissionsGranted) {
                            connectionManager.ensureAutoMeshRunning()
                        }
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            HopLinkTheme {
                HopLinkNavHost(
                    identity = identity,
                    connectionUiState = connectionUiState,
                    conversations = conversations,
                    meshPeers = meshPeers,
                    isInternetGatewayOnline = isGatewayOnline,
                    gatewayServerUrl = gatewayServerUrl,
                    routingMetrics = routingMetrics,
                    storageQueues = storageQueues,
                    recentDiagnostics = recentDiagnostics,
                    messageRepository = messageRepository,
                    permissionManager = permissionManager,
                    permissionsGranted = permissionsGranted,
                    onRequestPermissions = {
                        permissionLauncher.launch(permissionManager.permissionsToRequest())
                    },
                    onCompleteOnboarding = { name ->
                        identityRepo.completeOnboarding(name)
                    },
                    onUpdateDisplayName = { name ->
                        identityRepo.updateDisplayName(name)
                        messagingEngine.announcePresence(name)
                    },
                    onSaveGatewayUrl = { newUrl ->
                        gatewayConfigStore.updateServerUrl(newUrl)
                    },
                    onResetGatewayUrl = {
                        gatewayConfigStore.resetToDefault()
                    },
                    onRefreshGatewayStatus = {
                        internetGatewayPort.refreshOnlineState()
                    },
                    onPermissionsGranted = {
                        permissionsGranted = permissionManager.hasAllRequiredPermissions()
                        connectionManager.ensureAutoMeshRunning()
                    },
                    onRefreshScan = { connectionManager.refreshDiscovery() },
                    onRunMaintenanceNow = {
                        internetGatewayPort.refreshOnlineState()
                        connectionManager.ensureAutoMeshRunning()
                        messagingEngine.runMaintenanceTick()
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
