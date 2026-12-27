package com.buberlo.astraagent.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.buberlo.astraagent.ui.screens.AgentScreen
import com.buberlo.astraagent.ui.screens.DashboardScreen
import com.buberlo.astraagent.ui.screens.LogsSettingsScreen
import com.buberlo.astraagent.ui.screens.SetupModelsScreen
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import kotlinx.coroutines.delay

sealed class Tab(val route: String, val label: String) {
    data object Dashboard : Tab("dashboard", "Status")

    data object Agent : Tab("agent", "Agent")

    data object Setup : Tab("setup", "Setup")

    data object Logs : Tab("logs", "Logs")
}

@Composable
fun AstraRootApp(vm: AstraViewModel = viewModel()) {
    val nav = rememberNavController()
    val tabs =
        listOf(
            Tab.Dashboard,
            Tab.Agent,
            Tab.Setup,
            Tab.Logs,
        )

    LaunchedEffect(Unit) {
        vm.refreshTermuxStatus()
        vm.refreshTasks()
        while (true) {
            vm.refreshStatus()
            delay(3_000)
        }
    }

    Scaffold(
        containerColor = AstraPalette.Background,
        bottomBar = {
            Column {
                HorizontalDivider(color = AstraPalette.Outline, thickness = 1.dp)
                NavigationBar(
                    containerColor = AstraPalette.Surface,
                    tonalElevation = 0.dp,
                ) {
                    val navBackStackEntry by nav.currentBackStackEntryAsState()
                    val destination = navBackStackEntry?.destination
                    tabs.forEach { tab ->
                        val selected = destination?.hierarchy?.any { it.route == tab.route } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                nav.navigate(tab.route) {
                                    popUpTo(nav.graph.startDestinationId) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = {
                                when (tab) {
                                    Tab.Dashboard -> Icon(Icons.Default.Dashboard, contentDescription = tab.label)
                                    Tab.Agent -> Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = tab.label)
                                    Tab.Setup -> Icon(Icons.Default.Build, contentDescription = tab.label)
                                    Tab.Logs -> Icon(Icons.Default.Terminal, contentDescription = tab.label)
                                }
                            },
                            label = { Text(tab.label) },
                            colors =
                                NavigationBarItemDefaults.colors(
                                    selectedIconColor = AstraPalette.Primary,
                                    selectedTextColor = AstraPalette.Primary,
                                    unselectedIconColor = AstraPalette.Muted,
                                    unselectedTextColor = AstraPalette.Muted,
                                    indicatorColor = AstraPalette.SurfaceElevated,
                                ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = Tab.Dashboard.route,
            modifier = Modifier.padding(padding),
        ) {
            composable(Tab.Dashboard.route) { DashboardScreen(vm) }
            composable(Tab.Agent.route) { AgentScreen(vm) }
            composable(Tab.Setup.route) { SetupModelsScreen(vm) }
            composable(Tab.Logs.route) { LogsSettingsScreen(vm) }
        }
    }
}
