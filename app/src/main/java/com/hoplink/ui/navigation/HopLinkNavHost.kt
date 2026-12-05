package com.hoplink.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.hoplink.data.local.DemoNeighborConfig
import com.hoplink.domain.messaging.ConversationSummary
import com.hoplink.domain.messaging.MeshPeerEntry
import com.hoplink.domain.messaging.MessageRepository
import com.hoplink.domain.messaging.RoutingDiagnosticEvent
import com.hoplink.domain.messaging.StorageQueueSnapshot
import com.hoplink.domain.model.NodeIdentity
import com.hoplink.domain.routing.NeighborFilter
import com.hoplink.domain.routing.RoutingMetrics
import com.hoplink.network.ConnectionUiState
import com.hoplink.network.PermissionManager
import com.hoplink.ui.components.ConnectionApprovalDialog
import com.hoplink.ui.screens.ChatScreen
import com.hoplink.ui.screens.ConnectionStatusScreen
import com.hoplink.ui.screens.HomeScreen
import com.hoplink.ui.screens.NearbyDevicesScreen
import com.hoplink.ui.screens.OnboardingScreen
import com.hoplink.ui.screens.SettingsScreen

@Composable
fun HopLinkNavHost(
    identity: NodeIdentity,
    connectionUiState: ConnectionUiState,
    conversations: List<ConversationSummary>,
    meshPeers: List<MeshPeerEntry>,
    routingMetrics: RoutingMetrics,
    storageQueues: StorageQueueSnapshot,
    demoConfig: DemoNeighborConfig,
    neighborFilter: NeighborFilter,
    recentDiagnostics: List<RoutingDiagnosticEvent>,
    messageRepository: MessageRepository,
    permissionManager: PermissionManager,
    onCompleteOnboarding: (String) -> Unit,
    onUpdateDisplayName: (String) -> Unit,
    onUpdateDemoConfig: (Boolean, Set<String>, String?) -> Unit,
    onAnnouncePresence: () -> Unit,
    onRunMaintenanceNow: () -> Unit,
    onStartRadios: () -> Unit,
    onStopRadios: () -> Unit,
    onRestartDiscovery: () -> Unit,
    onConnectEndpoint: (String) -> Unit,
    onAcceptConnection: (String) -> Unit,
    onRejectConnection: (String) -> Unit,
    onDisconnectPeer: (String) -> Unit,
    onDismissError: () -> Unit,
    onSendMessage: (String, String) -> Unit
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val showBottomBar = TopLevelTab.entries.any { it.route == currentRoute }
    val startDestination = if (identity.onboardingCompleted) {
        HopLinkRoutes.HOME
    } else {
        HopLinkRoutes.ONBOARDING
    }

    connectionUiState.pendingApprovals.firstOrNull()?.let { pending ->
        ConnectionApprovalDialog(
            approval = pending,
            onAccept = onAcceptConnection,
            onReject = onRejectConnection
        )
    }

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    TopLevelTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(HopLinkRoutes.ONBOARDING) {
                OnboardingScreen(
                    identity = identity,
                    onContinue = { chosenName ->
                        onCompleteOnboarding(chosenName)
                        navController.navigate(HopLinkRoutes.HOME) {
                            popUpTo(HopLinkRoutes.ONBOARDING) { inclusive = true }
                        }
                    }
                )
            }

            composable(HopLinkRoutes.HOME) {
                HomeScreen(
                    identity = identity,
                    conversations = conversations,
                    connectedPeers = connectionUiState.connectedPeers,
                    meshPeers = meshPeers,
                    demoConfig = demoConfig,
                    neighborFilter = neighborFilter,
                    onOpenChat = { peerNodeId ->
                        navController.navigate(HopLinkRoutes.chatRoute(peerNodeId))
                    },
                    onOpenNearby = {
                        navController.navigate(HopLinkRoutes.NEARBY) {
                            popUpTo(navController.graph.findStartDestination().id) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onAnnouncePresence = onAnnouncePresence
                )
            }

            composable(HopLinkRoutes.NEARBY) {
                NearbyDevicesScreen(
                    localNodeId = identity.nodeId,
                    uiState = connectionUiState,
                    demoConfig = demoConfig,
                    neighborFilter = neighborFilter,
                    permissionManager = permissionManager,
                    onStartRadios = onStartRadios,
                    onStopRadios = onStopRadios,
                    onRestartDiscovery = onRestartDiscovery,
                    onConnectEndpoint = onConnectEndpoint,
                    onDisconnectPeer = onDisconnectPeer,
                    onOpenChat = { peerNodeId ->
                        navController.navigate(HopLinkRoutes.chatRoute(peerNodeId))
                    },
                    onDismissError = onDismissError
                )
            }

            composable(HopLinkRoutes.STATUS) {
                ConnectionStatusScreen(
                    identity = identity,
                    uiState = connectionUiState,
                    permissionManager = permissionManager,
                    routingMetrics = routingMetrics,
                    storageQueues = storageQueues,
                    demoConfig = demoConfig,
                    recentDiagnostics = recentDiagnostics,
                    onRunMaintenanceNow = onRunMaintenanceNow
                )
            }

            composable(HopLinkRoutes.SETTINGS) {
                SettingsScreen(
                    identity = identity,
                    demoConfig = demoConfig,
                    connectedPeers = connectionUiState.connectedPeers,
                    disconnectedPeers = connectionUiState.disconnectedPeers,
                    meshPeers = meshPeers,
                    onSaveDisplayName = onUpdateDisplayName,
                    onUpdateDemoConfig = onUpdateDemoConfig,
                    onAnnouncePresence = onAnnouncePresence
                )
            }

            composable(
                route = HopLinkRoutes.CHAT,
                arguments = listOf(navArgument("peerNodeId") { type = NavType.StringType })
            ) { backStackEntry ->
                val peerNodeId = backStackEntry.arguments?.getString("peerNodeId").orEmpty()
                val messagesFlow = remember(peerNodeId, messageRepository) {
                    messageRepository.observeMessages(peerNodeId)
                }
                val messages by messagesFlow.collectAsStateWithLifecycle(initialValue = emptyList())

                val connectedPeer = connectionUiState.connectedPeers.find { it.nodeId == peerNodeId }
                val isDirectAllowed = connectedPeer != null &&
                    neighborFilter.canCommunicate(identity.nodeId, peerNodeId)
                val meshPeerEntry = meshPeers.find { it.nodeId == peerNodeId }
                val disconnectedPeer = connectionUiState.disconnectedPeers.find { it.nodeId == peerNodeId }
                val resolvedName = connectedPeer?.displayName
                    ?: meshPeerEntry?.displayName
                    ?: disconnectedPeer?.displayName
                    ?: messageRepository.getPeerDisplayName(peerNodeId)
                    ?: "Peer #${peerNodeId.take(8)}"

                ChatScreen(
                    peerNodeId = peerNodeId,
                    peerDisplayName = resolvedName,
                    isPeerDirectlyConnected = isDirectAllowed,
                    meshPeerEntry = meshPeerEntry,
                    messages = messages,
                    onSendMessage = { text -> onSendMessage(peerNodeId, text) },
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}
