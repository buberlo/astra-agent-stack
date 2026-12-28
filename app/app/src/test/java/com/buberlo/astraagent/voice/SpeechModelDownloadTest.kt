package com.buberlo.astraagent.voice

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SpeechModelDownloadTest {
    private class Store : VoiceModelStore {
        var installed = false
        var fail = false
        val gate = CompletableDeferred<Unit>()
        override fun isInstalled() = installed
        override fun deleteModel() { installed = false }
        override suspend fun downloadModel(onProgress: (VoiceDownloadProgress) -> Unit) {
            onProgress(VoiceDownloadProgress(20, 100, "tokens.txt"))
            gate.await()
            if (fail) throw IOException("Verification failed")
            installed = true
        }
    }

    @Test fun cancellingOneVoiceLeavesTheOtherRunning() = runTest {
        val first = Store()
        val second = Store()
        val german = SpeechModelDownload(this, SpeechModel.THORSTEN, first)
        val english = SpeechModelDownload(this, SpeechModel.ENGLISH, second)
        german.download()
        english.download()
        german.cancel()
        runCurrent()
        assertNull(german.state.value.progress)
        assertFalse(german.state.value.installed)
        assertEquals(20L, english.state.value.progress?.bytesDownloaded)
        second.gate.complete(Unit)
        runCurrent()
        assertTrue(english.state.value.installed)
    }

    @Test fun failureCanBeRetried() = runTest {
        val store = Store()
        val model = SpeechModelDownload(this, SpeechModel.THORSTEN, store)
        store.gate.complete(Unit)
        store.fail = true
        model.download()
        assertEquals("Verification failed", model.state.value.error)
        store.fail = false
        model.download()
        assertTrue(model.state.value.installed)
        assertNull(model.state.value.error)
    }
}
