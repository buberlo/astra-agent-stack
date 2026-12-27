package com.buberlo.astraagent.data

import org.json.JSONObject

/**
 * Pure-Kotlin helpers for the in-app updater (unit-testable on the JVM):
 * semantic version comparison and GitHub "latest release" parsing.
 */
object AppUpdateLogic {
    const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/buberlo/astra-agent-stack/releases/latest"

    /** SHA-256 of the Astra stable signing certificate (see docs/apk-signing.md). */
    const val STABLE_SIGNER_SHA256 =
        "6aca796049d26e7af892c861559a12dc7c1b1e4071b0771ba67da95cbcf4e35b"

    private val VERSION_REGEX = Regex("""^[vV]?(\d+(?:\.\d+)*)(?:[-+][0-9A-Za-z.-]+)?$""")

    /**
     * Parses "v1.2.3", "1.2", "1.2.3-rc1" into numeric components, or null if not a version.
     */
    fun parseVersion(raw: String?): List<Int>? {
        val text = raw?.trim().orEmpty()
        val match = VERSION_REGEX.matchEntire(text) ?: return null
        return match.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
    }

    /**
     * Compares two versions numerically (missing components count as 0).
     * Returns a negative number if [a] < [b], 0 if equal, positive if [a] > [b],
     * or null if either side is not a parseable version.
     */
    fun compareVersions(a: String?, b: String?): Int? {
        val pa = parseVersion(a) ?: return null
        val pb = parseVersion(b) ?: return null
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    /** True only if [latest] is a strictly newer version than [current]. */
    fun isUpdateAvailable(current: String?, latest: String?): Boolean {
        val cmp = compareVersions(latest, current) ?: return false
        return cmp > 0
    }

    /** Strips a leading "v" for display, e.g. "v1.2.0" -> "1.2.0". */
    fun displayVersion(raw: String): String = raw.trim().removePrefix("v").removePrefix("V")

    data class ReleaseAsset(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long,
    )

    data class LatestRelease(
        val tagName: String,
        val versionName: String,
        val name: String,
        val notes: String,
        val htmlUrl: String,
        val apk: ReleaseAsset?,
    )

    /**
     * Parses the GitHub "releases/latest" JSON. Picks the APK asset, preferring
     * "app-debug.apk" (the artifact CI publishes to releases), then any *.apk.
     */
    fun parseLatestRelease(json: JSONObject): LatestRelease {
        val tag = json.optString("tag_name", "").trim()
        val assets = json.optJSONArray("assets")
        val apks = mutableListOf<ReleaseAsset>()
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val name = a.optString("name", "")
                val url = a.optString("browser_download_url", "")
                if (name.endsWith(".apk", ignoreCase = true) && url.startsWith("https://")) {
                    apks.add(ReleaseAsset(name, url, a.optLong("size", 0L)))
                }
            }
        }
        val apk =
            apks.firstOrNull { it.name.equals("app-debug.apk", ignoreCase = true) }
                ?: apks.firstOrNull()
        val body = if (json.isNull("body")) "" else json.optString("body", "")
        return LatestRelease(
            tagName = tag,
            versionName = displayVersion(tag),
            name = if (json.isNull("name")) "" else json.optString("name", ""),
            notes = body.trim(),
            htmlUrl = json.optString("html_url", ""),
            apk = apk,
        )
    }

    /** Short plain-text snippet of Markdown release notes for the UI. */
    fun notesSnippet(notes: String, maxChars: Int = 400): String {
        val cleaned =
            notes
                .replace("\r\n", "\n")
                .lines()
                .map { it.trim().removePrefix("#").trim().removePrefix("#").trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
        if (cleaned.length <= maxChars) return cleaned
        val cut = cleaned.take(maxChars)
        val lastSpace = cut.lastIndexOf(' ')
        return (if (lastSpace > maxChars / 2) cut.take(lastSpace) else cut).trimEnd() + "…"
    }

    /** Human readable byte count, e.g. "12.3 MB". */
    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "?"
        val kb = 1024.0
        return when {
            bytes >= kb * kb -> "%.1f MB".format(bytes / (kb * kb))
            bytes >= kb -> "%.0f KB".format(bytes / kb)
            else -> "$bytes B"
        }
    }

    /** Normalizes a fingerprint like "6A:CA:.." to lowercase hex without separators. */
    fun normalizeFingerprint(fp: String): String =
        fp.lowercase().filter { it in '0'..'9' || it in 'a'..'f' }
}
