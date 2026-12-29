package com.buberlo.astraagent.viewmodel

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.buberlo.astraagent.BuildConfig
import androidx.compose.runtime.mutableStateMapOf
import com.buberlo.astraagent.data.Bot
import com.buberlo.astraagent.data.BotCreateRequest
import com.buberlo.astraagent.data.BotUpdateRequest
import com.buberlo.astraagent.data.HttpError
import com.buberlo.astraagent.data.ToolProfileInfo
import com.buberlo.astraagent.data.defaultBotAstra
import com.buberlo.astraagent.ui.CompanionPane
import com.buberlo.astraagent.ui.SettingsCategory
import com.buberlo.astraagent.ui.extractBuiltApkPath
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import com.buberlo.astraagent.data.ApkInstallResult
import com.buberlo.astraagent.data.AppUpdateLogic
import com.buberlo.astraagent.data.AppUpdater
import com.buberlo.astraagent.data.AstraApi
import com.buberlo.astraagent.data.DeviceActionProposal
import com.buberlo.astraagent.data.AstraJobEvent
import com.buberlo.astraagent.data.AstraLogEvent
import com.buberlo.astraagent.data.AstraPreferences
import com.buberlo.astraagent.data.AstraTaskEvent
import com.buberlo.astraagent.data.BenchmarkResult
import com.buberlo.astraagent.data.CreatedTask
import com.buberlo.astraagent.data.LiveActivity
import com.buberlo.astraagent.data.DaemonSyncManager
import com.buberlo.astraagent.data.InferencePreset
import com.buberlo.astraagent.data.JobSummary
import com.buberlo.astraagent.data.LlamaServerStatus
import com.buberlo.astraagent.data.RemoteAccessInfo
import com.buberlo.astraagent.data.ModelInfo
import com.buberlo.astraagent.data.LlamaCapabilities
import com.buberlo.astraagent.data.InferenceOffloadSettings
import com.buberlo.astraagent.data.matchesQwen4Offload
import com.buberlo.astraagent.data.SystemStatus
import com.buberlo.astraagent.data.TaskDetail
import com.buberlo.astraagent.data.TaskMetrics
import com.buberlo.astraagent.data.TaskSummary
import com.buberlo.astraagent.data.TermuxAction
import com.buberlo.astraagent.data.TermuxAppTarget
import com.buberlo.astraagent.data.TermuxBridge
import com.buberlo.astraagent.data.TermuxCommandHelper
import com.buberlo.astraagent.data.TermuxCommandResult
import com.buberlo.astraagent.data.TermuxPackageStatus
import com.buberlo.astraagent.data.UpdateCheckResult
import com.buberlo.astraagent.data.UpdateDownloadResult
import com.buberlo.astraagent.data.WorkspaceApk
import com.buberlo.astraagent.data.WorkspaceFileContent
import com.buberlo.astraagent.data.WorkspaceListing
import com.buberlo.astraagent.service.AstraForegroundService
import com.buberlo.astraagent.voice.appendTranscript
import com.buberlo.astraagent.voice.HandsFreeSession
import com.buberlo.astraagent.voice.SileroVadModelSpec
import com.buberlo.astraagent.voice.AndroidAudioRecorder
import com.buberlo.astraagent.voice.AndroidSpeechSink
import com.buberlo.astraagent.voice.SherpaSpeechSynthesizer
import com.buberlo.astraagent.voice.SpeechController
import com.buberlo.astraagent.voice.SpeechModel
import com.buberlo.astraagent.voice.SpeechModelDownload
import com.buberlo.astraagent.voice.SpeechSettings
import com.buberlo.astraagent.voice.ParakeetTranscriber
import com.buberlo.astraagent.voice.VoiceInputController
import com.buberlo.astraagent.voice.VoiceInputState
import com.buberlo.astraagent.voice.VoiceModelManager
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// An archive is only selected deliberately from an already loaded bot list.
internal fun selectedBotAfterRefresh(id: String, previous: List<Bot>, refreshed: List<Bot>): String {
    val selected = refreshed.find { it.id == id } ?: return "astra"
    if (selected.isArchived && previous.none { it.id == id && it.isArchived }) return "astra"
    return id
}

// --- Dashboard State ---

data class DashboardUiState(
    val remoteInfo: RemoteAccessInfo? = null,
    val remoteBusy: Boolean = false,
    val remoteError: String? = null,
    val statusChecked: Boolean = false,
    val runningTasks: Int = 0,
    val noModelInstalled: Boolean = false,
    val daemonReachable: Boolean = false,
    val daemonVersion: String = "",
    val androidSdkInstalled: Boolean = false,
    val llama: LlamaServerStatus = LlamaServerStatus(),
    val system: SystemStatus = SystemStatus(),
    val keepScreenAwake: Boolean = true,
    val watchdogEnabled: Boolean = true,
    val autoStartOnBoot: Boolean = true,
    val appServiceRunning: Boolean = false,
    val appWakeLockHeld: Boolean = false,
    val benchmarkRunning: Boolean = false,
    val lastBenchmark: BenchmarkResult? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val allowExternalApps: Boolean = false,
)

// --- Agent Timeline & Workspace State ---

sealed interface TimelineItem {
    val itemId: String

    data class UserBubble(
        override val itemId: String,
        val text: String,
    ) : TimelineItem

    data class AssistantBubble(
        override val itemId: String,
        val text: String = "",
        val reasoning: String = "",
        val streaming: Boolean = false,
        val metrics: TaskMetrics? = null,
    ) : TimelineItem

    data class ToolCallCard(
        override val itemId: String,
        val callId: String,
        val name: String,
        val argumentsJson: String,
        val resultJson: String? = null,
        val ok: Boolean? = null,
        val durationMs: Long? = null,
        val inProgress: Boolean = true,
        val turn: Int = 0,
    ) : TimelineItem {
        internal val artifact = com.buberlo.astraagent.ui.artifactFromResult(name, ok, resultJson, itemId)
        val builtApkPath: String?
            get() = extractBuiltApkPath(name, ok == true, resultJson.orEmpty())
    }

    data class Confirmation(val proposal: DeviceActionProposal) : TimelineItem {
        override val itemId = "action_${proposal.id}"
    }

    data class StepChip(
        override val itemId: String,
        val phase: String,
        val message: String,
    ) : TimelineItem

    data class ErrorCard(
        override val itemId: String,
        val code: String,
        val message: String,
    ) : TimelineItem
}

data class AgentUiState(
    val incognito: Boolean = false,
    val handledActions: Set<String> = emptySet(),
    val tasks: List<TaskSummary> = emptyList(),
    val activeTaskId: String? = null,
    val activeTaskTitle: String = "New chat",
    val activeTaskStatus: String = "idle",
    val timeline: List<TimelineItem> = emptyList(),
    val isStreaming: Boolean = false,
    val activity: LiveActivity? = null,
    val lastSeq: Int = 0,
    val error: String? = null,
    val workspaceListing: WorkspaceListing? = null,
    val workspaceLoading: Boolean = false,
    val selectedWorkspaceFile: WorkspaceFileContent? = null,
    val workspaceFileLoading: Boolean = false,
    val workspaceError: String? = null,
    // A draft keeps its session when its first message receives a task ID.
    val chatSession: Long = 0,
) {
    internal fun switchChat(taskId: String?) =
        if (taskId != null && taskId == activeTaskId) this
        else copy(activeTaskId = taskId, chatSession = chatSession + 1)
}

// --- Setup & Models State ---

data class ApkDownloadUiState(
    val target: TermuxAppTarget,
    val percent: Int = 0,
    val message: String = "",
    val inProgress: Boolean = true,
)

data class JobUiState(
    val jobId: String,
    val kind: String,
    val title: String,
    val phase: String = "starting",
    val percent: Float = 0f,
    val message: String = "Starting…",
    val status: String = "running",
    val exitCode: Int? = null,
    val logTail: List<String> = emptyList(),
)

data class FallbackBanner(
    val title: String,
    val command: String,
    val reason: String,
)

internal const val QWEN_REQUIREMENT = "Requires llama.cpp b13758+ for Qwen4 SSD/MoE offload"

internal fun LlamaCapabilities.blocksOffload(mode: String, autoOffload: Boolean): Boolean =
    probed && !supportsQwen4 && (mode == "on" || (mode == "auto" && autoOffload))

internal fun ModelInfo.loadError(capabilities: LlamaCapabilities, mode: String = "auto"): String? = when {
    isIncompleteDownload -> "Incomplete model. Resume the download in GGUF Models."
    installed && (!complete || shardsPresent < shardCount) -> "Model files are missing. Check GGUF Models."
    capabilities.blocksOffload(mode, isQwen4Offload) -> QWEN_REQUIREMENT
    else -> null
}

internal fun mergeStatusModels(previous: List<ModelInfo>, status: List<ModelInfo>): List<ModelInfo> {
    val catalog = previous.associateBy { it.id }
    val ids = status.mapTo(mutableSetOf()) { it.id }
    return status.map { model ->
        val entry = catalog[model.id]
        if (entry == null || (model.url != null && entry.url != model.url)) return@map model
        val fields = model.reportedShardFields
        val count = if ("shard_count" in fields) model.shardCount else entry.shardCount
        val present = when {
            "shards_present" in fields -> model.shardsPresent
            "complete" in fields && model.complete && model.installed -> count
            entry.installed && !model.installed -> 0
            else -> entry.shardsPresent
        }
        model.copy(
            url = model.url ?: entry.url,
            displayName = entry.displayName,
            checksumPinned = entry.checksumPinned && (entry.files.isNotEmpty() || model.files.isEmpty()),
            sizeBytes = if (model.installed && model.sizeBytes > 0) model.sizeBytes else entry.sizeBytes,
            quant = if (model.quant == "Unknown") entry.quant else model.quant,
            tags = model.tags.ifEmpty { entry.tags },
            offloadProfile = model.offloadProfile ?: entry.offloadProfile,
            ramHint = entry.ramHint,
            // Keep the file list paired with the catalog's checksum decision.
            files = entry.files.ifEmpty { model.files },
            shardCount = count,
            shardsPresent = present,
            partial = if ("partial" in fields || entry.installed != model.installed) model.partial else entry.partial,
            partialBytes = if ("partial_bytes" in fields || entry.installed != model.installed) model.partialBytes else entry.partialBytes,
            complete = when {
                "shards_present" in fields && present < count -> false
                "complete" in fields -> model.complete
                else -> entry.complete
            },
        )
    } + previous.filter { it.id !in ids && !it.installed && it.url != null }
}

data class SetupUiState(
    val termuxStatus: TermuxPackageStatus = TermuxPackageStatus(),
    val apkDownload: ApkDownloadUiState? = null,
    val pendingApkFile: File? = null,
    val models: List<ModelInfo> = emptyList(),
    val llamaCapabilities: LlamaCapabilities = LlamaCapabilities(),
    val modelsDirFreeBytes: Long? = null,
    val modelsLoading: Boolean = false,
    val deletingModelId: String? = null,
    val activeJobs: Map<String, JobUiState> = emptyMap(),
    val downloadingModels: Map<String, String> = emptyMap(), // modelId -> jobId
    val modelErrors: Map<String, String> = emptyMap(), // modelId -> last failed/cancelled download message
    val fallbackBanner: FallbackBanner? = null,
    val statusMessage: String? = null,
    val error: String? = null,
)

// --- Logs & Settings State ---

enum class LogSource(val apiValue: String, val label: String) {
    ALL("all", "All"),
    DAEMON("daemon", "Daemon"),
    LLAMA("llama", "llama"),
}

