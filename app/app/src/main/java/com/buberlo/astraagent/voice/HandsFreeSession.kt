package com.buberlo.astraagent.voice

import android.media.AudioRecord
import android.media.MediaRecorder
import com.buberlo.astraagent.voice.HandsFreeLoop.Stage
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** UI callbacks run on Main. A session owns one detector and borrows the manual input recognizer. */
internal class HandsFreeSession(
    private val model: File,
    private val busy: () -> Boolean,
    private val speaking: () -> Boolean,
    stopReply: () -> Unit,
    private val send: suspend (String) -> Unit,
) {
    private val loop = HandsFreeLoop(stopReply)

    suspend fun run(transcriber: VoiceTranscriber, publish: (Stage) -> Unit) = withContext(Dispatchers.IO) {
        // A missing model must surface as an error before native initialization.
        check(model.isFile && model.length() == SileroVadModelSpec.totalBytes) { "Silero VAD is not installed." }
        val vad = Vad(null, VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(model = model.absolutePath, windowSize = WINDOW),
            sampleRate = AudioChunker.SAMPLE_RATE, numThreads = 1, provider = "cpu",
        ))
        try {
            loop.start()
            val buffer = FloatArray((HandsFreeLoop.MAX_UTTERANCE_MS / FRAME_MS + 1) * WINDOW + PRE_ROLL)
            val pcm = ShortArray(WINDOW)
            val frame = FloatArray(WINDOW)
            while (true) {
                ensureActive()
                vad.reset()
                var size = 0
                // Request device echo cancellation where available.
                withMicrophone(MediaRecorder.AudioSource.VOICE_COMMUNICATION, BUFFER_BYTES) { mic ->
                    while (loop.stage != Stage.Transcribing) {
                        ensureActive()
                        var offset = 0
                        var waited = 0
                        while (offset < WINDOW) {
                            val count = mic.read(pcm, offset, WINDOW - offset, AudioRecord.READ_NON_BLOCKING)
                            check(count >= 0) { "Could not read the microphone." }
                            if (count == 0) {
                                // A cancellable wait lets backgrounding release a stalled microphone.
                                check(waited < STALL_MS) { "The microphone stopped delivering audio." }
                                delay(POLL_MS)
                                waited += POLL_MS.toInt()
                            } else offset += count
                        }
                        for (i in frame.indices) frame[i] = pcm[i] / 32768f
                        val voiced = vad.compute(frame) >= 0.5f
                        withContext(Dispatchers.Main.immediate) {
                            val before = loop.stage
                            loop.reply(busy(), speaking())
                            if (before != loop.stage) size = 0
                            val keep = loop.frame(voiced, FRAME_MS)
                            // Keep quiet consonants before detection, excluding reply playback.
                            val listening = before == Stage.Listening && loop.stage == Stage.Listening
                            if (listening && size == PRE_ROLL) {
                                buffer.copyInto(buffer, 0, WINDOW, size)
                                size -= WINDOW
                            }
                            if (keep || listening) {
                                frame.copyInto(buffer, size)
                                size += WINDOW
                            } else size = 0
                            if (before != loop.stage) publish(loop.stage)
                        }
                    }
                }
                val text = transcriber.transcribe(buffer.copyOf(size)).trim()
                withContext(Dispatchers.Main.immediate) {
                    loop.transcribed(text.isNotEmpty())
                    publish(loop.stage)
                    if (text.isNotEmpty()) send(text)
                }
            }
        } finally {
            loop.stop()
            vad.release()
        }
    }

    private companion object {
        const val WINDOW = 512
        // Two seconds of PCM16 covers brief UI stalls while frames hop through Main.
        const val BUFFER_BYTES = AudioChunker.SAMPLE_RATE * 2 * Short.SIZE_BYTES
        const val POLL_MS = 10L
        const val STALL_MS = 3_000
        const val PRE_ROLL = 5 * WINDOW
        const val FRAME_MS = WINDOW * 1000 / AudioChunker.SAMPLE_RATE
    }
}
