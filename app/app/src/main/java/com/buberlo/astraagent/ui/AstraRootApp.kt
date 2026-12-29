package com.buberlo.astraagent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.buberlo.astraagent.ui.screens.AgentScreen
import com.buberlo.astraagent.ui.screens.DashboardScreen
import com.buberlo.astraagent.ui.screens.AstraHealthLevel
import com.buberlo.astraagent.ui.screens.AstraHealthState
import com.buberlo.astraagent.ui.screens.StatusDot
import com.buberlo.astraagent.ui.screens.rememberProtectionChecklist
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import com.buberlo.astraagent.ui.screens.LocalWideLayout
import com.buberlo.astraagent.ui.screens.LogsSettingsScreen
import com.buberlo.astraagent.ui.screens.SectionTitle
import com.buberlo.astraagent.ui.screens.SetupModelsScreen
import com.buberlo.astraagent.ui.screens.StatusPill
import com.buberlo.astraagent.ui.screens.deriveAstraHealthState
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import kotlinx.coroutines.delay

sealed class Tab(val route: String, val label: String) {
    data object Dashboard : Tab("dashboard", "Status")

    data object Agent : Tab("agent", "Chat")

    data object Setup : Tab("setup", "Setup")

    data object Logs : Tab("logs", "Settings")
}

@Composable
fun AstraRootApp(vm: AstraViewModel = viewModel()) {
    val nav = rememberNavController()
    val tabs =
        listOf(
            Tab.Agent,
            Tab.Dashboard,
            Tab.Setup,
            Tab.Logs,
        )

    LaunchedEffect(Unit) {
        vm.refreshTermuxStatus()
        while (true) {
            vm.refreshStatus()
            delay(3_000)
        }
    }

    val entry by nav.currentBackStackEntryAsState()
    fun selected(tab: Tab) = entry?.destination?.hierarchy?.any { it.route == tab.route } == true
    fun open(tab: Tab) {
        if (tab != Tab.Logs) vm.showSettingsList()
        nav.navigate(tab.route) {
            popUpTo(nav.graph.startDestinationId) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    LaunchedEffect(vm) {
        vm.settingsRequests.collect { open(Tab.Logs) }
    }
    val dashboard by vm.dashboard.collectAsState()
    val streaming by remember(vm) { vm.agent.map { it.isStreaming }.distinctUntilChanged() }
        .collectAsState(initial = vm.agent.value.isStreaming)
    val checklist = rememberProtectionChecklist(dashboard)
    val health = deriveAstraHealthState(dashboard, checklist.unmet.isNotEmpty(), streaming)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = splitCanvas(maxWidth.value, maxHeight.value)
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
                    NavigationRail(
                        modifier = Modifier.width(84.dp).verticalScroll(rememberScrollState()),
                        containerColor = AstraPalette.Background,
                        windowInsets = WindowInsets(0),
                    ) {
                        Icon(Icons.Default.AutoAwesome, "Astra", Modifier.padding(vertical = 12.dp))
                        EngineStatusPill(health, dashboard.daemonReachable, selected(Tab.Dashboard), ::open)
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
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    Column(Modifier.fillMaxSize()) {
                        // Hide the status header while the keyboard is open so the chat
                        // composer keeps enough height on short landscape screens.
                        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                        if (!imeVisible && !wide && !selected(Tab.Agent)) {
                            Row(
                                Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.AutoAwesome, null, Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                SectionTitle("Astra")
                                Spacer(Modifier.weight(1f))
                                EngineStatusPill(health, dashboard.daemonReachable, selected(Tab.Dashboard), ::open)
                            }
                        }
                        CompositionLocalProvider(LocalWideLayout provides wide) {
                            NavHost(nav, startDestination = Tab.Agent.route, modifier = Modifier.weight(1f)) {
                                composable(Tab.Dashboard.route) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                                        Box(Modifier.widthIn(max = 1080.dp)) { DashboardScreen(vm, health, checklist, { open(Tab.Agent) }) { open(Tab.Setup) } }
                                    }
                                }
                                composable(Tab.Agent.route) { AgentScreen(vm) }
                                composable(Tab.Setup.route) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                                        Box(Modifier.widthIn(max = 1080.dp)) { SetupModelsScreen(vm) }
                                    }
                                }
                                composable(Tab.Logs.route) { LogsSettingsScreen(vm, checklist) { open(Tab.Setup) } }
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
        Tab.Logs -> Icons.Default.Settings
    }
    Icon(icon, contentDescription = null)
}

@Composable
private fun EngineStatusPill(status: AstraHealthState, online: Boolean, compact: Boolean, open: (Tab) -> Unit) {
    Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clickable {
        open(if (online) Tab.Dashboard else Tab.Setup)
    }, contentAlignment = Alignment.Center) {
        val label = if (status.level == AstraHealthLevel.NeedsAttention) "Review" else status.label
        if (compact) StatusDot(status.color) else StatusPill(label, status.color)
    }
}
