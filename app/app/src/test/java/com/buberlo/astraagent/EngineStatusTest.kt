package com.buberlo.astraagent

import com.buberlo.astraagent.data.LlamaServerStatus
import com.buberlo.astraagent.ui.screens.EngineStatus
import com.buberlo.astraagent.ui.screens.engineStatus
import com.buberlo.astraagent.viewmodel.DashboardUiState
import org.junit.Assert.assertEquals
import org.junit.Test

class EngineStatusTest {
    @Test
    fun offlineOverridesStaleHealthAndStartingPreventsDuplicateStarts() {
        val offline = DashboardUiState(llama = LlamaServerStatus(healthy = true))
        assertEquals(EngineStatus.OFFLINE, offline.engineStatus)
        val online = offline.copy(daemonReachable = true)
        assertEquals(EngineStatus.READY, online.engineStatus)
        assertEquals(EngineStatus.STANDBY, online.copy(llama = LlamaServerStatus()).engineStatus)
        listOf(
            LlamaServerStatus(status = "loading"),
            LlamaServerStatus(status = "starting"),
            LlamaServerStatus(pid = 42),
            LlamaServerStatus(running = true),
        ).forEach { assertEquals(EngineStatus.RUNNING, online.copy(llama = it).engineStatus) }
    }
}
