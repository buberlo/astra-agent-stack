package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.data.DaemonSyncLogic
import com.buberlo.astraagent.data.DaemonSyncPhase
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel

/** "Daemon sources" card: shows daemon vs app version and reinstalls the bundled daemon sources. */
@Composable
fun DaemonSyncCard(vm: AstraViewModel) {
    val state by vm.daemonSync.collectAsState()
    val dashboard by vm.dashboard.collectAsState()
    val reachable = dashboard.daemonReachable
    val daemonVersion = if (reachable) dashboard.daemonVersion else state.daemonVersion

    AstraCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "DAEMON SOURCES",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = AstraPalette.Cyan,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Daemon version", style = MaterialTheme.typography.bodyMedium, color = AstraPalette.Secondary)
                Text(
                    if (reachable && daemonVersion.isNotBlank()) daemonVersion else "offline",
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("App version", style = MaterialTheme.typography.bodyMedium, color = AstraPalette.Secondary)
                Text(
                    state.appVersion,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
            }
            val decision = DaemonSyncLogic.decide(reachable, daemonVersion, state.appVersion)
            Text(
                text =
                    when (decision) {
                        DaemonSyncLogic.Decision.SYNC -> "Daemon sources are older than the app or the daemon is offline."
                        DaemonSyncLogic.Decision.DAEMON_NEWER -> "Daemon is newer than the app."
                        DaemonSyncLogic.Decision.UP_TO_DATE -> "Daemon sources match the app."
                    },
                style = MaterialTheme.typography.labelSmall,
                color = if (decision == DaemonSyncLogic.Decision.SYNC) AstraPalette.Crimson else AstraPalette.Emerald,
            )

            if (state.inProgress) {
                LinearProgressIndicator(
                    progress = { state.progress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                text = state.message,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color =
                    when (state.phase) {
                        DaemonSyncPhase.FAILED -> AstraPalette.Crimson
                        DaemonSyncPhase.DONE -> AstraPalette.Emerald
                        else -> AstraPalette.Muted
                    },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = { vm.updateDaemonSources() },
                    enabled = !state.inProgress,
                    shape = RoundedCornerShape(10.dp),
                ) {
                    if (state.inProgress) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = AstraPalette.Primary,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("Update daemon")
                }
            }
        }
    }
}
