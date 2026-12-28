package com.buberlo.astraagent.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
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
import com.buberlo.astraagent.data.hasFullScreenIntentAccess
import com.buberlo.astraagent.data.openFullScreenIntentSettings
import com.buberlo.astraagent.ui.SetupActionEmphasis
import com.buberlo.astraagent.ui.SetupActionState
import com.buberlo.astraagent.ui.SetupBannerState
import com.buberlo.astraagent.ui.androidSdkActionState
import com.buberlo.astraagent.ui.bootstrapActionState
import com.buberlo.astraagent.ui.externalAppsBannerState
import com.buberlo.astraagent.ui.fullScreenIntentBannerState
import com.buberlo.astraagent.ui.hasLiveServer
import com.buberlo.astraagent.ui.llamaBuildActionState
import com.buberlo.astraagent.ui.termuxAppActionState
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import com.buberlo.astraagent.viewmodel.JobUiState
import kotlinx.coroutines.delay

@Composable
fun SetupModelsScreen(vm: AstraViewModel) {
    val setup by vm.setup.collectAsState()
    val dash by vm.dashboard.collectAsState()
    var pendingAction by remember { mutableStateOf<TermuxAction?>(null) }
    var externalAppsCopied by remember { mutableStateOf(false) }
    LaunchedEffect(externalAppsCopied) {
        if (externalAppsCopied) {
            delay(2_500)
            externalAppsCopied = false
        }
    }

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

    val context = LocalContext.current
    var granted by remember(context) { mutableStateOf(context.hasFullScreenIntentAccess()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    granted = context.hasFullScreenIntentAccess()
                    vm.refreshTermuxStatus()
                    vm.refreshStatus()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        vm.refreshTermuxStatus()
        vm.refreshModels()
        vm.refreshWorkspaceApks()
    }

    fun launchAction(action: TermuxAction) {
        val needsPerm = vm.triggerStackAction(action)
        if (needsPerm) {
            pendingAction = action
            runCommandPermissionLauncher.launch(TermuxCommandHelper.PERMISSION_RUN_COMMAND)
        }
    }

    val download = setup.apkDownload?.takeIf { it.inProgress }
    fun running(kind: String) = setup.activeJobs.values.any { it.kind == kind && it.status == "running" }

    AdaptivePanes(first = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Setup & models",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                )
                Text(
                    "All-in-one provisioning inside Astra Agent",
                    style = MaterialTheme.typography.labelSmall,
                    color = AstraPalette.Secondary,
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
                SectionTitle("1 · Termux prerequisites")
                Text(
                    "APK source · GitHub Releases with F-Droid fallback",
                    style = MaterialTheme.typography.bodySmall,
                    color = AstraPalette.Secondary,
                )
                TermuxAppTarget.entries.forEach { target ->
                    val installed = when (target) {
                        TermuxAppTarget.TERMUX -> setup.termuxStatus.termuxInstalled
                        TermuxAppTarget.TERMUX_API -> setup.termuxStatus.termuxApiInstalled
                    }
                    HorizontalDivider()
                    SetupAction(
                        title = target.packageName,
                        state = termuxAppActionState(installed, download?.target == target, target.displayName),
                        blocked = download != null,
                    ) { vm.installTermuxApp(target) }
                }

                // Live APK download progress
                setup.apkDownload?.let { dl ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "${dl.target.displayName} · ${dl.message}",
                                modifier = Modifier.weight(1f),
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

                // 1-tap Enable allow-external-apps helper banner. Once the daemon reports
                // allow-external-apps=true it becomes a muted "Enabled" confirmation.
                val externalApps = externalAppsBannerState(dash.allowExternalApps, externalAppsCopied)
                SetupBanner(externalApps, Icons.Default.ContentCopy) {
                    vm.copyEnableExternalAppsAndOpenTermux()
                    externalAppsCopied = true
                }
                SetupBanner(fullScreenIntentBannerState(granted)) {
                    context.openFullScreenIntentSettings()
                }
            }
        }

        // STEP 2: One-Tap Stack Controls
        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle("2 · Stack controls")
                SetupAction(
                    title = if (dash.daemonReachable) "Stack · Daemon SSE" else "Stack · Termux RUN_COMMAND",
                    state = bootstrapActionState(dash.daemonReachable, running("bootstrap")),
                ) { launchAction(TermuxAction.BOOTSTRAP_STACK) }
                OutlinedButton(
                    onClick = { launchAction(TermuxAction.START_DAEMON) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Start / Restart Daemon")
                }
                HorizontalDivider()
                val llama = dash.llama
                SetupAction(
                    title = "llama-server",
                    state = llamaBuildActionState(
                        binaryInstalled = llama.binaryInstalled,
                        llamaRunning = llama.hasLiveServer,
                        daemonReachable = dash.daemonReachable,
                        busy = running("install-llama"),
                    ),
                ) { launchAction(TermuxAction.BUILD_LLAMA) }
                HorizontalDivider()
                SetupAction(
                    title = "Android SDK · On-device APK builder",
                    state = androidSdkActionState(dash.androidSdkInstalled, running("install-android-sdk")),
                    blocked = !dash.daemonReachable,
                    onAction = vm::installAndroidSdk,
                )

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
                                color = AstraPalette.Secondary,
                            )
                            WrapRow {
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

        BuiltApksCard(vm)
    }, second = {
        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionTitle("3 · GGUF model manager")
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
                        color = AstraPalette.Secondary,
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
    })
}

@Composable
internal fun SetupAction(
    title: String,
    state: SetupActionState,
    blocked: Boolean = false,
    onAction: () -> Unit,
) {
    val enabled = state.enabled && !blocked
    var confirming by remember(enabled, state.requiresConfirmation) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
        StatusPill(
            state.statusLabel,
            when {
                state.busy -> AstraPalette.Amber
                state.installed -> AstraPalette.Emerald
                else -> AstraPalette.Secondary
            },
        )
    }
    val click = { if (state.requiresConfirmation) confirming = true else onAction() }
    val label: @Composable () -> Unit = {
        if (state.busy) {
            CircularProgressIndicator(Modifier.size(16.dp), color = AstraPalette.Amber, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(state.label)
    }
    if (state.emphasis == SetupActionEmphasis.PRIMARY) {
        Button(
            onClick = click,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.buttonColors(containerColor = AstraPalette.Primary, contentColor = AstraPalette.OnPrimary),
        ) { label() }
    } else {
        OutlinedButton(
            onClick = click,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = AstraPalette.Secondary),
        ) { label() }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("${state.label}?") },
            text = { Text(state.confirmation) },
            confirmButton = {
                TextButton(enabled = enabled, onClick = {
                    confirming = false
                    onAction()
                }) { Text(state.label) }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
        )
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
                        style = MaterialTheme.typography.titleSmall,
                        color = AstraPalette.Primary,
                    )
                    Text(
                        text =
                            buildString {
                                append(model.quant)
                                if (model.sizeBytes > 0L) {
                                    append(" · ${formatByteSize(model.sizeBytes)}")
                                }
                            },
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = AstraPalette.Secondary,
                    )
                }

                when {
                    model.active -> StatusPill("Active", AstraPalette.Emerald)
                    model.installed -> StatusPill("Installed", AstraPalette.Cyan)
                    else -> StatusPill("Catalog", AstraPalette.Secondary)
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
                        enabled = !model.active && !deleting && downloadJob == null,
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
                        enabled = !model.active && !deleting && downloadJob == null,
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

@Composable
internal fun SetupBanner(
    state: SetupBannerState,
    actionIcon: ImageVector = Icons.AutoMirrored.Filled.OpenInNew,
    onClick: () -> Unit,
) {
    val bannerAccent = if (state.warning) AstraPalette.Amber else AstraPalette.Outline
    Surface(
        color = AstraPalette.SurfaceVariant,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, bannerAccent.copy(alpha = if (state.warning) 0.4f else 1f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        state.title,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.warning) AstraPalette.Amber else AstraPalette.Secondary,
                    )
                    state.statusPill?.let { StatusPill(it, AstraPalette.Emerald) }
                }
                Text(
                    state.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = AstraPalette.Secondary,
                )
            }
            val buttonColor = if (state.warning) AstraPalette.Amber else AstraPalette.Muted
            OutlinedButton(
                onClick = onClick,
                enabled = state.buttonEnabled,
                shape = RoundedCornerShape(8.dp),
                border =
                    BorderStroke(
                        1.dp,
                        if (state.buttonEnabled) {
                            AstraPalette.Amber.copy(alpha = 0.6f)
                        } else {
                            AstraPalette.Muted.copy(alpha = 0.4f)
                        },
                    ),
            ) {
                Icon(
                    if (state.enabled) Icons.Default.Check else actionIcon,
                    contentDescription = null,
                    tint = buttonColor,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(state.buttonLabel, color = buttonColor, fontSize = 12.sp)
            }
        }
    }
}
