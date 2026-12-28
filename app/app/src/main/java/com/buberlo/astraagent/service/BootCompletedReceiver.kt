package com.buberlo.astraagent.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.buberlo.astraagent.data.AstraPreferences

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_LOCKED_BOOT_COMPLETED
        ) return

        runCatching {
            // Credential-encrypted preferences and Termux become available at unlock.
            if (context.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return
            if (!AstraPreferences(context).autoStartOnBoot) return
            val start = Intent(context, AstraForegroundService::class.java)
                .putExtra(AstraForegroundService.EXTRA_ENSURE_DAEMON_ON_BOOT, true)
            ContextCompat.startForegroundService(context, start)
        }.onFailure {
            Log.w("BootCompletedReceiver", "Unable to start Astra after boot", it)
        }
    }
}
