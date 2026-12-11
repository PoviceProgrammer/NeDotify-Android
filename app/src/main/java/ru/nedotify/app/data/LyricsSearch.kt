package ru.nedotify.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal data class LyricsSearchMatch(val track: Track, val confidence: Int)

internal data class LyricsSearchDocument(val track: Track, val text: String, val expiresAt: Long)

internal const val LYRICS_SEARCH_TEXT_LIMIT = 8_000
private const val MAX_WORDS = 24

internal fun lyricsQueryLooksLikeFragment(query: String): Boolean = normalizedLyricQuery(query) != null

internal fun lyricsQueryIsSearchable(query: String): Boolean = lyricPhrase(query, explicit = true) != null

internal suspend fun lyricTextConfidence(query: String, text: String): Int? {
    val phrase = lyricPhrase(query, explicit = true) ?: return null
    return IndexedLyrics(SmartSearchText.normalize(text, LYRICS_SEARCH_TEXT_LIMIT)).match(phrase)
}

internal inline fun boundedLyricsSearchText(plain: String, lines: () -> Sequence<String>): String =
    plain.take(LYRICS_SEARCH_TEXT_LIMIT).ifBlank {
        buildString {
            for (line in lines()) {
                append(line.take(LYRICS_SEARCH_TEXT_LIMIT - length))
                if (length >= LYRICS_SEARCH_TEXT_LIMIT - 1) break
                append('\n')
            }
        }
    }

internal class CachedLyricsSearchProvider(
    private val load: suspend () -> List<LyricsSearchDocument>,
) {
    private val lock = Mutex()
    private var previous: List<LyricsSearchDocument>? = null
    private var index = emptyList<Pair<Track, IndexedLyrics>>()

    suspend fun search(query: String, explicit: Boolean = false): List<LyricsSearchMatch> = withContext(Dispatchers.Default) {
        val phrase = lyricPhrase(query, explicit) ?: return@withContext emptyList()
        val context = currentCoroutineContext()
        lock.withLock {
            val documents = load()
            if (documents !== previous) {
                index = documents.map { document ->
                    context.ensureActive()
                    document.track to IndexedLyrics(SmartSearchText.normalize(document.text, LYRICS_SEARCH_TEXT_LIMIT))
                }
                previous = documents
            }
            index.mapNotNull { (track, lyrics) ->
                context.ensureActive()
                lyrics.match(phrase)?.let { LyricsSearchMatch(track, it) }
            }.sortedWith(compareByDescending<LyricsSearchMatch> { it.confidence }.thenBy { it.track.id })
                .take(5)
        }
    }
}

private class IndexedLyrics(normalized: String) {
    private val original = " $normalized "
    private val latin by lazy(LazyThreadSafetyMode.NONE) { " ${SmartSearchText.latinFromNormalized(normalized)} " }
    private val words by lazy(LazyThreadSafetyMode.NONE) {
        val repeated = mutableMapOf<String, SearchLyricToken>()
        normalized.split(' ').map { repeated.getOrPut(it) { SearchLyricToken(it) } }
    }

    suspend fun match(query: LyricPhrase): Int? {
        if (query.original in original) return 100
        if (query.latin in latin) return 95
        if (!query.fuzzy) return null
        if (query.words.none { it.weight > 1 && (" ${it.original} " in original || " ${it.latin} " in latin) }) return null
        return approximateMatch(query.words, words)
    }
}

private data class LyricPhrase(val original: String, val latin: String, val words: List<SearchLyricToken>, val fuzzy: Boolean)

private fun normalizedLyricQuery(query: String): String? {
    if (query.length > 200) return null
    val normalized = SmartSearchText.normalize(query)
    val words = normalized.split(' ')
    if (normalized.length < 12 || words.size !in 2..MAX_WORDS || words.distinct().size < 2 ||
        words.count { it.length >= 4 && it.any(Char::isLetter) } < if (words.size == 2) 2 else 1) return null
    return normalized
}

private fun lyricPhrase(query: String, explicit: Boolean): LyricPhrase? {
    if (query.length > 200) return null
    val fuzzy = normalizedLyricQuery(query)
    if (fuzzy == null && !explicit) return null
    val normalized = fuzzy ?: SmartSearchText.normalize(query)
    val words = normalized.split(' ')
    if (normalized.length < 5 || words.size > MAX_WORDS || words.sumOf { it.count(Char::isLetter) } < 4) return null
    if (words.size == 1 && words.single().length < 6) return null
    return LyricPhrase(" $normalized ", " ${SmartSearchText.latinFromNormalized(normalized)} ", words.map(::SearchLyricToken), fuzzy != null)
}

