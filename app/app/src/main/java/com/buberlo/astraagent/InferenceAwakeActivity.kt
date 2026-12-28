package com.buberlo.astraagent

import android.os.Bundle
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.buberlo.astraagent.service.InferenceAwake
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.ui.theme.AstraTheme
import kotlinx.coroutines.launch

class InferenceAwakeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (InferenceAwake.status.value == null) {
            finish()
            return
        }
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0.05f }

        lifecycleScope.launch {
            InferenceAwake.status.collect { if (it == null) finish() }
        }
        setContent {
            AstraTheme {
                Column(
                    Modifier.fillMaxSize().background(Color.Black),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Inference running", color = AstraPalette.Secondary)
                    Text(InferenceAwake.status.collectAsState().value.orEmpty(), color = AstraPalette.Secondary.copy(alpha = 0.65f))
                    OutlinedButton(onClick = InferenceAwake::stopForCurrentRun) {
                        Text("Return and stop keeping awake", color = AstraPalette.Secondary)
                    }
                }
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
}
