package com.buberlo.astraagent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.buberlo.astraagent.MainActivity
import com.buberlo.astraagent.R
import com.buberlo.astraagent.data.AstraApi
import com.buberlo.astraagent.data.AstraPreferences
import com.buberlo.astraagent.data.DaemonSyncManager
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
    private var screenLock: PowerManager.WakeLock? = null
    private lateinit var prefs: AstraPreferences
    private lateinit var stopObserving: () -> Unit
    private lateinit var api: AstraApi

    override fun onCreate() {
        super.onCreate()
        prefs = AstraPreferences(this)
        api = AstraApi(prefs)
        stopObserving = prefs.observeKeepScreenAwake { enabled ->
            if (!enabled) releaseScreenLock()
        }
        acquireWakeLock()
        createChannel()
        startForegroundSpecialUse(buildNotification("Supervising local Astra daemon…"))
        _isRunning.value = true
        scope.launch { pollStatusLoop() }
        DaemonSyncManager.autoSyncOnStart(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        _isRunning.value = true
        if (wakeLock?.isHeld != true) {
            acquireWakeLock()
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

    private suspend fun pollStatusLoop() {
        val nm = getSystemService(NotificationManager::class.java)
        while (scope.isActive) {
            val status = runCatching { api.status() }.getOrNull()
            val summary = status?.let(api::statusSummary) ?: "Daemon unreachable"
            val busy = prefs.keepScreenAwake && status != null &&
                (status.benchmarkRunning || hasRunningTasksOrJobs())
            // Serialize acquisition with preference changes and service shutdown.
            withContext(Dispatchers.Main.immediate) {
                if (busy && prefs.keepScreenAwake) renewScreenLock() else releaseScreenLock()
            }
            _wakeLockHeld.value = wakeLock?.isHeld == true
            runCatching { nm.notify(NOTIFICATION_ID, buildNotification(summary)) }
            delay(5_000)
        }
    }

    private fun hasRunningTasksOrJobs(): Boolean {
        // Chat turns run as daemon tasks. Throughput can reflect a previous generation.
        return runCatching { api.listTasks().any { it.status == "running" } }.getOrDefault(false) ||
            runCatching { api.listJobs(status = "running").isNotEmpty() }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private fun renewScreenLock() {
        runCatching {
            val lock = screenLock ?: getSystemService(PowerManager::class.java).newWakeLock(
                PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
                "AstraAgent::TaskScreen",
            ).apply {
                // Each poll replaces the timeout and a single release ends the hold.
                setReferenceCounted(false)
                screenLock = this
            }
            lock.acquire(10 * 60 * 1_000L)
        }
    }

    private fun releaseScreenLock() {
        runCatching { screenLock?.let { if (it.isHeld) it.release() } }
        screenLock = null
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

    private fun stopSupervision() {
        scope.cancel()
        releaseScreenLock()
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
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
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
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
        const val CHANNEL_ID = "astra_agent_service"
        const val NOTIFICATION_ID = 42
        const val WAKE_LOCK_TAG = "AstraAgent::SupervisorWakeLock"
        const val ACTION_STOP_SERVER = "com.buberlo.astraagent.STOP_SERVER"
        const val ACTION_RESTART_SERVER = "com.buberlo.astraagent.RESTART_SERVER"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _wakeLockHeld = MutableStateFlow(false)
        val wakeLockHeld: StateFlow<Boolean> = _wakeLockHeld.asStateFlow()
    }
}
