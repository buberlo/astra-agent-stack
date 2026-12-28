package com.buberlo.astraagent.voice

import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun speechTokenCodePoints(lines: Sequence<String>): Set<Int> =
    lines.filter { it.isNotEmpty() }.map { it.codePointAt(0) }.toSet()

internal class SherpaSpeechSynthesizer(private val directory: (SpeechModel) -> File) : SpeechSynthesizer {
    private val lock = Any()
    private var loadedModel: SpeechModel? = null
    private var engine: OfflineTts? = null
    private var german: GermanPhonemizer? = null

    private fun load(model: SpeechModel): OfflineTts {
        release()
        val dir = directory(model)
        val tokens = dir.resolve("tokens.txt")
        val config = OfflineTtsModelConfig(numThreads = 3)
        var phonemizer: GermanPhonemizer? = null
        when (model) {
            SpeechModel.THORSTEN -> {
                val allowed = tokens.useLines(block = ::speechTokenCodePoints)
                phonemizer = dir.resolve("de.txt").inputStream().use { GermanPhonemizer(it, allowed) }
                // sherpa 2.x requires an empty VITS lexicon for phonemeCodepoints.
                config.vits = OfflineTtsVitsModelConfig(
                    model = dir.resolve("de_DE-thorsten-medium.onnx").absolutePath,
                    tokens = tokens.absolutePath,
                )
            }
            SpeechModel.ENGLISH -> config.kokoro = OfflineTtsKokoroModelConfig(
                model = dir.resolve("model.int8.onnx").absolutePath,
                tokens = tokens.absolutePath,
                voices = dir.resolve("voices.bin").absolutePath,
                lexicon = dir.resolve("lexicon-us-en.txt").absolutePath,
            )
        }
        return OfflineTts(config = OfflineTtsConfig(model = config)).also {
            engine = it
            german = phonemizer
            loadedModel = model
        }
    }

    override suspend fun synthesize(sentence: String, voice: SpeechSettings): SpeechAudio? {
        val context = currentCoroutineContext()
        return synchronized(lock) {
            context.ensureActive()
            val tts = engine?.takeIf { voice.canReuseEngine(loadedModel) } ?: load(voice.model)
            context.ensureActive()
            val audio = when (voice.model) {
                SpeechModel.THORSTEN -> {
                    val phones = checkNotNull(german).phonemize(sentence)
                    if (phones.none { it.isLetter() }) return null
                    tts.generateWithConfig(
                        text = "",
                        config = GenerationConfig(sid = 0, speed = 1f, phonemeCodepoints = arrayOf(phones.codePoints().toArray())),
                    )
                }
                SpeechModel.ENGLISH -> tts.generate(sentence, sid = voice.speaker.sid, speed = 1f)
            }
            if (audio.samples.isEmpty()) null else SpeechAudio(audio.samples, audio.sampleRate)
        }
    }

    fun release(model: SpeechModel) = synchronized(lock) {
        if (loadedModel == model) release()
    }

    override fun release() = synchronized(lock) {
        german = null
        loadedModel = null
        engine?.release()
        engine = null
    }
}
