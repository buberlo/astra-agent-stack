package com.buberlo.astraagent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.buberlo.astraagent.service.AstraForegroundService
import com.buberlo.astraagent.service.InferenceAwake
import com.buberlo.astraagent.ui.AstraRootApp
import com.buberlo.astraagent.ui.theme.AstraTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            startAstraService()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureNotificationPermission()
        lifecycleScope.launch {
            InferenceAwake.status.collect { work ->
                if (work != null) window.addFlags(FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(FLAG_KEEP_SCREEN_ON)
            }
        }
        setContent {
            AstraTheme {
                AstraRootApp()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        InferenceAwake.windowStarted()
    }

    override fun onStop() {
        InferenceAwake.windowStopped()
        super.onStop()
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted =
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        startAstraService()
    }

    private fun startAstraService() {
        val intent = Intent(this, AstraForegroundService::class.java)
        ContextCompat.startForegroundService(this, intent)
    }
}