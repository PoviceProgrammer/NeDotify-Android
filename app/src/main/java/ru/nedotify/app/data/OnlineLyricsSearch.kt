package ru.nedotify.app.data

import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

data class LyricSearchEvidence(
    val fragment: String,
    val highlights: List<IntRange>,
    val source: String,
    val sourceUrl: String,
    val contributor: String? = null,
    val contributorUrl: String? = null,
)

internal data class OnlineLyricMatch(
    val metadata: CatalogTrack,
    val confidence: Int,
    val evidence: LyricSearchEvidence,
)

internal class OnlineLyricsSearch(
    private val network: MusicNetwork,
    private val budget: SearchProviderBudget,
    private val lrcRed: HttpUrl = "https://lrc.red/".toHttpUrl(),
    private val unison: HttpUrl = "https://unison.betterlyrics.org/".toHttpUrl(),
) {
    suspend fun lrcRed(query: String, anchorOnly: Boolean = false): List<OnlineLyricMatch> {
        val term = if (anchorOnly) {
            SmartSearchText.normalize(query).split(' ').maxByOrNull(String::length)
                ?.takeIf { it.length >= 5 && it != query } ?: return emptyList()
        } else query
        val root = get("lrc.red", lrcRed, "search.json", "q" to term, "in" to "lyrics")
        val hits = root.optJSONArray("hits") ?: throw SourceFailure("lrc.red вернул неверный формат поиска")
        return hits.objects().take(24).mapNotNull { item ->
            val isrc = item.optText("isrc")
            if (!isrcPattern.matches(isrc)) return@mapNotNull null
            val metadata = lyricsMetadata("lrc.red", isrc, item.optText("title"), item.optText("artist"),
                item.optText("album"), item.optDouble("duration"))
                ?: return@mapNotNull null
            val line = item.optText("line").take(512)
            val confidence = lyricTextConfidence(query, line) ?: return@mapNotNull null
            OnlineLyricMatch(metadata.copy(isrc = isrc, mbid = SearchRecordingIds.from(null, item.optText("recording_mbid")).mbid), confidence,
                lyricEvidence(query, line, "lrc.red", "https://lrc.red/s/$isrc"))
        }.sortedByDescending { it.confidence }
    }

    suspend fun unisonCandidates(query: String): List<String> {
        val root = get("unison", unison, "lyrics/search", "q" to query, "limit" to "4")
        return (root.optJSONArray("data") ?: throw SourceFailure("Unison вернул неверный формат поиска"))
            .objects().take(4).map { it.optText("videoId") }.filter(videoIdPattern::matches).distinct()
    }

    suspend fun unisonMatch(query: String, videoId: String): OnlineLyricMatch? {
        if (!videoIdPattern.matches(videoId)) return null
        val root = get("unison", unison, "lyrics", "v" to videoId)
        val item = root.optJSONObject("data") ?: throw SourceFailure("Unison вернул неверный формат текста")
        if (item.optText("videoId") != videoId) return null
        val metadata = lyricsMetadata("unison", videoId, item.optText("song"), item.optText("artist"),
            item.optText("album"), item.optDouble("duration")) ?: return null
        val raw = item.optText("lyrics").takeIf { it.length <= 192_000 } ?: return null
        val lyrics = when (item.optText("format")) {
            "plain" -> raw
            "lrc" -> LyricsIdentity.stripLrc(raw)
            "ttml" -> Jsoup.parse(raw, "", Parser.xmlParser()).getElementsByTag("p")
                .asSequence().take(500).joinToString("\n") { it.wholeText() }
            else -> return null
        }
        val words = SmartSearchText.normalize(query).split(' ').map(SmartSearchText::latinFromNormalized).toSet()
        var best: OnlineLyricMatch? = null
        val lines = lyrics.take(LYRICS_SEARCH_TEXT_LIMIT).lineSequence().filter(String::isNotBlank).take(250).toList()
        val submitter = item.optJSONObject("submitter")
        val contributor = submitter?.optText("displayName")?.take(100)?.takeIf(String::isNotBlank)
        val contributorKey = submitter?.optText("keyId")?.takeIf(contributorIdPattern::matches)
        val segments = lines.windowed(minOf(3, lines.size.coerceAtLeast(1)), partialWindows = false)
        for (segment in segments) {
            val text = segment.joinToString("\n")
            val normalized = SmartSearchText.latinFromNormalized(SmartSearchText.normalize(text, LYRICS_SEARCH_TEXT_LIMIT))
            if (' ' in query && normalized.split(' ').none { it in words }) continue
            val confidence = lyricTextConfidence(query, text) ?: continue
            if (confidence <= (best?.confidence ?: 0)) continue
            best = OnlineLyricMatch(metadata, confidence, lyricEvidence(query, text, "Unison",
                "https://unison.betterlyrics.org/song/$videoId", contributor,
                contributorKey?.let { "https://unison.betterlyrics.org/curator/$it" }))
            if (confidence == 100) break
        }
        return best
    }

    private suspend fun get(provider: String, base: HttpUrl, path: String, vararg params: Pair<String, String>) =
        withTimeout(3_500) {
            budget.request(provider) {
                val url = base.newBuilder().addPathSegments(path).apply {
                    for ((key, value) in params) addQueryParameter(key, value)
                }.build()
                val headers = if (provider == "lrc.red") mapOf("User-Agent" to LRC_RED_CLIENT) else emptyMap()
                val reply = sourceObject(network.get(url.toString(), headers, maxBytes = 256 * 1024))
                if (provider == "unison" && !reply.optBoolean("success")) throw SourceFailure("Unison не ответил на запрос")
                reply
            }
        }

    private companion object {
        private val isrcPattern = Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")
        private val videoIdPattern = Regex("[A-Za-z0-9_-]{11}")
        private val contributorIdPattern = Regex("[A-Za-z0-9_-]{1,100}")
        private const val LRC_RED_CLIENT =
            "Soneth Android (https://github.com/PoviceProgrammer/NeDotify-Android; valeevartur91@gmail.com)"
    }
}

