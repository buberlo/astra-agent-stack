package com.buberlo.astraagent.service

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.buberlo.astraagent.InferenceAwakeActivity
import com.buberlo.astraagent.MainActivity
import com.buberlo.astraagent.R
import com.buberlo.astraagent.data.AstraApi
import com.buberlo.astraagent.data.AstraPreferences
import com.buberlo.astraagent.data.DaemonSyncLogic
import com.buberlo.astraagent.data.TermuxBridge
import com.buberlo.astraagent.data.hasFullScreenIntentAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AstraForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val watchdog = WatchdogPolicy()
    private var awaitingRecovery = false
    private var recoveryTimeout: kotlinx.coroutines.Job? = null
    private var bootCheckStarted = false
    private lateinit var prefs: AstraPreferences
    private lateinit var stopObserving: () -> Unit
    private lateinit var api: AstraApi

    override fun onCreate() {
        super.onCreate()
        prefs = AstraPreferences(this)
        api = AstraApi(prefs)
        stopObserving = prefs.observeKeepScreenAwake { enabled ->
            if (!enabled) InferenceAwake.update(null)
        }
        acquireWakeLock()
        acquireWifiLock()
        createChannel()
        try {
            startForegroundSpecialUse(buildNotification("Supervising local Astra daemon…"))
        } catch (error: RuntimeException) {
            Log.w(TAG, "Foreground supervision unavailable", error)
            stopSupervision()
            stopSelf()
            return
        }
        _isRunning.value = true
        scope.launch(Dispatchers.Main.immediate) { observeAwakeWindows() }
        scope.launch { pollStatusLoop() }
        // The UI owns source installation. Boot supervision only starts provisioned stacks.
        scope.launch { watchdogLoop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!scope.isActive) return START_NOT_STICKY
        _isRunning.value = true
        if (wakeLock?.isHeld != true) {
            acquireWakeLock()
        }
        if (wifiLock?.isHeld != true) acquireWifiLock()
        if (!bootCheckStarted && intent?.getBooleanExtra(EXTRA_ENSURE_DAEMON_ON_BOOT, false) == true) {
            bootCheckStarted = true
            scope.launch { ensureDaemonOnBoot() }
        }
        when (intent?.action) {
            ACTION_STOP_SERVER -> scope.launch { runCatching { api.stopServer() } }
            ACTION_RESTART_SERVER -> scope.launch { runCatching { api.restartServer() } }
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int) {
        stopSupervision()
        _isRunning.value = false
        stopSelf(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSupervision()
        _isRunning.value = false
        stopSelf(startId)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopObserving()
        stopSupervision()
        _isRunning.value = false
        super.onDestroy()
    }

    private fun startForegroundSpecialUse(notification: Notification) {
        val type =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private suspend fun ensureDaemonOnBoot() {
        repeat(2) {
            delay(3_000)
            if (!prefs.autoStartOnBoot) return
            if (api.health().ok) {
                recordHealthy()
                return
            }
        }
        restartIfNeeded(boot = true)
    }

    private suspend fun watchdogLoop() {
        while (scope.isActive) {
            delay(WatchdogPolicy.CHECK_INTERVAL_MS)
            when {
                !prefs.watchdogEnabled -> watchdog.healthy()
                api.health().ok -> recordHealthy()
                else -> restartIfNeeded(boot = false)
            }
        }
    }

    @Synchronized
    private fun recordHealthy() {
        watchdog.healthy()
        if (awaitingRecovery) {
            _watchdogLastRecoveryMs.value = System.currentTimeMillis()
            awaitingRecovery = false
            _recovering.value = false
        }
    }

    @Synchronized
    private fun restartIfNeeded(boot: Boolean) {
        if (!scope.isActive || !DaemonSyncLogic.isLocalDaemonUrl(prefs.baseUrl)) return
        val now = SystemClock.elapsedRealtime()
        val allowed = if (boot) {
            prefs.autoStartOnBoot && prefs.stackProvisioned && watchdog.reserveRestart(now)
        } else {
            prefs.watchdogEnabled && watchdog.missed(now, prefs.stackProvisioned)
        }
        if (!allowed) return
        val launched = runCatching { TermuxBridge.startDaemon(this) }
            .onFailure { Log.w(TAG, "Termux daemon start failed", it) }
            .getOrDefault(false)
        if (launched && !boot) {
            _watchdogRestartCount.value++
            awaitingRecovery = true
            recoveryTimeout?.cancel()
            _recovering.value = true
            recoveryTimeout = scope.launch {
                delay(WatchdogPolicy.CHECK_INTERVAL_MS)
                _recovering.value = false
            }
        }
    }

    private suspend fun pollStatusLoop() {
        val nm = getSystemService(NotificationManager::class.java)
        val power = getSystemService(PowerManager::class.java)
        val keyguard = getSystemService(KeyguardManager::class.java)
        while (scope.isActive) {
            val status = runCatching { api.status() }.getOrNull()
            val summary = status?.let(api::statusSummary) ?: "Daemon unreachable"
            if (status != null) recordHealthy()
            val work = if (prefs.keepScreenAwake) status?.activeWork(::runningTaskOrJob) else null
            withContext(Dispatchers.Main.immediate) {
                InferenceAwake.update(
                    work.takeIf { prefs.keepScreenAwake },
                    lockedOrScreenOff = keyguard.isKeyguardLocked || !power.isInteractive,
                )
            }
            _wakeLockHeld.value = wakeLock?.isHeld == true
            _wifiLockHeld.value = wifiLock?.isHeld == true
            // The full-screen-intent app-op can change while the awake notification is showing.
            withContext(Dispatchers.Main.immediate) { refreshAwakeNotificationAccess() }
            runCatching { nm.notify(NOTIFICATION_ID, buildNotification(summary)) }
            delay(5_000)
        }
    }

    private fun runningTaskOrJob(): String? {
        // Chat turns run as daemon tasks. Throughput can reflect a previous generation.
        if (runCatching { api.listTasks().any { it.status == "running" } }.getOrDefault(false)) {
            return "Task running"
        }
        return if (runCatching { api.listJobs(status = "running").isNotEmpty() }.getOrDefault(false)) {
            "Job running"
        } else null
    }

    private suspend fun observeAwakeWindows() {
        val manager = getSystemService(NotificationManager::class.java)
        // Let Android decide whether to launch or present a heads-up notification.
        InferenceAwake.notificationMode.collect { mode ->
            if (mode != InferenceAwake.NotificationMode.NONE) {
                // A heads-up notification posted before locking needs a fresh full-screen intent.
                if (awakeNotificationPosted && mode == InferenceAwake.NotificationMode.LOCKED) {
                    manager.cancel(AWAKE_NOTIFICATION_ID)
                }
                runCatching {
                    manager.notify(AWAKE_NOTIFICATION_ID, awakeNotification(hasFullScreenIntentAccess()))
                }
            } else {
                awakeNotificationPosted = false
                awakeNotificationFullScreen = null
                manager.cancel(AWAKE_NOTIFICATION_ID)
            }
        }
    }

    private var awakeNotificationPosted = false
    private var awakeNotificationFullScreen: Boolean? = null

    /** Re-posts the awake notification only when full-screen-intent access changed since it was posted. */
    private fun refreshAwakeNotificationAccess() {
        if (!awakeNotificationPosted || InferenceAwake.status.value == null) return
        val fullScreen = hasFullScreenIntentAccess()
        if (fullScreen != awakeNotificationFullScreen) {
            val manager = getSystemService(NotificationManager::class.java)
            // An in-place update with onlyAlertOnce would not fire a newly attached full-screen intent.
            if (fullScreen) manager.cancel(AWAKE_NOTIFICATION_ID)
            runCatching { manager.notify(AWAKE_NOTIFICATION_ID, awakeNotification(fullScreen)) }
        }
    }

    private fun awakeNotification(fullScreen: Boolean): Notification {
        awakeNotificationPosted = true
        awakeNotificationFullScreen = fullScreen
        val open = PendingIntent.getActivity(
            this,
            3,
            Intent(this, InferenceAwakeActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = awakeNotificationText(fullScreen)
        if (!fullScreen) Log.w(TAG, text)
        return NotificationCompat.Builder(this, AWAKE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Inference running")
            .setContentText(text)
            .apply { if (!fullScreen) setStyle(NotificationCompat.BigTextStyle().bigText(text)) }
            .setContentIntent(open)
            .addAction(0, "Keep awake", open)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .apply { if (fullScreen) setFullScreenIntent(open, true) }
            .build()
    }

    private fun acquireWakeLock() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl =
                wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                    setReferenceCounted(false)
                }
            if (!wl.isHeld) {
                wl.acquire()
            }
            wakeLock = wl
            _wakeLockHeld.value = wl.isHeld
        }.onFailure {
            _wakeLockHeld.value = false
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        runCatching {
            val manager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            val lock = wifiLock ?: manager.createWifiLock(mode, "AstraAgent::SupervisorWifiLock").apply {
                setReferenceCounted(false)
            }
            if (!lock.isHeld) lock.acquire()
            wifiLock = lock
            _wifiLockHeld.value = lock.isHeld
        }.onFailure {
            _wifiLockHeld.value = false
            Log.w(TAG, "Wi-Fi lock unavailable", it)
        }
    }

    private fun stopSupervision() {
        scope.cancel()
        _recovering.value = false
        getSystemService(NotificationManager::class.java).cancel(AWAKE_NOTIFICATION_ID)
        InferenceAwake.update(null)
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
        wifiLock = null
        _wifiLockHeld.value = false
        wakeLock = null
        _wakeLockHeld.value = false
    }

    private fun createChannel() {
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.channel_desc)
            }
        val awake = NotificationChannel(
            AWAKE_CHANNEL_ID,
            "Keep screen awake during inference",
            NotificationManager.IMPORTANCE_HIGH,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(channel, awake))
    }

    private fun buildNotification(body: String): Notification {
        val openIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val stopIntent =
            PendingIntent.getService(
                this,
                1,
                Intent(this, AstraForegroundService::class.java).setAction(ACTION_STOP_SERVER),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val restartIntent =
            PendingIntent.getService(
                this,
                2,
                Intent(this, AstraForegroundService::class.java).setAction(ACTION_RESTART_SERVER),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(body)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Stop", stopIntent)
            .addAction(0, "Restart", restartIntent)
            .build()
    }

    companion object {
        private const val TAG = "AstraForegroundService"
        const val EXTRA_ENSURE_DAEMON_ON_BOOT = "com.buberlo.astraagent.ENSURE_DAEMON_ON_BOOT"
        private const val AWAKE_CHANNEL_ID = "astra_inference_awake"
        private const val AWAKE_NOTIFICATION_ID = 43
        const val CHANNEL_ID = "astra_agent_service"
        const val NOTIFICATION_ID = 42
        const val WAKE_LOCK_TAG = "AstraAgent::SupervisorWakeLock"
        const val ACTION_STOP_SERVER = "com.buberlo.astraagent.STOP_SERVER"
        const val ACTION_RESTART_SERVER = "com.buberlo.astraagent.RESTART_SERVER"

        private val _wifiLockHeld = MutableStateFlow(false)
        val wifiLockHeld: StateFlow<Boolean> = _wifiLockHeld.asStateFlow()

        private val _recovering = MutableStateFlow(false)
        val recovering = _recovering.asStateFlow()
        private val _watchdogRestartCount = MutableStateFlow(0)
        val watchdogRestartCount: StateFlow<Int> = _watchdogRestartCount.asStateFlow()

        private val _watchdogLastRecoveryMs = MutableStateFlow<Long?>(null)
        val watchdogLastRecoveryMs: StateFlow<Long?> = _watchdogLastRecoveryMs.asStateFlow()

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _wakeLockHeld = MutableStateFlow(false)
        val wakeLockHeld: StateFlow<Boolean> = _wakeLockHeld.asStateFlow()
    }
}

internal fun awakeNotificationText(fullScreen: Boolean): String =
    if (fullScreen) "Tap to keep the screen dim and awake."
    else "Full-screen intent not allowed: tap Keep awake to open the dim screen"
