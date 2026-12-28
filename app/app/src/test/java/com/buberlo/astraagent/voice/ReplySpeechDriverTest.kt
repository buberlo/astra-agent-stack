package com.buberlo.astraagent.voice

import com.buberlo.astraagent.data.AstraTaskEvent
import com.buberlo.astraagent.data.TaskDetail
import com.buberlo.astraagent.data.TaskMessage
import com.buberlo.astraagent.viewmodel.AgentUiState
import com.buberlo.astraagent.viewmodel.ReplySpeechDriver
import com.buberlo.astraagent.viewmodel.TimelineItem
import com.buberlo.astraagent.viewmodel.applyTaskEvent
import org.junit.Assert.*
import org.junit.Test

class ReplySpeechDriverTest {
    private val said = mutableListOf<String>()
    private var state = AgentUiState(activeTaskId = "task", isStreaming = true, lastSeq = 10, timeline = listOf(
        TimelineItem.AssistantBubble("msg_1", "Historical answer."),
        TimelineItem.UserBubble("user_2", "User prompt."),
    ))
    private val driver = ReplySpeechDriver(state, "task", 2) { said += it }

    private fun emit(event: AstraTaskEvent) {
        state = applyTaskEvent(state, event)
        driver.observe(state)
    }

    private fun detail(answer: String, status: String = "completed") = TaskDetail(
        id = "task", title = "", status = status, prompt = "", currentTurn = 2,
        result = null, error = null, metrics = null, events = emptyList(),
        messages = listOf(TaskMessage(1, 1, "assistant", "Historical answer."), TaskMessage(7, 2, "assistant", answer)),
    )

    @Test fun reopeningReplaysTokensWithoutRepeatingSpeech() {
        val initial = state
        val first = AstraTaskEvent.Token(11, 2, "First. Sec", "content")
        emit(first)
        state = initial
        driver.reattach(state)
        emit(first)
        emit(AstraTaskEvent.Token(12, 2, "ond. Last", "content"))
        assertEquals(listOf("First.", "Second."), said)
    }

    @Test fun reconnectFlushesOnlyTheUnspokenSuffixDespiteNewIds() {
        emit(AstraTaskEvent.Token(11, 2, "First. Sec", "content"))
        val saved = detail("First. Second. Last")
        assertTrue(driver.finishWith(saved))
        assertTrue(driver.finishWith(saved))
        assertEquals(listOf("First.", "Second.", "Last"), said)
    }

    @Test fun reconnectRejectsFailuresAndOtherTurns() {
        emit(AstraTaskEvent.Token(11, 2, "First. Sec", "content"))
        assertFalse(driver.finishWith(detail("First. Second.", "cancelled")))
        assertFalse(driver.finishWith(detail("First. Second.", "failed")))
        assertFalse(driver.finishWith(detail("Other.").copy(currentTurn = 3)))
        assertEquals(listOf("First."), said)
    }

    @Test fun reconnectSkipsRewrittenPrefix() {
        emit(AstraTaskEvent.Token(11, 2, "First. Sec", "content"))
        assertTrue(driver.finishWith(detail("Rewritten. Second.")))
        assertEquals(listOf("First."), said)
    }

    @Test fun reconnectAfterToolReadsNewAnswerWithoutTokens() {
        emit(AstraTaskEvent.Token(11, 2, "Checking", "content"))
        emit(AstraTaskEvent.ToolCall(12, 2, "id", "read", "arguments."))
        assertTrue(driver.finishWith(detail("The result.")))
        assertEquals(listOf("Checking", "The result."), said)
    }

    @Test fun toolDuringDisconnectStartsANewAnswer() {
        emit(AstraTaskEvent.Token(11, 2, "Checking. More", "content"))
        val saved = detail("The result.").copy(events = listOf(AstraTaskEvent.ToolCall(12, 2, "id", "read", "arguments.")))
        assertTrue(driver.finishWith(saved))
        assertTrue(driver.finishWith(saved))
        assertEquals(listOf("Checking.", "The result."), said)
    }

    @Test fun onlyNewAssistantTextAndNoReplays() {
        driver.observe(state)
        emit(AstraTaskEvent.Token(10, 1, "Previous reply.", "content"))
        emit(AstraTaskEvent.Token(11, 2, "Private.", "reasoning"))
        assertTrue(said.isEmpty())
        val token = AstraTaskEvent.Token(12, 2, "Hello. Still", "content")
        emit(token)
        emit(token)
        assertEquals(listOf("Hello."), said)
        emit(AstraTaskEvent.Token(13, 2, " private.", "reasoning"))
        val done = AstraTaskEvent.Done(14, 2, "completed", "Hello. Finished", 2)
        emit(done)
        emit(done)
        assertEquals(listOf("Hello.", "Finished"), said)
    }

    @Test fun neverRestartsOnRewrittenAnswer() {
        emit(AstraTaskEvent.Token(11, 2, "First. Second", "content"))
        emit(AstraTaskEvent.Done(12, 2, "completed", "Different first. Second.", 2))
        assertEquals(listOf("First."), said)
    }

    @Test fun flushesAtToolsAndSkipsArguments() {
        emit(AstraTaskEvent.Token(11, 2, "Checking", "content"))
        emit(AstraTaskEvent.ToolCall(12, 2, "id", "read", "arguments."))
        assertEquals(listOf("Checking"), said)
        emit(AstraTaskEvent.Token(13, 2, "Result.", "content"))
        emit(AstraTaskEvent.Done(14, 2, "completed", "Result.", 2))
        assertEquals(listOf("Checking", "Result."), said)
    }

    @Test fun doneWithoutTokens() {
        emit(AstraTaskEvent.Done(11, 2, "completed", "Only the answer", 2))
        assertEquals(listOf("Only the answer"), said)
    }
}
