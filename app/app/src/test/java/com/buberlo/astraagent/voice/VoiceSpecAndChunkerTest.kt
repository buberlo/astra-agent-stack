package com.buberlo.astraagent.voice

import org.junit.Assert.*
import org.junit.Test

class VoiceSpecAndChunkerTest {
    @Test fun immutableModelRevision() {
        val files = ParakeetV3ModelSpec.files
        assertEquals(listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"), files.map { it.name })
        assertEquals(listOf(653_312_901L, 11_845_274L, 6_355_277L, 93_939L), files.map { it.size })
        assertEquals(671_607_391L, ParakeetV3ModelSpec.totalBytes)
        for (file in files) {
            assertTrue(file.sha256.matches(Regex("[a-f0-9]{64}")))
            assertEquals("https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/" +
                "resolve/1b9656b62082e659d631466eedad15e7fa75b2e0/${file.name}", file.url)
        }
    }

    @Test fun shortClipsPassThrough() {
        assertTrue(AudioChunker.split(floatArrayOf()).isEmpty())
        for (size in listOf(1, 16_000, 320_000)) {
            val samples = FloatArray(size)
            assertSame(samples, AudioChunker.split(samples).single())
        }
    }

    @Test fun longRecordingSplitsInSilenceWithoutDroppingSamples() {
        val samples = FloatArray(90 * 16000) { if (it in 280000..288000) 0f else 0.6f }
        val chunks = AudioChunker.split(samples)
        assertTrue(chunks.first().size in 280001..288000)
        assertTrue(chunks.all { it.size in 1..320000 })
        var offset = 0
        chunks.forEach {
            assertArrayEquals(samples.copyOfRange(offset, offset + it.size), it, 0f)
            offset += it.size
        }
        assertEquals(samples.size, offset)
    }
}
