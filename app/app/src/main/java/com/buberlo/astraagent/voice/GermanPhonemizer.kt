package com.buberlo.astraagent.voice

import java.io.InputStream
import java.text.Normalizer
import java.util.Locale

// Keep original spellings in one UTF-8 array. The index sorts by folded hash,
// lowercase first, then offset, so a sentence-initial lowercase match comes first.
private class GermanDictionary(input: InputStream) {
    private var data = ByteArray(input.available().coerceIn(1024, 32_000_000))
    private var index = LongArray(if (data.size > 1_000_000) 800_000 else 64)
    private var count = 0

    init {
        var offset = 0
        input.bufferedReader().useLines { lines ->
            for (line in lines) {
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val original = line.substring(0, tab)
                val word = original.lowercase(Locale.ROOT)
                if (word.any { !it.isLetter() && it != '-' }) continue
                val ipa = line.substring(tab + 1).substringBefore(',').trim().trim('/')
                if (ipa.isEmpty()) continue
                val entry = "$original\t$ipa\n".toByteArray()
                if (offset + entry.size > data.size) data = data.copyOf(maxOf(data.size * 2, offset + entry.size))
                if (count == index.size) index = index.copyOf(count * 2)
                val priority = if (original == word) 0L else 1L shl 31
                index[count++] = (word.hashCode().toLong() shl 32) or priority or offset.toLong()
                entry.copyInto(data, offset)
                offset += entry.size
            }
        }
        index.sort(0, count)
    }

    class Match(val ipa: String, val abbreviation: Boolean)

    fun lookup(token: String, sentenceStart: Boolean = false): Match? {
        val word = token.lowercase(Locale.ROOT)
        val hash = word.hashCode()
        val key = hash.toLong() shl 32
        val found = index.binarySearch(key, 0, count)
        var i = if (found >= 0) found else -found - 1
        val preferLower = sentenceStart && token.length > 1 && token == word.replaceFirstChar { it.uppercaseChar() }
        var fallback: Match? = null
        while (i < count && (index[i] shr 32).toInt() == hash) {
            val start = index[i++].toInt() and Int.MAX_VALUE
            var tab = start
            while (data[tab] != 9.toByte()) tab++
            val spelling = data.decodeToString(start, tab)
            if (spelling.lowercase(Locale.ROOT) != word) continue
            val preferred = spelling == token || (preferLower && spelling == word)
            val abbreviation = spelling.all { it.isUpperCase() || it == '-' }
            if (!preferred && (fallback != null || abbreviation)) continue
            var end = tab + 1
            while (data[end] != 10.toByte()) end++
            val match = Match(data.decodeToString(tab + 1, end), abbreviation)
            if (preferred) return match
            fallback = match
        }
        return fallback
    }
}

internal class GermanPhonemizer(input: InputStream, private val allowed: Set<Int>) {
    private val dictionary = GermanDictionary(input)

    constructor(entries: Map<String, String>, allowed: Set<Int>) : this(
        entries.entries.joinToString("\n") { "${it.key}\t${it.value}" }.byteInputStream(), allowed,
    )

    internal fun phonemize(sentence: String): String = buildString {
        var sentenceStart = true
        for (match in words.findAll(Normalizer.normalize(sentence, Normalizer.Form.NFC))) {
            val token = match.value
            if (token.first() in ",.!?;:") {
                if (isNotEmpty()) append(token)
                if (token.first() in ".!?") sentenceStart = true
            } else {
                val sound = pronounce(token, sentenceStart)
                sentenceStart = false
                if (sound.isEmpty()) continue
                if (isNotEmpty()) append(' ')
                append(sound)
            }
        }
    }.let { text ->
        buildString {
            Normalizer.normalize(text, Normalizer.Form.NFC).codePoints().forEach { if (it in allowed) appendCodePoint(it) }
        }.trim()
    }

    private fun pronounce(token: String, sentenceStart: Boolean): String {
        val word = token.lowercase(Locale.ROOT)
        val entry = dictionary.lookup(token, sentenceStart)
        val stress = when {
            entry?.abbreviation == true -> 'ˈ'
            word in weakWords -> null
            word in secondaryWords -> 'ˌ'
            else -> 'ˈ'
        }
        if (entry != null) return convert(entry.ipa, word, stress)
        for (split in token.length - 3 downTo 3) {
            val first = dictionary.lookup(token.substring(0, split), sentenceStart) ?: continue
            for ((link, sound) in links) {
                val next = split + link.length
                if (token.length - next < 3 || !word.startsWith(link, split)) continue
                val second = dictionary.lookup(token.substring(next)) ?: continue
                return convert(first.ipa, word.substring(0, split)) + sound +
                    convert(second.ipa, word.substring(next), 'ˌ')
            }
        }
        if ('-' in word) return token.split('-').mapIndexed { i, part ->
            pronounce(part, sentenceStart && i == 0)
        }.joinToString(" ")
        if (word.length == 1 || (word.length <= 5 && token.all { it.isUpperCase() })) {
            val spelled = word.mapNotNull { letters[it] }.joinToString(" ") { convert(it) }
            if (spelled.isNotEmpty()) return spelled
        }
        return convert(fallback(word), word, stress)
    }

