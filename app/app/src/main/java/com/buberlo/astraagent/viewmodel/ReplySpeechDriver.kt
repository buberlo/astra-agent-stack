package com.buberlo.astraagent.viewmodel

import com.buberlo.astraagent.data.AstraTaskEvent
import com.buberlo.astraagent.data.TaskDetail
import com.buberlo.astraagent.voice.SentenceSplitter

/** One driver per live turn, including reconnects. */
internal class ReplySpeechDriver(
    initial: AgentUiState,
    val taskId: String,
    val turn: Int,
    private val enqueue: (String) -> Unit,
) {
    var muted = false
    private val history = initial.timeline.mapTo(mutableSetOf()) { it.itemId }
    private var cursor = initial.lastSeq
    private var bubbleId: String? = null
    private var splitter = SentenceSplitter()

    fun reattach(state: AgentUiState) {
        // A rebuilt timeline has persisted IDs. Keep the live splitter and replay cursor.
        state.timeline.mapTo(history) { it.itemId }
        cursor = maxOf(cursor, state.lastSeq)
    }

    fun observe(state: AgentUiState) {
        if (state.activeTaskId != taskId || state.lastSeq <= cursor) return
        cursor = state.lastSeq
        val bubble = state.timeline.lastOrNull { it is TimelineItem.AssistantBubble } as? TimelineItem.AssistantBubble
            ?: return
        if (bubble.itemId in history) return
        if (bubble.itemId != bubbleId) {
            bubbleId = bubble.itemId
            splitter = SentenceSplitter()
        }
        splitter.update(bubble.text, final = !bubble.streaming).forEach(enqueue)
        if (!bubble.streaming && state.isStreaming) {
            // A tool closed this bubble. The final answer may arrive during a disconnect.
            history += bubble.itemId
            splitter = SentenceSplitter()
        }
    }

    /** Returns false if queued speech must be cancelled. Persisted IDs differ from live IDs. */
    fun finishWith(detail: TaskDetail): Boolean {
        if (detail.id != taskId || detail.currentTurn != turn || detail.status != "completed") return false
        val answer = detail.messages.lastOrNull { it.turn == turn && it.role == "assistant" && it.toolCallsJson == null }
            ?.content ?: detail.result ?: return true
        if (detail.events.any { it is AstraTaskEvent.ToolCall && it.turn == turn && it.seq > cursor }) {
            splitter = SentenceSplitter()
        }
        splitter.update(answer, final = true).forEach(enqueue)
        cursor = maxOf(cursor, detail.events.maxOfOrNull { it.seq } ?: 0)
        return true
    }
}
