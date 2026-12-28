package com.buberlo.astraagent.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.buberlo.astraagent.data.ModelInfo
import com.buberlo.astraagent.data.TermuxAction
import com.buberlo.astraagent.data.TermuxAppTarget
import com.buberlo.astraagent.data.TermuxCommandHelper
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import com.buberlo.astraagent.viewmodel.JobUiState

@Composable
fun SetupModelsScreen(vm: AstraViewModel) {
    val setup by vm.setup.collectAsState()
    val dash by vm.dashboard.collectAsState()
    var pendingAction by remember { mutableStateOf<TermuxAction?>(null) }

    val runCommandPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            vm.refreshTermuxStatus()
            val action = pendingAction
            pendingAction = null
            if (action != null) {
                if (granted) {
                    vm.triggerStackAction(action, forceTermux = true)
                } else {
                    vm.termuxBridge.copyToClipboard(action.label, TermuxCommandHelper.buildCommand(action))
                    vm.termuxBridge.openTermux()
                }
            }
        }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    vm.refreshTermuxStatus()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        vm.refreshTermuxStatus()
        vm.refreshModels()
    }

    fun launchAction(action: TermuxAction) {
        val needsPerm = vm.triggerStackAction(action)
        if (needsPerm) {
            pendingAction = action
            runCommandPermissionLauncher.launch(TermuxCommandHelper.PERMISSION_RUN_COMMAND)
        }
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(AstraPalette.Background)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    "SETUP & MODELS",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                )
                Text(
                    "All-in-one provisioning inside Astra Agent",
                    style = MaterialTheme.typography.labelSmall,
                    color = AstraPalette.Muted,
                )
            }
            IconButton(
                onClick = {
                    vm.refreshTermuxStatus()
                    vm.refreshModels()
                    vm.refreshStatus()
                },
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = AstraPalette.Secondary)
            }
        }

        // Status / Error Toast Banners
        setup.statusMessage?.let { msg ->
            Surface(
                color = AstraPalette.Emerald.copy(alpha = 0.12f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, AstraPalette.Emerald.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = msg,
                    color = AstraPalette.Emerald,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        setup.error?.let { err ->
            Surface(
                color = AstraPalette.Crimson.copy(alpha = 0.14f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, AstraPalette.Crimson.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = err,
                    color = AstraPalette.Crimson,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        // STEP 1: Termux Prerequisites Card
        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "STEP 1 · TERMUX PREREQUISITES",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = AstraPalette.Cyan,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PackageStatusChip(
                        name = "com.termux",
                        installed = setup.termuxStatus.termuxInstalled,
                        modifier = Modifier.weight(1f),
                    )
                    PackageStatusChip(
                        name = "com.termux.api",
                        installed = setup.termuxStatus.termuxApiInstalled,
                        modifier = Modifier.weight(1f),
                    )
                }

                // Live APK download progress
                setup.apkDownload?.let { dl ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "${dl.target.displayName}: ${dl.message}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = AstraPalette.Primary,
                            )
                            Text(
                                "${dl.percent}%",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = AstraPalette.Cyan,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { (dl.percent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            color = AstraPalette.Cyan,
                            trackColor = AstraPalette.SurfaceElevated,
                        )
                    }
                }

                // Resume Install button if unknown-sources permission was just granted
                if (setup.pendingApkFile != null) {
                    Button(
                        onClick = { vm.resumePendingApkInstall() },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = AstraPalette.Amber,
                                contentColor = AstraPalette.OnPrimary,
                            ),
                    ) {
                        Text("Resume APK Install")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val downloading = setup.apkDownload?.inProgress == true
                    Button(
                        onClick = { vm.installTermuxApp(TermuxAppTarget.TERMUX) },
                        enabled = !downloading,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = AstraPalette.Primary,
                                contentColor = AstraPalette.OnPrimary,
                            ),
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Install Termux (F-Droid)", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { vm.installTermuxApp(TermuxAppTarget.TERMUX_API) },
                        enabled = !downloading,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, AstraPalette.Outline),
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Install Termux:API (F-Droid)", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                    }
                }

                // Compact 1-tap Enable allow-external-apps helper banner
                Surface(
                    color = AstraPalette.SurfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AstraPalette.Amber.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Enable allow-external-apps",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = AstraPalette.Amber,
                            )
                            Text(
                                "Copies one-liner & opens Termux so 1-tap RUN_COMMAND works.",
                                style = MaterialTheme.typography.labelSmall,
                                color = AstraPalette.Muted,
                            )
                        }
                        OutlinedButton(
                            onClick = { vm.copyEnableExternalAppsAndOpenTermux() },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, AstraPalette.Amber.copy(alpha = 0.6f)),
                        ) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = null,
                                tint = AstraPalette.Amber,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Enable", color = AstraPalette.Amber, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // STEP 2: One-Tap Stack Controls
        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "STEP 2 · ONE-TAP STACK CONTROLS",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = AstraPalette.Cyan,
                    )
                    Text(
                        if (dash.daemonReachable) "Daemon SSE" else "Termux RUN_COMMAND",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = AstraPalette.Muted,
                    )
                }

                Button(
                    onClick = { launchAction(TermuxAction.BOOTSTRAP_STACK) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = AstraPalette.Primary,
                            contentColor = AstraPalette.OnPrimary,
                        ),
                ) {
                    Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Install / Bootstrap Stack")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { launchAction(TermuxAction.START_DAEMON) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, AstraPalette.Outline),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Start / Restart Daemon", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { launchAction(TermuxAction.BUILD_LLAMA) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, AstraPalette.Outline),
                    ) {
                        Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Build / Update llama-server", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                    }
                }

                // Fallback clipboard banner if RUN_COMMAND failed
                setup.fallbackBanner?.let { banner ->
                    Surface(
                        color = AstraPalette.SurfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, AstraPalette.Amber.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                banner.title,
                                style = MaterialTheme.typography.labelMedium,
                                color = AstraPalette.Amber,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                banner.reason,
                                style = MaterialTheme.typography.labelSmall,
                                color = AstraPalette.Muted,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { vm.termuxBridge.openTermux() },
                                    shape = RoundedCornerShape(8.dp),
                                    colors =
                                        ButtonDefaults.buttonColors(
                                            containerColor = AstraPalette.Amber,
                                            contentColor = AstraPalette.OnPrimary,
                                        ),
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Open Termux", fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = {
                                        vm.termuxBridge.copyToClipboard(banner.title, banner.command)
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, AstraPalette.Outline),
                                ) {
                                    Text("Copy Again", fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = { vm.dismissFallbackBanner() },
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, AstraPalette.Outline),
                                ) {
                                    Text("Dismiss", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }

                // Active / Recent SSE Job Progress Cards
                val nonModelJobs = setup.activeJobs.values.filter { it.kind != "download-model" }
                nonModelJobs.forEach { job ->
                    JobProgressCard(job, onCancel = { vm.cancelJob(job.jobId) })
                }
            }
        }

        // STEP 3: GGUF Model Manager
        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "STEP 3 · GGUF MODEL MANAGER",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = AstraPalette.Cyan,
                    )
                    if (setup.modelsLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = AstraPalette.Cyan,
                        )
                    }
                }

                if (setup.models.isEmpty()) {
                    Text(
                        text =
                            if (dash.daemonReachable) {
                                "No models found yet. Tap refresh to query catalog."
                            } else {
                                "Start the Astra daemon in Step 2 to browse Q4 GGUF models, download, and manage storage."
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = AstraPalette.Muted,
                    )
                } else {
                    setup.models.forEach { model ->
                        val downloadJobId = setup.downloadingModels[model.id]
                        val downloadJob = downloadJobId?.let { setup.activeJobs[it] }
                        ModelRowCard(
                            model = model,
                            downloadJob = downloadJob,
                            lastError = setup.modelErrors[model.id],
                            deleting = setup.deletingModelId == model.id,
                            onDownload = { vm.downloadModel(model) },
                            onLoad = { vm.loadModel(model) },
                            onDelete = { vm.deleteModel(model) },
                            onCancelDownload = { downloadJobId?.let { vm.cancelJob(it) } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PackageStatusChip(
    name: String,
    installed: Boolean,
    modifier: Modifier = Modifier,
) {
    val color = if (installed) AstraPalette.Emerald else AstraPalette.Amber
    Surface(
        modifier = modifier,
        color = color.copy(alpha = 0.12f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = if (installed) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(15.dp),
            )
            Column {
                Text(
                    text = name,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = AstraPalette.Primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (installed) "Installed" else "Missing",
                    style = MaterialTheme.typography.labelSmall,
                    color = color,
                    fontSize = 10.sp,
                )
            }
        }
    }
}

@Composable
private fun JobProgressCard(job: JobUiState, onCancel: () -> Unit) {
    var showLogs by remember(job.jobId) { mutableStateOf(false) }
    val accent =
        when (job.status) {
            "completed" -> AstraPalette.Emerald
            "failed" -> AstraPalette.Crimson
            "cancelled" -> AstraPalette.Amber
            else -> AstraPalette.Cyan
        }

    Surface(
        color = AstraPalette.SurfaceVariant,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { showLogs = !showLogs },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${job.title} · ${job.phase}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = AstraPalette.Primary,
                    )
                    Text(
                        text = job.message,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = AstraPalette.Secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "${job.percent.toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = accent,
                )
                if (job.status == "running") {
                    TextButton(onClick = onCancel) { Text("Cancel", fontSize = 12.sp) }
                }
                Icon(
                    if (showLogs) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = AstraPalette.Muted,
                    modifier = Modifier.size(18.dp),
                )
            }

            LinearProgressIndicator(
                progress = { (job.percent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                color = accent,
                trackColor = AstraPalette.Background,
            )

            AnimatedVisibility(visible = showLogs && job.logTail.isNotEmpty()) {
                Surface(
                    color = AstraPalette.Background,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = job.logTail.takeLast(16).joinToString("\n"),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = AstraPalette.Secondary,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelRowCard(
    model: ModelInfo,
    downloadJob: JobUiState?,
    lastError: String?,
    deleting: Boolean,
    onDownload: () -> Unit,
    onLoad: () -> Unit,
    onDelete: () -> Unit,
    onCancelDownload: () -> Unit,
) {
    Surface(
        color = AstraPalette.SurfaceVariant,
        shape = RoundedCornerShape(12.dp),
        border =
            BorderStroke(
                1.dp,
                if (model.active) AstraPalette.Emerald.copy(alpha = 0.6f) else AstraPalette.Outline,
            ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = AstraPalette.Primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text =
                            buildString {
                                append(model.quant)
                                if (model.installed && model.sizeBytes > 0L) {
                                    append(" · ${formatByteSize(model.sizeBytes)}")
                                }
                            },
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = AstraPalette.Muted,
                    )
                }

                val badgeText =
                    when {
                        model.active -> "ACTIVE"
                        model.installed -> "INSTALLED"
                        else -> "CATALOG"
                    }
                val badgeColor =
                    when {
                        model.active -> AstraPalette.Emerald
                        model.installed -> AstraPalette.Cyan
                        else -> AstraPalette.Muted
                    }
                Surface(
                    color = badgeColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f)),
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = badgeColor,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }

            if (downloadJob == null && lastError != null) {
                Text(
                    text = lastError,
                    style = MaterialTheme.typography.labelSmall,
                    color = AstraPalette.Crimson,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (downloadJob != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = downloadJob.message,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = AstraPalette.Secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${downloadJob.percent.toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = AstraPalette.Cyan,
                        )
                        if (downloadJob.status == "running") {
                            TextButton(
                                onClick = onCancelDownload,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier.height(24.dp),
                            ) { Text("Cancel", fontSize = 12.sp) }
                        }
                    }
                    LinearProgressIndicator(
                        progress = { (downloadJob.percent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                        color = AstraPalette.Cyan,
                        trackColor = AstraPalette.Background,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!model.installed) {
                    Button(
                        onClick = onDownload,
                        enabled = downloadJob == null,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(9.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = AstraPalette.Primary,
                                contentColor = AstraPalette.OnPrimary,
                            ),
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (downloadJob != null) "Downloading…" else "Download")
                    }
                } else {
                    Button(
                        onClick = onLoad,
                        enabled = !model.active && !deleting,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(9.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = AstraPalette.Primary,
                                contentColor = AstraPalette.OnPrimary,
                            ),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (model.active) "Running" else "Load")
                    }
                    OutlinedButton(
                        onClick = onDelete,
                        enabled = !model.active && !deleting,
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(1.dp, AstraPalette.Crimson.copy(alpha = 0.5f)),
                    ) {
                        if (deleting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = AstraPalette.Crimson,
                            )
                        } else {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Delete model",
                                tint = if (model.active) AstraPalette.Muted else AstraPalette.Crimson,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "Delete",
                            color = if (model.active) AstraPalette.Muted else AstraPalette.Crimson,
                        )
                    }
                }
            }
        }
    }
}