private class SearchLyricToken(val original: String) {
    val latin = SmartSearchText.latinFromNormalized(original)
    val stem = SmartSearchText.latinFromNormalized(stemLyricWord(original))
    val weight = when {
        original.length >= 8 -> 3
        original.length >= 4 -> 2
        else -> 1
    }

    fun score(word: SearchLyricToken): Int {
        if (original == word.original) return 100
        if (latin == word.latin) return 94
        if (stem.length >= 4 && stem == word.stem) return 86
        val length = minOf(latin.length, word.latin.length)
        if (length < 4 || maxOf(latin.length, word.latin.length) > 48) return 0
        val limit = if (length >= 8) 2 else 1
        if (abs(latin.length - word.latin.length) > limit) return 0
        if (limit == 1 && latin.first() != word.latin.first() && latin.last() != word.latin.last()) return 0
        return when (boundedDamerauDistance(latin, word.latin, limit)) {
            1 -> 77
            2 -> 66
            else -> 0
        }
    }
}

private suspend fun approximateMatch(query: List<SearchLyricToken>, lyrics: List<SearchLyricToken>): Int? {
    val minimum = if (query.size <= 3) query.size else (query.size * 2 + 2) / 3
    val context = currentCoroutineContext()
    val scores = query.map { term ->
        context.ensureActive()
        val repeated = mutableMapOf<String, Int>()
        IntArray(lyrics.size) { i -> repeated.getOrPut(lyrics[i].original) { term.score(lyrics[i]) } }
    }
    if (scores.count { scoresByWord -> scoresByWord.any { it > 0 } } < minimum) return null
    val width = query.size + maxOf(2, query.size / 2)
    val weight = query.sumOf { it.weight }
    val priority = query.indices.sortedByDescending { query[it].weight }
    val used = IntArray(lyrics.size)
    val matched = IntArray(query.size)
    var best = 0
    for (start in lyrics.indices) {
        if (start % 32 == 0) context.ensureActive()
        if (scores.none { it[start] > 0 }) continue
        val stop = minOf(lyrics.size, start + width)
        val marker = start + 1
        var weightedScore = 0
        var matchedWords = 0
        var strongWords = 0
        var informative = 0
        var first = stop
        var last = start
        for (q in priority) {
            var bestPosition = -1
            var value = 0
            for (position in start until stop) {
                val score = scores[q][position]
                if (score > value && used[position] != marker) {
                    value = score
                    bestPosition = position
                }
            }
            matched[q] = bestPosition
            if (bestPosition < 0) continue
            used[bestPosition] = marker
            matchedWords++
            if (value >= 94) strongWords++
            if (query[q].weight > 1) informative++
            weightedScore += value * query[q].weight
            first = minOf(first, bestPosition)
            last = maxOf(last, bestPosition)
        }
        if (matchedWords < minimum || informative < if (query.size > 3) 2 else 1) continue
        // A fully covered fragment can combine inflections and typos around one exact anchor.
        // Allowing absent query words as well needs stronger evidence to suppress false hits.
        if (strongWords == 0 || (query.size > 3 && matchedWords < query.size && strongWords < 2)) continue
        var disruptions = 0
        var previous = -1
        for (position in matched) {
            if (position < 0) continue
            if (position < previous) disruptions++
            previous = position
        }
        val gaps = last - first + 1 - matchedWords
        val confidence = (weightedScore / weight - gaps - disruptions * 2).coerceAtMost(93)
        best = maxOf(best, confidence)
    }
    return best.takeIf { it >= 56 }
}

private val cyrillicEndings = listOf(
    "иями", "ями", "ами", "ыми", "ими", "ого", "ему", "ому", "ешь", "ишь", "ете", "ите", "ая", "яя", "ое", "ее",
    "ую", "юю", "ые", "ие", "ой", "ей", "ый", "ий", "ам", "ям", "ах", "ях", "ов", "ев", "ом", "ем", "ют", "ят",
    "а", "я", "ы", "и", "у", "ю", "е", "о",
)
private val latinEndings = listOf("ingly", "edly", "ing", "ed", "es", "s")

private fun stemLyricWord(value: String): String {
    val endings = if (value.any { it in 'а'..'я' }) cyrillicEndings else latinEndings
    val ending = endings.firstOrNull { value.length - it.length >= 4 && value.endsWith(it) } ?: return value
    return value.dropLast(ending.length)
}
