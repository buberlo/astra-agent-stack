package com.buberlo.astraagent.voice

import com.buberlo.astraagent.voice.HandsFreeLoop.Stage
import org.junit.Assert.*
import org.junit.Test

class HandsFreeLoopTest {
    private class FakePlayer {
        var stops = 0
        fun stop() { stops++ }
    }

    private val player = FakePlayer()
    private val loop = HandsFreeLoop(player::stop)

    @Test fun fullTurnWaitsForTrailingSilenceAndPlayback() {
        assertEquals(Stage.Idle, loop.stage)
        loop.start()
        assertEquals(Stage.Listening, loop.stage)
        loop.frame(true, HandsFreeLoop.MIN_UTTERANCE_MS)
        loop.frame(false, HandsFreeLoop.TRAILING_SILENCE_MS - 1)
        assertEquals(Stage.Capturing, loop.stage)
        loop.frame(true, 32)
        loop.frame(false, HandsFreeLoop.TRAILING_SILENCE_MS - 1)
        assertEquals(Stage.Capturing, loop.stage)
        loop.frame(false, 1)
        assertEquals(Stage.Transcribing, loop.stage)
        loop.transcribed(true)
        assertEquals(Stage.Sending, loop.stage)
        assertFalse(loop.frame(true, 500))
        loop.reply(busy = true, speaking = true)
        assertEquals(Stage.Speaking, loop.stage)
        loop.reply(busy = false, speaking = true)
        assertEquals(Stage.Speaking, loop.stage)
        loop.reply(busy = false, speaking = false)
        assertEquals(Stage.Listening, loop.stage)
    }

    @Test fun bargeInRequiresContinuousSpeechAndStopsOnlyOncePerReply() {
        loop.start()
        repeat(2) { turn ->
            loop.reply(busy = true, speaking = true)
            assertTrue(loop.frame(true, 299))
            assertFalse(loop.frame(false, 1))
            loop.frame(true, 299)
            assertEquals(turn, player.stops)
            loop.frame(true, 1)
            assertEquals(Stage.Capturing, loop.stage)
            loop.reply(busy = true, speaking = false)
            loop.frame(true, 500)
            assertEquals(turn + 1, player.stops)
            loop.frame(false, HandsFreeLoop.TRAILING_SILENCE_MS)
            assertEquals(Stage.Transcribing, loop.stage)
            loop.transcribed(true)
        }
    }

    @Test fun usesFirstWholeSileroWindowAtOrAfterThreshold() {
        loop.start()
        repeat(9) {
            loop.reply(false, true)
            assertTrue(loop.frame(true, 32))
        }
        assertEquals(0, player.stops)
        loop.frame(true, 32)
        assertEquals(1, player.stops)
        loop.frame(false, HandsFreeLoop.TRAILING_SILENCE_MS)
        assertEquals(Stage.Transcribing, loop.stage)
    }

    @Test fun shortNoiseEmptyRecognitionAndFailedSendRecover() {
        loop.start()
        loop.frame(true, HandsFreeLoop.MIN_UTTERANCE_MS - 1)
        assertFalse(loop.frame(false, HandsFreeLoop.TRAILING_SILENCE_MS))
        assertEquals(Stage.Listening, loop.stage)
        loop.frame(true, 500)
        loop.frame(false, HandsFreeLoop.TRAILING_SILENCE_MS)
        loop.transcribed(false)
        assertEquals(Stage.Listening, loop.stage)
        loop.frame(true, HandsFreeLoop.MAX_UTTERANCE_MS)
        assertEquals(Stage.Transcribing, loop.stage)
        loop.transcribed(true)
        loop.reply(false, false)
        assertEquals(Stage.Listening, loop.stage)
    }

    @Test fun playbackGapResetsTheInterruptionTimer() {
        loop.start()
        loop.reply(true, true)
        loop.frame(true, 299)
        loop.reply(true, false)
        assertEquals(Stage.Sending, loop.stage)
        loop.reply(true, true)
        loop.frame(true, 1)
        assertEquals(Stage.Speaking, loop.stage)
        assertEquals(0, player.stops)
    }

    @Test fun stopIgnoresLateEventsAndClearsCandidate() {
        loop.start()
        loop.reply(false, true)
        loop.frame(true, 299)
        loop.stop()
        loop.transcribed(true)
        loop.reply(false, true)
        assertFalse(loop.frame(true, 500))
        assertEquals(Stage.Idle, loop.stage)
        loop.start()
        loop.reply(false, true)
        loop.frame(true, 1)
        assertEquals(0, player.stops)
    }
}