    private fun convert(ipa: String, word: String = "", stress: Char? = 'ˈ'): String {
        val restoreN = "en" in word && "em" !in word
        val sounds = ipa.filterNot { it in ".͜͡⁀‿|·‖ ʔ" }
            .replace("ːɐ̯", "ːɾ")
            .replace("̯", "").replace("ɔɪ", "ɔø").replace("ɔʏ", "ɔø")
            .replace('ʏ', 'y').replace('ɐ', 'ɜ').replace("aː", "ɑː").replace('g', 'ɡ')
            .replace(syllabic) {
                val consonant = it.value.first()
                if (restoreN && consonant in "mŋ") "ən" else "ə$consonant"
            }
        val result = StringBuilder()
        var pending: Char? = null
        for (c in sounds) {
            if (c == 'ˈ' || c == 'ˌ') {
                if (stress != null) pending = if (c == 'ˈ') stress else c
                continue
            }
            if (c in vowels && pending != null) {
                result.append(pending)
                pending = null
            }
            result.append(when (c) {
                'ʁ' -> if (result.isEmpty() || result.last() in "fʃsənm") 'r' else 'ɾ'
                'ʀ' -> 'ɾ'
                else -> c
            })
        }
        if (word.endsWith("ig") && result.endsWith("ɪk")) result.setCharAt(result.lastIndex, 'ç')
        if (stress != null && stress !in result) {
            val first = result.indexOfFirst { it in vowels && it !in "əɜ" }
            if (first > 0 && result[first - 1] == 'ˌ') result.setCharAt(first - 1, stress)
            else if (first >= 0) result.insert(first, stress)
        }
        return result.toString()
    }

    private fun fallback(word: String) = buildString {
        var i = 0
        while (i < word.length) {
            if (word.startsWith("sch", i)) {
                append('ʃ')
                i += 3
                continue
            }
            val pair = word.substring(i, minOf(i + 2, word.length))
            val sound = when {
                i == 0 && (pair == "st" || pair == "sp") -> "ʃ" + pair[1]
                pair == "ch" -> if (i > 0 && word[i - 1] in "aou") "x" else "ç"
                pair == "er" && i + 2 == word.length -> "ɜ"
                else -> pairs[pair]
            }
            if (sound != null) {
                append(sound)
                i += 2
            } else {
                val c = word[i]
                append(when {
                    c == 'e' && i == word.lastIndex -> "ə"
                    c == 'r' && i > 0 -> "ɾ"
                    else -> singles[c] ?: c.toString()
                })
                i++
            }
        }
    }

    companion object {
        private val words = Regex("""\p{L}+(?:-\p{L}+)*|[,.!?;:]""")
        private val syllabic = Regex("[nmlŋɱɲr][̩̍]")
        private const val vowels = "aeiouyæøœɑɒɔəɛɜɪʊ"
        private val weakWords = ("der die das den dem des ein eine einer und ist in zu es im am an auf mit von für als " +
            "ich du er sie wir ihr habe hat sind war noch mich wie so da").split(' ').toSet()
        private val secondaryWords = setOf("kann", "wird", "auch", "weil", "wo", "soll")
        private val links = mapOf("" to "", "s" to "s", "n" to "n", "en" to "ən", "es" to "əs")
        private val pairs = mapOf(
            "ei" to "aɪ", "ai" to "aɪ", "ie" to "iː", "eu" to "ɔø", "äu" to "ɔø", "au" to "aʊ",
            "qu" to "kv", "ng" to "ŋ", "ck" to "k", "tz" to "ts", "ph" to "f", "th" to "t", "ss" to "s",
        )
        private val singles = mapOf(
            'z' to "ts", 'w' to "v", 'v' to "f", 'ß' to "s", 'ä' to "ɛ", 'ö' to "ø", 'ü' to "y",
            'x' to "ks", 'c' to "k", 'y' to "y", 'e' to "ɛ", 'i' to "ɪ", 'o' to "ɔ", 'u' to "ʊ",
        )
        private val letters = "abcdefghijklmnopqrstuvwxyzäöü".toList().zip(
            "aː beː tseː deː eː ɛf ɡeː haː iː jɔt kaː ɛl ɛm ɛn oː peː kuː ɛɾ ɛs teː uː faʊ veː ɪks ʏpsilɔn tsɛt ɛː øː yː".split(' ')
        ).toMap()
    }
}
