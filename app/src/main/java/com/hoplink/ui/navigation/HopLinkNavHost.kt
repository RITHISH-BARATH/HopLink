package com.hoplink.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.hoplink.domain.model.NodeIdentity
import com.hoplink.network.MeshRadioStatus
import com.hoplink.ui.screens.ChatScreen
import com.hoplink.ui.screens.ConnectionStatusScreen
import com.hoplink.ui.screens.HomeScreen
import com.hoplink.ui.screens.NearbyDevicesScreen
import com.hoplink.ui.screens.OnboardingScreen
import com.hoplink.ui.screens.SettingsScreen

@Composable
fun HopLinkNavHost(
    identity: NodeIdentity,
    radioStatus: MeshRadioStatus,
    onCompleteOnboarding: (String) -> Unit,
    onUpdateDisplayName: (String) -> Unit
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
                    onOpenNearby = {
                        navController.navigate(HopLinkRoutes.NEARBY) {
                            popUpTo(navController.graph.findStartDestination().id) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }

            composable(HopLinkRoutes.NEARBY) {
                NearbyDevicesScreen()
            }

            composable(HopLinkRoutes.STATUS) {
                ConnectionStatusScreen(
                    identity = identity,
                    radioStatus = radioStatus
                )
            }

            composable(HopLinkRoutes.SETTINGS) {
                SettingsScreen(
                    identity = identity,
                    onSaveDisplayName = onUpdateDisplayName
                )
            }

            composable(
                route = HopLinkRoutes.CHAT,
                arguments = listOf(navArgument("peerNodeId") { type = NavType.StringType })
            ) { backStackEntry ->
                val peerNodeId = backStackEntry.arguments?.getString("peerNodeId").orEmpty()
                ChatScreen(
                    peerNodeId = peerNodeId,
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}
