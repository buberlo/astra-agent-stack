package com.buberlo.astraagent.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Actions run on the owning UI scope. Only progress and level callbacks run on IO.
class VoiceInputController(
    private val scope: CoroutineScope,
    private val models: VoiceModelStore,
    private val recorder: VoiceAudioRecorder,
    private val transcriber: VoiceTranscriber,
    private val onTranscript: (String) -> Unit,
) {
    private fun ready() = if (models.isInstalled()) VoiceInputState.Idle else VoiceInputState.ModelMissing
    private val current = MutableStateFlow<VoiceInputState>(ready())
    val state = current.asStateFlow()
    private var operation: Job? = null
    private var finish = CompletableDeferred<Boolean>()
    private var closed = false

    private fun runOperation(initial: VoiceInputState, work: suspend () -> Unit) {
        if (closed || operation?.isCompleted == false) return
        current.value = initial
        operation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                work()
                current.value = ready()
            } catch (e: CancellationException) {
                current.value = ready()
                throw e
            } catch (e: Exception) {
                current.value = VoiceInputState.Error(e.message ?: "Voice input failed. Please retry.")
            } catch (e: LinkageError) {
                current.value = VoiceInputState.Error("Voice recognition is unavailable on this device.", canRetry = false)
            }
        }
    }

    fun downloadModel() {
        val reinstall = current.value == VoiceInputState.Idle
        if (!reinstall && current.value != VoiceInputState.ModelMissing) return
        runOperation(VoiceInputState.Downloading(0, ParakeetV3ModelSpec.totalBytes, "")) {
            if (reinstall) removeFiles()
            models.downloadModel {
                current.value = VoiceInputState.Downloading(it.bytesDownloaded, it.totalBytes, it.currentFile)
            }
        }
    }

    fun cancelDownload() {
        if (current.value is VoiceInputState.Downloading) operation?.cancel()
    }

    private suspend fun removeFiles() = withContext(Dispatchers.IO) {
        transcriber.release()
        models.deleteModel()
    }

    fun deleteModel() {
        if (current.value == VoiceInputState.Idle || current.value == VoiceInputState.ModelMissing) {
            runOperation(current.value) { removeFiles() }
        }
    }

    internal fun startHandsFree(session: HandsFreeSession) {
        if (current.value != VoiceInputState.Idle) return
        runOperation(VoiceInputState.HandsFree(HandsFreeLoop.Stage.Listening)) {
            session.run(transcriber) { current.value = VoiceInputState.HandsFree(it) }
        }
    }

    suspend fun stopHandsFreeAndJoin() {
        val job = operation ?: return
        if (current.value !is VoiceInputState.HandsFree) return
        job.cancel()
        job.join()
    }

    fun stopHandsFree() {
        if (current.value is VoiceInputState.HandsFree) operation?.cancel()
    }

    fun startRecording() {
        if (current.value != VoiceInputState.Idle) return
        runOperation(VoiceInputState.Recording(0f, 0)) {
            val signal = CompletableDeferred<Boolean>()
            finish = signal
            val samples = coroutineScope {
                try {
                    recorder.start(
                        scope = this,
                        onLevel = { level, ms -> current.value = VoiceInputState.Recording(level, ms) },
                        onLimit = { signal.complete(true) },
                    )
                    if (signal.await()) recorder.stop() else null
                } finally {
                    withContext(NonCancellable) { recorder.cancel() }
                }
            } ?: return@runOperation
            current.value = VoiceInputState.Transcribing
            val text = if (samples.isEmpty()) "" else transcriber.transcribe(samples).trim()
            check(text.isNotEmpty()) { "No speech detected. Please try again." }
            onTranscript(text)
        }
    }

    fun stopRecording() { finish.complete(true) }
    fun cancelRecording() { finish.complete(false) }

    fun permissionDenied() {
        if (current.value == VoiceInputState.Idle) {
            current.value = VoiceInputState.Error(
                "Allow microphone access in Settings to use voice input.",
                openSettings = true,
            )
        }
    }

    fun dismissError() {
        if (current.value is VoiceInputState.Error) current.value = ready()
    }

    fun release() {
        if (closed) return
        closed = true
        val job = operation
        if (job == null) transcriber.release() else {
            job.invokeOnCompletion { transcriber.release() }
            job.cancel()
        }
    }
}
