package com.buberlo.astraagent.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class SpeechModelState(
    val installed: Boolean = false,
    val progress: VoiceDownloadProgress? = null,
    val deleting: Boolean = false,
    val error: String? = null,
)

internal class SpeechModelDownload(
    private val scope: CoroutineScope,
    private val model: DownloadableModel,
    private val store: VoiceModelStore,
) {
    private val current = MutableStateFlow(SpeechModelState(installed = store.isInstalled()))
    val state = current.asStateFlow()
    private var operation: Job? = null

    fun download() = runOperation(deleting = false) {
        store.downloadModel { current.value = SpeechModelState(progress = it) }
    }

    fun refresh() {
        if (operation?.isCompleted == false) return
        current.value = current.value.copy(installed = store.isInstalled())
    }

    fun cancel() {
        if (current.value.progress != null) operation?.cancel()
    }

    fun remove(beforeDelete: suspend () -> Unit) = runOperation(deleting = true) {
        withContext(Dispatchers.IO) {
            beforeDelete()
            store.deleteModel()
        }
    }

    private fun runOperation(deleting: Boolean, action: suspend () -> Unit) {
        if (operation?.isCompleted == false) return
        current.value = if (deleting) SpeechModelState(deleting = true)
            else SpeechModelState(progress = VoiceDownloadProgress(0, model.totalBytes, ""))
        operation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var error: String? = null
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not update the speech model."
            } catch (e: LinkageError) {
                error = "Speech synthesis is unavailable on this device."
            } finally {
                current.value = SpeechModelState(installed = store.isInstalled(), error = error)
            }
        }
    }
}
