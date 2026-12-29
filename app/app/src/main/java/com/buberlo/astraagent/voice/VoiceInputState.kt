package com.buberlo.astraagent.voice

sealed interface VoiceInputState {
    data object ModelMissing : VoiceInputState
    data class Downloading(val bytesDownloaded: Long, val totalBytes: Long, val currentFile: String) : VoiceInputState {
        val progress get() = (bytesDownloaded.toFloat() / totalBytes.coerceAtLeast(1)).coerceIn(0f, 1f)
    }
    data object Idle : VoiceInputState
    data class HandsFree(val stage: HandsFreeLoop.Stage) : VoiceInputState
    data class Recording(val level: Float, val durationMs: Long) : VoiceInputState
    data object Transcribing : VoiceInputState
    data class Error(
        val message: String,
        val canRetry: Boolean = true,
        val openSettings: Boolean = false,
    ) : VoiceInputState
}

fun appendTranscript(draft: String, transcript: String): String {
    val text = transcript.trim()
    return when {
        text.isEmpty() -> draft
        draft.isBlank() -> text
        draft.last().isWhitespace() -> draft + text
        else -> "$draft $text"
    }
}
