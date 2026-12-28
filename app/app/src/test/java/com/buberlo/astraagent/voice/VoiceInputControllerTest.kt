package com.buberlo.astraagent.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceInputControllerTest {
    private var installed = false
    private val download = CompletableDeferred<Unit>()
    private val result = CompletableDeferred<String>()
    private val transcripts = mutableListOf<String>()
    private var discarded = false
    private var released = false
    private var automaticStop = false

    private val models = object : VoiceModelStore {
        override fun isInstalled() = installed
        override fun deleteModel() { installed = false }
        override suspend fun downloadModel(onProgress: (VoiceDownloadProgress) -> Unit) {
            onProgress(VoiceDownloadProgress(5, 10, "encoder"))
            download.await()
            installed = true
        }
    }

    private val recorder = object : VoiceAudioRecorder {
        override fun start(scope: CoroutineScope, onLevel: (Float, Long) -> Unit, onLimit: () -> Unit) {
            onLevel(0.25f, 4000)
            if (automaticStop) onLimit()
        }
        override suspend fun stop() = floatArrayOf(0.5f)
        override suspend fun cancel() { discarded = true }
    }

    private val transcriber = object : VoiceTranscriber {
        override suspend fun transcribe(samples: FloatArray): String {
            assertArrayEquals(floatArrayOf(0.5f), samples, 0f)
            return result.await()
        }
        override fun release() { released = true }
    }

    private fun controller(scope: CoroutineScope) =
        VoiceInputController(scope, models, recorder, transcriber) { transcripts += it }

    @Test fun downloadRecordAndTranscribe() = runTest {
        val voice = controller(this)
        assertEquals(VoiceInputState.ModelMissing, voice.state.value)
        voice.startRecording()
        voice.downloadModel()
        assertEquals(0.5f, (voice.state.value as VoiceInputState.Downloading).progress)
        download.complete(Unit)
        runCurrent()
        assertEquals(VoiceInputState.Idle, voice.state.value)
        voice.startRecording()
        runCurrent()
        assertEquals(VoiceInputState.Recording(0.25f, 4000), voice.state.value)
        voice.stopRecording()
        runCurrent()
        assertEquals(VoiceInputState.Transcribing, voice.state.value)
        voice.deleteModel()
        voice.startRecording()
        result.complete("  hello  ")
        runCurrent()
        assertEquals(listOf("hello"), transcripts)
        assertTrue(installed)
        assertEquals(VoiceInputState.Idle, voice.state.value)
        voice.release()
        assertTrue(released)
    }

    @Test fun cancellationAndRetry() = runTest {
        val voice = controller(this)
        voice.downloadModel()
        voice.cancelDownload()
        runCurrent()
        assertEquals(VoiceInputState.ModelMissing, voice.state.value)
        voice.downloadModel()
        download.complete(Unit)
        runCurrent()
        voice.startRecording()
        runCurrent()
        voice.cancelRecording()
        voice.stopRecording()
        runCurrent()
        assertTrue(discarded)
        assertTrue(transcripts.isEmpty())
        assertEquals(VoiceInputState.Idle, voice.state.value)
    }

    @Test fun downloadFailureRecovers() = runTest {
        val voice = controller(this)
        voice.downloadModel()
        download.completeExceptionally(IllegalStateException("Download failed"))
        runCurrent()
        assertEquals(VoiceInputState.Error("Download failed"), voice.state.value)
        voice.dismissError()
        assertEquals(VoiceInputState.ModelMissing, voice.state.value)
    }

    @Test fun permissionAndEmptySpeechErrorsRecover() = runTest {
        installed = true
        automaticStop = true
        val voice = controller(this)
        voice.permissionDenied()
        assertTrue((voice.state.value as VoiceInputState.Error).openSettings)
        voice.dismissError()
        voice.startRecording()
        result.complete("  ")
        runCurrent()
        assertTrue((voice.state.value as VoiceInputState.Error).message.contains("No speech"))
        assertTrue(transcripts.isEmpty())
        voice.dismissError()
        assertEquals(VoiceInputState.Idle, voice.state.value)
    }

    @Test fun nativeLinkageFailureIsNotRetryable() = runTest {
        installed = true
        automaticStop = true
        val voice = controller(this)
        voice.startRecording()
        result.completeExceptionally(UnsatisfiedLinkError("Missing native library"))
        runCurrent()
        val error = voice.state.value as VoiceInputState.Error
        assertFalse(error.canRetry)
        assertFalse(error.openSettings)
        assertTrue(transcripts.isEmpty())
    }

    @Test fun reinstallAndDeleteReleaseRecognizer() = runTest {
        installed = true
        val voice = controller(this)
        download.complete(Unit)
        voice.downloadModel()
        voice.state.first { it !is VoiceInputState.Downloading }
        assertTrue(released && installed)
        assertEquals(VoiceInputState.Idle, voice.state.value)
        released = false
        voice.deleteModel()
        voice.state.first { it != VoiceInputState.Idle }
        assertEquals(VoiceInputState.ModelMissing, voice.state.value)
        assertTrue(released && !installed)
    }

    @Test fun releaseWhileRecording() = runTest {
        installed = true
        val voice = controller(this)
        voice.startRecording()
        runCurrent()
        voice.release()
        runCurrent()
        assertTrue(discarded && released)
        assertTrue(transcripts.isEmpty())
    }

    @Test fun appendPreservesDraftWhitespace() {
        assertEquals("hello", appendTranscript(" ", " hello "))
        assertEquals("hello there", appendTranscript("hello", "  there "))
        assertEquals("hello there", appendTranscript("hello ", "there"))
        assertEquals("hello\nthere", appendTranscript("hello\n", "there"))
        assertEquals("hello ", appendTranscript("hello ", "  "))
    }
}
