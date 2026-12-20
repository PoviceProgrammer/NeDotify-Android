package ru.nedotify.app.data

import java.text.Normalizer
import java.util.Locale

internal object SmartSearchText {
    enum class VariantKind { ALIAS, KEYBOARD_LAYOUT, TRANSLITERATION, STYLIZATION, NORMALIZED }

    data class Variant(val text: String, val confidence: Double, val kind: VariantKind)

    data class Profile(
        val normalized: String,
        val compact: String,
        val styled: String,
        val phonetic: Set<String>,
        val words: List<String>,
        val consonants: String,
    )

    private const val maxTextLength = 360
    private const val variantLimit = 6
    private const val variantCacheSize = 96
    private const val latinKeys = "`qwertyuiop[]asdfghjkl;'zxcvbnm,."
    private const val cyrillicKeys = "ёйцукенгшщзхъфывапролджэячсмитьбю"
    private const val cyrillicVowels = "аеёиоуыэюя"
    private const val latinVowels = "aeiouy"
    private val latinMarks = Regex("(\\p{IsLatin})\\p{M}+")
    private val separators = Regex("[^\\p{L}\\p{N}]+")
    private val latinWord = Regex("[a-z]+")
    private val styledWord = Regex("[\\p{L}\\p{N}@!$+]+")
    private val keyboardWord = Regex("[a-zа-яё`\\[\\];',.]+")
    private val softC = Regex("c(?=[eiy])")
    private val repeatedLetter = Regex("([a-z])\\1+")
    private val ambiguousDiphthong = Regex("ai|ay|ei|ey")
    private val silentFinalE = Regex("([aeiou][a-z])e\\b")

    private val cyrillicToLatin = "абвгдежзийклмнопрстуфхцчшщъыьэюя".asIterable().zip(
        listOf(
            "a", "b", "v", "g", "d", "e", "zh", "z", "i", "y", "k", "l", "m", "n", "o", "p",
            "r", "s", "t", "u", "f", "kh", "ts", "ch", "sh", "shch", "", "y", "", "e", "yu", "ya",
        ),
    ).toMap()
    private val latinToCyrillic = "abcdefghijklmnopqrstuvwxyz".zip("абкдефгхийклмнопкрстуввкыз").toMap()
    private val latinClusters = mapOf(
        "shch" to "щ", "sch" to "щ", "zh" to "ж", "kh" to "х", "ts" to "ц", "ch" to "ч",
        "sh" to "ш", "yo" to "ё", "yu" to "ю", "ya" to "я", "ye" to "е", "ph" to "ф",
    )
    private val latinStyling = mapOf(
        '0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '6' to 'b',
        '7' to 't', '8' to 'b', '9' to 'g', '@' to 'a', '$' to 's', '!' to 'i', '+' to 't',
    )
    private val cyrillicStyling = mapOf(
        '0' to 'о', '3' to 'з', '4' to 'ч', '6' to 'б', '@' to 'а',
    )

    // A few official spellings are ambiguous even after transliteration.
    private val officialSpellings = mapOf(
        listOf(
            "медкид", "мэдкид", "мадкид", "мед кид", "мэд кид", "мад кид",
            "medkid", "madkid", "med kid", "mad kid",
        ) to "madk1d",
        listOf("плейбой карти", "плэйбой карти") to "Playboi Carti",
        listOf("скриптонит") to "Scriptonite",
        listOf("зе викенд", "зе уикенд", "зэ уикенд") to "The Weeknd",
    )

