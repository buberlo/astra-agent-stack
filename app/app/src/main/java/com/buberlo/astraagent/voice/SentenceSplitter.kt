package com.buberlo.astraagent.voice

/** One cursor per assistant bubble. Only the unfinished sentence needs rescanning. */
internal class SentenceSplitter {
    private var consumed = 0
    private var previous = ""
    private var fence: String? = null
    private var finished = false

    fun update(text: String, final: Boolean = false): List<String> {
        if (finished) return emptyList()
        finished = final
        // Done can replace the streamed answer. Only trust a matching spoken prefix.
        if (final && !text.regionMatches(0, previous, 0, consumed)) return emptyList()
        previous = text
        val output = mutableListOf<String>()
        while (consumed < text.length) {
            val start = consumed
            val lineStart = start == 0 || text[start - 1] == '\n'
            val marker = if (lineStart) fencePattern.matchAt(text, start)?.groupValues?.get(1) else null
            if (fence != null || marker != null) {
                val newline = text.indexOf('\n', start)
                if (newline < 0 && !final) break
                consumed = if (newline < 0) text.length else newline + 1
                val open = fence
                if (open == null) fence = marker
                else if (marker?.startsWith(open) == true && text.substring(start, consumed).trim() == marker) fence = null
                continue
            }
            val end = boundary(text, start, final) ?: break
            consumed = end
            val sentence = text.substring(start, end).trim()
            if (sentence.any { it.isLetterOrDigit() }) output += sentence
        }
        return output
    }

    private fun boundary(text: String, start: Int, final: Boolean): Int? {
        var i = start
        var space = -1
        var clause = -1
        var label = false
        var destinationDepth = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n') return i + 1
            if (destinationDepth > 0) {
                if (c == '(') destinationDepth++
                if (c == ')') destinationDepth--
                i++
                continue
            }
            if (c == ']' && label && text.getOrNull(i + 1) == '(') {
                label = false
                destinationDepth = 1
                i += 2
                continue
            }
            if (i - start >= LIMIT) return when {
                clause > start + LIMIT / 2 -> clause
                space > start -> space
                else -> {
                    // With no earlier space, a bare URL can exceed the entire chunk.
                    val url = SpeechText.urls.find(text, start)
                    if (url == null || i !in url.range) return i
                    val end = url.range.last + 1
                    if (end == text.length && !final) null else end
                }
            }
            if (c == '[') label = true
            if (c == ']') label = false
            if (c.isWhitespace()) space = i + 1
            if (c in ",;:" && text.getOrNull(i + 1)?.isWhitespace() == true) clause = i + 1
            if (label || c !in ".!?…") {
                i++
                continue
            }
            var end = i + 1
            while (end < text.length && text[end] in ".!?…") end++
            if (c == '.' && end == i + 1) {
                val before = text.substring(start, i + 1)
                val numeric = text.getOrNull(i - 1)?.isDigit() == true
                if (abbreviation.containsMatchIn(before) || (numeric && listMarker.matches(before)) ||
                    startsAbbreviation(before, text, end, final)) {
                    i = end
                    continue
                }
            }
            while (end < text.length && text[end] in "\"'”’“»«)]*_") end++
            // The next token can continue a domain, decimal, image or punctuation run.
            if (end == text.length) return if (final) end else null
            if (text[end].isWhitespace()) return end
            i = end
        }
        return if (final) text.length else null
    }

    private fun startsAbbreviation(before: String, text: String, end: Int, final: Boolean): Boolean {
        if (before.length < 2 || before.getOrNull(before.length - 3)?.isLetterOrDigit() == true) return false
        val expected = followers[before[before.length - 2].lowercaseChar()] ?: return false
        var next = end
        while (next < text.length && text[next] in " \t") next++
        if (next == text.length) return !final
        if (text[next].lowercaseChar() != expected) return false
        return if (next == text.lastIndex) !final else text[next + 1] == '.'
    }

    companion object {
        const val LIMIT = 250
        private val followers = mapOf('z' to 'b', 'd' to 'h', 'e' to 'g', 'i' to 'e')
        private val fencePattern = Regex("[ \t]*(```+|~~~+)")
        private val listMarker = Regex("""\s*\d+\.""")
        private val abbreviation = Regex(
            """(?i)\b(?:z\.\s*b|d\.\s*h|e\.\s*g|i\.\s*e|bzw|nr|ca|dr|prof|mr|mrs|ms|vs|etc)\.$""",
        )
    }
}
