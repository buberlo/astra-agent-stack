package com.buberlo.astraagent.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.buberlo.astraagent.data.AstraApi
import com.buberlo.astraagent.data.AstraPreferences
import com.buberlo.astraagent.viewmodel.AstraViewModel

@Composable
fun SetupModelsScreen(vm: AstraViewModel) {
    val context = LocalContext.current
    val api = AstraApi(AstraPreferences(context))
    val bootstrap = api.bootstrapTermuxCommand()

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Setup & Models", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Curated GGUF targets for 12 GB RAM: Qwen3-4B, Qwen2.5-Coder-7B, Llama-3.2-3B, Gemma-3-4B (Q4_K_M).",
            style = MaterialTheme.typography.bodyMedium,
        )
        Button(onClick = { vm.runSetup("bootstrap") }, modifier = Modifier.fillMaxWidth()) {
            Text("Run Termux bootstrap job")
        }
        Button(onClick = { vm.runSetup("install-llama") }, modifier = Modifier.fillMaxWidth()) {
            Text("Build / update llama-server")
        }
        Button(
            onClick = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("bootstrap", bootstrap))
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Copy Termux bootstrap one-liner")
        }
        Text(bootstrap, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
    }
}