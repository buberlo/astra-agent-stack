package com.buberlo.astraagent

import com.buberlo.astraagent.data.AppUpdateLogic
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateLogicTest {

    @Test
    fun compareVersions_comparesNumerically_notLexically() {
        assertTrue(AppUpdateLogic.compareVersions("1.10.0", "1.9.9")!! > 0)
        assertTrue(AppUpdateLogic.compareVersions("v2.0.0", "1.99.99")!! > 0)
        assertTrue(AppUpdateLogic.compareVersions("1.0.0", "1.0.1")!! < 0)
        assertEquals(0, AppUpdateLogic.compareVersions("v1.1.0", "1.1.0"))
    }

    @Test
    fun compareVersions_treatsMissingComponentsAsZero() {
        assertEquals(0, AppUpdateLogic.compareVersions("1.2", "1.2.0"))
        assertTrue(AppUpdateLogic.compareVersions("1.2.1", "1.2")!! > 0)
        assertEquals(0, AppUpdateLogic.compareVersions("V1", "1.0.0"))
    }

    @Test
    fun compareVersions_returnsNullForUnparseableVersions() {
        assertNull(AppUpdateLogic.compareVersions("latest", "1.0.0"))
        assertNull(AppUpdateLogic.compareVersions("1.0.0", ""))
        assertNull(AppUpdateLogic.compareVersions(null, "1.0.0"))
        assertNull(AppUpdateLogic.compareVersions("1..0", "1.0.0"))
    }

    @Test
    fun isUpdateAvailable_onlyWhenLatestIsStrictlyNewer() {
        assertTrue(AppUpdateLogic.isUpdateAvailable("1.1.0", "v1.2.0"))
        assertFalse(AppUpdateLogic.isUpdateAvailable("1.1.0", "v1.1.0"))
        assertFalse(AppUpdateLogic.isUpdateAvailable("1.2.0", "v1.1.0"))
        assertFalse(AppUpdateLogic.isUpdateAvailable("1.1.0", "nightly"))
    }

    @Test
    fun parseLatestRelease_picksDebugApkAsset_andHandlesNullBody() {
        val json =
            JSONObject(
                """
                {
                  "tag_name": "v1.2.0",
                  "name": "v1.2.0",
                  "body": null,
                  "html_url": "https://github.com/buberlo/astra-agent-stack/releases/tag/v1.2.0",
                  "assets": [
                    {"name": "checksums.txt", "browser_download_url": "https://example.com/checksums.txt", "size": 10},
                    {"name": "app-release.apk", "browser_download_url": "https://example.com/app-release.apk", "size": 20},
                    {"name": "app-debug.apk", "browser_download_url": "https://example.com/app-debug.apk", "size": 58948444}
                  ]
                }
                """.trimIndent(),
            )
        val release = AppUpdateLogic.parseLatestRelease(json)
        assertEquals("v1.2.0", release.tagName)
        assertEquals("1.2.0", release.versionName)
        assertEquals("", release.notes)
        assertEquals("app-debug.apk", release.apk?.name)
        assertEquals(58948444L, release.apk?.sizeBytes)
    }

    @Test
    fun parseLatestRelease_withoutApkAsset_hasNoApk() {
        val release = AppUpdateLogic.parseLatestRelease(JSONObject("""{"tag_name":"v1.3.0","assets":[]}"""))
        assertNull(release.apk)
    }

    @Test
    fun notesSnippet_stripsHeadings_andTruncates() {
        assertEquals("Title\nFixed bug", AppUpdateLogic.notesSnippet("## Title\r\n\r\nFixed bug\n"))
        val long = "word ".repeat(200)
        val snippet = AppUpdateLogic.notesSnippet(long, maxChars = 50)
        assertTrue(snippet.length <= 51)
        assertTrue(snippet.endsWith("…"))
    }

    @Test
    fun normalizeFingerprint_matchesStableKeyFormat() {
        assertEquals(
            AppUpdateLogic.STABLE_SIGNER_SHA256,
            AppUpdateLogic.normalizeFingerprint(
                "6A:CA:79:60:49:D2:6E:7A:F8:92:C8:61:55:9A:12:DC:7C:1B:1E:40:71:B0:77:1B:A6:7D:A9:5C:BC:F4:E3:5B",
            ),
        )
    }
}
