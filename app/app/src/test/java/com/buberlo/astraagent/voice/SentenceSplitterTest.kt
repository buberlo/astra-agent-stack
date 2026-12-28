package com.buberlo.astraagent.voice

import org.junit.Assert.*
import org.junit.Test

class SentenceSplitterTest {
    private val splitter = SentenceSplitter()

    private fun stream(text: String) =
        (1..text.length).flatMap { splitter.update(text.take(it)) } + splitter.update(text, final = true)

    @Test fun waitsForLookaheadOrFinalEvenAfterPunctuationRuns() {
        assertTrue(splitter.update("Visit example.").isEmpty())
        assertTrue(splitter.update("Visit example.com for 3.").isEmpty())
        assertTrue(splitter.update("Visit example.com for 3.14?!").isEmpty())
        assertEquals(listOf("Visit example.com for 3.14?!"), splitter.update("Visit example.com for 3.14?! Yes."))
        assertEquals(listOf("Yes."), splitter.update("Visit example.com for 3.14?! Yes.", final = true))
    }

    @Test fun isolatedLettersCanEndSentences() {
        val sentences = listOf("So do I.", "Even e.", "Go to d.", "Here is z.", "Back again.")
        assertEquals(sentences, stream(sentences.joinToString(" ")))
    }

    @Test fun waitsForBothHalvesOfSpacedAbbreviations() {
        val sentence = "Try e. g. this, i. e. that, z. B. here and d. h. there."
        assertEquals(listOf(sentence, "End."), stream("$sentence End."))
    }

    @Test fun onlyLineStartsOpenFences() {
        val text = "One. ~~~inline~~~ here. Next.\n  ~~~lang\nHidden.\n  ~~~\nLast."
        assertEquals(listOf("One.", "~~~inline~~~ here.", "Next.", "Last."), stream(text))
    }

    @Test fun emitsOnlyCompletedSentencesAndFlushesOnce() {
        assertEquals(emptyList<String>(), splitter.update("One"))
        assertEquals(listOf("One."), splitter.update("One. Two"))
        assertTrue(splitter.update("One. Two").isEmpty())
        assertEquals(listOf("Two!", "Next?"), splitter.update("One. Two! Next? Last"))
        assertEquals(listOf("Last"), splitter.update("One. Two! Next? Last", final = true))
        assertTrue(splitter.update("One. Two! Next? Last", final = true).isEmpty())
    }

    @Test fun abbreviationsSurviveTokenBoundaries() {
        val sentences = listOf("Dr. Lee vs. Mr. Li, e.g. today, i.e. now.",
            "Siehe z. B. Nr. fünf bzw. sechs, d. h. ca. acht.")
        val text = sentences.joinToString(" ")
        assertEquals(sentences, stream(text))
    }

    @Test fun numbersListsQuotesAndEllipses() {
        assertTrue(splitter.update("1. Rate 3.").isEmpty())
        assertEquals(listOf("1. Rate 3.14", "2. „Gut!“", "Wait...", "Really?!", "Yes…"),
            splitter.update("1. Rate 3.14\n2. „Gut!“ Wait... Really?! Yes…", final = true))
    }

    @Test fun suppressesFencesEvenWithPartialDelimitersAndNoClosingFence() {
        val text = "Before\n```kotlin\nSystem.exit(0).\n```\nAfter.\n~~~\nNo speech!"
        val output = (1..text.length).flatMap { splitter.update(text.take(it)) }
        assertEquals(listOf("Before", "After."), output)
        assertTrue(splitter.update(text, true).isEmpty())
    }

    @Test fun capsAtClauseOrWordAndPreservesContent() {
        val clause = "words ".repeat(30).trimEnd() + ","
        val text = clause + " more".repeat(150)
        val sentences = splitter.update(text, final = true)
        assertEquals(clause, sentences.first())
        assertTrue(sentences.all { it.length <= 250 })
        assertEquals(text, sentences.joinToString(" "))
    }

    @Test fun longBareUrlsStayIntactUntilWhitespaceOrFinal() {
        val url = "https://example.com/" + "path".repeat(100)
        val trailing = "www.example.com/" + "tail".repeat(100)
        val pieces = stream("See $url then $trailing")
        assertTrue(pieces.any { url in it })
        assertTrue(pieces.any { trailing in it })
        assertEquals(listOf("See", "then"), pieces.map { SpeechText.clean(it, SpeechModel.ENGLISH) }
            .filter { it.isNotEmpty() })
    }

    @Test fun finalReplacementMustMatchConsumedPrefix() {
        assertEquals(listOf("Hello."), splitter.update("Hello. Unfinished"))
        assertTrue(splitter.update("Revised hello. New.", final = true).isEmpty())
    }
}
