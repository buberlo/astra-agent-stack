package com.buberlo.astraagent.voice

object AudioChunker {
    const val SAMPLE_RATE = 16_000
    private const val LIMIT = 20 * SAMPLE_RATE
    private const val WINDOW = SAMPLE_RATE / 20

    fun split(samples: FloatArray): List<FloatArray> {
        if (samples.isEmpty()) return emptyList()
        if (samples.size <= LIMIT) return listOf(samples)
        val chunks = mutableListOf<FloatArray>()
        var start = 0
        while (samples.size - start > LIMIT) {
            // Search backwards over the final four seconds, preferring later cuts on ties.
            var cut = start + LIMIT
            var lowest = Float.MAX_VALUE
            for (end in cut downTo start + 16 * SAMPLE_RATE step WINDOW / 2) {
                var energy = 0f
                for (i in end - WINDOW until end) energy += samples[i] * samples[i]
                if (energy < lowest) {
                    lowest = energy
                    cut = end - WINDOW / 2
                }
            }
            chunks += samples.copyOfRange(start, cut)
            start = cut
        }
        chunks += samples.copyOfRange(start, samples.size)
        return chunks
    }
}