private val lyricAlternateVersion = Regex(
    """(?i)(?:\s*[(\[][^)\]]*|\s+[-–—]\s+)(?:\b(?:remix|cover|karaoke|instrumental|acoustic|slowed|nightcore|sped up|live|pianoforte|piano version|home session|demo)\b|ремикс|кавер|караоке|акустика|концерт)""",
)
internal val lyricRemasterSuffix = Regex("""(?i)\s*(?:\(|\s+-\s+)(?:\d{4}\s+)?remaster(?:ed)?(?:\s+\d{4})?\)?\s*$""")

private fun lyricsMetadata(provider: String, id: String, title: String, artist: String, album: String, duration: Double): CatalogTrack? {
    if (title.isBlank() || artist.isBlank() || title.length > 240 || artist.length > 240 ||
        lyricAlternateVersion.containsMatchIn(title)) return null
    val millis = duration.takeIf { it in 1.0..7200.0 }?.times(1_000)?.toLong() ?: 0L
    return CatalogTrack(provider, id, title, listOf(artist), album.take(240), millis)
}

private val lyricWord = Regex("[\\p{L}\\p{M}\\p{N}]+")
private val lyricWhitespace = Regex("\\s+")

private fun lyricEvidence(
    query: String, text: String, source: String, url: String, contributor: String? = null, contributorUrl: String? = null,
): LyricSearchEvidence {
    val terms = SmartSearchText.normalize(query).split(' ').map(SmartSearchText::latinFromNormalized).toSet()
    val clean = text.replace(lyricWhitespace, " ").trim()
    val matches = lyricWord.findAll(clean).filter { SmartSearchText.latin(it.value) in terms }.toList()
    val first = matches.firstOrNull()?.range?.first ?: 0
    val start = (first - 24).coerceIn(0, (clean.length - 180).coerceAtLeast(0))
    val end = minOf(clean.length, start + 180)
    val prefix = if (start > 0) "…" else ""
    val fragment = prefix + clean.substring(start, end) + if (end < clean.length) "…" else ""
    val highlights = matches.filter { it.range.first >= start && it.range.last < end }
        .map { (it.range.first - start + prefix.length)..(it.range.last - start + prefix.length) }
    return LyricSearchEvidence(fragment, highlights, source, url, contributor, contributorUrl)
}

internal fun matchLyricsRecording(metadata: CatalogTrack, candidates: List<Track>): Track? {
    val base = metadata.copy(title = lyricRemasterSuffix.replace(metadata.title, ""))
    CatalogMatcher.match(metadata, candidates)?.let { return it.track }
    if (base.title != metadata.title) CatalogMatcher.match(base, candidates)?.let { return it.track }
    val cyrillic = Regex("[А-Яа-яЁё]")
    fun transliterate(value: String) = lyricWord.replace(value) {
        if (cyrillic.containsMatchIn(it.value)) SmartSearchText.latin(it.value) else it.value
    }
    val relevant = candidates.filter { candidate ->
        cyrillic.containsMatchIn(base.title + base.artist + candidate.title + candidate.artist)
    }
    if (relevant.isEmpty()) return null
    val transliterated = relevant.map { it.copy(title = transliterate(it.title), artist = transliterate(it.artist)) }
    val match = CatalogMatcher.match(base.copy(title = transliterate(base.title), artists = base.artists.map(::transliterate)),
        transliterated) ?: return null
    return relevant.firstOrNull { it.id == match.track.id }
}