data class LogsUiState(
    val source: LogSource = LogSource.ALL,
    val lines: List<AstraLogEvent> = emptyList(),
    val autoScroll: Boolean = true,
    val filterText: String = "",
    val connected: Boolean = false,
    val error: String? = null,
    val connectionTestResult: String? = null,
    val testingConnection: Boolean = false,
)

// --- In-App Update State ---

data class AppUpdateUiState(
    val currentVersion: String = "",
    val checking: Boolean = false,
    val checked: Boolean = false,
    val latestVersion: String? = null,
    val releaseNotes: String? = null,
    val updateAvailable: Boolean = false,
    val apkAvailable: Boolean = false,
    val downloading: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val downloadPercent: Int? = null,
    val downloadedApk: File? = null,
    val needsInstallPermission: Boolean = false,
    val statusMessage: String? = null,
    val error: String? = null,
)

data class WorkspaceApksState(
    val apks: List<WorkspaceApk> = emptyList(),
    val downloading: String? = null,
    val pending: Pair<WorkspaceApk, File>? = null,
    val listError: String? = null,
    val installError: String? = null,
    val errorPath: String? = null,
) {
    fun resolve(path: String): WorkspaceApk? = apks.firstOrNull { it.path == path }
}

class AstraViewModel(app: Application) : AndroidViewModel(app) {
    private var recordingTarget: Pair<String, String?>? = null
    private val voiceModels = VoiceModelManager(app.filesDir)
    private val voice = VoiceInputController(
        viewModelScope, voiceModels, AndroidAudioRecorder(), ParakeetTranscriber(voiceModels.modelDir),
    ) { transcript ->
        recordingTarget?.let { (bot, task) ->
            setDraft(appendTranscript(getDraft(bot, task), transcript), bot, task)
        }
    }
    val voiceState: StateFlow<VoiceInputState> = voice.state

    fun startVoiceRecording() {
        if (voiceState.value != VoiceInputState.Idle || agent.value.isStreaming) return
        stopSpeaking()
        recordingTarget = selectedBotId.value to agent.value.activeTaskId
        voice.startRecording()
    }
    fun stopVoiceRecording() = voice.stopRecording()
    fun cancelVoiceRecording() = voice.cancelRecording()
    fun downloadVoiceModel() = voice.downloadModel()
    fun cancelVoiceModelDownload() = voice.cancelDownload()
    fun deleteVoiceModel() = voice.deleteModel()
    fun dismissVoiceError() = voice.dismissError()
    fun voicePermissionDenied() = voice.permissionDenied()

    val prefs = AstraPreferences(app)
    private val _speechSettings = MutableStateFlow(prefs.speechSettings)
    val speechSettings = _speechSettings.asStateFlow()
    private val speechStores = SpeechModel.entries.associateWith {
        VoiceModelManager(app.filesDir, files = it.files, directoryName = it.directoryName)
    }
    private val synthesizer = SherpaSpeechSynthesizer { speechStores.getValue(it).modelDir }
    private val speech = SpeechController(viewModelScope, synthesizer, ::AndroidSpeechSink)
    internal val speechState = speech.state
    internal val speechDownloads = speechStores.mapValues { (model, store) ->
        SpeechModelDownload(viewModelScope, model, store)
    }
    private val vadStore = VoiceModelManager(app.filesDir, files = SileroVadModelSpec.files,
        directoryName = SileroVadModelSpec.directoryName)
    internal val vadDownload = SpeechModelDownload(viewModelScope, SileroVadModelSpec, vadStore)
    private val _handsFree = MutableStateFlow(prefs.handsFree)
    val handsFree = _handsFree.asStateFlow()

    fun setHandsFree(enabled: Boolean) {
        if (!enabled) stopHandsFree()
        prefs.handsFree = enabled
        _handsFree.value = enabled
    }

    fun removeVad() {
        setHandsFree(false)
        // Wait for the detector to be released before deleting its model.
        vadDownload.remove { withContext(Dispatchers.Main) { voice.stopHandsFreeAndJoin() } }
    }

    fun stopHandsFree() = voice.stopHandsFree()

    fun startHandsFree() {
        if (!handsFree.value || !vadDownload.state.value.installed) return
        if (!vadStore.isInstalled() || !voiceModels.isInstalled()) {
            setHandsFree(false)
            vadDownload.refresh()
            return
        }
        voice.startHandsFree(HandsFreeSession(
            model = vadStore.modelDir.resolve(SileroVadModelSpec.fileName),
            busy = { agent.value.isStreaming || agent.value.activeTaskStatus == "loading" },
            speaking = { speechState.value.speaking },
            stopReply = { stopSpeaking(mute = true) },
            send = { text ->
                // Barge-in can finish before the interrupted turn stops streaming.
                agent.first { !it.isStreaming && it.activeTaskStatus != "loading" }
                sendAgentPrompt(text, preserveDraft = true)
            },
        ))
    }

