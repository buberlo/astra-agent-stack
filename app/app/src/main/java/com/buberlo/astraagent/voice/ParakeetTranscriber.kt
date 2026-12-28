package com.buberlo.astraagent.voice

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

interface VoiceTranscriber {
    suspend fun transcribe(samples: FloatArray): String
    fun release()
}

class ParakeetTranscriber(private val modelDir: File, private val numThreads: Int = 4) : VoiceTranscriber {
    private val lock = Any()
    private var recognizer: OfflineRecognizer? = null

    private fun createRecognizer() = OfflineRecognizer(
        assetManager = null,
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = AudioChunker.SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = modelDir.resolve("encoder.int8.onnx").absolutePath,
                    decoder = modelDir.resolve("decoder.int8.onnx").absolutePath,
                    joiner = modelDir.resolve("joiner.int8.onnx").absolutePath,
                ),
                tokens = modelDir.resolve("tokens.txt").absolutePath,
                numThreads = numThreads,
                debug = false,
                provider = "cpu",
                modelType = "nemo_transducer",
            ),
            decodingMethod = "greedy_search",
        ),
    )

    override suspend fun transcribe(samples: FloatArray): String = withContext(Dispatchers.IO) {
        synchronized(lock) {
            ensureActive()
            val engine = recognizer ?: createRecognizer().also { recognizer = it }
            AudioChunker.split(samples).mapNotNull { chunk ->
                ensureActive()
                val stream = engine.createStream()
                try {
                    stream.acceptWaveform(chunk, AudioChunker.SAMPLE_RATE)
                    engine.decode(stream)
                    engine.getResult(stream).text.trim().ifEmpty { null }
                } finally {
                    stream.release()
                }
            }.joinToString(" ")
        }
    }

    override fun release() = synchronized(lock) {
        recognizer?.release()
        recognizer = null
    }
}
