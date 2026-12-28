package com.buberlo.astraagent.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class SpeechAudio(val samples: FloatArray, val sampleRate: Int)

internal interface SpeechSynthesizer {
    suspend fun synthesize(sentence: String, voice: SpeechSettings): SpeechAudio?
    fun release()
}

internal interface SpeechSink {
    suspend fun play(audio: SpeechAudio)
    suspend fun drain()
    fun stop()
}

internal data class SpeechState(val speaking: Boolean = false, val error: String? = null)

/** Actions and pending counts belong to the UI scope. Each reply owns its sink and queues. */
internal class SpeechController(
    private val scope: CoroutineScope,
    private val synthesizer: SpeechSynthesizer,
    private val createSink: () -> SpeechSink,
    private val worker: CoroutineDispatcher = Dispatchers.IO,
) {
    // Queue engine teardown and native generation in order, independently of audio writes.
    private val engineWorker = worker.limitedParallelism(1)
    private val current = MutableStateFlow(SpeechState())
    val state = current.asStateFlow()
    private var generation = 0L
    private var session: Session? = null

    private class Session(val id: Long, val sink: SpeechSink) {
        val sentences = Channel<String>(Channel.UNLIMITED)
        var pending = 0
        var job: Job? = null
    }

    fun begin(voice: SpeechSettings) {
        stop()
        if (!voice.enabled) return
        val reply = Session(generation, createSink())
        session = reply
        reply.job = scope.launch {
            try {
                stream(reply, voice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                fail(reply, "Not enough memory to read this reply aloud.")
            } catch (e: LinkageError) {
                fail(reply, "Speech synthesis is unavailable on this device.")
            } catch (e: Exception) {
                fail(reply, e.message ?: "Could not read the reply aloud.")
            } finally {
                if (reply.id == generation) {
                    reply.sentences.cancel()
                    reply.sink.stop()
                    session = null
                }
            }
        }
    }

    fun enqueue(sentence: String) {
        val reply = session ?: return
        if (reply.sentences.trySend(sentence).isSuccess) {
            reply.pending++
            current.value = SpeechState(speaking = true)
        }
    }

    fun finish() {
        session?.sentences?.close()
    }

    private data class Clip(val audio: SpeechAudio?, val last: Boolean)

    private suspend fun stream(reply: Session, voice: SpeechSettings) = coroutineScope {
        val audio = Channel<Clip>(capacity = 1)
        launch(engineWorker) {
            for (raw in reply.sentences) {
                ensureActive()
                val sentence = SpeechText.clean(raw, voice.model)
                // Number expansion can make a short sentence exceed the input limit.
                val parts = if (sentence.length > SentenceSplitter.LIMIT) SentenceSplitter().update(sentence, final = true)
                    else listOf(sentence)
                for ((index, part) in parts.withIndex()) {
                    ensureActive()
                    val result = if (part.isBlank()) null else synthesizer.synthesize(part, voice)
                    ensureActive()
                    audio.send(Clip(result, index == parts.lastIndex))
                }
            }
            audio.close()
        }
        for ((clip, last) in audio) {
            if (reply.id != generation) break
            if (clip != null && clip.samples.isNotEmpty()) withContext(worker) { reply.sink.play(clip) }
            if (last && reply.id == generation && --reply.pending == 0) {
                withContext(worker) { reply.sink.drain() }
                // More text can arrive while the last audible frames play.
                if (reply.id == generation && reply.pending == 0) current.value = SpeechState()
            }
        }
    }

    private fun fail(reply: Session, message: String) {
        if (reply.id == generation) current.value = SpeechState(error = message)
    }

    fun stop() {
        generation++
        session?.let {
            it.job?.cancel()
            it.sentences.cancel()
            it.sink.stop()
        }
        session = null
        current.value = SpeechState()
    }

    fun release() {
        stop()
        // Native generation may still hold the engine lock after cancellation.
        val id = generation
        scope.launch(NonCancellable, start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(engineWorker) { synthesizer.release() }
            } catch (e: LinkageError) {
                if (id == generation) current.value = SpeechState(error = "Speech synthesis is unavailable on this device.")
            } catch (e: Exception) {
                if (id == generation) current.value = SpeechState(error = "Could not release the speech engine.")
            }
        }
    }
}
