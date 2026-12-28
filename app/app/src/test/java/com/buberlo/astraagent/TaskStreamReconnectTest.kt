package com.buberlo.astraagent

import com.buberlo.astraagent.data.AstraTaskEvent
import com.buberlo.astraagent.viewmodel.AgentUiState
import com.buberlo.astraagent.viewmodel.TaskStreamReconnect
import com.buberlo.astraagent.viewmodel.TimelineItem
import com.buberlo.astraagent.viewmodel.applyTaskEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskStreamReconnectTest {
    @Test
    fun backoffGrowsExponentiallyAndCaps() {
        assertEquals(1_000L, TaskStreamReconnect.backoffMs(1))
        assertEquals(2_000L, TaskStreamReconnect.backoffMs(2))
        assertEquals(8_000L, TaskStreamReconnect.backoffMs(4))
        assertEquals(15_000L, TaskStreamReconnect.backoffMs(5))
        assertEquals(15_000L, TaskStreamReconnect.backoffMs(50))
    }

    @Test
    fun terminalStatusesStopReconnecting() {
        assertFalse(TaskStreamReconnect.isTerminal("running"))
        assertFalse(TaskStreamReconnect.isTerminal("queued"))
        assertTrue(TaskStreamReconnect.isTerminal("completed"))
        assertTrue(TaskStreamReconnect.isTerminal("failed"))
        assertTrue(TaskStreamReconnect.isTerminal("cancelled"))
    }

    @Test
    fun replayedFramesAfterReconnectAreIgnored() {
        val first = applyTaskEvent(AgentUiState(isStreaming = true), AstraTaskEvent.Token(5, 1, "Hello ", "content"))
        val second = applyTaskEvent(first, AstraTaskEvent.Token(6, 1, "world", "content"))
        val replayed = applyTaskEvent(second, AstraTaskEvent.Token(6, 1, "world", "content"))
        assertEquals(second, replayed)
        val bubble = replayed.timeline.single() as TimelineItem.AssistantBubble
        assertEquals("Hello world", bubble.text)
        assertEquals(6, replayed.lastSeq)
    }
}
