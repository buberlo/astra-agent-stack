package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.buberlo.astraagent.BuildConfig
import com.buberlo.astraagent.data.DaemonSyncLogic
import com.buberlo.astraagent.data.DaemonSyncPhase
import com.buberlo.astraagent.ui.daemonSyncActionState
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel

@Composable
internal fun DaemonSyncCard(vm: AstraViewModel, manual: Boolean = false) {
    val state by vm.daemonSync.collectAsState()
    val dashboard by vm.dashboard.collectAsState()
    val reachable = dashboard.daemonReachable
    val version = if (reachable) dashboard.daemonVersion else state.daemonVersion
    val decision = DaemonSyncLogic.decide(reachable, version, state.appVersion)
    if (manual) {
        SetupAction(
            title = "Reinstall daemon sources",
            state = daemonSyncActionState(decision, reachable, state.inProgress),
        ) { vm.updateDaemonSources() }
        return
    }
    val engine = when {
        !reachable -> "offline"
        version.isBlank() -> "unknown"
        else -> "v$version"
    }
    Text("SM8750 · App v${BuildConfig.VERSION_NAME} · Engine $engine",
        style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary)
    if (state.inProgress) {
        LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth(), color = AstraPalette.Cyan)
    } else when (decision) {
        DaemonSyncLogic.Decision.SYNC -> Button(onClick = { vm.updateDaemonSources() }) {
            Text("Sync Background Engine")
        }
        DaemonSyncLogic.Decision.DAEMON_NEWER -> Text("Engine is newer than the app.", color = AstraPalette.Secondary)
        DaemonSyncLogic.Decision.UP_TO_DATE -> Unit
    }
    if (state.message.isNotBlank()) {
        Text(state.message, style = MaterialTheme.typography.labelSmall,
            color = when (state.phase) {
                DaemonSyncPhase.FAILED -> AstraPalette.Crimson
                DaemonSyncPhase.DONE -> AstraPalette.Emerald
                else -> AstraPalette.Secondary
            })
    }
}
