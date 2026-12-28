package com.buberlo.astraagent

import com.buberlo.astraagent.data.AstraJsonParser
import com.buberlo.astraagent.data.DaemonStatus
import com.buberlo.astraagent.service.InferenceAwake
import com.buberlo.astraagent.service.activeWork
import org.json.JSONObject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceAwakeTest {
    @After
    fun reset() {
        InferenceAwake.update(null)
    }

    @Test
    fun stopSuppressesFurtherPollsUntilIdle() {
        InferenceAwake.update("Task running")
        InferenceAwake.stopForCurrentRun()
        assertNull(InferenceAwake.status.value)
        InferenceAwake.update("Job running")
        assertNull(InferenceAwake.status.value)
        InferenceAwake.update(null)
        InferenceAwake.update("Benchmark running")
        assertEquals("Benchmark running", InferenceAwake.status.value)
    }

    @Test
    fun offerAwakeScreenOnlyWhileBusyWithNoVisibleWindow() = runTest {
        assertFalse(InferenceAwake.notificationNeeded.first())
        InferenceAwake.update("Task running")
        assertTrue(InferenceAwake.notificationNeeded.first())
        InferenceAwake.windowStarted()
        try {
            assertFalse(InferenceAwake.notificationNeeded.first())
        } finally {
            InferenceAwake.windowStopped()
        }
        assertTrue(InferenceAwake.notificationNeeded.first())
        InferenceAwake.update(null)
        assertFalse(InferenceAwake.notificationNeeded.first())
    }

    @Test
    fun remoteSlotWakesLockedDeviceEvenWithVisibleApp() = runTest {
        val status = AstraJsonParser.parseStatus(JSONObject(
            """{"llama_server":{"slots":[null,{"is_processing":false},{"is_processing":true}]}}"""
        ))
        val work = status.activeWork { error("Slot activity is sufficient") }
        assertEquals("Inference running", work)
        InferenceAwake.windowStarted()
        try {
            InferenceAwake.update(work, lockedOrScreenOff = true)
            assertTrue(InferenceAwake.notificationNeeded.first())
            InferenceAwake.update(work, lockedOrScreenOff = false)
            assertFalse(InferenceAwake.notificationNeeded.first())
            InferenceAwake.update(null, lockedOrScreenOff = true)
            assertFalse(InferenceAwake.notificationNeeded.first())
        } finally {
            InferenceAwake.windowStopped()
        }
    }

    @Test
    fun taskAndBenchmarkAndServerFlagEachAvoidFallback() {
        val tasks = AstraJsonParser.parseStatus(JSONObject("""{"running_tasks":3}"""))
        assertEquals(3, tasks.runningTasks)
        assertEquals("Task running", tasks.activeWork { error("Unexpected fallback") })
        val benchmark = DaemonStatus(benchmarkRunning = true)
        assertEquals("Benchmark running", benchmark.activeWork { error("Unexpected fallback") })
        val server = AstraJsonParser.parseStatus(JSONObject("""{"llama_server":{"is_processing":true}}"""))
        assertEquals("Inference running", server.activeWork { error("Unexpected fallback") })
    }

    @Test
    fun legacyAndIdleServersUseJobFallbackAndIgnoreOldThroughput() {
        for (raw in listOf("{}", """{"llama_server":{"tok_per_sec":42,"slots":[{},{"is_processing":false}]}}""")) {
            val status = AstraJsonParser.parseStatus(JSONObject(raw))
            assertEquals(0, status.runningTasks)
            assertFalse(status.llamaServer.isProcessing)
            assertNull(status.activeWork { null })
            assertEquals("Job running", status.activeWork { "Job running" })
        }
    }

    @Test
    fun lockingDuringBackgroundWorkRequestsFreshNotification() = runTest {
        InferenceAwake.update("Inference running")
        assertEquals(InferenceAwake.NotificationMode.BACKGROUND, InferenceAwake.notificationMode.first())
        InferenceAwake.update("Inference running", true)
        assertEquals(InferenceAwake.NotificationMode.LOCKED, InferenceAwake.notificationMode.first())
    }

    @Test
    fun lockDoesNotOverrideExplicitStop() = runTest {
        InferenceAwake.update("Inference running", true)
        InferenceAwake.stopForCurrentRun()
        InferenceAwake.update("Inference running", true)
        assertFalse(InferenceAwake.notificationNeeded.first())
    }
}
