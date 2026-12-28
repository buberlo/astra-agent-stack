package com.buberlo.astraagent.voice

import org.junit.Assert.*
import org.junit.Test

class SpeechModelTest {
    @Test fun distinctPinnedCatalog() {
        val models = SpeechModel.entries
        assertEquals(2, models.map { it.id }.distinct().size)
        assertEquals(3, (models.map { it.directoryName } + ParakeetV3ModelSpec.directoryName).distinct().size)
        assertEquals(93_928_728L, SpeechModel.THORSTEN.totalBytes)
        assertEquals(148_419_067L, SpeechModel.ENGLISH.totalBytes)
        for (model in models) {
            assertEquals(model.files.size, model.files.distinctBy { it.name }.size)
            for (file in model.files) {
                assertTrue(file.size > 0)
                assertTrue(file.sha256.matches(Regex("[a-f0-9]{64}")))
                assertTrue(file.url.startsWith("https://"))
                assertTrue(file.url.endsWith("/${file.name}"))
                assertTrue(Regex("/[a-f0-9]{40}/").containsMatchIn(file.url))
            }
        }
    }

    @Test fun speakerChangesKeepTheEngineUntilDisabledOrSwitched() {
        val settings = SpeechSettings(enabled = true)
        assertTrue(settings.copy(speaker = KokoroSpeaker.BELLA).canReuseEngine(settings.model))
        assertFalse(settings.copy(model = SpeechModel.THORSTEN).canReuseEngine(settings.model))
        assertFalse(settings.copy(enabled = false).canReuseEngine(settings.model))
        assertFalse(settings.canReuseEngine(null))
    }

    @Test fun tokenParsingIgnoresEmptyLinesAndPreservesTheSpaceToken() {
        assertEquals(setOf(' '.code, 'a'.code, 0x1F600),
            speechTokenCodePoints(sequenceOf("", "  0", "a 1", "", "😀 2")))
    }

    @Test fun speakerWhitelist() {
        assertFalse(SpeechSettings().enabled)
        assertEquals(listOf(3, 2, 16, 14), KokoroSpeaker.entries.map { it.sid })
        for (speaker in KokoroSpeaker.entries) assertEquals(speaker, KokoroSpeaker.fromId(speaker.sid))
        for (id in listOf(-1, 0, 7, 54)) assertEquals(KokoroSpeaker.HEART, KokoroSpeaker.fromId(id))
    }
}