    private var replySpeech: ReplySpeechDriver? = null
    // Keep progress across navigation. History is paged, so bound entries for tasks that disappear.
    private val speechTurns = object : LinkedHashMap<String, ReplySpeechDriver>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ReplySpeechDriver>) = size > 50
    }

    fun stopSpeaking(mute: Boolean = false) {
        if (mute) replySpeech?.muted = true
        replySpeech = null
        speech.stop()
    }

    fun updateSpeechSettings(settings: SpeechSettings) {
        if (settings == speechSettings.value) return
        replySpeech = null
        if (settings.canReuseEngine(speechSettings.value.model)) speech.stop() else speech.release()
        prefs.speechSettings = settings
        _speechSettings.value = settings
    }

    fun deleteSpeechModel(model: SpeechModel) {
        if (speechSettings.value.model == model) stopSpeaking()
        speechDownloads.getValue(model).remove { synthesizer.release(model) }
    }

    val termuxBridge = TermuxBridge(app)
    private val api = AstraApi(prefs)
    private val _offloadSettings = MutableStateFlow(prefs.offloadSettings)
    val offloadSettings = _offloadSettings.asStateFlow()
    private val _offloadNotice = MutableStateFlow<String?>(null)
    val offloadNotice = _offloadNotice.asStateFlow()
    private var settingsJob: Job? = null

    fun refreshOffloadSettings() {
        if (settingsJob?.isActive == true) return
        settingsJob = viewModelScope.launch { syncOffloadSettings() }
    }

    private suspend fun syncOffloadSettings() {
        try {
            // Read first so an offline edit preserves the daemon's PLE path.
            val remote = withContext(Dispatchers.IO) { api.getSettings() }
            val settings = if (prefs.offloadSyncPending) {
                val local = _offloadSettings.value.copy(plePath = remote.plePath)
                require(local.hostCacheValid) { "Host Expert Cache requires MoE Cache Fit." }
                withContext(Dispatchers.IO) { api.updateSettings(local) }
                prefs.offloadSyncPending = false
                local
            } else remote
            prefs.offloadSettings = settings
            _offloadSettings.value = settings
            _offloadNotice.value = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val unsupported = e is HttpError && e.code in listOf(404, 405, 501)
            _offloadNotice.value = if (unsupported) "Update the daemon to apply SSD / MoE settings."
                else "Could not sync offload settings: ${e.message}"
        }
    }

    private val _dashboard = MutableStateFlow(
        DashboardUiState(
            keepScreenAwake = prefs.keepScreenAwake,
            watchdogEnabled = prefs.watchdogEnabled,
            autoStartOnBoot = prefs.autoStartOnBoot,
        ),
    )
    val dashboard: StateFlow<DashboardUiState> = _dashboard.asStateFlow()

    private val _agent = MutableStateFlow(
        AgentUiState(incognito = prefs.defaultIncognito, handledActions = prefs.handledDeviceActions),
    )
    val agent: StateFlow<AgentUiState> = _agent.asStateFlow()

    private val _bots = MutableStateFlow(listOf(defaultBotAstra()))
    val bots = _bots.asStateFlow()
    private val latestBotTasks = MutableStateFlow<Map<String, TaskSummary>>(emptyMap())
    private val pendingByTask = MutableStateFlow<Map<String, String>>(emptyMap())
    val botStatuses = combine(latestBotTasks, pendingByTask) { latest, pending ->
        latest.mapValues { it.value.status } + pending.values.associateWith { "waiting" }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private fun trackPendingActions(state: AgentUiState) {
        val task = state.activeTaskId ?: return
        val pending = state.timeline.any { it is TimelineItem.Confirmation && "$task:${it.proposal.id}" !in state.handledActions }
        pendingByTask.update { if (pending) it + (task to selectedBotId.value) else it - task }
    }

    private val _toolProfiles = MutableStateFlow<List<ToolProfileInfo>>(emptyList())
    val toolProfiles = _toolProfiles.asStateFlow()
    private val _selectedBotId = MutableStateFlow(prefs.selectedBotId)
    val selectedBotId = _selectedBotId.asStateFlow()
    private val _botSidebarExpanded = MutableStateFlow(prefs.botSidebarExpanded)
    val botSidebarExpanded = _botSidebarExpanded.asStateFlow()
    private val _defaultIncognito = MutableStateFlow(prefs.defaultIncognito)
    val defaultIncognito = _defaultIncognito.asStateFlow()
    private val _companionPane = MutableStateFlow<CompanionPane>(CompanionPane.None)
    val companionPane = _companionPane.asStateFlow()
    private val _activeSettingsCategory = MutableStateFlow(SettingsCategory.AI_ENGINE)
    val activeSettingsCategory = _activeSettingsCategory.asStateFlow()
    private val _settingsDetailVisible = MutableStateFlow(false)
    val settingsDetailVisible = _settingsDetailVisible.asStateFlow()
    fun showSettingsList() { _settingsDetailVisible.value = false }

    private val settingsNavigation = Channel<Unit>(Channel.CONFLATED)
    val settingsRequests = settingsNavigation.receiveAsFlow()
    private val _botError = MutableStateFlow<String?>(null)
    val botError = _botError.asStateFlow()
    private val drafts = mutableStateMapOf<Pair<String, String>, String>()
    private var botRefreshJob: Job? = null
    private var historyJob: Job? = null
    private var pendingSend: Deferred<CreatedTask>? = null
    private var chatRequestJob: Job? = null
    val tasksForSelectedBot = combine(agent.map { it.tasks }.distinctUntilChanged(), selectedBotId) { tasks, id ->
        tasks.filter { it.botId == id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun getDraft(botId: String = selectedBotId.value, taskId: String? = agent.value.activeTaskId): String =
        drafts[botId to (taskId ?: "new")].orEmpty()

    fun setDraft(text: String, botId: String = selectedBotId.value, taskId: String? = agent.value.activeTaskId) {
        val key = botId to (taskId ?: "new")
        if (text.isEmpty()) drafts.remove(key) else drafts[key] = text
    }

    fun setBotSidebarExpanded(expanded: Boolean) {
        prefs.botSidebarExpanded = expanded
        _botSidebarExpanded.value = expanded
    }

    fun setDefaultIncognito(enabled: Boolean) {
        prefs.defaultIncognito = enabled
        _defaultIncognito.value = enabled
        _agent.update { if (it.activeTaskId == null && !it.isStreaming) it.copy(incognito = enabled) else it }
    }

    fun selectSettingsCategory(category: SettingsCategory) {
        _activeSettingsCategory.value = category
        _settingsDetailVisible.value = true
    }

    fun navigateToSettings(category: SettingsCategory) {
        selectSettingsCategory(category)
        settingsNavigation.trySend(Unit)
    }

    fun openCompanionPane(pane: CompanionPane) {
        _companionPane.value = pane
        if (pane == CompanionPane.Workspace) {
            markWorkspaceSeen()
            closeWorkspaceFile()
            loadWorkspaceFiles()
            refreshWorkspaceApks()
        }
    }

    fun closeCompanionPane() = openCompanionPane(CompanionPane.None)

    private val seenPaths = MutableStateFlow(prefs.seenWorkspacePaths)

    fun markWorkspaceSeen() {
        val paths = workspacePaths(agent.value.workspaceListing, workspaceApks.value.apks)
        val seen = seenPaths.value + paths
        if (seen != seenPaths.value) {
            prefs.seenWorkspacePaths = seen
            seenPaths.value = seen
        }
    }

    fun markDeviceActionHandled(key: String, dismissed: Boolean = false) {
        val handled = agent.value.handledActions + if (dismissed) setOf(key, "dismissed:$key") else setOf(key)
        prefs.handledDeviceActions = handled
        _agent.update { it.copy(handledActions = handled) }
        trackPendingActions(agent.value)
    }

    fun isDeviceActionHandled(key: String) = key in agent.value.handledActions

    private val _setup = MutableStateFlow(SetupUiState())
    val setup: StateFlow<SetupUiState> = _setup.asStateFlow()

    private val _logs = MutableStateFlow(LogsUiState())
    val logs: StateFlow<LogsUiState> = _logs.asStateFlow()

    private val appUpdater = AppUpdater(app)
    private val _appUpdate =
        MutableStateFlow(AppUpdateUiState(currentVersion = BuildConfig.VERSION_NAME))
    val appUpdate: StateFlow<AppUpdateUiState> = _appUpdate.asStateFlow()
    private var latestRelease: AppUpdateLogic.LatestRelease? = null
    private var updateDownloadJob: Job? = null
    private var updateDownloadAttempt = 0

    private var benchmarkJob: Job? = null
    private var activeTaskStreamJob: Job? = null
    private var logStreamJob: Job? = null
    private val jobStreamJobs = mutableMapOf<String, Job>()

    val daemonSync = DaemonSyncManager.state

    /** Explicit "Update daemon": reinstall the daemon sources bundled in this APK. */
    fun updateDaemonSources() {
        DaemonSyncManager.request(getApplication(), force = true)
    }

    init {
        refreshTermuxStatus()
        DaemonSyncManager.autoSyncOnStart(app)
        viewModelScope.launch {
            DaemonSyncManager.state.collect { sync ->
                if (!sync.inProgress && sync.phase == com.buberlo.astraagent.data.DaemonSyncPhase.DONE) {
                    refreshStatus()
                }
            }
        }
        viewModelScope.launch {
            AstraForegroundService.isRunning.collect { running ->
                _dashboard.update { it.copy(appServiceRunning = running) }
            }
        }
        viewModelScope.launch {
            AstraForegroundService.wakeLockHeld.collect { held ->
                _dashboard.update { it.copy(appWakeLockHeld = held) }
            }
        }
    }

    // --- Dashboard & Server Controls ---

    fun setWatchdogEnabled(enabled: Boolean) {
        prefs.watchdogEnabled = enabled
        _dashboard.update { it.copy(watchdogEnabled = enabled) }
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        prefs.autoStartOnBoot = enabled
        _dashboard.update { it.copy(autoStartOnBoot = enabled) }
    }

    fun setKeepScreenAwake(enabled: Boolean) {
        prefs.keepScreenAwake = enabled
        _dashboard.update { it.copy(keepScreenAwake = enabled) }
    }

    fun refreshStatus() {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { api.status() }
            }.onSuccess { status ->
                if (!_dashboard.value.daemonReachable) refreshOffloadSettings()
                val capabilities = status.llamaServer.capabilities.takeUnless { it == LlamaCapabilities() }
                    ?: _setup.value.llamaCapabilities
                if (!_dashboard.value.daemonReachable || status.runningTasks != _dashboard.value.runningTasks) {
                    refreshBots()
                    if (historyJob?.isActive != true) refreshTasks()
                }
                _dashboard.update { cur ->
                    cur.copy(
                        statusChecked = true,
                        runningTasks = status.runningTasks,
                        noModelInstalled = !status.llamaServer.healthy && status.models.isNotEmpty() &&
                            status.models.none { it.installed && it.complete },
                        daemonReachable = true,
                        daemonVersion = status.daemonVersion,
                        llama = status.llamaServer.copy(capabilities = capabilities),
                        androidSdkInstalled = status.androidSdk.installed,
                        system = status.system,
                        benchmarkRunning = benchmarkJob?.isActive == true || status.benchmarkRunning,
                        lastBenchmark = status.lastBenchmark ?: cur.lastBenchmark,
                        allowExternalApps = status.allowExternalApps,
                        error = null,
                    )
                }
                updateRemote(false) { api.getRemoteInfo() }
                refreshWorkspaceApks()
                reattachRunningJobs()
                _setup.update { setup ->
                    setup.copy(
                        llamaCapabilities = capabilities,
                        models = if (status.models.isEmpty()) setup.models else mergeStatusModels(setup.models, status.models),
                    )
                }
                if (prefs.defaultModelPath.isBlank()) {
                    _setup.value.models.firstOrNull {
                        it.installed && !it.path.isNullOrBlank() && it.loadError(capabilities, _offloadSettings.value.ssdOffloadMode) == null
                    }?.path?.let { prefs.defaultModelPath = it }
                }
            }.onFailure { err ->
                _dashboard.update {
                    it.copy(
                        remoteInfo = null,
                        statusChecked = true,
                        runningTasks = 0,
                        daemonReachable = false,
                        llama = LlamaServerStatus(),
                        allowExternalApps = false,
                        error = err.message ?: "Daemon unreachable",
                    )
                }
            }
        }
    }

    private var remoteJob: Job? = null

    private fun updateRemote(action: Boolean, request: () -> RemoteAccessInfo) {
        if (_dashboard.value.remoteBusy || (!action && remoteJob?.isActive == true)) return
        remoteJob?.cancel()
        if (action) _dashboard.update { it.copy(remoteBusy = true, remoteError = null) }
        remoteJob = viewModelScope.launch {
            try {
                val info = withContext(Dispatchers.IO) { request() }
                _dashboard.update { it.copy(remoteInfo = info, remoteBusy = false, remoteError = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = if (e.message?.startsWith("HTTP 404") == true) {
                    "Remote access unavailable. Open Advanced and select Reinstall daemon."
                } else {
                    e.message ?: "Remote access unavailable"
                }
                _dashboard.update { it.copy(remoteBusy = false, remoteError = message) }
            }
        }
    }

    fun toggleRemoteAccess(enabled: Boolean) = updateRemote(true) { api.setRemoteAccess(enabled) }

    fun rotateRemoteToken() {
        val info = _dashboard.value.remoteInfo ?: return
        updateRemote(true) { info.copy(token = api.rotateRemoteToken()) }
    }

    fun startServer() = launchServer(restart = false)

    fun restartServer() = launchServer(restart = true)

    private fun launchServer(restart: Boolean) = serverAction {
        val setup = _setup.value
        // The web UI may have changed the mode since the last settings refresh.
        val settings = try {
            api.getSettings()
        } catch (e: HttpError) {
            if (e.code !in listOf(404, 405, 501)) throw e
            // Older daemons have no offload settings endpoint.
            InferenceOffloadSettings(ssdOffloadMode = "off")
        }
        require(settings.hostCacheValid) { "Host Expert Cache requires MoE Cache Fit." }
        val mode = settings.ssdOffloadMode
        val available = setup.models.filter { it.installed && !it.path.isNullOrBlank() }
        val target = prefs.defaultModelPath.ifBlank {
            if (restart) _dashboard.value.llama.model.orEmpty() else ""
        }.ifBlank {
            available.firstOrNull { it.loadError(setup.llamaCapabilities, mode) == null }?.path.orEmpty()
        }
        val model = setup.models.find { it.path == target || it.id == target }
        val reason = when {
            target.isBlank() -> available.firstNotNullOfOrNull { it.loadError(setup.llamaCapabilities, mode) }
                ?: "No installed GGUF model selected. Download or pick a model in Setup first."
            model != null -> model.loadError(setup.llamaCapabilities, mode)
            setup.llamaCapabilities.blocksOffload(mode, matchesQwen4Offload(target)) -> QWEN_REQUIREMENT
            else -> null
        }
        if (reason != null) {
            _setup.update { it.copy(error = reason) }
            error(reason)
        }
        prefs.defaultModelPath = target
        // The daemon owns persisted settings, including changes made through the web UI.
        if (restart) api.restartServer(modelPath = target) else api.startServer(modelPath = target)
    }

    fun stopAll() = serverAction {
        try {
            api.stopAll()
        } finally {
            // Respect an intentional shutdown even if the daemon closes the socket mid-shutdown.
            val app = getApplication<Application>()
            app.stopService(Intent(app, AstraForegroundService::class.java))
        }
    }

    fun stopServer() = serverAction { api.stopServer() }

    private fun serverAction(block: () -> Unit) {
        viewModelScope.launch {
            _dashboard.update { it.copy(busy = true, error = null) }
            runCatching { withContext(Dispatchers.IO) { block() } }
                .onFailure { err ->
                    _dashboard.update { it.copy(error = err.message ?: "Server action failed") }
                }
                .onSuccess { refreshStatus() }
            _dashboard.update { it.copy(busy = false) }
        }
    }

    fun engineWorking(): Boolean {
        val state = dashboard.value
        return state.benchmarkRunning || state.runningTasks > 0 || state.llama.isProcessing ||
            agent.value.isStreaming || state.llama.status in setOf("loading", "starting")
    }

    fun runBenchmark() {
        if (engineWorking()) return
        benchmarkJob = viewModelScope.launch {
            _dashboard.update { it.copy(benchmarkRunning = true, error = null) }
            runCatching {
                withContext(Dispatchers.IO) { api.runBenchmark() }
            }.onSuccess { result ->
                _dashboard.update {
                    it.copy(
                        benchmarkRunning = false,
                        lastBenchmark = result,
                        error = null,
                    )
                }
                refreshStatus()
            }.onFailure { err ->
                _dashboard.update {
                    it.copy(
                        benchmarkRunning = false,
                        error = "Benchmark failed: ${err.message}",
                    )
                }
            }
        }
    }

    // --- Agent & Real-Time SSE Streaming ---

    fun refreshBots() {
        botRefreshJob?.cancel()
        botRefreshJob = viewModelScope.launch {
            try {
                val list = withContext(Dispatchers.IO) { api.listBots() }
                val selection = selectedBotAfterRefresh(selectedBotId.value, _bots.value, list)
                _bots.value = list
                if (selection != selectedBotId.value) selectBot(selection)
                _toolProfiles.value = withContext(Dispatchers.IO) { api.listToolProfiles() }
                _botError.value = null
                val recent = withContext(Dispatchers.IO) { api.listTasks() }
                latestBotTasks.update { known ->
                    known + recent.groupBy { it.botId }.mapValues { (_, rows) -> rows.maxBy { it.updatedAt } }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _botError.value = e.message
            }
        }
    }

    private val _savingBot = MutableStateFlow(false)
    val savingBot = _savingBot.asStateFlow()

    private fun changeBot(onSuccess: () -> Unit = {}, request: () -> Unit) {
        if (_savingBot.value) return
        val source = companionPane.value
        _savingBot.value = true
        _botError.value = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { request() }
                if (source === companionPane.value) onSuccess()
                refreshBots()
                refreshTasks()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _botError.value = if (e is HttpError && (e.code == 404 || e.code == 501)) {
                    "Bot management requires a daemon with multi-bot support."
                } else e.message ?: "Could not save bot"
            } finally {
                _savingBot.value = false
            }
        }
    }

    fun createBot(req: BotCreateRequest, onSuccess: () -> Unit = {}) = changeBot(onSuccess) { api.createBot(req) }
    fun updateBot(id: String, req: BotUpdateRequest, onSuccess: () -> Unit = {}) = changeBot(onSuccess) { api.updateBot(id, req) }
    fun deleteBot(id: String, chats: String = "keep", onSuccess: () -> Unit = {}) = changeBot(onSuccess) { check(api.deleteBot(id, chats)) }
    fun resetBot(id: String, onSuccess: () -> Unit = {}) = changeBot(onSuccess) { api.resetBot(id) }

    fun selectBot(botId: String) {
        if (botId == selectedBotId.value || bots.value.none { it.id == botId }) return
        prefs.selectedBotId = botId
        _selectedBotId.value = botId
        startNewTask()
        _agent.update { it.copy(tasks = emptyList()) }
        loadHistory(openLatest = true)
    }

    fun refreshTasks() = loadHistory(openLatest = false)

    private fun loadHistory(openLatest: Boolean) {
        historyJob?.cancel()
        val id = selectedBotId.value
        historyJob = viewModelScope.launch {
            try {
                val list = withContext(Dispatchers.IO) { api.listTasks(botId = id) }.filter { it.botId == id }
                for (task in list) {
                    val driver = speechTurns[task.id] ?: continue
                    if (task.currentTurn > driver.turn ||
                        (task.currentTurn == driver.turn && TaskStreamReconnect.isTerminal(task.status))) {
                        speechTurns.remove(task.id)
                    }
                }
                list.maxByOrNull { it.updatedAt }?.let { latest -> latestBotTasks.update { it + (id to latest) } }
                _agent.update { it.copy(tasks = list) }
                if (openLatest) list.maxByOrNull { it.updatedAt }?.let { selectTask(it.id) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (openLatest) _agent.update { it.copy(error = e.message) }
            }
        }
    }

    suspend fun listMemories(query: String, limit: Int = 50) =
        withContext(Dispatchers.IO) { api.listMemories(query, limit) }

    suspend fun saveMemory(content: String, category: String, tags: String) =
        withContext(Dispatchers.IO) { api.saveMemory(content, category, tags) }

    suspend fun deleteMemory(id: String) = withContext(Dispatchers.IO) { api.deleteMemory(id) }

    suspend fun workspaceIndex(enabled: Boolean? = null, reindex: Boolean = false) =
        withContext(Dispatchers.IO) { api.workspaceIndex(enabled, reindex) }

    suspend fun semanticMemory() = withContext(Dispatchers.IO) { api.semanticMemory() }

    suspend fun setSemanticMemory(enabled: Boolean) =
        withContext(Dispatchers.IO) { api.setSemanticMemory(enabled) }

    suspend fun removeSemanticMemory() = withContext(Dispatchers.IO) { api.removeSemanticMemory() }

    fun startNewTask(incognito: Boolean = defaultIncognito.value) {
        stopHandsFree()
        stopSpeaking()
        historyJob?.cancel()
        chatRequestJob?.cancel()
        activeTaskStreamJob?.cancel()
        activeTaskStreamJob = null
        _agent.update {
            it.switchChat(null).copy(
                incognito = incognito,
                activeTaskTitle = "New chat",
                activeTaskStatus = "idle",
                timeline = emptyList(),
                isStreaming = false,
                activity = null,
                lastSeq = 0,
                error = null,
            )
        }
    }

    fun selectTask(taskId: String) {
        if (agent.value.activeTaskId == taskId && agent.value.isStreaming) return
        stopHandsFree()
        stopSpeaking()
        chatRequestJob?.cancel()
        activeTaskStreamJob?.cancel()
        activeTaskStreamJob = null
        _agent.update { state ->
            val summary = state.tasks.find { it.id == taskId && it.botId == selectedBotId.value }
            val busy = summary?.status == "running"
            state.switchChat(taskId).copy(
                activeTaskTitle = summary?.title.orEmpty(), timeline = emptyList(),
                lastSeq = 0, error = null, activeTaskStatus = "loading", isStreaming = busy,
                activity = if (busy) LiveActivity(phase = "loading") else null,
            )
        }
        chatRequestJob = viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.getTask(taskId) } }
                .onSuccess { detail ->
                    if (detail.botId != selectedBotId.value) {
                        _agent.update { it.switchChat(null).copy(activeTaskStatus = "idle", isStreaming = false,
                            activity = null, error = "This chat belongs to another bot.") }
                        return@launch
                    }
                    val rebuilt = buildTimelineFromDetail(detail)
                    val maxSeq = detail.events.maxOfOrNull { it.seq } ?: 0
                    val stillRunning = detail.status == "running"
                    if (TaskStreamReconnect.isTerminal(detail.status)) speechTurns.remove(taskId)
                    val staleRunning = !stillRunning && agent.value.tasks.any {
                        it.id == detail.id && it.status == "running"
                    }
                    _agent.update {
                        it.copy(
                            incognito = detail.incognito,
                            activeTaskId = detail.id,
                            activeTaskTitle = detail.title,
                            activeTaskStatus = detail.status,
                            tasks = it.tasks.withStatus(detail.id, detail.status),
                            timeline = rebuilt,
                            lastSeq = maxSeq,
                            isStreaming = stillRunning,
                            activity = if (stillRunning) detail.runningActivity().copy(stopping = it.activity?.stopping == true) else null,
                            error = detail.error,
                        )
                    }
                    trackPendingActions(agent.value)
                    if (stillRunning) {
                        attachTaskStream(detail.id, afterSeq = maxSeq, turn = detail.currentTurn)
                    } else if (staleRunning) {
                        refreshTasks()
                        refreshBots()
                    }
                }.onFailure { err ->
                    ensureActive()
                    _agent.update { it.switchChat(null).copy(activeTaskStatus = "failed",
                        isStreaming = false, activity = null, error = "Failed to load task: ${err.message}") }
                }
        }
    }

    fun sendAgentPrompt(input: String, preserveDraft: Boolean = false) {
        val text = input.trim()
        if (text.isEmpty() || _agent.value.isStreaming || _agent.value.activeTaskStatus == "loading") return
        stopSpeaking()

        historyJob?.cancel()
        chatRequestJob?.cancel()
        activeTaskStreamJob?.cancel()
        val botId = selectedBotId.value
        val incognito = _agent.value.incognito
        val existingTaskId = _agent.value.activeTaskId
        if (!preserveDraft) setDraft("")
        val userBubble = TimelineItem.UserBubble(itemId = "user_${UUID.randomUUID()}", text = text)
        _agent.update {
            it.copy(
                timeline = it.timeline + userBubble,
                isStreaming = true,
                activity = LiveActivity(),
                activeTaskStatus = "running",
                error = null,
            )
        }

        // A queued Stop must still receive the new ID if the user switches chats.
        val request = viewModelScope.async(Dispatchers.IO) {
            if (existingTaskId == null) api.createTask(prompt = text, incognito = incognito, botId = botId)
            else api.sendTaskMessage(id = existingTaskId, content = text)
        }
        pendingSend = request
        chatRequestJob = viewModelScope.launch {
            runCatching { request.await() }.onSuccess { created ->
                ensureActive()
                // Keep text entered while POST /tasks was in flight with the new conversation.
                if (existingTaskId == null) {
                    setDraft(getDraft(botId, null), botId, created.taskId)
                    setDraft("", botId, null)
                }
                val afterSeq = if (existingTaskId == null) 0 else _agent.value.lastSeq
                _agent.update {
                    it.copy(
                        activeTaskId = created.taskId,
                        activeTaskTitle =
                            if (existingTaskId == null) text.take(64) else it.activeTaskTitle,
                        activeTaskStatus = created.status,
                        activity = it.activity?.copy(phase = "prefill"),
                    )
                }
                refreshTasks()
                attachTaskStream(created.taskId, afterSeq = afterSeq, turn = created.turn)
            }.onFailure { err ->
                ensureActive()
                _agent.update {
                    it.copy(
                        isStreaming = false,
                        activity = null,
                        activeTaskStatus = "failed",
                        error = err.message ?: "Failed to send prompt",
                        timeline =
                            it.timeline +
                                TimelineItem.ErrorCard(
                                    itemId = "err_${UUID.randomUUID()}",
                                    code = "request_error",
                                    message = err.message ?: "Failed to contact daemon",
                                ),
                    )
                }
            }
        }
    }

    fun cancelActiveTask() {
        val current = agent.value
        val live = current.activity ?: return
        if (live.stopping) return
        stopSpeaking(mute = true)
        val request = if (live.phase == "sending") pendingSend else null
        val owner = chatRequestJob
        _agent.update { it.copy(activity = live.copy(stopping = true)) }
        viewModelScope.launch {
            val id = runCatching { request?.await()?.taskId ?: current.activeTaskId }.getOrNull() ?: return@launch
            fun stillStopping() = chatRequestJob === owner && agent.value.activeTaskId == id &&
                agent.value.activity?.stopping == true

            val cancelled = try {
                withContext(Dispatchers.IO) { api.cancelTask(id) }
            } catch (err: Exception) {
                ensureActive()
                if (stillStopping()) _agent.update {
                    it.copy(error = "Cancel failed: ${err.message}", activity = it.activity?.copy(stopping = false))
                }
                return@launch
            }

            // SSE may finish first. Refresh both lists even if its terminal event already arrived.
            refreshBots()
            if (chatRequestJob === owner) refreshTasks()
            if (!stillStopping()) return@launch

            // Keep the transcript visible while recovering the terminal cursor during SSE backoff.
            val detail = runCatching { withContext(Dispatchers.IO) { api.getTask(id) } }.getOrNull()
            ensureActive()
            if (!stillStopping()) return@launch
            if (detail?.status == "running" || (detail == null && !cancelled)) {
                _agent.update { it.copy(activity = it.activity?.copy(stopping = false)) }
                return@launch
            }
            activeTaskStreamJob?.cancel()
            chatRequestJob?.cancel()
            speechTurns.remove(id)
            _agent.update { it.afterCancellation(id, detail) }
            trackPendingActions(agent.value)
            refreshWorkspaceApks()
        }
    }

    private fun attachTaskStream(taskId: String, afterSeq: Int, turn: Int) {
        activeTaskStreamJob?.cancel()
        val settings = speechSettings.value
        val previous = speechTurns[taskId]?.takeIf { it.turn == turn }
        if (previous == null) speechTurns.remove(taskId)
        if (settings.enabled && previous?.muted != true && speechDownloads.getValue(settings.model).state.value.installed &&
            agent.value.activity?.stopping != true && voiceState.value !is VoiceInputState.Recording) {
            speech.begin(settings)
            previous?.reattach(agent.value)
            replySpeech = previous ?: ReplySpeechDriver(agent.value, taskId, turn, speech::enqueue)
                .also { speechTurns[taskId] = it }
        }
        activeTaskStreamJob =
            viewModelScope.launch {
                var cursor = afterSeq
                var attempt = 0
                var unreachable = 0
                var lastError: String? = null
                while (isActive) {
                    try {
                        api.streamTaskEvents(taskId = taskId, afterSeq = cursor).collect { event ->
                            // If the previous terminal cursor was unavailable, replay may span turns.
                            if (event.turn < turn) return@collect
                            ensureActive()
                            if (event.seq > 0 && event.seq <= agent.value.lastSeq) return@collect
                            _agent.update { applyTaskEvent(it, event) }
                            if (event is AstraTaskEvent.Error || (event is AstraTaskEvent.Done && event.status != "completed")) {
                                stopSpeaking()
                            } else if (event is AstraTaskEvent.Token || event is AstraTaskEvent.ToolCall || event is AstraTaskEvent.Done) {
                                replySpeech?.observe(agent.value)
                            }
                            if (event is AstraTaskEvent.Done || event is AstraTaskEvent.Error) speechTurns.remove(taskId)
                            if (event is AstraTaskEvent.DeviceAction) trackPendingActions(agent.value)
                            attempt = 0
                        }
                        lastError = "Task stream ended before done or error"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastError = e.message ?: "SSE disconnected"
                    }
                    // Done/Error already arrived: a late transport error is irrelevant.
                    if (!_agent.value.isStreaming) {
                        lastError = null
                        break
                    }
                    if (_agent.value.activeTaskId != taskId) return@launch
                    cursor = maxOf(cursor, _agent.value.lastSeq)
                    // The daemon keeps working while the stream is down; ask it whether the
                    // task already finished before deciding to resume the stream.
                    val detail =
                        runCatching { withContext(Dispatchers.IO) { api.getTask(taskId) } }.getOrNull()
                    ensureActive()
                    if (detail != null && TaskStreamReconnect.isTerminal(detail.status)) {
                        if (_agent.value.activeTaskId == taskId) {
                            speechTurns.remove(taskId)
                            if (replySpeech?.finishWith(detail) == false) stopSpeaking()
                            _agent.update {
                                it.copy(
                                    activeTaskStatus = detail.status,
                                    timeline = buildTimelineFromDetail(detail),
                                    lastSeq = maxOf(it.lastSeq, detail.events.maxOfOrNull { e -> e.seq } ?: 0),
                                    isStreaming = false,
                                    activity = null,
                                    error = detail.error,
                                )
                            }
                        }
                        lastError = null
                        break
                    }
                    detail?.activity?.let { snapshot ->
                        _agent.update { it.copy(activity = snapshot.copy(stopping = it.activity?.stopping == true)) }
                    }
                    attempt += 1
                    // Keep retrying (capped backoff) while the daemon confirms the task is still
                    // running; give up only when the daemon itself stays unreachable.
                    unreachable = if (detail == null) unreachable + 1 else 0
                    if (unreachable > TaskStreamReconnect.MAX_ATTEMPTS) break
                    _agent.update {
                        it.copy(error = "Stream interrupted, reconnecting (attempt " + attempt + ")…")
                    }
                    delay(TaskStreamReconnect.backoffMs(attempt))
                    _agent.update { if (it.error?.startsWith("Stream interrupted") == true) it.copy(error = null) else it }
                }
                if (lastError != null && isActive && _agent.value.activeTaskId == taskId) {
                    stopSpeaking()
                    _agent.update {
                        it.copy(
                            isStreaming = false,
                            activity = null,
                            error = lastError,
                            timeline =
                                it.timeline +
                                    TimelineItem.ErrorCard(
                                        itemId = "sse_err_" + UUID.randomUUID(),
                                        code = "stream_error",
                                        message = lastError ?: "Task stream closed unexpectedly",
                                    ),
                        )
                    }
                }
                if (isActive) {
                    replySpeech = null
                    speech.finish()
                    _agent.update { it.finishStreaming() }
                    trackPendingActions(agent.value)
                    refreshTasks()
                    refreshWorkspaceApks()
                }
            }
    }

    private val _workspaceApks = MutableStateFlow(WorkspaceApksState())
    val workspaceApks = _workspaceApks.asStateFlow()
    val unseenWorkspaceCount = combine(
        agent.map { it.workspaceListing }.distinctUntilChanged(),
        workspaceApks.map { it.apks }.distinctUntilChanged(),
        seenPaths,
    ) { listing, builds, seen ->
        workspacePaths(listing, builds).count { it !in seen }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    private var apkListJob: Job? = null

    fun refreshWorkspaceApks() {
        if (apkListJob?.isActive == true) return
        apkListJob = viewModelScope.launch {
            try {
                val list = withContext(Dispatchers.IO) { api.listWorkspaceApks() }
                _workspaceApks.update { it.copy(apks = list, listError = null) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _workspaceApks.update { it.copy(apks = emptyList(), listError = "Could not load APKs. Check the daemon connection and version.") }
            }
        }
    }

    fun installWorkspaceApk(apk: WorkspaceApk) {
        if (_workspaceApks.value.downloading != null) return
        viewModelScope.launch {
            val cached = _workspaceApks.value.pending?.takeIf { it.first == apk && it.second.isFile }?.second
            _workspaceApks.update { it.copy(downloading = apk.path, errorPath = apk.path, pending = null, installError = null) }
            try {
                val file = cached ?: withContext(Dispatchers.IO) {
                    api.downloadWorkspaceApk(apk, getApplication<Application>().cacheDir)
                }
                when (val result = termuxBridge.launchPackageInstaller(file, apk.name)) {
                    is ApkInstallResult.InstallerLaunched -> Unit
                    is ApkInstallResult.NeedsInstallPermission -> _workspaceApks.update { it.copy(pending = apk to file) }
                    is ApkInstallResult.Failed -> _workspaceApks.update { it.copy(installError = result.message) }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _workspaceApks.update { it.copy(installError = e.message ?: "APK download failed.") }
            } finally {
                _workspaceApks.update { it.copy(downloading = null) }
            }
        }
    }

    fun installAndroidSdk() {
        val force = dashboard.value.androidSdkInstalled
        startDaemonJob("install-android-sdk", "Install Android SDK") { api.installAndroidSdk(force) }
    }

    // --- Workspace Inspector ---

    private var workspaceListingJob: Job? = null

    fun loadWorkspaceFiles(path: String = "") {
        workspaceListingJob?.cancel()
        workspaceListingJob = viewModelScope.launch {
            _agent.update { it.copy(workspaceLoading = true, workspaceError = null) }
            runCatching {
                withContext(Dispatchers.IO) { api.listWorkspaceFiles(path = path, recursive = false) }
            }.onSuccess { listing ->
                _agent.update {
                    it.copy(
                        workspaceListing = listing,
                        workspaceLoading = false,
                        workspaceError = null,
                    )
                }
            }.onFailure { err ->
                ensureActive()
                _agent.update {
                    it.copy(
                        workspaceLoading = false,
                        workspaceError = err.message ?: "Failed to list workspace files",
                    )
                }
            }
        }
    }

    private var previewJob: Job? = null

    internal suspend fun readArtifact(path: String, taskId: String) = withContext(Dispatchers.IO) { api.readArtifact(path, taskId) }

    fun openWorkspaceFile(relPath: String) {
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            _agent.update { it.copy(workspaceFileLoading = true, workspaceError = null) }
            runCatching {
                withContext(Dispatchers.IO) { api.readWorkspaceFile(relPath) }
            }.onSuccess { content ->
                _agent.update {
                    it.copy(
                        selectedWorkspaceFile = content,
                        workspaceFileLoading = false,
                        workspaceError = null,
                    )
                }
            }.onFailure { err ->
                ensureActive()
                _agent.update {
                    it.copy(
                        workspaceFileLoading = false,
                        workspaceError = err.message ?: "Failed to read file",
                    )
                }
            }
        }
    }

    fun closeWorkspaceFile() {
        previewJob?.cancel()
        _agent.update { it.copy(selectedWorkspaceFile = null, workspaceFileLoading = false, workspaceError = null) }
    }

    // --- Setup, Termux Bridge, Jobs & Models ---

    fun refreshTermuxStatus() {
        val status = termuxBridge.inspectPackages()
        _setup.update { it.copy(termuxStatus = status) }
    }

    fun installTermuxApp(target: TermuxAppTarget) {
        if (_setup.value.apkDownload?.inProgress == true) return
        viewModelScope.launch {
            _setup.update {
                it.copy(
                    apkDownload = ApkDownloadUiState(target = target, percent = 0, message = "Starting…"),
                    error = null,
                    statusMessage = null,
                )
            }
            val result =
                termuxBridge.downloadAndInstallTermux(target) { pct, msg ->
                    _setup.update { state ->
                        state.copy(
                            apkDownload =
                                ApkDownloadUiState(
                                    target = target,
                                    percent = pct,
                                    message = msg,
                                    inProgress = pct < 100,
                                ),
                        )
                    }
                }
            when (result) {
                is ApkInstallResult.InstallerLaunched -> {
                    _setup.update {
                        it.copy(
                            apkDownload = null,
                            pendingApkFile = null,
                            statusMessage = "Installer opened for ${result.assetName}.",
                        )
                    }
                }
                is ApkInstallResult.NeedsInstallPermission -> {
                    _setup.update {
                        it.copy(
                            apkDownload = null,
                            pendingApkFile = result.apkFile,
                            statusMessage =
                                "Allow 'Install unknown apps' for Astra Agent, then tap Resume Install.",
                        )
                    }
                }
                is ApkInstallResult.Failed -> {
                    _setup.update {
                        it.copy(
                            apkDownload = null,
                            error = result.message,
                        )
                    }
                }
            }
            refreshTermuxStatus()
        }
    }

    fun resumePendingApkInstall() {
        val apk = _setup.value.pendingApkFile ?: return
        when (val result = termuxBridge.launchPackageInstaller(apk)) {
            is ApkInstallResult.InstallerLaunched -> {
                _setup.update {
                    it.copy(
                        pendingApkFile = null,
                        statusMessage = "Installer opened for ${result.assetName}.",
                        error = null,
                    )
                }
            }
            is ApkInstallResult.NeedsInstallPermission -> {
                _setup.update {
                    it.copy(statusMessage = "Please enable 'Allow from this source' in Settings first.")
                }
            }
            is ApkInstallResult.Failed -> {
                _setup.update { it.copy(error = result.message) }
            }
        }
        refreshTermuxStatus()
    }

    fun copyEnableExternalAppsAndOpenTermux() {
        termuxBridge.copyToClipboard(
            "enable-external-apps",
            TermuxCommandHelper.ENABLE_EXTERNAL_APPS_COMMAND,
        )
        val opened = termuxBridge.openTermux()
        _setup.update {
            it.copy(
                statusMessage =
                    if (opened) {
                        "Copied one-liner and opened Termux. Paste & press Enter."
                    } else {
                        "Copied one-liner to clipboard. Install & open Termux to paste it."
                    },
            )
        }
    }

    /**
     * Executes a stack control action.
     * - For BOOTSTRAP_STACK and BUILD_LLAMA: runs via daemon SSE job if daemon is reachable,
     *   otherwise fires Termux RUN_COMMAND (with clipboard fallback).
     * - For START_DAEMON: always fires Termux RUN_COMMAND to start/restart the tmux daemon session.
     * Returns true if RUN_COMMAND permission should be requested by the UI.
     */
    fun triggerStackAction(action: TermuxAction, forceTermux: Boolean = false): Boolean {
        val daemonUp = _dashboard.value.daemonReachable
        if (!forceTermux && daemonUp && action == TermuxAction.BOOTSTRAP_STACK) {
            startDaemonJob(kind = "bootstrap", title = "Bootstrap Stack") { api.startSetupBootstrap() }
            return false
        }
        if (!forceTermux && daemonUp && action == TermuxAction.BUILD_LLAMA) {
            startDaemonJob(kind = "install-llama", title = "Build llama-server") { api.startLlamaBuild() }
            return false
        }

        return when (val res = termuxBridge.runCommand(action)) {
            is TermuxCommandResult.Launched -> {
                _setup.update {
                    it.copy(
                        fallbackBanner = null,
                        statusMessage = "Sent '${action.label}' to Termux.",
                        error = null,
                    )
                }
                if (action == TermuxAction.START_DAEMON) {
                    viewModelScope.launch {
                        delay(2_500)
                        refreshStatus()
                    }
                }
                false
            }
            TermuxCommandResult.TermuxNotInstalled -> {
                _setup.update {
                    it.copy(error = "Termux is not installed. Install Termux in Setup first.")
                }
                false
            }
            TermuxCommandResult.PermissionRequired -> true
            is TermuxCommandResult.FallbackToClipboard -> {
                _setup.update {
                    it.copy(
                        fallbackBanner =
                            FallbackBanner(
                                title = "Fallback: ${action.label} copied to clipboard",
                                command = res.command,
                                reason = res.reason,
                            ),
                        statusMessage = "Command copied. Open Termux & paste (or enable allow-external-apps=true).",
                    )
                }
                false
            }
        }
    }

    fun dismissFallbackBanner() {
        _setup.update { it.copy(fallbackBanner = null) }
    }

    fun rebuildLlamaServer() {
        triggerStackAction(TermuxAction.BUILD_LLAMA)
    }

    fun refreshModels(useAfterDownload: String? = null) {
        refreshOffloadSettings()
        viewModelScope.launch {
            _setup.update { it.copy(modelsLoading = true, error = null) }
            runCatching { withContext(Dispatchers.IO) { api.modelsResponse() } }
                .onSuccess { response ->
                    val list = response.models
                    _setup.update { it.copy(models = list, modelsLoading = false,
                        llamaCapabilities = response.llamaCapabilities ?: it.llamaCapabilities,
                        modelsDirFreeBytes = response.modelsDirFreeBytes ?: it.modelsDirFreeBytes) }
                    if (useAfterDownload != null) {
                        val installed = list.find { it.id == useAfterDownload && it.installed && !it.path.isNullOrBlank() }
                        val reason = list.find { it.id == useAfterDownload }?.loadError(_setup.value.llamaCapabilities, _offloadSettings.value.ssdOffloadMode)
                        if (reason != null) _setup.update { it.copy(error = reason) }
                        else if (installed != null && !engineWorking()) loadModel(installed)
                        else _setup.update { it.copy(statusMessage = "Select Use in GGUF Models when the engine is idle.") }
                    }
                }.onFailure { err ->
                    _setup.update {
                        it.copy(
                            modelsLoading = false,
                            error = "Could not load models: ${err.message}",
                        )
                    }
                }
        }
    }

    fun downloadModel(model: ModelInfo, useAfterDownload: Boolean = false) {
        if (_setup.value.downloadingModels.containsKey(model.id)) return
        _setup.update { it.copy(modelErrors = it.modelErrors - model.id) }
        startDaemonJob(
            kind = "download-model",
            title = "Download ${model.displayName}",
            modelId = model.id,
            useAfterDownload = useAfterDownload,
        ) {
            api.startModelDownload(model.id, model.url.takeIf { model.files.isEmpty() })
        }
    }

    fun deleteModel(model: ModelInfo) {
        viewModelScope.launch {
            _setup.update { it.copy(deletingModelId = model.id, error = null) }
            runCatching { withContext(Dispatchers.IO) { api.deleteModel(model.id) } }
                .onSuccess {
                    if (model.path != null && prefs.defaultModelPath == model.path) {
                        prefs.defaultModelPath = ""
                    }
                    _setup.update {
                        it.copy(
                            deletingModelId = null,
                            statusMessage = "Deleted ${model.displayName}.",
                        )
                    }
                    refreshModels()
                    refreshStatus()
                }.onFailure { err ->
                    _setup.update {
                        it.copy(
                            deletingModelId = null,
                            error = "Delete failed: ${err.message}",
                        )
                    }
                }
        }
    }

    fun loadModel(model: ModelInfo) {
        model.loadError(_setup.value.llamaCapabilities, _offloadSettings.value.ssdOffloadMode)?.let { reason ->
            _setup.update { it.copy(error = reason) }
            return
        }
        val path = model.path ?: return
        prefs.defaultModelPath = path
        _setup.update { it.copy(statusMessage = "Starting llama-server with ${model.displayName}…") }
        startServer()
    }

    private fun startDaemonJob(
        kind: String,
        title: String,
        modelId: String? = null,
        useAfterDownload: Boolean = false,
        starter: () -> String,
    ) {
        viewModelScope.launch {
            _setup.update { it.copy(error = null) }
            runCatching { withContext(Dispatchers.IO) { starter() } }
                .onSuccess { jobId ->
                    // The daemon hands back an already running job instead of starting a twin.
                    if (_setup.value.activeJobs.containsKey(jobId) || jobStreamJobs[jobId]?.isActive == true) {
                        return@onSuccess
                    }
                    val initial = JobUiState(jobId = jobId, kind = kind, title = title)
                    _setup.update { state ->
                        state.copy(
                            activeJobs = state.activeJobs + (jobId to initial),
                            downloadingModels =
                                if (modelId != null) {
                                    state.downloadingModels + (modelId to jobId)
                                } else {
                                    state.downloadingModels
                                },
                        )
                    }
                    watchJobStream(jobId, modelId, useAfterDownload)
                }.onFailure { err ->
                    _setup.update { it.copy(error = "$title failed: ${err.message}") }
                }
        }
    }

    fun cancelJob(jobId: String) {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.cancelJob(jobId) } }
                .onSuccess { cancelled ->
                    if (!cancelled) _setup.update { it.copy(error = "Job is no longer running.") }
                }.onFailure { err ->
                    _setup.update { it.copy(error = "Cancel failed: " + err.message) }
                }
        }
    }

    private var reattachJob: Job? = null

    /**
     * Picks up daemon jobs that are still running but unknown to this process, e.g. after the
     * app was killed or updated mid-download, so progress and the download lock come back.
     */
    private fun reattachRunningJobs() {
        if (reattachJob?.isActive == true) return
        reattachJob =
            viewModelScope.launch {
                val running =
                    runCatching { withContext(Dispatchers.IO) { api.listJobs(status = "running") } }
                        .getOrNull() ?: return@launch // older daemons have no /api/jobs
                val fresh = jobsToReattach(_setup.value, running).filter { jobStreamJobs[it.id]?.isActive != true }
                if (fresh.isEmpty()) return@launch
                _setup.update { state -> withReattachedJobs(state, fresh) }
                fresh.forEach { job -> watchJobStream(job.id, reattachedModelId(job)) }
            }
    }

    private fun watchJobStream(jobId: String, modelId: String?, useAfterDownload: Boolean = false) {
        jobStreamJobs[jobId]?.cancel()
        jobStreamJobs[jobId] =
            viewModelScope.launch {
                try {
                    var cursor = 0
                    var failures = 0
                    var networkError = false
                    var lastError: String? = null
                    // Long installs/downloads outlive single SSE connections (lock screen, Wi-Fi
                    // handover, daemon dropping slow subscribers): resume from the last seq.
                    while (isActive) {
                        try {
                            api.streamJobEvents(jobId, afterSeq = cursor).collect { ev ->
                                if (ev.seq > 0) {
                                    if (ev.seq <= cursor) return@collect
                                    cursor = ev.seq
                                }
                                failures = 0
                                _setup.update { state -> applyJobEvent(state, jobId, ev) }
                            }
                            lastError = "Job stream ended before done"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: IOException) {
                            // Network/socket trouble: the job may well still be running.
                            lastError = e.message ?: "Stream error"
                            networkError = true
                        } catch (e: Exception) {
                            lastError = e.message ?: "Stream error"
                            networkError = false
                        }
                        val current = _setup.value.activeJobs[jobId] ?: break
                        if (current.kind == "bootstrap" && current.status == "completed") {
                            prefs.stackProvisioned = true
                        }
                        if (current.status != "running") {
                            lastError = null
                            break
                        }
                        failures += 1
                        // Keep retrying through network outages; give up only on repeated
                        // daemon-side answers (HTTP errors, streams closing without done).
                        if (!networkError && failures > TaskStreamReconnect.MAX_ATTEMPTS) break
                        _setup.update { state ->
                            val job = state.activeJobs[jobId] ?: return@update state
                            state.copy(
                                activeJobs =
                                    state.activeJobs +
                                        (jobId to job.copy(message = "Reconnecting to job stream (attempt " + failures + ")…")),
                            )
                        }
                        delay(TaskStreamReconnect.backoffMs(failures))
                    }
                    if (lastError != null) {
                        _setup.update { state ->
                            val current = state.activeJobs[jobId] ?: return@update state
                            state.copy(
                                activeJobs =
                                    state.activeJobs +
                                        (jobId to current.copy(status = "failed", message = lastError ?: "Stream error")),
                            )
                        }
                    }
                } finally {
                    if (modelId != null) {
                        _setup.update { state ->
                            // A newer job may own the lock by now; only release our own.
                            if (state.downloadingModels[modelId] == jobId) {
                                val finished = state.activeJobs[jobId]
                                state.copy(
                                    downloadingModels = state.downloadingModels - modelId,
                                    modelErrors =
                                        if (finished != null && finished.status != "running" && finished.status != "completed") {
                                            state.modelErrors + (modelId to finished.message)
                                        } else {
                                            state.modelErrors - modelId
                                        },
                                )
                            } else {
                                state
                            }
                        }
                        val completed = _setup.value.activeJobs[jobId]?.status == "completed"
                        refreshModels(modelId.takeIf { completed && useAfterDownload })
                    }
                    if (_setup.value.activeJobs[jobId]?.kind == "install-llama") refreshModels()
                    refreshStatus()
                    jobStreamJobs.remove(jobId)
                }
            }
    }

    // --- Logs & Settings ---

    fun setLogSource(source: LogSource) {
        if (_logs.value.source == source) return
        _logs.update { it.copy(source = source, lines = emptyList(), error = null) }
        if (logStreamJob?.isActive == true) {
            startLogStream()
        }
    }

    fun toggleLogAutoScroll() {
        _logs.update { it.copy(autoScroll = !it.autoScroll) }
    }

    fun setLogFilter(filter: String) {
        _logs.update { it.copy(filterText = filter) }
    }

    fun clearLogs() {
        _logs.update { it.copy(lines = emptyList()) }
    }

    fun startLogStream() {
        logStreamJob?.cancel()
        val source = _logs.value.source
        logStreamJob =
            viewModelScope.launch {
                while (isActive) {
                    _logs.update { it.copy(connected = true, error = null) }
                    try {
                        api.streamLogs(source = source.apiValue, tail = 100).collect { entry ->
                            _logs.update { state ->
                                state.copy(
                                    connected = true,
                                    lines = (state.lines + entry).takeLast(1000),
                                )
                            }
                        }
                        _logs.update { it.copy(connected = false) }
                    } catch (e: CancellationException) {
                        _logs.update { it.copy(connected = false) }
                        throw e
                    } catch (e: Exception) {
                        _logs.update {
                            it.copy(
                                connected = false,
                                error = e.message ?: "Log stream disconnected",
                            )
                        }
                    }
                    delay(3_000)
                }
            }
    }

    fun stopLogStream() {
        logStreamJob?.cancel()
        logStreamJob = null
        _logs.update { it.copy(connected = false) }
    }

    // --- In-App Update (GitHub Releases) ---

    fun checkForAppUpdate() {
        if (_appUpdate.value.checking || _appUpdate.value.downloading) return
        viewModelScope.launch {
            _appUpdate.update { it.copy(checking = true, error = null, statusMessage = null) }
            when (val result = appUpdater.checkLatest()) {
                is UpdateCheckResult.Ok -> {
                    val release = result.release
                    val previous = latestRelease
                    val releaseChanged =
                        previous == null ||
                            previous.tagName != release.tagName ||
                            previous.apk?.downloadUrl != release.apk?.downloadUrl
                    latestRelease = release
                    val current = BuildConfig.VERSION_NAME
                    val newer = AppUpdateLogic.isUpdateAvailable(current, release.versionName)
                    val notes = AppUpdateLogic.notesSnippet(release.notes).ifBlank { null }
                    _appUpdate.update {
                        it.copy(
                            checking = false,
                            checked = true,
                            latestVersion = release.versionName.ifBlank { release.tagName },
                            releaseNotes = notes,
                            updateAvailable = newer,
                            apkAvailable = release.apk != null,
                            downloadedApk = if (releaseChanged) null else it.downloadedApk,
                            needsInstallPermission = if (releaseChanged) false else it.needsInstallPermission,
                            statusMessage =
                                when {
                                    newer && release.apk == null ->
                                        "Version ${release.versionName} is available, but the release has no APK asset."
                                    newer -> "Update available: ${release.versionName}"
                                    AppUpdateLogic.compareVersions(release.versionName, current) == null ->
                                        "Latest release tag '${release.tagName}' is not a version number."
                                    else -> "You are on the latest version."
                                },
                        )
                    }
                }
                is UpdateCheckResult.Failed -> {
                    _appUpdate.update { it.copy(checking = false, checked = true, error = result.message) }
                }
            }
        }
    }

    fun downloadAndInstallAppUpdate() {
        val release = latestRelease ?: return
        val asset = release.apk ?: return
        if (_appUpdate.value.downloading || _appUpdate.value.checking) return
        val attempt = ++updateDownloadAttempt
        updateDownloadJob =
            viewModelScope.launch {
                _appUpdate.update {
                    it.copy(
                        downloading = true,
                        downloadedBytes = 0L,
                        totalBytes = asset.sizeBytes,
                        downloadPercent = if (asset.sizeBytes > 0L) 0 else null,
                        downloadedApk = null,
                        needsInstallPermission = false,
                        error = null,
                        statusMessage = "Downloading ${asset.name}…",
                    )
                }
                val result =
                    appUpdater.download(asset, release.versionName) { done, total ->
                        _appUpdate.update {
                            if (!it.downloading || attempt != updateDownloadAttempt) return@update it
                            it.copy(
                                downloadedBytes = done,
                                totalBytes = total,
                                downloadPercent =
                                    if (total > 0L) ((done * 100) / total).toInt().coerceIn(0, 100) else null,
                            )
                        }
                    }
                when (result) {
                    is UpdateDownloadResult.Ready -> {
                        _appUpdate.update {
                            it.copy(
                                downloading = false,
                                downloadedApk = result.apkFile,
                                statusMessage = "Download verified (stable signing key).",
                            )
                        }
                        launchAppUpdateInstaller(result.apkFile)
                    }
                    is UpdateDownloadResult.Failed -> {
                        _appUpdate.update {
                            it.copy(downloading = false, error = result.message, statusMessage = null)
                        }
                    }
                }
            }
    }

    fun cancelAppUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        _appUpdate.update {
            if (it.downloading) {
                it.copy(downloading = false, statusMessage = "Download cancelled.", downloadPercent = null)
            } else {
                it
            }
        }
    }

    /** Re-opens the installer for an already downloaded update (e.g. after granting install permission). */
    fun installDownloadedAppUpdate() {
        val apk = _appUpdate.value.downloadedApk ?: return
        launchAppUpdateInstaller(apk)
    }

    private fun launchAppUpdateInstaller(apk: File) {
        if (!apk.isFile) {
            _appUpdate.update {
                it.copy(downloadedApk = null, needsInstallPermission = false, error = "Downloaded APK not found. Download it again.")
            }
            return
        }
        when (val result = termuxBridge.launchPackageInstaller(apk)) {
            is ApkInstallResult.InstallerLaunched -> {
                _appUpdate.update {
                    it.copy(
                        needsInstallPermission = false,
                        statusMessage = "Installer opened. Confirm the update to install it.",
                        error = null,
                    )
                }
            }
            is ApkInstallResult.NeedsInstallPermission -> {
                _appUpdate.update {
                    it.copy(
                        needsInstallPermission = true,
                        statusMessage =
                            "Allow 'Install unknown apps' for Astra Agent in Settings, then tap 'Install update'.",
                    )
                }
            }
            is ApkInstallResult.Failed -> {
                _appUpdate.update { it.copy(error = result.message) }
            }
        }
    }

    fun openInstallPermissionSettings() {
        termuxBridge.openUnknownAppSourcesSettings()
    }

    fun testDaemonConnection() {
        viewModelScope.launch {
            _logs.update { it.copy(testingConnection = true, connectionTestResult = null) }
            val result = withContext(Dispatchers.IO) { api.health() }
            val msg =
                if (result.ok) {
                    val ver = result.version.ifBlank { "1.0" }
                    "Connected (v$ver · ${result.latencyMs} ms)"
                } else {
                    "Unreachable (${result.latencyMs} ms)"
                }
            _logs.update { it.copy(testingConnection = false, connectionTestResult = msg) }
            if (result.ok) {
                refreshStatus()
                refreshModels()
            }
        }
    }

    fun saveSettingsAndRestart(
        baseUrl: String,
        bearerToken: String,
        backend: String,
        modelPath: String,
        ctxSize: Int,
        kvCache: String,
        preset: InferencePreset,
        restart: Boolean,
        offload: InferenceOffloadSettings = _offloadSettings.value,
    ) {
        if (!offload.hostCacheValid) {
            _offloadNotice.value = "Host Expert Cache requires MoE Cache Fit."
            return
        }
        val endpointChanged = baseUrl != prefs.baseUrl || bearerToken != prefs.bearerToken
        prefs.baseUrl = baseUrl
        prefs.bearerToken = bearerToken
        prefs.defaultBackend = backend
        prefs.defaultModelPath = modelPath
        prefs.ctxSize = ctxSize
        prefs.kvCache = kvCache
        prefs.inferencePreset = preset.id
        settingsJob?.cancel()
        if (endpointChanged) {
            prefs.offloadSyncPending = false
            _setup.update { it.copy(models = emptyList(), modelsDirFreeBytes = null, llamaCapabilities = LlamaCapabilities()) }
        }
        if (offload != _offloadSettings.value) {
            prefs.offloadSettings = offload
            prefs.offloadSyncPending = true
            _offloadSettings.value = offload
        }
        settingsJob = viewModelScope.launch {
            if (dashboard.value.daemonReachable || endpointChanged) syncOffloadSettings()
            if (restart && !prefs.offloadSyncPending) restartServer() else refreshStatus()
        }
    }

    override fun onCleared() {
        speech.release()
        voice.release()
        activeTaskStreamJob?.cancel()
        logStreamJob?.cancel()
        jobStreamJobs.values.forEach { it.cancel() }
        jobStreamJobs.clear()
        super.onCleared()
    }
}

