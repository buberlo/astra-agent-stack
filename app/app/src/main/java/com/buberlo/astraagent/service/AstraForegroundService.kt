package com.buberlo.astraagent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.buberlo.astraagent.MainActivity
import com.buberlo.astraagent.R
import com.buberlo.astraagent.data.AstraApi
import com.buberlo.astraagent.data.AstraPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class AstraForegroundService : Service() {

    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var api: AstraApi

    override fun onCreate() {
        super.onCreate()
        api = AstraApi(AstraPreferences(this))
        acquireWakeLock()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Starting…"))
        scope.launch { pollStatusLoop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVER -> scope.launch { api.stopServer() }
            ACTION_RESTART_SERVER -> scope.launch { api.restartServerFromPrefs() }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private suspend fun pollStatusLoop() {
        while (true) {
            val summary = runCatching { api.fetchStatusSummary() }.getOrElse { "Daemon unreachable" }
            val notification = buildNotification(summary)
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, notification)
            delay(5_000)
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock =
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AstraAgent::FgService").apply {
                setReferenceCounted(false)
                acquire()
            }
    }

    private fun createChannel() {
        val channel =
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.channel_desc)
            }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(body: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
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
            .addAction(0, "Stop", stopIntent)
            .addAction(0, "Restart", restartIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "astra_agent_service"
        const val NOTIFICATION_ID = 42
        const val ACTION_STOP_SERVER = "com.buberlo.astraagent.STOP_SERVER"
        const val ACTION_RESTART_SERVER = "com.buberlo.astraagent.RESTART_SERVER"
    }
}