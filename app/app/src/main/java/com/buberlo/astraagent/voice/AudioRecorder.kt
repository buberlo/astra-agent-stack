package com.buberlo.astraagent.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

interface VoiceAudioRecorder {
    fun start(scope: CoroutineScope, onLevel: (Float, Long) -> Unit, onLimit: () -> Unit)
    suspend fun stop(): FloatArray
    suspend fun cancel()
}

class AndroidAudioRecorder : VoiceAudioRecorder {
    private val rate = AudioChunker.SAMPLE_RATE
    private var samples = FloatArray(0)
    private var size = 0

    private var capture: Job? = null

    override fun start(scope: CoroutineScope, onLevel: (Float, Long) -> Unit, onLimit: () -> Unit) {
        check(capture == null) { "Already recording." }
        capture = scope.launch(Dispatchers.IO) {
            record(onLevel)
            onLimit()
        }
    }

    private fun CoroutineScope.record(onLevel: (Float, Long) -> Unit) {
        val frame = ShortArray(rate / 25)
        samples = FloatArray(rate * 90)
        size = 0
        withMicrophone(MediaRecorder.AudioSource.MIC) { recorder ->
            while (size < samples.size) {
                ensureActive()
                val count = recorder.read(frame, 0, minOf(frame.size, samples.size - size))
                if (count == 0) continue
                check(count >= 0) { "Could not read the microphone." }
                var energy = 0f
                for (i in 0 until count) {
                    val value = frame[i] / 32768f
                    samples[size++] = value
                    energy += value * value
                }
                onLevel(sqrt(energy / count), size * 1000L / rate)
            }
        }
    }

    override suspend fun stop(): FloatArray {
        capture?.cancelAndJoin()
        return samples.copyOf(size).also { clear() }
    }

    override suspend fun cancel() {
        capture?.cancelAndJoin()
        clear()
    }

    private fun clear() {
        capture = null
        samples = FloatArray(0)
        size = 0
    }
}

@SuppressLint("MissingPermission")
internal inline fun <T> withMicrophone(
    source: Int,
    bufferBytes: Int = AudioChunker.SAMPLE_RATE / 2,
    block: (AudioRecord) -> T,
): T {
    val rate = AudioChunker.SAMPLE_RATE
    val channel = AudioFormat.CHANNEL_IN_MONO
    val format = AudioFormat.ENCODING_PCM_16BIT
    val recorder = AudioRecord(
        source, rate, channel, format,
        maxOf(AudioRecord.getMinBufferSize(rate, channel, format), bufferBytes),
    )
    try {
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "Could not initialize the microphone." }
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone unavailable." }
        return block(recorder)
    } finally {
        runCatching {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
        }
        recorder.release()
    }
}