    private val variantCache = object : LinkedHashMap<String, List<Variant>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Variant>>?): Boolean =
            size > variantCacheSize
    }

    fun normalize(value: String): String = normalize(value, maxTextLength)

    fun normalize(value: String, limit: Int): String = normalizedCompatible(compatible(value, limit))

    fun latin(value: String): String = transliterateLatin(normalize(value))

    fun latinFromNormalized(value: String): String = transliterateLatin(value)

    fun profile(value: String): Profile {
        val compatible = compatible(value)
        val normalized = normalizedCompatible(compatible)
        val styled = styledText(compatible)
        val folded = phoneticLatin(transliterateLatin(styled))
        return Profile(
            normalized = normalized,
            compact = normalized.replace(" ", ""),
            styled = styled.replace(" ", ""),
            phonetic = linkedSetOf(
                folded.replace(" ", ""),
                folded.replace(ambiguousDiphthong, "ay").replace(" ", ""),
            ).filterTo(linkedSetOf()) { it.length >= 3 },
            words = if (normalized.isEmpty()) emptyList() else normalized.split(' '),
            consonants = folded.filter { it in 'a'..'z' && it !in latinVowels },
        )
    }

    fun variants(query: String): List<Variant> {
        val key = query.trim().take(maxTextLength)
        synchronized(variantCache) { variantCache[key] }?.let { return it }
        val variants = createVariants(key)
        synchronized(variantCache) { variantCache[key] = variants }
        return variants
    }

    private fun createVariants(original: String): List<Variant> {
        val value = compatible(original)
        val normalized = normalizedCompatible(value)
        if (normalized.length < 3) return emptyList()
        val variants = mutableListOf<Variant>()
        fun add(text: String, confidence: Double, kind: VariantKind) {
            if (text.length >= 3 && !text.equals(original, ignoreCase = true)) {
                variants.add(Variant(text, confidence, kind))
            }
        }

        for ((forms, spelling) in officialSpellings) {
            for (form in forms) {
                val padded = " $normalized "
                val match = padded.indexOf(" $form ")
                if (match >= 0) {
                    add(
                        padded.replaceRange(match + 1, match + 1 + form.length, spelling).trim(),
                        if (normalized == form) 0.98 else 0.93,
                        VariantKind.ALIAS,
                    )
                    break
                }
            }
        }

        val layout = repairLayout(value)
        if (layout != null) add(layout.text, layout.confidence, VariantKind.KEYBOARD_LAYOUT)
        if (normalized.any { it in cyrillicKeys }) {
            val latin = transliterateLatin(normalized)
            add(latin, 0.86, VariantKind.TRANSLITERATION)
            add(
                transliterateLatin(normalized, alternative = true),
                0.79,
                VariantKind.TRANSLITERATION,
            )
        }
        if (normalized.any { it in 'a'..'z' }) {
            add(transliterateCyrillic(normalized), 0.83, VariantKind.TRANSLITERATION)
        }
        val styled = styledText(value)
        if (styled != normalized) add(styled, 0.9, VariantKind.STYLIZATION)
        add(normalized, 0.88, VariantKind.NORMALIZED)
        return variants.sortedByDescending(Variant::confidence)
            .distinctBy { normalize(it.text) }
            .take(variantLimit)
    }

    private fun compatible(value: String, limit: Int = maxTextLength): String =
        Normalizer.normalize(value.take(limit), Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim()

    private fun normalizedCompatible(value: String): String {
        val decomposed = Normalizer.normalize(value, Normalizer.Form.NFD)
        val withoutLatinMarks = decomposed.replace(latinMarks, "$1")
        return Normalizer.normalize(withoutLatinMarks, Normalizer.Form.NFC)
            .replace('ё', 'е')
            .replace(separators, " ")
            .trim()
    }

    private fun styledText(value: String): String {
        val substituted = value.replace(styledWord) { match ->
            val word = match.value
            if (word.count(Char::isLetter) < 2) return@replace word
            val replacements = if (word.any { it in cyrillicKeys }) cyrillicStyling else latinStyling
            buildString(word.length) {
                for ((index, char) in word.withIndex()) {
                    val interior = index > 0 && index < word.lastIndex
                    append(if ((char == '!' || char == '+') && !interior) char else replacements[char] ?: char)
                }
            }
        }
        return normalizedCompatible(substituted)
    }

    private fun transliterateLatin(normalized: String, alternative: Boolean = false): String =
        buildString(normalized.length) {
            for (char in normalized) {
                append(when {
                    alternative && char == 'й' -> "i"
                    alternative && char == 'х' -> "h"
                    alternative && char == 'ы' -> "i"
                    else -> cyrillicToLatin[char] ?: char
                })
            }
        }.trim()

    private fun transliterateCyrillic(normalized: String): String = normalized.replace(latinWord) { match ->
        val word = match.value
        buildString(word.length) {
            var index = 0
            while (index < word.length) {
                val cluster = (minOf(4, word.length - index) downTo 2).firstNotNullOfOrNull { length ->
                    val key = word.substring(index, index + length)
                    latinClusters[key]?.let { it to length }
                }
                if (cluster != null) {
                    append(cluster.first)
                    index += cluster.second
                } else {
                    val char = word[index]
                    val previous = word.getOrNull(index - 1)
                    append(when {
                        char == 'x' -> "кс"
                        char == 'y' && previous != null && previous in latinVowels -> "й"
                        else -> latinToCyrillic.getValue(char)
                    })
                    index++
                }
            }
        }
    }

    private fun phoneticLatin(value: String): String = value
        .replace("ph", "f")
        .replace("kh", "h")
        .replace("ck", "k")
        .replace("igh", "ay")
        .replace("oy", "oi")
        .replace("qu", "kv")
        .replace(softC, "s")
        .replace('w', 'v')
        .replace('c', 'k')
        .replace('q', 'k')
        .replace("x", "ks")
        .replace(silentFinalE, "$1")
        .replace(repeatedLetter, "$1")

    private fun repairLayout(value: String): Variant? {
        var confidence = 0.0
        val repaired = value.replace(keyboardWord) { match ->
            val word = match.value
            val hasCyrillic = word.any { it in 'а'..'я' || it == 'ё' }
            val hasLatin = word.any { it in 'a'..'z' }
            if (hasCyrillic == hasLatin || word.count(Char::isLetter) < 3) return@replace word
            val from = if (hasLatin) latinKeys else cyrillicKeys
            val to = if (hasLatin) cyrillicKeys else latinKeys
            val mapped = buildString(word.length) {
                for (char in word) append(to.getOrNull(from.indexOf(char)) ?: char)
            }
            val gain = keyboardPlausibility(mapped, cyrillic = hasLatin) -
                keyboardPlausibility(word, cyrillic = hasCyrillic)
            if (gain < 2) return@replace word
            confidence = maxOf(confidence, if (gain >= 4) 0.96 else 0.85)
            mapped
        }
        return if (confidence > 0.0) {
            Variant(normalizedCompatible(repaired), confidence, VariantKind.KEYBOARD_LAYOUT)
        } else null
    }

    private fun keyboardPlausibility(word: String, cyrillic: Boolean): Int {
        val vowels = if (cyrillic) cyrillicVowels else latinVowels
        val letters = word.filter(Char::isLetter)
        val vowelCount = letters.count { it in vowels }
        if (vowelCount == 0 || letters.length < 2) return -4
        val cluster = letters.split(*vowels.toCharArray()).maxOf(String::length)
        val balance = vowelCount.toDouble() / letters.length
        val startsWithSign = cyrillic && letters.first() in "ъьы"
        // A 3-consonant cluster is already implausible in both scripts,
        // while real words in either layout rarely exceed it outside
        // position-stable clusters the other side of the repair cannot beat.
        // A Latin word whose only vowel is 'y' ("rbyj", cluster "rb"+"j"
        // around it) is likewise implausible as typed English.
        val yOnlyVowel = !cyrillic && vowelCount == 1 && 'y' in letters
        return (if (balance in 0.24..0.7) 3 else 0) -
            (if (cluster >= 3) 2 else 0) - (if (startsWithSign) 3 else 0) -
            (if (yOnlyVowel) 2 else 0)
    }
}
