package com.buberlo.astraagent.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Base64
import androidx.core.content.ContextCompat
import com.buberlo.astraagent.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

enum class DaemonSyncPhase { IDLE, CHECKING, SENDING, INSTALLING, DONE, FAILED, SKIPPED }

data class DaemonSyncUiState(
    val appVersion: String = BuildConfig.VERSION_NAME,
    val daemonVersion: String = "",
    val daemonReachable: Boolean = false,
    val phase: DaemonSyncPhase = DaemonSyncPhase.IDLE,
    val progress: Int = 0,
    val message: String = "Not checked yet.",
    val inProgress: Boolean = false,
)

/**
 * Installs the daemon/Termux sources bundled in this APK into ~/.astra-agent-stack/repo
 * through Termux RUN_COMMAND (the same Termux execution path the setup actions use).
 * The payload travels as base64 on the command's stdin, so no shared storage is needed.
 */
object DaemonSyncManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(DaemonSyncUiState())
    val state: StateFlow<DaemonSyncUiState> = _state.asStateFlow()

    @Volatile
    private var autoChecked = false

    /** Runs the automatic check once per process. */
    fun autoSyncOnStart(context: Context) {
        if (autoChecked) return
        autoChecked = true
        request(context, force = false)
    }

    fun request(context: Context, force: Boolean) {
        val app = context.applicationContext
        if (!mutex.tryLock()) return
        scope.launch {
            try {
                run(app, force)
            } catch (err: Exception) {
                set(DaemonSyncPhase.FAILED, 0, "Daemon sync failed: ${err.message ?: err.javaClass.simpleName}", false)
            } finally {
                mutex.unlock()
            }
        }
    }

    private fun set(phase: DaemonSyncPhase, progress: Int, message: String, inProgress: Boolean) {
        _state.update { it.copy(phase = phase, progress = progress, message = message, inProgress = inProgress) }
    }

    private suspend fun run(context: Context, force: Boolean) {
        val appVersion = BuildConfig.VERSION_NAME
        val api = AstraApi(AstraPreferences(context))
        set(DaemonSyncPhase.CHECKING, 5, "Checking daemon version…", true)
        var health = api.health()
        // The daemon may still be starting; give it a few seconds before treating it as missing.
        var tries = 0
        while (!health.ok && tries < 5) {
            delay(2_000)
            health = api.health()
            tries++
        }
        _state.update { it.copy(daemonReachable = health.ok, daemonVersion = if (health.ok) health.version else "") }
        val decision = DaemonSyncLogic.decide(health.ok, health.version, appVersion)
        val baseUrl = AstraPreferences(context).baseUrl
        if (!DaemonSyncLogic.isLocalDaemonUrl(baseUrl)) {
            set(DaemonSyncPhase.SKIPPED, 100, "Daemon URL $baseUrl is not on this device; daemon sync skipped.", false)
            return
        }
        if (force && decision == DaemonSyncLogic.Decision.DAEMON_NEWER) {
            set(
                DaemonSyncPhase.SKIPPED,
                100,
                "Daemon ${health.version} is newer than app $appVersion; not downgrading.",
                false,
            )
            return
        }
        if (!force && decision != DaemonSyncLogic.Decision.SYNC) {
            val msg =
                if (decision == DaemonSyncLogic.Decision.DAEMON_NEWER) {
                    "Daemon ${health.version} is newer than app $appVersion; left unchanged."
                } else {
                    "Daemon is up to date (${health.version})."
                }
            set(DaemonSyncPhase.SKIPPED, 100, msg, false)
            return
        }
        val before = if (health.ok) health.version else ""
        val beforePid = if (health.ok) health.pid else 0L

        val bridge = TermuxBridge(context)
        val packages = bridge.inspectPackages()
        if (!packages.termuxInstalled) {
            set(DaemonSyncPhase.FAILED, 0, "Termux is not installed; cannot update the daemon.", false)
            return
        }
        if (!packages.runCommandPermissionGranted) {
            set(DaemonSyncPhase.FAILED, 0, "Termux RUN_COMMAND permission is not granted.", false)
            return
        }

        set(DaemonSyncPhase.SENDING, 20, "Sending bundled daemon sources $appVersion to Termux…", true)
        val payload =
            withContext(Dispatchers.IO) {
                val script = context.assets.open(DaemonSyncLogic.ASSET_SCRIPT).use { it.readBytes() }
                val tarball = context.assets.open(DaemonSyncLogic.ASSET_TARBALL).use { it.readBytes() }
                DaemonSyncLogic.buildStdinPayload(script, tarball) { Base64.encodeToString(it, Base64.NO_WRAP) }
            }
        val intent =
            Intent(TermuxCommandHelper.ACTION_RUN_COMMAND).apply {
                component =
                    ComponentName(
                        TermuxCommandHelper.TERMUX_PACKAGE,
                        TermuxCommandHelper.TERMUX_RUN_COMMAND_SERVICE,
                    )
                putExtra(TermuxCommandHelper.EXTRA_COMMAND_PATH, TermuxCommandHelper.TERMUX_BASH_PATH)
                putExtra(
                    TermuxCommandHelper.EXTRA_ARGUMENTS,
                    arrayOf("-c", DaemonSyncLogic.buildSyncCommand(appVersion)),
                )
                putExtra(TermuxCommandHelper.EXTRA_WORKDIR, TermuxCommandHelper.TERMUX_HOME_DIR)
                putExtra(TermuxCommandHelper.EXTRA_BACKGROUND, true)
                putExtra(DaemonSyncLogic.EXTRA_STDIN, payload)
            }
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (err: Exception) {
            set(DaemonSyncPhase.FAILED, 0, "Could not start Termux command: ${err.message}", false)
            return
        }

        set(DaemonSyncPhase.INSTALLING, 40, "Installing sources and restarting the daemon…", true)
        val deadline = System.currentTimeMillis() + 120_000
        var sawDown = false
        while (System.currentTimeMillis() < deadline) {
            delay(2_000)
            val h = api.health()
            if (!h.ok) {
                sawDown = true
                _state.update { it.copy(progress = (it.progress + 2).coerceAtMost(85)) }
                continue
            }
            _state.update { it.copy(daemonReachable = true, daemonVersion = h.version) }
            // Success requires the daemon to have restarted: it went down, reported another
            // version before, or (daemon >= 1.4.0) runs under a new pid.
            val restarted = sawDown || before != appVersion || (beforePid != 0L && h.pid != 0L && h.pid != beforePid)
            if (h.version == appVersion && restarted) {
                set(DaemonSyncPhase.DONE, 100, "Daemon sources installed; daemon reports ${h.version}.", false)
                return
            }
        }
        val last = api.health()
        _state.update { it.copy(daemonReachable = last.ok, daemonVersion = if (last.ok) last.version else "") }
        if (last.ok && last.version == appVersion && beforePid == 0L && !sawDown && before == appVersion) {
            // Daemon older than 1.4.0 reports no pid; a very fast same-version reinstall may be missed.
            set(DaemonSyncPhase.DONE, 100, "Daemon reports ${last.version} (restart not observed).", false)
            return
        }
        set(
            DaemonSyncPhase.FAILED,
            0,
            "Daemon did not report version $appVersion within 2 minutes" +
                (if (last.ok) " (still ${last.version})." else " (daemon unreachable).") +
                " See ~/.astra-agent-stack/logs/daemon-sync.log in Termux.",
            false,
        )
    }
}