internal fun workspacePaths(listing: WorkspaceListing?, apks: List<WorkspaceApk>): Set<String> = buildSet {
    listing?.entries?.filterNot { it.isDir }?.forEach { add(it.relPath) }
    apks.forEach { add(it.path) }
}

internal fun buildTimelineFromDetail(detail: TaskDetail): List<TimelineItem> {
    val items = mutableListOf<TimelineItem>()
    // Call IDs can repeat across completions. Match each occurrence in message order.
    val cards = linkedMapOf<Int, TimelineItem.ToolCallCard>()
    val calls = mutableMapOf<Pair<Int, String>, ArrayDeque<Int>>()
    for (ev in detail.events) {
        when (ev) {
            is AstraTaskEvent.ToolCall -> {
                calls.getOrPut(ev.turn to ev.callId) { ArrayDeque() }.addLast(ev.seq)
                cards[ev.seq] = TimelineItem.ToolCallCard(
                    itemId = "tool_${ev.callId}_${ev.seq}",
                    callId = ev.callId,
                    turn = ev.turn,
                    name = ev.name,
                    argumentsJson = ev.argumentsJson,
                    inProgress = detail.status == "running" && ev.turn == detail.currentTurn,
                )
            }
            is AstraTaskEvent.ToolResult -> {
                val queue = calls.getOrPut(ev.turn to ev.callId) { ArrayDeque() }
                val seq = queue.lastOrNull() ?: ev.seq.also {
                    queue.addLast(it)
                    cards[it] = TimelineItem.ToolCallCard(
                        itemId = "tool_res_${ev.callId}_${ev.seq}",
                        callId = ev.callId,
                        name = ev.name,
                        argumentsJson = "{}",
                        turn = ev.turn,
                    )
                }
                cards[seq] = cards.getValue(seq).copy(
                    resultJson = ev.resultJson,
                    ok = ev.ok,
                    durationMs = ev.durationMs,
                    inProgress = false,
                )
            }
            else -> Unit
        }
    }

    val actions = detail.events.filterIsInstance<AstraTaskEvent.DeviceAction>()
        .distinctBy { it.proposal.id }.groupBy { it.turn }.toMutableMap()
    for ((index, msg) in detail.messages.withIndex()) {
        when (msg.role) {
            "user" ->
                items.add(
                    TimelineItem.UserBubble(
                        itemId = "msg_${msg.id}",
                        text = msg.content,
                    ),
                )
            "assistant" -> {
                if (msg.content.isNotBlank() || !msg.reasoning.isNullOrBlank()) {
                    items.add(
                        TimelineItem.AssistantBubble(
                            itemId = "msg_${msg.id}",
                            text = msg.content,
                            reasoning = msg.reasoning.orEmpty(),
                            streaming = false,
                        ),
                    )
                }
            }
            "tool" -> {
                val cid = msg.toolCallId
                if (cid != null) {
                    val card =
                        calls[msg.turn to cid]?.removeFirstOrNull()?.let { cards.remove(it) }
                            ?: TimelineItem.ToolCallCard(
                                itemId = "tool_msg_${msg.id}",
                                callId = cid,
                                turn = msg.turn,
                                name = msg.name ?: "tool",
                                argumentsJson = "{}",
                                resultJson = msg.content,
                                // A history message alone does not confirm a successful build.
                                ok = if (msg.name == "build_android_apk") null else !msg.content.contains("\"error\""),
                                inProgress = false,
                            )
                    items.add(card)
                }
            }
        }
        if (detail.messages.getOrNull(index + 1)?.turn != msg.turn) {
            // Some batches have results but no persisted tool messages yet.
            cards.values.filter { it.turn == msg.turn }.forEach { items.add(it) }
            cards.entries.removeAll { it.value.turn == msg.turn }
            actions.remove(msg.turn)?.forEach { items.add(TimelineItem.Confirmation(it.proposal)) }
        }
    }
    actions.values.flatten().forEach { items.add(TimelineItem.Confirmation(it.proposal)) }

    // The daemon persists tool messages only once the entire batch finishes.
    items.addAll(cards.values)

    if (detail.metrics != null && detail.messages.lastOrNull()?.role == "assistant") {
        val idx = items.indexOfLast { it is TimelineItem.AssistantBubble }
        if (idx >= 0) {
            val b = items[idx] as TimelineItem.AssistantBubble
            items[idx] = b.copy(metrics = detail.metrics)
        }
    }
    if (!detail.error.isNullOrBlank()) {
        items.add(
            TimelineItem.ErrorCard(
                itemId = "detail_err",
                code = "task_error",
                message = detail.error,
            ),
        )
    }
    return items
}

