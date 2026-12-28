package com.buberlo.astraagent

import com.buberlo.astraagent.service.InferenceAwake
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
}
