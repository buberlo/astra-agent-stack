package com.buberlo.astraagent.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import com.buberlo.astraagent.ui.isSetupConfigured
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
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.buberlo.astraagent.ui.modelCardLabel
import com.buberlo.astraagent.ui.modelOffloadBadge
import com.buberlo.astraagent.ui.shardProgressLabel
import com.buberlo.astraagent.viewmodel.QWEN_REQUIREMENT
import com.buberlo.astraagent.viewmodel.loadError
import com.buberlo.astraagent.viewmodel.blocksOffload
import com.buberlo.astraagent.data.TermuxAction
import com.buberlo.astraagent.data.TermuxAppTarget
import com.buberlo.astraagent.data.TermuxCommandHelper
import com.buberlo.astraagent.data.hasFullScreenIntentAccess
import com.buberlo.astraagent.data.openFullScreenIntentSettings
import com.buberlo.astraagent.ui.SetupActionEmphasis
import com.buberlo.astraagent.ui.SetupActionState
import com.buberlo.astraagent.ui.SetupBannerState
import com.buberlo.astraagent.ui.SetupStep
import com.buberlo.astraagent.ui.androidSdkActionState
import com.buberlo.astraagent.ui.bootstrapActionState
import com.buberlo.astraagent.ui.computeSetupReadiness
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
    val confirmInterruption = rememberWorkConfirmation(vm)
    val setup by vm.setup.collectAsState()
    val offload by vm.offloadSettings.collectAsState()
    val dash by vm.dashboard.collectAsState()
    var pendingAction by remember { mutableStateOf<TermuxAction?>(null) }
    var commandCopied by rememberSaveable { mutableStateOf(false) }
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
    }
    LaunchedEffect(dash.daemonReachable) {
        if (dash.daemonReachable) {
            commandCopied = false
            vm.refreshModels()
        }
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

    val termux = setup.termuxStatus
    val engine = llamaBuildActionState(dash.llama.binaryInstalled, dash.llama.hasLiveServer,
        dash.daemonReachable, running("install-llama"))
    val summary = computeSetupReadiness(
        termuxInstalled = termux.termuxInstalled,
        apiInstalled = termux.termuxApiInstalled,
        allowExternalApps = dash.allowExternalApps,
        daemonReachable = dash.daemonReachable,
        localEngineInstalled = engine.installed,
        keepScreenAwake = dash.keepScreenAwake,
        fullScreenGranted = granted,
        builderInstalled = dash.androidSdkInstalled,
        modelInstalled = setup.models.any { it.installed && it.complete },
        commandCopied = commandCopied,
    )
    fun enableCommands() {
        vm.copyEnableExternalAppsAndOpenTermux()
        externalAppsCopied = true
        commandCopied = true
    }
    fun perform(step: SetupStep) {
        when (step) {
            SetupStep.TERMUX -> vm.installTermuxApp(TermuxAppTarget.TERMUX)
            SetupStep.API -> vm.installTermuxApp(TermuxAppTarget.TERMUX_API)
            SetupStep.COMMANDS -> enableCommands()
            SetupStep.BACKGROUND -> launchAction(TermuxAction.BOOTSTRAP_STACK)
            SetupStep.LOCAL -> launchAction(TermuxAction.BUILD_LLAMA)
            SetupStep.FULL_SCREEN -> context.openFullScreenIntentSettings()
        }
    }

    val configured = isSetupConfigured(summary.allRequiredReady, summary.modelInstalled)
    var managing by rememberSaveable { mutableStateOf(false) }
    val feedback: @Composable () -> Unit = {
        setup.statusMessage?.let { msg ->
            Surface(
                color = AstraPalette.Emerald.copy(alpha = 0.12f),
                shape = RoundedCornerShape(10.dp),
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
        val nonModelJobs = setup.activeJobs.values.filter {
            it.kind != "download-model" && it.status != "completed"
        }
        nonModelJobs.forEach { job ->
            JobProgressCard(job, onCancel = { vm.cancelJob(job.jobId) })
        }

    }
    if (managing) {
        AlertDialog(onDismissRequest = { managing = false },
            title = { Text("Manage & reinstall components") },
            confirmButton = { TextButton({ managing = false }) { Text("Done") } },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Termux apps come from GitHub Releases with F-Droid as a fallback.",
                        color = AstraPalette.Secondary, style = MaterialTheme.typography.bodySmall)
                    TermuxAppTarget.entries.forEach { target ->
                        val installed = if (target == TermuxAppTarget.TERMUX) termux.termuxInstalled else termux.termuxApiInstalled
                        SetupAction(target.displayName, termuxAppActionState(installed, download?.target == target, target.displayName),
                            blocked = download != null) { vm.installTermuxApp(target) }
                    }
                    SetupBanner(externalAppsBannerState(dash.allowExternalApps, externalAppsCopied),
                        Icons.Default.ContentCopy, ::enableCommands)
                    SetupBanner(fullScreenIntentBannerState(granted)) { context.openFullScreenIntentSettings() }
                    SetupAction("Background Engine", bootstrapActionState(dash.daemonReachable, running("bootstrap"))) {
                        launchAction(TermuxAction.BOOTSTRAP_STACK)
                    }
                    OutlinedButton(onClick = { launchAction(TermuxAction.START_DAEMON) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Start or restart Background Engine")
                    }
                    SetupAction("Local AI Engine", engine) { launchAction(TermuxAction.BUILD_LLAMA) }
                    CollapsibleSection("Details") {
                        Text(TermuxAppTarget.entries.joinToString(" · ") { it.packageName })
                        Text("RUN_COMMAND permission · " + if (termux.runCommandPermissionGranted) "Granted" else "Not granted")
                        Text("allow-external-apps in ~/.termux/termux.properties")
                        Text("The background daemon runs llama-server and reports job progress.")
                    }
                }
            })
    }

    val catalog: @Composable () -> Unit = {
        AstraCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        SectionTitle(if (configured) "GGUF Models" else "Choose your first AI model")
                    }
                    IconButton(onClick = { vm.refreshModels() }, enabled = !setup.modelsLoading) {
                        Icon(Icons.Default.Refresh, "Refresh models")
                    }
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
                                "Start the Background Engine to browse and download models."
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = AstraPalette.Secondary,
                    )
                } else {
                    setup.modelsDirFreeBytes?.let {
                        Text("${formatByteSize(it)} free in model storage", color = AstraPalette.Secondary,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    val caps = setup.llamaCapabilities
                    val mode = offload.ssdOffloadMode
                    val sorted = setup.models.sortedByDescending { if (it.active) 2 else if (it.installed) 1 else 0 }
                    val curated = sorted.filter { (it.checksumPinned && it.sizeBytes > 0) || it.isQwen4 || it.isIncompleteDownload }
                    val choices = if (configured || curated.isEmpty()) sorted else curated
                    var selection by rememberSaveable { mutableStateOf<String?>(null) }
                    val selected = choices.find { it.id == selection } ?: choices.first()
                    choices.forEach { model ->
                        key(model.id) {
                            val downloadJobId = setup.downloadingModels[model.id]
                            val downloadJob = downloadJobId?.let { setup.activeJobs[it] }
                            ModelRowCard(
                                model = model,
                                canLoad = model.loadError(caps, mode) == null,
                                requiresRebuild = caps.blocksOffload(mode, model.isQwen4Offload),
                                rebuilding = running("install-llama") || !dash.daemonReachable,
                                onRebuild = vm::rebuildLlamaServer,
                                selected = model == selected,
                                onSelect = if (configured || model.isIncompleteDownload) null else ({ selection = model.id }),
                                downloadJob = downloadJob,
                                lastError = setup.modelErrors[model.id],
                                deleting = setup.deletingModelId == model.id,
                                onDownload = { vm.downloadModel(model) },
                                onLoad = { confirmInterruption("Switch model") { vm.loadModel(model) } },
                                onDelete = { vm.deleteModel(model) },
                                onCancelDownload = { downloadJobId?.let { vm.cancelJob(it) } },
                            )
                        }
                    }
                    if (!configured && !selected.isIncompleteDownload) Button(
                        onClick = { vm.downloadModel(selected, useAfterDownload = selected.loadError(caps, mode) == null) },
                        enabled = !setup.modelsLoading && setup.downloadingModels.isEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (selected.loadError(caps, mode) == null) "Download & Use" else "Download") }
                }
            }
        }
    }
    if (configured) {
        AdaptivePanes(first = {
            AstraCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("✓ Everything is set up · 6/6", Modifier.weight(1f), color = AstraPalette.Emerald,
                        style = MaterialTheme.typography.titleMedium)
                    TextButton({ managing = true }) { Text("Manage") }
                }
            }
            feedback()
            SectionTitle("Capability Packs")
            VoiceModelCard(vm)
            SpeechModelCards(vm)
            AstraCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SetupAction("Android App Builder SDK",
                        androidSdkActionState(dash.androidSdkInstalled, running("install-android-sdk")),
                        blocked = !dash.daemonReachable, onAction = vm::installAndroidSdk)
                }
            }
        }, second = catalog)
        return
    }

    // Lock-screen access, when needed, completes local engine setup before model selection.
    val step = summary.nextStep
    val number = when (step) {
        SetupStep.TERMUX -> 1
        SetupStep.API -> 2
        SetupStep.COMMANDS -> 3
        SetupStep.BACKGROUND -> 4
        SetupStep.LOCAL, SetupStep.FULL_SCREEN -> 5
        null -> 6
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SectionTitle("Step $number of 6")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(6) { index ->
                    Spacer(Modifier.weight(1f).height(5.dp).background(
                        if (index < number) AstraPalette.Accent else AstraPalette.SurfaceVariant, RoundedCornerShape(4.dp)))
                }
            }
            if (step == null) catalog() else AstraCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionTitle(step.title)
                    Text(step.description, color = AstraPalette.Secondary)
                    if (setup.pendingApkFile != null) {
                        Button({ vm.resumePendingApkInstall() }, Modifier.fillMaxWidth()) { Text("Resume APK Install") }
                    } else Button(onClick = { perform(step) }, modifier = Modifier.fillMaxWidth(),
                        enabled = download == null && !running("bootstrap") && !engine.busy) {
                        Text(step.action)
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

                    if (running("bootstrap") || engine.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            feedback()
            TextButton({ managing = true }, Modifier.align(Alignment.CenterHorizontally)) { Text("Need manual control?") }
        }
    }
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
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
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
    canLoad: Boolean,
    requiresRebuild: Boolean,
    rebuilding: Boolean,
    onRebuild: () -> Unit,
    selected: Boolean,
    onSelect: (() -> Unit)?,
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
        modifier = if (onSelect == null) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().clickable(onClick = onSelect),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = modelCardLabel(model.displayName),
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
                        color = AstraPalette.Secondary,
                    )
                }

                if (onSelect != null && !model.isIncompleteDownload) RadioButton(selected = selected, onClick = null)
                else if (model.installed && model.active && model.complete) StatusPill("Active", AstraPalette.Emerald)
                else if (downloadJob == null) {
                    if (model.installed || model.isIncompleteDownload) {
                        if (model.isIncompleteDownload) {
                            FilledTonalButton(onClick = onDownload, enabled = !deleting) { Text("Resume") }
                        } else {
                            FilledTonalButton(onClick = onLoad, enabled = !deleting && canLoad) { Text("Use") }
                        }
                        var confirm by remember { mutableStateOf(false) }
                        IconButton(onClick = { confirm = true }, enabled = !deleting) {
                            if (deleting) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Default.Delete, "Delete model", tint = AstraPalette.Secondary)
                        }
                        if (confirm) {
                            AlertDialog(
                                onDismissRequest = { confirm = false },
                                title = { Text("Delete ${model.displayName}?") },
                                text = { Text("This removes the model from this device.") },
                                confirmButton = {
                                    TextButton(onClick = {
                                        confirm = false
                                        onDelete()
                                    }) { Text("Delete", color = AstraPalette.Crimson) }
                                },
                                dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
                            )
                        }
                    } else {
                        Button(onClick = onDownload) { Text("Download") }
                    }
                }
            }

            modelOffloadBadge(model)?.let { StatusPill(it, AstraPalette.Cyan) }
            model.ramHint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Secondary) }
            if (model.isIncompleteDownload && downloadJob == null) {
                Text("Incomplete · ${model.shardsPresent}/${model.shardCount} shards present", color = AstraPalette.Amber)
            }
            if (requiresRebuild) {
                Text(QWEN_REQUIREMENT, style = MaterialTheme.typography.bodySmall, color = AstraPalette.Amber)
                FilledTonalButton(onClick = onRebuild, enabled = !rebuilding) { Text("Rebuild llama-server") }
            }
            if (model.checksumPinned && !model.installed) {
                StatusPill("SHA-256 verified on download", AstraPalette.Emerald)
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
                val shardLabel = shardProgressLabel(downloadJob.message)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = shardLabel ?: downloadJob.message,
                            style = MaterialTheme.typography.labelSmall,
                            color = AstraPalette.Secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (shardLabel == null) Text(
                            text = "${downloadJob.percent.toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = AstraPalette.Cyan,
                        )
                        if (downloadJob.status == "running") {
                            TextButton(
                                onClick = onCancelDownload,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier.height(48.dp),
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

        }
    }
}

@Composable
internal fun SetupBanner(
    state: SetupBannerState,
    actionIcon: ImageVector = Icons.AutoMirrored.Filled.OpenInNew,
    onClick: () -> Unit,
) {
    Surface(
        color = AstraPalette.SurfaceVariant,
        shape = RoundedCornerShape(10.dp),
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