internal fun applyJobEvent(state: SetupUiState, jobId: String, ev: AstraJobEvent): SetupUiState {
    val current = state.activeJobs[jobId] ?: return state
    val updated =
        when (ev) {
            is AstraJobEvent.Progress ->
                current.copy(phase = ev.phase, percent = ev.percent, message = ev.message)
            is AstraJobEvent.Log ->
                current.copy(logTail = (current.logTail + ev.line).takeLast(80))
            is AstraJobEvent.Done ->
                current.copy(
                    status = ev.status,
                    exitCode = ev.exitCode,
                    percent = if (ev.status == "completed") 100f else current.percent,
                    message = jobDoneMessage(ev.status, ev.exitCode, current.logTail.lastOrNull()),
                )
        }
    return state.copy(activeJobs = state.activeJobs + (jobId to updated))
}

/** Final card text; failures surface the script's last line (e.g. "Not enough free storage…"). */
internal fun jobDoneMessage(status: String, exitCode: Int, lastLog: String?): String =
    when (status) {
        "completed" -> "Completed"
        "cancelled" -> "Cancelled"
        else -> {
            val hint = lastLog?.trim()?.takeIf { it.isNotEmpty() }?.take(160)
            if (hint != null) "Failed (exit $exitCode): $hint" else "Failed (exit $exitCode)"
        }
    }

