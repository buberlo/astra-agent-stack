package com.buberlo.astraagent.voice

data class VoiceModelFile(val name: String, val size: Long, val sha256: String, val url: String)

object ParakeetV3ModelSpec {
    const val directoryName = "parakeet-tdt-0.6b-v3-int8"
    const val commit = "1b9656b62082e659d631466eedad15e7fa75b2e0"
    const val baseUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-$directoryName/resolve/$commit"

    private fun modelFile(name: String, size: Long, hash: String) =
        VoiceModelFile(name, size, hash, "$baseUrl/$name")

    val files = listOf(
        modelFile("encoder.int8.onnx", 653_312_901L, "75746d7d8c3c386eb12e4a853f97bc821c577f2635aba078777ed3466c5dfd2f"),
        modelFile("decoder.int8.onnx", 11_845_274L, "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
        modelFile("joiner.int8.onnx", 6_355_277L, "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
        modelFile("tokens.txt", 93_939L, "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"),
    )
    val totalBytes = files.sumOf { it.size }
}

object SileroVadModelSpec : DownloadableModel {
    const val directoryName = "silero-vad"
    const val fileName = "silero_vad.onnx"
    val files = listOf(VoiceModelFile(
        fileName, 643_854L, "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6",
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$fileName",
    ))
    override val totalBytes = files.single().size
}

interface DownloadableModel {
    val totalBytes: Long
}
