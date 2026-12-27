package com.buberlo.astraagent.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.data.AppUpdateLogic
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel

/** "App update" card: checks GitHub Releases and installs newer APKs in place. */
@Composable
fun AppUpdateCard(vm: AstraViewModel) {
    val state by vm.appUpdate.collectAsState()

    LaunchedEffect(Unit) {
        if (!state.checked && !state.checking) vm.checkForAppUpdate()
    }

    AstraCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "APP UPDATE",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = AstraPalette.Cyan,
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Installed", style = MaterialTheme.typography.bodyMedium, color = AstraPalette.Secondary)
                Text(
                    state.currentVersion.ifBlank { "?" },
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Latest release", style = MaterialTheme.typography.bodyMedium, color = AstraPalette.Secondary)
                Text(
                    state.latestVersion ?: if (state.checking) "checking…" else "—",
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    color = if (state.updateAvailable) AstraPalette.Emerald else AstraPalette.Primary,
                )
            }

            state.releaseNotes?.let { notes ->
                Text(
                    notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = AstraPalette.Secondary,
                )
            }

            if (state.downloading) {
                val pct = state.downloadPercent
                if (pct != null) {
                    LinearProgressIndicator(
                        progress = { pct / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = AstraPalette.Cyan,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = AstraPalette.Cyan,
                    )
                }
                val total = state.totalBytes
                Text(
                    text =
                        AppUpdateLogic.formatBytes(state.downloadedBytes) +
                            (if (total > 0L) " / " + AppUpdateLogic.formatBytes(total) else "") +
                            (if (pct != null) " (${pct}%)" else ""),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = AstraPalette.Secondary,
                )
            }

            state.statusMessage?.let { msg ->
                Text(msg, style = MaterialTheme.typography.labelSmall, color = AstraPalette.Emerald)
            }
            state.error?.let { err ->
                Text(err, style = MaterialTheme.typography.labelSmall, color = AstraPalette.Crimson)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = { vm.checkForAppUpdate() },
                    enabled = !state.checking && !state.downloading,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AstraPalette.Outline),
                ) {
                    if (state.checking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = AstraPalette.Primary,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("Check for updates")
                }

                if (state.downloading) {
                    OutlinedButton(
                        onClick = { vm.cancelAppUpdateDownload() },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, AstraPalette.Outline),
                    ) {
                        Text("Cancel")
                    }
                } else if (state.needsInstallPermission) {
                    Button(
                        onClick = { vm.installDownloadedAppUpdate() },
                        shape = RoundedCornerShape(10.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = AstraPalette.Amber,
                                contentColor = AstraPalette.OnPrimary,
                            ),
                    ) {
                        Text("Install update")
                    }
                } else if (state.updateAvailable && state.apkAvailable) {
                    Button(
                        enabled = !state.checking,
                        onClick = {
                            if (state.downloadedApk != null) vm.installDownloadedAppUpdate() else vm.downloadAndInstallAppUpdate()
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = AstraPalette.Primary,
                                contentColor = AstraPalette.OnPrimary,
                            ),
                    ) {
                        Text(if (state.downloadedApk != null) "Install update" else "Download & install")
                    }
                }
            }

            if (state.needsInstallPermission) {
                OutlinedButton(
                    onClick = { vm.openInstallPermissionSettings() },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AstraPalette.Outline),
                ) {
                    Text("Open install permission settings")
                }
            }
        }
    }
}