internal fun daemonJobTitle(kind: String, target: String?): String =
    when (kind) {
        "download-model" -> "Download " + (target ?: "model")
        "bootstrap" -> "Bootstrap Stack"
        "install-android-sdk" -> "Install Android SDK"
        "install-llama" -> "Build llama-server"
        else -> kind.replace('-', ' ').replaceFirstChar { it.uppercase() }
    }

internal fun reattachedModelId(job: JobSummary): String? = job.target?.takeIf { job.kind == "download-model" }

internal fun jobsToReattach(state: SetupUiState, running: List<JobSummary>): List<JobSummary> =
    // Also re-adopt jobs this process gave up on (retries exhausted) while the daemon still runs them.
    running.filter { it.status == "running" && state.activeJobs[it.id]?.status != "running" }

internal fun withReattachedJobs(state: SetupUiState, jobs: List<JobSummary>): SetupUiState =
    jobs.fold(state) { acc, job ->
        val modelId = reattachedModelId(job)
        acc.copy(
            activeJobs =
                acc.activeJobs +
                    (
                        job.id to
                            JobUiState(
                                jobId = job.id,
                                kind = job.kind,
                                title = daemonJobTitle(job.kind, job.target),
                                phase = job.phase.ifBlank { "running" },
                                percent = job.progress,
                                message = job.message.ifBlank { "Resumed after app restart…" },
                            )
                    ),
            downloadingModels =
                if (modelId != null) {
                    acc.downloadingModels + (modelId to job.id)
                } else {
                    acc.downloadingModels
                },
        )
    }

