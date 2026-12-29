package com.buberlo.astraagent.voice

/** One session. Time comes from PCM samples, independent of inference and UI latency. */
class HandsFreeLoop(private val stopReply: () -> Unit) {
    enum class Stage { Idle, Listening, Capturing, Transcribing, Sending, Speaking }

    var stage = Stage.Idle
        private set
    private var voiced = 0
    private var silence = 0
    private var duration = 0

    fun start() {
        if (stage == Stage.Idle) reset(Stage.Listening)
    }

    fun stop() = reset(Stage.Idle)

    fun transcribed(hasText: Boolean) {
        if (stage == Stage.Transcribing) reset(if (hasText) Stage.Sending else Stage.Listening)
    }

    fun reply(busy: Boolean, speaking: Boolean) {
        if (stage != Stage.Listening && stage != Stage.Sending && stage != Stage.Speaking) return
        val next = when {
            speaking -> Stage.Speaking
            busy -> Stage.Sending
            else -> Stage.Listening
        }
        if (stage != next) reset(next)
    }

    /** True while the frame belongs to a candidate, including the start of a barge-in. */
    fun frame(speech: Boolean, ms: Int): Boolean {
        when (stage) {
            Stage.Listening -> if (speech) stage = Stage.Capturing else return false
            Stage.Speaking -> {
                if (!speech) {
                    reset(Stage.Speaking)
                    return false
                }
                if (voiced + ms >= BARGE_IN_MS) {
                    stage = Stage.Capturing
                    stopReply()
                }
            }
            Stage.Capturing -> Unit
            else -> return false
        }
        duration += ms
        if (speech) {
            voiced += ms
            silence = 0
        } else silence += ms
        if (silence >= TRAILING_SILENCE_MS || duration >= MAX_UTTERANCE_MS) {
            reset(if (voiced >= MIN_UTTERANCE_MS) Stage.Transcribing else Stage.Listening)
            return stage == Stage.Transcribing
        }
        return true
    }

    private fun reset(next: Stage) {
        stage = next
        voiced = 0
        silence = 0
        duration = 0
    }

    companion object {
        const val MIN_UTTERANCE_MS = 256
        const val TRAILING_SILENCE_MS = 640
        const val BARGE_IN_MS = 300
        const val MAX_UTTERANCE_MS = 90_000
    }
}
