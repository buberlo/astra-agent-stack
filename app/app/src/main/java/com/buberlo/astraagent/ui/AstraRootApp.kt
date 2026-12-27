package com.buberlo.astraagent.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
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
import com.buberlo.astraagent.viewmodel.AstraViewModel
import kotlinx.coroutines.delay

sealed class Tab(val route: String, val label: String) {
    data object Dashboard : Tab("dashboard", "Status")

    data object Agent : Tab("agent", "Agent")

    data object Setup : Tab("setup", "Setup")

    data object Settings : Tab("settings", "Logs")
}

@Composable
fun AstraRootApp(vm: AstraViewModel = viewModel()) {
    val nav = rememberNavController()
    val tabs =
        listOf(
            Tab.Dashboard,
            Tab.Agent,
            Tab.Setup,
            Tab.Settings,
        )

    LaunchedEffect(Unit) {
        while (true) {
            vm.refreshStatus()
            delay(3_000)
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                val navBackStackEntry by nav.currentBackStackEntryAsState()
                val destination = navBackStackEntry?.destination
                tabs.forEach { tab ->
                    NavigationBarItem(
                        selected = destination?.hierarchy?.any { it.route == tab.route } == true,
                        onClick = { nav.navigate(tab.route) { launchSingleTop = true } },
                        icon = {
                            when (tab) {
                                Tab.Dashboard -> Icon(Icons.Default.Dashboard, contentDescription = null)
                                Tab.Agent -> Icon(Icons.Default.Chat, contentDescription = null)
                                Tab.Setup -> Icon(Icons.AutoMirrored.Filled.List, contentDescription = null)
                                Tab.Settings -> Icon(Icons.Default.Settings, contentDescription = null)
                            }
                        },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = Tab.Dashboard.route, Modifier.padding(padding)) {
            composable(Tab.Dashboard.route) { DashboardScreen(vm) }
            composable(Tab.Agent.route) { AgentScreen(vm) }
            composable(Tab.Setup.route) { SetupModelsScreen(vm) }
            composable(Tab.Settings.route) { LogsSettingsScreen(vm) }
        }
    }
}