/** Reconnect policy for task SSE streams that drop while the daemon keeps working. */
internal object TaskStreamReconnect {
    const val MAX_ATTEMPTS = 8

    /** Exponential backoff: 1 s, 2 s, 4 s, 8 s, then capped at 15 s. */
    fun backoffMs(attempt: Int): Long = minOf(1_000L shl (attempt - 1).coerceIn(0, 4), 15_000L)

    fun isTerminal(status: String): Boolean = status !in setOf("queued", "running", "pending")
}

private fun List<TaskSummary>.withStatus(id: String, status: String) =
    map { if (it.id == id) it.copy(status = status) else it }

private fun AgentUiState.finishStreaming() = copy(
    isStreaming = false,
    activity = null,
    timeline = timeline.map {
        when {
            it is TimelineItem.ToolCallCard && it.inProgress -> it.copy(inProgress = false)
            it is TimelineItem.AssistantBubble && it.streaming -> it.copy(streaming = false)
            else -> it
        }
    },
)

internal fun AgentUiState.afterCancellation(id: String, detail: TaskDetail?): AgentUiState {
    if (activeTaskId != id || activity?.stopping != true) return this
    val status = detail?.status ?: "cancelled"
    // A cancelled response can contain partial text that was never persisted.
    val transcript = if (detail != null && (status != "cancelled" || timeline.isEmpty())) {
        buildTimelineFromDetail(detail)
    } else timeline.dropLastWhile { it is TimelineItem.StepChip }
    return copy(
        activeTaskStatus = status,
        tasks = tasks.withStatus(id, status),
        timeline = transcript,
        lastSeq = maxOf(lastSeq, detail?.events?.maxOfOrNull { it.seq } ?: 0),
        error = detail?.error,
    ).finishStreaming()
}

