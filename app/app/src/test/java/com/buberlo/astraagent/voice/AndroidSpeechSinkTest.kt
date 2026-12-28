package com.buberlo.astraagent.voice

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidSpeechSinkTest {
    private class FakeTrack : SpeechTrack {
        override val bufferFrames = 8
        override var playing = true
        var head = 0L
        var closed = false
        var writeLimit = Int.MAX_VALUE
        val samples = mutableListOf<Float>()
        override val played: Long get() {
            check(!closed)
            return head
        }

        override fun start() = Unit
        override fun write(samples: FloatArray, offset: Int): Int {
            check(!closed)
            val count = minOf(writeLimit, samples.size - offset)
            if (count > 0) this.samples.addAll(samples.slice(offset until offset + count))
            return count
        }

        override fun close() {
            check(!closed)
            closed = true
            head = 0
        }
    }

    private val track = FakeTrack()
    private val clip = SpeechAudio(floatArrayOf(1f, 2f, 3f), 22050)
    private fun TestScope.sink() = AndroidSpeechSink({ track }, { currentTime })

    @Test fun bufferIsWholeMonoFloatFramesEvenForUnalignedMinimum() {
        assertEquals(11024, speechBufferBytes(22050, 4096))
        assertEquals(12000, speechBufferBytes(24000, 4096))
        assertEquals(12004, speechBufferBytes(22050, 12001))
    }

    @Test fun shortClipsAreContiguousAndDrainWaitsOnlyForAudibleFrames() = runTest {
        val sink = sink()
        track.writeLimit = 2
        sink.play(clip)
        sink.play(clip)
        assertEquals(listOf(1f, 2f, 3f, 1f, 2f, 3f), track.samples)
        track.writeLimit = Int.MAX_VALUE
        val drain = launch { sink.drain() }
        runCurrent()
        assertTrue(drain.isActive)
        assertEquals(List(track.bufferFrames) { 0f }, track.samples.drop(6))
        track.head = 6
        drain.join()
        assertTrue(track.closed)
        sink.stop()
    }

    @Test fun playbackResumesWithAFreshHeadAfterGoingIdle() = runTest {
        val next = FakeTrack()
        val outputs = ArrayDeque(listOf(track, next))
        val sink = AndroidSpeechSink({ outputs.removeFirst() }, { currentTime })
        sink.play(clip)
        track.head = 3
        sink.drain()
        assertTrue(track.closed)
        sink.play(clip)
        assertEquals(clip.samples.toList(), next.samples)
        next.head = 3
        sink.drain()
        assertTrue(next.closed)
        assertEquals(0L, currentTime)
    }

    @Test fun stalledHeadHasDeadlineBasedOnRemainingAudio() = runTest {
        val sink = sink()
        sink.play(SpeechAudio(FloatArray(24000), 24000))
        track.head = 18000
        assertTrue(runCatching { sink.drain() }.exceptionOrNull() is IllegalStateException)
        assertEquals(1250L, currentTime)
        sink.stop()
    }

    @Test fun repeatedZeroWritesTimeOut() = runTest {
        val sink = sink()
        track.writeLimit = 0
        assertTrue(runCatching { sink.play(clip) }.exceptionOrNull() is IllegalStateException)
        assertEquals(1000L, currentTime)
        sink.stop()
    }

    @Test fun writeFailureAndDeadTrackFailImmediately() = runTest {
        val sink = sink()
        track.writeLimit = -6
        assertTrue(runCatching { sink.play(clip) }.exceptionOrNull() is IllegalStateException)
        track.playing = false
        track.writeLimit = 0
        assertTrue(runCatching { sink.play(clip) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { sink.drain() }.exceptionOrNull() is IllegalStateException)
        assertEquals(0L, currentTime)
        sink.stop()
    }

    @Test fun stopInterruptsDrainWithoutReadingTheResetHead() = runTest {
        val sink = sink()
        sink.play(clip)
        val drain = launch { sink.drain() }
        runCurrent()
        sink.stop()
        assertTrue(track.closed)
        drain.join()
        assertTrue(currentTime < 100)
    }
}
