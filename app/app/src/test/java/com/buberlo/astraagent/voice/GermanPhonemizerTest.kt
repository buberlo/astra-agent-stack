package com.buberlo.astraagent.voice

import org.junit.Assert.*
import org.junit.Test

class GermanPhonemizerTest {
    private val allowed = " abcdefhijklmnopqrstuvwxyzɡʃŋɪʊɑɔøɾəɜɛçʏʔˈˌː,.!?;:".map { it.code }.toSet()
    private fun phones(input: String, vararg entries: Pair<String, String>) =
        GermanPhonemizer(mapOf(*entries), allowed).phonemize(input)

    @Test fun readsFirstVariantAndPreservesPunctuation() {
        val data = "Guten\t/ˈguːt.n̩/\nMorgen\t/ˈmɔʁgn̩/, /ˈmɔʁgŋ̍/\nSchön\t/ʃøːn/\n"
        val engine = GermanPhonemizer(data.byteInputStream(), allowed)
        assertEquals("ɡˈuːtən mˈɔɾɡən! ʃˈøːn.", engine.phonemize("guten MORGEN! Schön."))
    }

    @Test fun prefersExactCaseExceptAtSentenceStarts() {
        val engine = GermanPhonemizer(mapOf(
            "Daten" to "ˈdaːtn̩", "daten" to "ˈdɛɪ̯tn̩", "kosten" to "ˈkoːstn̩", "Kosten" to "ˈkɔstn̩"
        ), allowed)
        assertEquals("dˈɛɪtən dˈɑːtən dˈɛɪtən, kˈɔstən kˈoːstən",
            engine.phonemize("Daten Daten daten, Kosten kosten"))
        assertEquals("kˈoːstən. dˈɛɪtən! kˈoːstən? dˈɛɪtən", engine.phonemize("Kosten. Daten! Kosten? Daten"))
    }

    @Test fun onlyAllCapsSelectsAnAbbreviation() {
        assertEquals("iˈɛn ɪn ɪn ˈap ˈap ˈɑːbeː", phones("IN In in Ab ab AB",
            "IN" to "iˈʔɛn", "in" to "ɪn", "AB" to "aːbeː", "Ab" to "ap"))
        assertEquals("ɪn diː", phones("In die", "IN" to "iˈʔɛn", "in" to "ɪn", "Die" to "daɪ", "die" to "diː"))
    }

    @Test fun changesOnlyFinalIgAndRestoresWrittenNasals() {
        assertEquals("rˈɪçtɪç kˈøːnɪç kˈøːnɪɡɪn klˈiːnɪk",
            phones("Richtig König Königin Klinik", "richtig" to "ˈʁɪçtɪk", "König" to "ˈkøːnɪk",
                "Königin" to "ˈkøːnɪɡɪn", "Klinik" to "ˈkliːnɪk"))
        assertEquals("nˈeːbən ˈɑːbənt tɾˈɑːɡən jˈeːnəm",
            phones("Neben Abend tragen jenem", "neben" to "ˈneːbm̩", "Abend" to "ˈaːbm̩t",
                "tragen" to "ˈtʁaːɡŋ̍", "jenem" to "ˈjeːnm̩"))
    }

    @Test fun mapsLongVowelRAndConsonantalRByContext() {
        assertEquals("mˈiːɾ ˈuːɾ vɑːɾ fˈɛnstɜ", phones("Mir Uhr war Fenster",
            "mir" to "miːɐ̯", "Uhr" to "uːɐ̯", "war" to "vaːɐ̯", "Fenster" to "ˈfɛnstɐ"))
        assertEquals("frˈɪʃ ʃrˈaɪbən ˈʊnzərə vˈyɾdə", phones("Frisch schreiben unsere Würde",
            "frisch" to "fʁɪʃ", "schreiben" to "ˈʃʁaɪ̯bm̩", "unsere" to "ˈʊnzəʁə", "Würde" to "ˈvʏʁdə"))
    }

    @Test fun distinguishesWeakSecondaryAndPrimaryStress() {
        assertEquals("ɪç hɑːbə kˌan ˌaʊx vˌɪɾt vˌaɪl vˌoː zˌɔl ˈɑːbɜ",
            phones("Ich habe kann auch wird weil wo soll aber", "ich" to "ˈʔɪç", "habe" to "ˈhaːbə",
                "kann" to "ˈkan", "auch" to "aʊ̯x", "wird" to "vɪʁt", "weil" to "vaɪ̯l",
                "wo" to "voː", "soll" to "zɔl", "aber" to "ˈaːbɐ"))
    }

    @Test fun mapsRhoticDiphthongsAndSyllabicConsonants() {
        assertEquals("rˈɑːɾəmələŋɜ hˈɔøtə ˈaɪ ˈaʊ ˈɔø",
            phones("Rar heute ei au neu", "rar" to "ˈʁaːʀm̩l̩ŋ̍ɐ", "heute" to "ˈhɔɪ̯tə",
                "ei" to "aɪ̯", "au" to "aʊ̯", "neu" to "ɔʏ"))
    }

    @Test fun stressAndTokenFilter() {
        assertEquals("ɪst tˈɛst, ʃtˌɑːtˈuː!", phones("Ist Test, Staat!",
            "ist" to "ˈɪst", "test" to "t͡ɛ|stˈ", "staat" to "ˌʃtaː⁀ˈtuː☃"))
        assertTrue(phones("123 🎧.").isEmpty())
        assertEquals("", GermanPhonemizer(mapOf("test" to "tɛst"), emptySet()).phonemize("Test"))
    }

    @Test fun splitsCompoundsWithLinkAndHyphens() {
        assertEquals("hˈaɪmszˌiːl hˈaɪm zˈiːl", phones("Heimsziel Heim-Ziel", "heim" to "haɪm", "ziel" to "ziːl"))
    }

    @Test fun preservesLinkingSoundsBeforeSecondaryStress() {
        assertEquals("zˈɔnənlˌɪçt tˈɑːkəstsˌaɪt hˈaɪmlˌɪçt",
            phones("Sonnenlicht Tageszeit Heimlicht", "sonn" to "zɔn", "licht" to "lɪçt",
                "tag" to "taːk", "zeit" to "tsaɪt", "heim" to "haɪm"))
        assertEquals("zˈɔnənlˌɪçt", phones("Sonnenlicht", "sonne" to "zɔnə", "licht" to "lɪçt"))
    }

    @Test fun spellingFallbackIsDeterministic() {
        assertEquals("ʃpˈaɪçɜ ʃˈʊlə ʃtˈɔøɜ kvˈɛlə bˈax",
            phones("Speicher Schule Steuer Quele Bach"))
        assertEquals("kˈɑː ˈiː", phones("KI"))
    }
}
