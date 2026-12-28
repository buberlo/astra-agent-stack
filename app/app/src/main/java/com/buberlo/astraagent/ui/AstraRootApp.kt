package com.buberlo.astraagent.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.buberlo.astraagent.BuildConfig
import com.buberlo.astraagent.ui.screens.AgentScreen
import com.buberlo.astraagent.ui.screens.DashboardScreen
import com.buberlo.astraagent.ui.screens.LocalWideLayout
import com.buberlo.astraagent.ui.screens.LogsSettingsScreen
import com.buberlo.astraagent.ui.screens.SectionTitle
import com.buberlo.astraagent.ui.screens.SetupModelsScreen
import com.buberlo.astraagent.ui.screens.StatusPill
import com.buberlo.astraagent.ui.screens.WrapRow
import com.buberlo.astraagent.ui.screens.backendDisplayLabel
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

    val entry by nav.currentBackStackEntryAsState()
    fun selected(tab: Tab) = entry?.destination?.hierarchy?.any { it.route == tab.route } == true
    fun open(tab: Tab) {
        nav.navigate(tab.route) {
            popUpTo(nav.graph.startDestinationId) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 840.dp && maxWidth > maxHeight
        Scaffold(
            bottomBar = {
                if (!wide) {
                    NavigationBar(containerColor = AstraPalette.Surface, tonalElevation = 0.dp) {
                        tabs.forEach { tab ->
                            NavigationBarItem(
                                selected = selected(tab),
                                onClick = { open(tab) },
                                icon = { TabIcon(tab) },
                                label = { Text(tab.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = AstraPalette.Cyan,
                                    selectedTextColor = AstraPalette.Cyan,
                                    indicatorColor = AstraPalette.Cyan.copy(alpha = 0.12f),
                                ),
                            )
                        }
                    }
                }
            },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                if (wide) {
                    NavigationRail(containerColor = AstraPalette.Surface, windowInsets = WindowInsets(0)) {
                        Spacer(Modifier.height(16.dp))
                        tabs.forEach { tab ->
                            NavigationRailItem(
                                selected = selected(tab),
                                onClick = { open(tab) },
                                icon = { TabIcon(tab) },
                                label = { Text(tab.label) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = AstraPalette.Cyan,
                                    selectedTextColor = AstraPalette.Cyan,
                                    indicatorColor = AstraPalette.Cyan.copy(alpha = 0.12f),
                                ),
                            )
                        }
                    }
                    VerticalDivider()
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    Column(Modifier.widthIn(max = if (wide) 1160.dp else 760.dp).fillMaxSize()) {
                        // Hide the status header while the keyboard is open so the chat
                        // composer keeps enough height on short landscape screens.
                        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                        if (!imeVisible) {
                            StatusHeader(vm)
                            HorizontalDivider()
                        }
                        CompositionLocalProvider(LocalWideLayout provides wide) {
                            NavHost(nav, startDestination = Tab.Dashboard.route, modifier = Modifier.weight(1f)) {
                                composable(Tab.Dashboard.route) { DashboardScreen(vm) }
                                composable(Tab.Agent.route) { AgentScreen(vm) }
                                composable(Tab.Setup.route) { SetupModelsScreen(vm) }
                                composable(Tab.Logs.route) { LogsSettingsScreen(vm) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TabIcon(tab: Tab) {
    val icon = when (tab) {
        Tab.Dashboard -> Icons.Default.Dashboard
        Tab.Agent -> Icons.AutoMirrored.Filled.Chat
        Tab.Setup -> Icons.Default.Build
        Tab.Logs -> Icons.Default.Terminal
    }
    Icon(icon, contentDescription = null)
}

@Composable
private fun StatusHeader(vm: AstraViewModel) {
    val state by vm.dashboard.collectAsState()
    val online = state.daemonReachable
    val daemon = when {
        !online -> "offline"
        state.daemonVersion.isBlank() -> "online"
        else -> "v${state.daemonVersion}"
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        WrapRow {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.AutoAwesome, null, tint = AstraPalette.Cyan, modifier = Modifier.size(20.dp))
                SectionTitle("Astra Agent")
            }
            StatusPill(if (online) "Daemon Online" else "Daemon Offline", if (online) AstraPalette.Emerald else AstraPalette.Crimson)
            StatusPill(backendDisplayLabel(state.llama.backend), AstraPalette.Cyan)
            LockStatus("App", state.appWakeLockHeld)
            LockStatus("Termux", state.system.termuxWakeLockActive.takeIf { online })
        }
        Text(
            "Daemon $daemon · App v${BuildConfig.VERSION_NAME} · SM8750",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = AstraPalette.Secondary,
        )
    }
}

@Composable
private fun LockStatus(name: String, held: Boolean?) {
    val value = when (held) {
        true -> "On"
        false -> "Off"
        null -> "?"
    }
    StatusPill("$name lock $value", if (held == true) AstraPalette.Emerald else AstraPalette.Secondary)
}