internal fun TaskDetail.runningActivity(): LiveActivity {
    activity?.let { return it }
    val start = events.indexOfLast { it is AstraTaskEvent.Done || it is AstraTaskEvent.Error } + 1
    return events.drop(start).fold(LiveActivity(phase = "prefill")) { live, event -> live.advance(event) }
}

internal fun applyTaskEvent(state: AgentUiState, event: AstraTaskEvent): AgentUiState {
    // Replayed frames after a reconnect must not duplicate tokens or tool cards.
    if (event.seq > 0 && event.seq <= state.lastSeq) return state
    val updated = reduceTaskEvent(state, event)
    return if (updated.isStreaming) updated.copy(activity = (state.activity ?: LiveActivity()).advance(event))
    else updated
}

private fun reduceTaskEvent(state: AgentUiState, event: AstraTaskEvent): AgentUiState {
    val nextSeq = maxOf(state.lastSeq, event.seq)
    val list = state.timeline.toMutableList()
    return when (event) {
        is AstraTaskEvent.DeviceAction -> {
            val card = TimelineItem.Confirmation(event.proposal)
            if (list.none { it.itemId == card.itemId }) list.add(card)
            state.copy(lastSeq = nextSeq, timeline = list)
        }
        is AstraTaskEvent.Step -> {
            val lastIdx = list.lastIndex
            if (lastIdx >= 0 && list[lastIdx] is TimelineItem.StepChip) {
                list[lastIdx] =
                    TimelineItem.StepChip(
                        itemId = "step_${event.seq}",
                        phase = event.phase,
                        message = event.message,
                    )
            } else {
                list.add(
                    TimelineItem.StepChip(
                        itemId = "step_${event.seq}",
                        phase = event.phase,
                        message = event.message,
                    ),
                )
            }
            state.copy(lastSeq = nextSeq, timeline = list)
        }

        is AstraTaskEvent.Token -> {
            // Remove trailing ephemeral step chip once assistant begins emitting tokens.
            if (list.lastOrNull() is TimelineItem.StepChip) {
                list.removeAt(list.lastIndex)
            }
            val last = list.lastOrNull()
            if (last is TimelineItem.AssistantBubble && last.streaming) {
                val updated =
                    if (event.channel == "reasoning") {
                        last.copy(reasoning = last.reasoning + event.delta)
                    } else {
                        last.copy(text = last.text + event.delta)
                    }
                list[list.lastIndex] = updated
            } else {
                list.add(
                    TimelineItem.AssistantBubble(
                        itemId = "asst_${event.seq}",
                        text = if (event.channel == "reasoning") "" else event.delta,
                        reasoning = if (event.channel == "reasoning") event.delta else "",
                        streaming = true,
                    ),
                )
            }
            state.copy(lastSeq = nextSeq, timeline = list)
        }

        is AstraTaskEvent.ToolCall -> {
            if (list.lastOrNull() is TimelineItem.StepChip) list.removeAt(list.lastIndex)
            // Close any active streaming assistant bubble before tool execution.
            val last = list.lastOrNull()
            if (last is TimelineItem.AssistantBubble && last.streaming) {
                list[list.lastIndex] = last.copy(streaming = false)
            }
            val card =
                TimelineItem.ToolCallCard(
                    itemId = "tool_${event.callId}_${event.seq}",
                    callId = event.callId,
                    turn = event.turn,
                    name = event.name,
                    argumentsJson = event.argumentsJson,
                    inProgress = true,
                )
            // llama may reuse call_0 in every completion.
            list.add(card)
            state.copy(lastSeq = nextSeq, timeline = list)
        }

        is AstraTaskEvent.ToolResult -> {
            val idx =
                list.indexOfLast { it is TimelineItem.ToolCallCard && it.callId == event.callId && it.turn == event.turn }
            if (idx >= 0) {
                val existing = list[idx] as TimelineItem.ToolCallCard
                list[idx] =
                    existing.copy(
                        resultJson = event.resultJson,
                        ok = event.ok,
                        durationMs = event.durationMs,
                        inProgress = false,
                    )
            } else {
                list.add(
                    TimelineItem.ToolCallCard(
                        itemId = "tool_res_${event.callId}_${event.seq}",
                        callId = event.callId,
                        turn = event.turn,
                        name = event.name,
                        argumentsJson = "{}",
                        resultJson = event.resultJson,
                        ok = event.ok,
                        durationMs = event.durationMs,
                        inProgress = false,
                    ),
                )
            }
            state.copy(lastSeq = nextSeq, timeline = list)
        }

        is AstraTaskEvent.Metrics -> {
            val idx = list.indexOfLast { it is TimelineItem.AssistantBubble && it.streaming }
            if (idx >= 0) {
                val b = list[idx] as TimelineItem.AssistantBubble
                list[idx] = b.copy(metrics = event.metrics)
            }
            state.copy(lastSeq = nextSeq, timeline = list)
        }

        is AstraTaskEvent.Done -> {
            if (list.lastOrNull() is TimelineItem.StepChip) {
                list.removeAt(list.lastIndex)
            }
            val idx = list.indexOfLast { it is TimelineItem.AssistantBubble && it.streaming }
            if (idx >= 0) {
                val b = list[idx] as TimelineItem.AssistantBubble
                val finalText = event.answer.ifEmpty { b.text }
                list[idx] = b.copy(text = finalText, streaming = false)
            } else if (event.answer.isNotBlank()) {
                list.add(
                    TimelineItem.AssistantBubble(
                        itemId = "asst_done_${event.seq}",
                        text = event.answer,
                        streaming = false,
                    ),
                )
            }
            state.copy(
                lastSeq = nextSeq,
                timeline = list,
                activeTaskStatus = event.status,
                isStreaming = false,
                activity = null,
            )
        }

        is AstraTaskEvent.Error -> {
            if (list.lastOrNull() is TimelineItem.StepChip) {
                list.removeAt(list.lastIndex)
            }
            list.add(
                TimelineItem.ErrorCard(
                    itemId = "err_${event.seq}",
                    code = event.code,
                    message = event.message,
                ),
            )
            state.copy(
                lastSeq = nextSeq,
                timeline = list,
                activeTaskStatus = "failed",
                isStreaming = false,
                activity = null,
                error = event.message,
            )
        }
    }
}
