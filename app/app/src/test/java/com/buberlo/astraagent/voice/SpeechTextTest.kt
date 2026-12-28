package com.buberlo.astraagent.voice

import org.junit.Assert.*
import org.junit.Test

class SpeechTextTest {
    private fun en(s: String) = SpeechText.clean(s, SpeechModel.ENGLISH)
    private fun de(s: String) = SpeechText.clean(s, SpeechModel.THORSTEN)

    @Test fun cleansMarkdownLinksAndDecorations() {
        val input = "# **Hello**\n> 1. [world](https://site.test/a) ![alt](path.png) | `code` <b>here</b> 🌐 https://x.y"
        assertEquals("Hello world code here", en(input))
        assertEquals("", en("🤖!? __ <br> https://example.com"))
    }

    @Test fun stripsFencedCodeAndStreamedImagesAndUrls() {
        assertEquals("Before After", en("Before\n```kotlin\nsecret()\n```\nAfter"))
        val text = "See ![Image. Secret!](secret.png) here https://example.com/abc then continue."
        val splitter = SentenceSplitter()
        val pieces = (1..text.length).flatMap { splitter.update(text.take(it)) } + splitter.update(text, true)
        assertEquals("See here then continue.", pieces.joinToString(" ") { en(it) })
    }

    @Test fun groupedNumbersUseTheSelectedLocale() {
        assertEquals("one thousand two hundred fifty", en("1,250"))
        assertEquals("eintausendzweihundertfünfzig", de("1.250"))
        assertEquals("one thousand two hundred fifty point zero five", en("1,250.05"))
        assertEquals("eintausendzweihundertfünfzig Komma null fünf", de("1.250,05"))
        assertEquals(en("1234567"), en("1,234,567"))
        assertEquals(de("1234567"), de("1.234.567"))
        assertEquals("one, two", en("1,2"))
    }

    @Test fun keepsInlineCodeAfterSentenceBoundary() {
        val pieces = SentenceSplitter().update("One. ~~~inline~~~ here.", final = true)
        assertEquals("One. inline here.", pieces.joinToString(" ") { en(it) })
    }

    @Test fun englishCardinalsAndSymbols() {
        assertEquals("zero and forty two plus two thousand twenty six equals three point one four percent",
            en("0 & 42+2026=3.14%"))
        assertEquals("nine hundred ninety nine thousand nine hundred ninety nine", en("999999"))
        assertEquals("one two three four five six seven", en("1234567"))
    }

    @Test fun germanCardinalsAndSymbols() {
        assertEquals("eins und einundzwanzig plus zweitausendsechsundzwanzig gleich zwölf Komma null fünf Prozent.",
            de("1 & 21 + 2026 = 12,05%."))
        assertEquals("einhunderteins", de("101"))
        assertEquals("eins zwei drei vier fünf sechs sieben", de("1234567"))
    }
}
