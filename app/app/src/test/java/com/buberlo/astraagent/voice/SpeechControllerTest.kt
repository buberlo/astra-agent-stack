package com.buberlo.astraagent.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SpeechControllerTest {
    private val voice = SpeechSettings(enabled = true)
    private val generated = mutableListOf<String>()
    private val played = mutableListOf<Int>()
    private var stopped = 0
    private var released = 0
    private var synthesize: suspend (String) -> Unit = {}
    private var play: suspend () -> Unit = {}
    private var drain: suspend () -> Unit = {}
    private val drains = mutableListOf<Int>()

    private fun TestScope.controller() = SpeechController(this, object : SpeechSynthesizer {
        override suspend fun synthesize(sentence: String, voice: SpeechSettings): SpeechAudio {
            generated += sentence
            synthesize.invoke(sentence)
            val samples = if (sentence == "Empty") floatArrayOf() else floatArrayOf(sentence.first().code.toFloat())
            return SpeechAudio(samples, 24000)
        }
        override fun release() { released++ }
    }, {
        object : SpeechSink {
            override suspend fun play(audio: SpeechAudio) {
                played += audio.samples.first().toInt()
                play.invoke()
            }
            override suspend fun drain() {
                drains += played.size
                drain.invoke()
            }
            override fun stop() { stopped++ }
        }
    }, StandardTestDispatcher(testScheduler))

    @Test fun synthesizesAheadInOrderAndDrains() = runTest {
        val controller = controller()
        val gate = CompletableDeferred<Unit>()
        play = { gate.await() }
        controller.begin(voice)
        listOf("A", "B", "C", "D", "E").forEach(controller::enqueue)
        controller.finish()
        runCurrent()
        assertTrue(controller.state.value.speaking)
        assertEquals(listOf('A'.code), played)
        assertTrue(generated.size in 2..3)
        gate.complete(Unit)
        runCurrent()
        assertEquals("ABCDE".map { it.code }, played)
        assertEquals(listOf(5), drains)
        assertFalse(controller.state.value.speaking)
        assertEquals(1, stopped)
    }

    @Test fun stopIsAvailableUntilIdleAudioHasPlayed() = runTest {
        val controller = controller()
        val gate = CompletableDeferred<Unit>()
        drain = { gate.await() }
        controller.begin(voice)
        controller.enqueue("One")
        runCurrent()
        assertEquals(listOf(1), drains)
        assertTrue(controller.state.value.speaking)
        gate.complete(Unit)
        runCurrent()
        assertFalse(controller.state.value.speaking)
        controller.enqueue("Two")
        controller.finish()
        runCurrent()
        assertEquals(listOf(1, 2), drains)
        assertFalse(controller.state.value.speaking)
    }

    @Test fun enqueueDuringDrainKeepsStopAvailable() = runTest {
        val controller = controller()
        val gate = CompletableDeferred<Unit>()
        drain = { gate.await() }
        controller.begin(voice)
        controller.enqueue("One")
        runCurrent()
        synthesize = { CompletableDeferred<Unit>().await() }
        controller.enqueue("Two")
        gate.complete(Unit)
        runCurrent()
        assertTrue(controller.state.value.speaking)
        controller.stop()
        runCurrent()
        assertFalse(controller.state.value.speaking)
        assertEquals(1, stopped)
    }

    @Test fun releaseRunsBeforeNextEngineUse() = runTest {
        val controller = controller()
        val releasesAtSynthesis = mutableListOf<Int>()
        synthesize = { releasesAtSynthesis += released }
        controller.release()
        controller.begin(voice)
        controller.enqueue("One")
        controller.enqueue("Two")
        controller.finish()
        runCurrent()
        assertEquals(listOf(1, 1), releasesAtSynthesis)
    }

    @Test fun lowMemoryEndsTheSessionAndAllowsRetry() = runTest {
        val controller = controller()
        synthesize = { throw OutOfMemoryError() }
        controller.begin(voice)
        controller.enqueue("One")
        runCurrent()
        assertTrue(controller.state.value.error.orEmpty().contains("memory"))
        assertFalse(controller.state.value.speaking)
        assertEquals(1, stopped)
        synthesize = {}
        controller.begin(voice)
        controller.enqueue("Two")
        controller.finish()
        runCurrent()
        assertEquals(listOf('T'.code), played)
        assertNull(controller.state.value.error)
    }

    @Test fun stopDropsQueueAndSilencesRestOfReply() = runTest {
        val controller = controller()
        play = { CompletableDeferred<Unit>().await() }
        controller.begin(voice)
        controller.enqueue("One")
        controller.enqueue("Two")
        runCurrent()
        controller.stop()
        assertEquals(1, stopped)
        controller.enqueue("Three")
        runCurrent()
        assertEquals(listOf('O'.code), played)
        assertFalse(controller.state.value.speaking)
    }

    @Test fun staleNativeResultNeverReachesNewSession() = runTest {
        val controller = controller()
        val gate = CompletableDeferred<Unit>()
        synthesize = { if (it == "Old") withContext(NonCancellable) { gate.await() } }
        controller.begin(voice)
        controller.enqueue("Old")
        runCurrent()
        controller.begin(voice)
        controller.enqueue("New")
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf('N'.code), played)
        controller.release()
        runCurrent()
        assertEquals(1, released)
    }

    @Test fun skipsDisabledEmptyAndZeroSamples() = runTest {
        val controller = controller()
        controller.begin(SpeechSettings())
        controller.enqueue("Disabled")
        controller.begin(voice)
        controller.enqueue("!!!")
        controller.enqueue("Empty")
        controller.finish()
        runCurrent()
        assertEquals(listOf("Empty"), generated)
        assertTrue(played.isEmpty())
        assertFalse(controller.state.value.speaking)
    }

    @Test fun boundsExpandedNumberInput() = runTest {
        val controller = controller()
        controller.begin(voice)
        controller.enqueue("987654 ".repeat(30))
        controller.finish()
        runCurrent()
        assertTrue(generated.size > 1)
        assertTrue(generated.all { it.length <= SentenceSplitter.LIMIT })
        assertFalse(controller.state.value.speaking)
    }

    @Test fun nativeAndPlaybackFailuresAreNonFatal() = runTest {
        val controller = controller()
        synthesize = { throw UnsatisfiedLinkError() }
        controller.begin(voice)
        controller.enqueue("Bad")
        runCurrent()
        assertNotNull(controller.state.value.error)
        synthesize = {}
        play = { error("Audio failed") }
        controller.begin(voice)
        controller.enqueue("Bad")
        runCurrent()
        assertEquals("Audio failed", controller.state.value.error)
        assertFalse(controller.state.value.speaking)
    }
}
