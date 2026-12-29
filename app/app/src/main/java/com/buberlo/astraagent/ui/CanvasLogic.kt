package com.buberlo.astraagent.ui

import org.json.JSONObject

internal fun splitCanvas(widthDp: Float, heightDp: Float) = widthDp >= 840 && widthDp > heightDp

internal enum class ArtifactKind { HTML, SVG, Markdown, Image, Text }

internal data class Artifact(val path: String, val revision: String, val modified: Double) {
    val kind = when (path.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> ArtifactKind.HTML
        "svg" -> ArtifactKind.SVG
        "md", "markdown" -> ArtifactKind.Markdown
        "png", "jpg", "jpeg", "webp" -> ArtifactKind.Image
        else -> ArtifactKind.Text
    }
}

internal fun artifactFromResult(name: String, ok: Boolean?, json: String?, revision: String): Artifact? {
    if (ok != true || json == null || (name != "write_file" && name != "edit_file")) return null
    val result = runCatching { JSONObject(json) }.getOrNull() ?: return null
    val path = result.opt("path") as? String ?: return null
    if (result.has("error") || path.isBlank() || path.split('/').any { it.isEmpty() || it.startsWith('.') }) return null
    return Artifact(path, revision, result.optDouble("mtime", 0.0))
}

internal fun markdownHtml(source: String) = buildString {
    var fenced = false
    for (line in source.lineSequence()) {
        if (line.startsWith("```")) {
            append(if (fenced) "</code></pre>" else "<pre><code>")
            fenced = !fenced
            continue
        }
        val safe = line.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;")
        val level = safe.takeWhile { it == '#' }.length
        when {
            fenced -> appendLine(safe)
            level in 1..6 && safe.getOrNull(level) == ' ' ->
                append("<h$level>").append(safe.substring(level + 1)).append("</h$level>")
            safe.startsWith("- ") -> append("<div>• ").append(safe.substring(2)).append("</div>")
            safe.isBlank() -> append("<br>")
            else -> append("<div>").append(safe).append("</div>")
        }
    }
    if (fenced) append("</code></pre>")
}

// Trim common edges before LCS. Large changes become one replacement to bound CPU and memory.
internal fun unifiedDiff(path: String, before: String, after: String): String {
    if (before == after) return ""
    fun lines(text: String) = text.splitToSequence('\n').toList().let {
        if (text.endsWith('\n') || text.isEmpty()) it.dropLast(1) else it
    }
    val a = lines(before)
    val b = lines(after)
    fun same(i: Int, j: Int) = a[i] == b[j] &&
        (i == a.lastIndex && !before.endsWith('\n')) == (j == b.lastIndex && !after.endsWith('\n'))
    var first = 0
    var endA = a.size
    var endB = b.size
    while (first < minOf(endA, endB) && same(first, first)) first++
    while (endA > first && endB > first && same(endA - 1, endB - 1)) { endA--; endB-- }
    val start = maxOf(0, first - 3)
    val tail = minOf(3, a.size - endA)
    val stride = endB - first + 1
    val cells = (endA - first + 1L) * stride
    val table = if (cells <= 500_000) IntArray(cells.toInt()) else null
    fun index(i: Int, j: Int) = (i - first) * stride + j - first
    if (table != null) {
        for (i in endA - 1 downTo first) for (j in endB - 1 downTo first) {
            val k = index(i, j)
            table[k] = if (same(i, j)) 1 + table[k + stride + 1] else maxOf(table[k + stride], table[k + 1])
        }
    }
    fun range(end: Int): String {
        val count = end + tail - start
        return "${if (count == 0) start else start + 1},$count"
    }
    return buildString {
        appendLine("--- a/$path")
        appendLine("+++ b/$path")
        appendLine("@@ -${range(endA)} +${range(endB)} @@")
        fun emit(prefix: Char, i: Int) {
            val added = prefix == '+'
            val source = if (added) b else a
            append(prefix).appendLine(source[i])
            if (i == source.lastIndex && !(if (added) after else before).endsWith('\n')) {
                appendLine("\\ No newline at end of file")
            }
        }
        for (i in start until first) emit(' ', i)
        var i = first
        var j = first
        while (i < endA || j < endB) {
            when {
                i == endA -> emit('+', j++)
                j == endB -> emit('-', i++)
                same(i, j) -> { emit(' ', i++); j++ }
                table == null || table[index(i + 1, j)] >= table[index(i, j + 1)] -> emit('-', i++)
                else -> emit('+', j++)
            }
        }
        for (n in 0 until tail) emit(' ', endA + n)
    }
}
