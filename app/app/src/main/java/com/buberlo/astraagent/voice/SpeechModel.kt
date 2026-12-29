package com.buberlo.astraagent.voice

private const val PIPER = "vits-piper-de_DE-thorsten-medium"
private const val KOKORO = "kokoro-int8-multi-lang-v1_0"

private fun modelFiles(directory: String, commit: String, vararg files: Triple<String, Long, String>) =
    files.map { (name, bytes, hash) ->
        VoiceModelFile(name, bytes, hash, "https://huggingface.co/csukuangfj/$directory/resolve/$commit/$name")
    }

enum class SpeechModel(val id: String, val label: String, val directoryName: String, val files: List<VoiceModelFile>) : DownloadableModel {
    THORSTEN("de", "Piper Thorsten (German)", PIPER,
        modelFiles(PIPER, "da8bed7888b27d17e1aa8fbd53e6703ab939583a",
            Triple("de_DE-thorsten-medium.onnx", 63_201_421L, "1c305abe13dda2f50a9783da3e7645396833cdf2d09f24fa9a823c91293d65a6"),
            Triple("tokens.txt", 907L, "2619c1a9de1bcf928162f40c583caf39368cfd6b2340c7bcad51dc634411ec36"),
        ) + VoiceModelFile("de.txt", 30_726_400L, "d36d11dbcc226468a22f0fb3a0794ee0ce142bf277e26e517a8bfd0de1ec2653",
            "https://raw.githubusercontent.com/open-dict-data/ipa-dict/972cd67dd5f96bc5660e28070cde26e3928abcd7/data/de.txt"),
    ),
    ENGLISH("en", "Kokoro-82M (English)", KOKORO,
        modelFiles(KOKORO, "d384ef19c482b7ada4a247f3441a652c9c3a7c87",
            Triple("model.int8.onnx", 114_260_535L, "6bd8278f9da7ef00b4efba1478b05a8d284187dc3de441685ffe23e96c13ec61"),
            Triple("voices.bin", 28_200_960L, "1c5a5b983d3d50d8586d437a51f3faa2da7919ce76a013c081e65671a3447c29"),
            Triple("tokens.txt", 687L, "6ebb6bb288f20f3ae8d004d3c2ca27697da27c037d75e81a60e2a6a663f95425"),
            Triple("lexicon-us-en.txt", 5_956_885L, "7daaab53a181be9885b853a8582bf1838186317e5dadacbcef9c426d6fa0da14"),
        ),
    );

    override val totalBytes = files.sumOf { it.size }
}

enum class KokoroSpeaker(val sid: Int, val label: String) {
    HEART(3, "Heart"), BELLA(2, "Bella"), MICHAEL(16, "Michael"), FENRIR(14, "Fenrir");

    companion object {
        fun fromId(id: Int) = entries.find { it.sid == id } ?: HEART
    }
}

data class SpeechSettings(
    val enabled: Boolean = false,
    val model: SpeechModel = SpeechModel.ENGLISH,
    val speaker: KokoroSpeaker = KokoroSpeaker.HEART,
) {
    internal fun canReuseEngine(loadedModel: SpeechModel?) = enabled && loadedModel == model
}
