package com.buberlo.astraagent.voice

internal object SpeechText {
    private val links = Regex("""(!?)\[([^]]*)]\((?:[^()]|\([^()]*\))*\)""")
    private val tags = Regex("<[^>]+>")
    val urls = Regex("""(?i)\b(?:https?://|www\.)\S+""")
    private val markers = Regex("""(?m)^\s*(?:[>#]+\s*|(?:[-*+]|\d+[.)])\s+)+""")
    private val unsupported = Regex("""[^\p{L}\p{M}0-9\s,.!?;:'’%&+=-]|[\uFE0E\uFE0F]""")
    private val spaces = Regex("""\s+""")
    private val punctuation = Regex("""\s+([,.!?;:])""")
    private val english = Regex("""(?:[0-9]{1,3}(?:,[0-9]{3})+(?![0-9])|[0-9]+)(?:\.[0-9]+)?""")
    private val german = Regex("""(?:[0-9]{1,3}(?:\.[0-9]{3})+(?![0-9])|[0-9]+)(?:,[0-9]+)?""")
    private val smallEn = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(' ')
    private val tensEn = "zero ten twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
    private val smallDe = "null eins zwei drei vier fünf sechs sieben acht neun zehn elf zwölf dreizehn vierzehn fünfzehn sechzehn siebzehn achtzehn neunzehn".split(' ')
    private val tensDe = "null zehn zwanzig dreißig vierzig fünfzig sechzig siebzig achtzig neunzig".split(' ')

    fun clean(text: String, model: SpeechModel): String {
        val de = model == SpeechModel.THORSTEN
        // A single streamed sentence may begin mid-line with inline backticks.
        val prose = if ('\n' in text && ("```" in text || "~~~" in text)) SentenceSplitter().update(text, final = true).joinToString(" ")
            else text
        val plain = prose.replace(links) { if (it.groupValues[1].isEmpty()) it.groupValues[2] else "" }
            .replace(tags, " ").replace(urls, " ").replace(markers, "")
            .replace(unsupported, " ")
            .replace("%", if (de) " Prozent " else " percent ")
            .replace("&", if (de) " und " else " and ")
            .replace("+", " plus ").replace("=", if (de) " gleich " else " equals ")
        val spoken = plain.replace(if (de) german else english) {
            val parts = it.value.replace(if (de) "." else ",", "").split(if (de) ',' else '.')
            val whole = parts.first()
            val integer = if (whole.length > 6) digits(whole, de) else number(whole.toInt(), de)
            val fraction = if (parts.size == 1) "" else (if (de) " Komma " else " point ") + digits(parts.last(), de)
            " $integer$fraction "
        }.replace(spaces, " ").replace(punctuation, "$1").trim()
        return spoken.takeIf { it.any { c -> if (de) c.isLetter() else c.lowercaseChar() in 'a'..'z' } }.orEmpty()
    }

    private fun digits(s: String, de: Boolean) = s.map { number(it - '0', de) }.joinToString(" ")

    private fun number(n: Int, de: Boolean): String {
        if (n < 20) return if (de) smallDe[n] else smallEn[n]
        if (n < 100) {
            val tens = (if (de) tensDe else tensEn)[n / 10]
            val units = n % 10
            if (units == 0) return tens
            return if (de) (if (units == 1) "ein" else smallDe[units]) + "und" + tens
            else "$tens ${smallEn[units]}"
        }
        val divisor = if (n >= 1000) 1000 else 100
        val multiplier = if (de && n / divisor == 1) "ein" else number(n / divisor, de)
        val scale = if (de) {
            if (divisor == 100) "hundert" else "tausend"
        } else if (divisor == 100) " hundred" else " thousand"
        val rest = n % divisor
        return multiplier + scale + if (rest == 0) "" else (if (de) "" else " ") + number(rest, de)
    }
}
