package com.buberlo.astraagent.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal fun speechBufferBytes(rate: Int, minimumBytes: Int): Int {
    val frame = Float.SIZE_BYTES
    val minimumFrames = (minimumBytes + frame - 1) / frame
    return maxOf(minimumFrames, rate / 8) * frame
}

internal interface SpeechTrack {
    val bufferFrames: Int
    val playing: Boolean
    val played: Long
    fun start()
    fun write(samples: FloatArray, offset: Int): Int
    fun close()
}

private class AndroidSpeechTrack(rate: Int) : SpeechTrack {
    private val track: AudioTrack

    init {
        val channel = AudioFormat.CHANNEL_OUT_MONO
        val format = AudioFormat.ENCODING_PCM_FLOAT
        val buffer = AudioTrack.getMinBufferSize(rate, channel, format)
        check(buffer > 0) { "Unsupported speech audio format." }
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(format).setChannelMask(channel).setSampleRate(rate).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(speechBufferBytes(rate, buffer))
            .build()
    }

    override val bufferFrames get() = track.bufferSizeInFrames
    override val playing get() = track.playState == AudioTrack.PLAYSTATE_PLAYING
    override val played get() = track.playbackHeadPosition.toUInt().toLong()
    override fun start() = track.play()
    override fun write(samples: FloatArray, offset: Int) =
        track.write(samples, offset, samples.size - offset, AudioTrack.WRITE_NON_BLOCKING)

    override fun close() {
        try {
            track.pause()
            track.flush()
        } catch (_: IllegalStateException) {
            // Initialization failed or the audio service disconnected.
        } finally {
            track.release()
        }
    }
}

internal class AndroidSpeechSink(
    private val create: (Int) -> SpeechTrack = ::AndroidSpeechTrack,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) : SpeechSink {
    private var track: SpeechTrack? = null
    private var stopped = false
    private var written = 0L
    private var rate = 0

    override suspend fun play(audio: SpeechAudio) {
        val context = currentCoroutineContext()
        var offset = 0
        var deadline = nowMs() + STALL_MS
        while (offset < audio.samples.size) {
            val count = synchronized(this) {
                if (stopped) return
                context.ensureActive()
                val output = track ?: create(audio.sampleRate).also {
                    track = it
                    rate = audio.sampleRate
                    it.start()
                }
                check(output.playing) { "Speech playback stopped unexpectedly." }
                val accepted = output.write(audio.samples, offset)
                check(accepted >= 0) { "Could not play speech audio." }
                written += accepted
                accepted
            }
            if (count > 0) {
                offset += count
                deadline = nowMs() + STALL_MS
            } else {
                check(nowMs() < deadline) { "Speech playback stalled." }
                delay(10)
            }
        }
    }

    override suspend fun drain() {
        val context = currentCoroutineContext()
        // Pad only at idle. A buffer of silence covers both the start threshold
        // for tiny clips and the mixer's last partial block. Only wait for speech.
        val (silence, deadline) = synchronized(this) {
            val output = track ?: return
            val remaining = (written - output.played).coerceAtLeast(0)
            FloatArray(output.bufferFrames) to (nowMs() + remaining * 1000 / rate + STALL_MS)
        }
        var offset = 0
        while (true) {
            synchronized(this) {
                val output = track ?: return
                context.ensureActive()
                check(output.playing) { "Speech playback stopped unexpectedly." }
                if (output.played >= written) {
                    // Closing can reset the head. Discard excess silence before reusing the sink.
                    closeTrack()
                    return
                }
                check(nowMs() < deadline) { "Speech playback stalled." }
                if (offset < silence.size) {
                    val count = output.write(silence, offset)
                    check(count >= 0) { "Could not finish speech playback." }
                    offset += count
                }
            }
            delay(10)
        }
    }

    @Synchronized
    override fun stop() {
        stopped = true
        closeTrack()
    }

    private fun closeTrack() {
        track?.close()
        track = null
        written = 0L
    }

    private companion object {
        const val STALL_MS = 1_000L
    }
}
