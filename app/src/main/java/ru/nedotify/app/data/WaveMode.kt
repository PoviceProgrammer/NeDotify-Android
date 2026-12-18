package ru.nedotify.app.data

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

enum class WaveMode(val storageKey: String, val title: String, val subtitle: String) {
    FOR_YOU("for_you", "Для меня", "Сбалансированный поток по твоему вкусу"),
    NEW("new", "Новое", "Незнакомые треки и свежие открытия"),
    FAMILIAR("familiar", "Знакомое", "Любимые и проверенные композиции"),
    MOOD("mood", "Настроение", "Музыка под выбранное настроение"),
    ENERGY("energy", "Энергия", "Ритмичные и заряжающие треки"),
    CALM("calm", "Спокойствие", "Спокойные и атмосферные композиции");

    companion object {
        fun fromKey(key: String?): WaveMode = entries.firstOrNull { it.storageKey == key } ?: FOR_YOU
    }
}

enum class WaveMood(val storageKey: String, val title: String) {
    BRIGHT("bright", "Радостное"),
    MELANCHOLY("melancholy", "Меланхоличное"),
    FOCUS("focus", "Фокус"),
    ROMANTIC("romantic", "Романтичное"),
    NIGHT("night", "Ночное");

    companion object {
        fun fromKey(key: String?): WaveMood = entries.firstOrNull { it.storageKey == key } ?: BRIGHT
    }
}

data class WaveSettings(
    val mode: WaveMode = WaveMode.FOR_YOU,
    val mood: WaveMood = WaveMood.BRIGHT,
) {
    val isDefault: Boolean get() = mode == WaveMode.FOR_YOU && mood == WaveMood.BRIGHT
}

/** Explicit lifecycle state of the «Моя волна» engine exposed from PlaybackService to UI. */
enum class WaveStatus(val wire: String) {
    IDLE("idle"),
    PREPARING("preparing"),
    REPLENISHING("replenishing"),
    PLAYING("playing"),
    PAUSED("paused"),
    TEMPORARY_ERROR("temporary_error"),
    EXHAUSTED("exhausted");

    companion object {
        fun fromWire(value: String?): WaveStatus = entries.firstOrNull { it.wire == value } ?: IDLE
    }
}

/**
 * Real metadata extracted from catalog responses (SoundCloud, Deezer, iTunes, Last.fm).
 * Values remain null/empty when the provider does not report them — never fabricated.
 */
data class WaveTrackMetadata(
    val bpm: Double? = null,
    val gainDb: Double? = null,
    val genre: String = "",
    val tags: Set<String> = emptySet(),
    val releaseDate: String = "",
    val releaseTimestampMs: Long = 0L,
)

data class TrackMoodSignal(
    val bpm: Double? = null,
    val energy: Double? = null,
    val valence: Double? = null,
    val calmness: Double? = null,
    val tags: Set<String> = emptySet(),
    val genre: String = "",
    val releaseDate: String = "",
    val releaseTimestampMs: Long = 0L,
    val moodScores: Map<WaveMood, Double> = emptyMap(),
)

/** Bounded in-memory LRU cache of real track/artist metadata harvested from network responses. */
internal object WaveMetadataCache {
    private const val MAX_TRACK_ENTRIES = 1024
    private const val MAX_ARTIST_TAG_ENTRIES = 512

    private val lock = Any()
    private val tracks = object : LinkedHashMap<String, WaveTrackMetadata>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, WaveTrackMetadata>?): Boolean =
            size > MAX_TRACK_ENTRIES
    }
    private val artistTags = object : LinkedHashMap<String, Set<String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Set<String>>?): Boolean =
            size > MAX_ARTIST_TAG_ENTRIES
    }

    fun putTrack(trackId: String, meta: WaveTrackMetadata) {
        if (trackId.isBlank()) return
        synchronized(lock) {
            val prev = tracks[trackId]
            tracks[trackId] = if (prev == null) meta else WaveTrackMetadata(
                bpm = meta.bpm ?: prev.bpm,
                gainDb = meta.gainDb ?: prev.gainDb,
                genre = meta.genre.ifBlank { prev.genre },
                tags = prev.tags + meta.tags,
                releaseDate = meta.releaseDate.ifBlank { prev.releaseDate },
                releaseTimestampMs = maxOf(meta.releaseTimestampMs, prev.releaseTimestampMs),
            )
        }
    }

    fun getTrack(trackId: String): WaveTrackMetadata? = synchronized(lock) { tracks[trackId] }

    fun putArtistTags(artistName: String, tags: Set<String>) {
        val key = artistKey(artistName)
        if (key.isBlank() || tags.isEmpty()) return
        synchronized(lock) {
            val prev = artistTags[key].orEmpty()
            artistTags[key] = (prev + tags).take(24).toSet()
        }
    }

    fun getArtistTags(artistName: String): Set<String> {
        val key = artistKey(artistName)
        if (key.isBlank()) return emptySet()
        return synchronized(lock) { artistTags[key].orEmpty() }
    }

    fun clearForTests() {
        synchronized(lock) {
            tracks.clear()
            artistTags.clear()
        }
    }
}

internal object WaveReleaseDateParser {
    private val isoDate = Regex("""^(\d{4})-(\d{2})-(\d{2})""")
    private val yearOnly = Regex("""^([12]\d{3})$""")
    private val ruMonths = arrayOf(
        "янв", "фев", "мар", "апр", "мая", "июн",
        "июл", "авг", "сен", "окт", "ноя", "дек",
    )

    data class ParsedDate(
        val formatted: String,
        val timestampMs: Long,
        val year: Int,
    )

    fun parse(raw: String?, fallbackYear: Int? = null): ParsedDate? {
        val text = raw?.trim().orEmpty()
        if (text.isNotEmpty()) {
            // Try ISO timestamp (e.g. iTunes "2025-11-14T08:00:00Z" or SoundCloud "2024-06-01T12:00:00Z")
            runCatching { OffsetDateTime.parse(text) }.getOrNull()?.let { odt ->
                val date = odt.toLocalDate()
                return formatLocalDate(date)
            }
            // SoundCloud created_at format: "2024/05/12 10:20:30 +0000"
            if (text.length >= 10 && text[4] == '/' && text[7] == '/') {
                val normalized = text.substring(0, 10).replace('/', '-')
                runCatching { LocalDate.parse(normalized, DateTimeFormatter.ISO_LOCAL_DATE) }.getOrNull()?.let {
                    return formatLocalDate(it)
                }
            }
            // ISO date prefix YYYY-MM-DD (Deezer "2025-11-14")
            isoDate.find(text)?.let { match ->
                val year = match.groupValues[1].toIntOrNull()
                val month = match.groupValues[2].toIntOrNull()
                val day = match.groupValues[3].toIntOrNull()
                if (year != null && month in 1..12 && day in 1..31) {
                    val date = runCatching { LocalDate.of(year, month!!, day!!) }.getOrNull()
                    if (date != null) return formatLocalDate(date)
                }
            }
            yearOnly.matchEntire(text)?.groupValues?.get(1)?.toIntOrNull()?.let { y ->
                if (y in 1900..2100) return formatYearOnly(y)
            }
        }
        val year = fallbackYear?.takeIf { it in 1900..2100 } ?: return null
        return formatYearOnly(year)
    }

    private fun formatLocalDate(date: LocalDate): ParsedDate {
        val ts = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val label = "${date.dayOfMonth} ${ruMonths[date.monthValue - 1]} ${date.year}"
        return ParsedDate(label, ts, date.year)
    }

    private fun formatYearOnly(year: Int): ParsedDate {
        val ts = LocalDate.of(year, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return ParsedDate(year.toString(), ts, year)
    }
}

internal object WaveTrackSignals {
    private val quotedTagPattern = Regex(""""([^"]+)"""")
    private val splitNonTag = Regex("""[^\p{L}\p{N}\s+-]+""")

    private val energeticTerms = setOf(
        "energy", "energetic", "workout", "gym", "running", "run", "sport", "cardio", "fitness",
        "party", "club", "rave", "dance", "edm", "electro", "electronic", "house", "techno",
        "trance", "dubstep", "dnb", "drum and bass", "drum & bass", "trap", "phonk", "hardstyle",
        "rock", "hard rock", "metal", "heavy metal", "punk", "pop punk", "grunge", "metalcore",
        "hip hop", "hip-hop", "rap", "grime", "hyperpop", "sped up", "speed up", "remix", "bass",
        "pump", "hype", "power", "drive", "fast", "upbeat",
        "энергия", "тренировка", "спорт", "бег", "фитнес", "клуб", "танцевальная", "рейв",
        "рок", "метал", "панк", "фонк", "рэп", "драйв", "ремикс",
    )

    private val calmTerms = setOf(
        "calm", "chill", "chillout", "chillstep", "ambient", "lofi", "lo-fi", "sleep", "relax",
        "relaxation", "meditation", "peaceful", "quiet", "soft", "gentle", "acoustic", "unplugged",
        "piano", "classical", "instrumental", "jazz", "smooth jazz", "bossa nova", "downtempo",
        "folk", "indie folk", "dream pop", "shoegaze", "new age", "spa", "rain", "nature",
        "slow", "slowed", "ballad", "soul", "study",
        "спокойная", "спокойствие", "сон", "релакс", "чиллаут", "чилл", "эмбиент", "акустика",
        "пианино", "фортепиано", "инструментал", "джаз", "классика", "тихая", "медитация",
    )

    private val moodTerms: Map<WaveMood, Pair<Set<String>, Set<String>>> = mapOf(
        WaveMood.BRIGHT to (
            setOf(
                "happy", "bright", "sunny", "summer", "fun", "upbeat", "feel good", "joy", "cheerful",
                "pop", "dance pop", "synthpop", "funk", "disco", "nu-disco", "tropical", "reggae",
                "indie pop", "party", "holiday", "good vibes", "positive", "smile",
                "радость", "радостное", "веселая", "позитив", "лето", "солнце", "праздник", "поп", "диско", "фанк",
            ) to setOf("sad", "depressive", "melancholy", "doom", "goth", "dark", "грусть", "депрессия")
        ),
        WaveMood.MELANCHOLY to (
            setOf(
                "sad", "melancholy", "melancholic", "emo", "blue", "blues", "heartbreak", "lonely",
                "nostalgia", "nostalgic", "rain", "autumn", "bittersweet", "post-punk", "darkwave",
                "shoegaze", "ballad", "slow", "slowed", "tears", "sorrow", "indie rock", "goth",
                "грусть", "меланхолия", "меланхоличное", "тоска", "осень", "дождь", "лирика", "драма", "печаль",
            ) to setOf("party", "happy", "cheerful", "rave", "summer", "праздник", "веселая")
        ),
        WaveMood.FOCUS to (
            setOf(
                "focus", "study", "work", "coding", "reading", "concentration", "deep focus",
                "instrumental", "lofi", "lo-fi", "ambient", "classical", "piano", "minimal",
                "soundtrack", "score", "ost", "synthwave", "chillhop", "beats", "electronic",
                "brain", "flow",
                "фокус", "работа", "учеба", "концентрация", "инструментал", "без слов", "саундтрек", "пианино",
            ) to setOf("karaoke", "live", "party", "screamo", "death metal", "караоке")
        ),
        WaveMood.ROMANTIC to (
            setOf(
                "romantic", "romance", "love", "rnb", "r&b", "soul", "neo soul", "neo-soul",
                "slow jam", "sensual", "intimate", "date", "jazz", "smooth jazz", "bossa nova",
                "acoustic", "ballad", "valentine", "tender", "dreamy", "serenade",
                "романтика", "романтичное", "любовь", "свидание", "нежность", "душа", "соул",
            ) to setOf("metal", "hardcore", "punk", "phonk", "workout", "метал", "панк", "тренировка")
        ),
        WaveMood.NIGHT to (
            setOf(
                "night", "midnight", "nocturne", "nocturnal", "late night", "afterhours", "after hours",
                "dark", "synthwave", "retrowave", "outrun", "cyberpunk", "trip-hop", "trip hop",
                "downtempo", "deep house", "uk garage", "2-step", "dub", "atmospheric", "phonk",
                "moon", "neon", "drive", "night drive", "witch house", "chillwave",
                "ночь", "ночное", "полночь", "дорога", "неон", "ночная", "вечер",
            ) to setOf("morning", "kids", "children", "утро", "детская")
        ),
    )

    private val textCues = energeticTerms + calmTerms + moodTerms.values.flatMap { it.first + it.second }

    fun parseSoundCloudTagList(raw: String): Set<String> {
        if (raw.isBlank()) return emptySet()
        val result = linkedSetOf<String>()
        var remaining = raw
        for (match in quotedTagPattern.findAll(raw)) {
            val tag = normalizeTerm(match.groupValues[1])
            if (tag.isNotBlank()) result += tag
        }
        remaining = quotedTagPattern.replace(remaining, " ")
        for (token in remaining.split(' ', ',')) {
            val tag = normalizeTerm(token)
            if (tag.isNotBlank()) result += tag
        }
        return result
    }

    fun analyze(
        track: Track,
        playlistNames: List<String> = emptyList(),
        metadata: WaveTrackMetadata? = WaveMetadataCache.getTrack(track.id),
        artistTags: Set<String> = WaveMetadataCache.getArtistTags(track.artist),
    ): TrackMoodSignal {
        val rawTerms = linkedSetOf<String>()
        val genreNorm = normalizeTerm(metadata?.genre.orEmpty())
        if (genreNorm.isNotBlank()) rawTerms += genreNorm
        metadata?.tags?.forEach { tag ->
            val norm = normalizeTerm(tag)
            if (norm.isNotBlank()) rawTerms += norm
        }
        artistTags.forEach { tag ->
            val norm = normalizeTerm(tag)
            if (norm.isNotBlank()) rawTerms += norm
        }
        for (playlist in playlistNames) {
            extractTextCues(playlist, rawTerms)
        }
        extractTextCues(track.title, rawTerms)
        extractTextCues(track.album, rawTerms)

        val bpm = metadata?.bpm?.takeIf { it in 30.0..260.0 }
        val energyMatches = countTermHits(rawTerms, energeticTerms)
        val calmMatches = countTermHits(rawTerms, calmTerms)

        val energy: Double? = when {
            bpm != null || energyMatches > 0 || calmMatches > 0 -> {
                var score = 0.5
                if (bpm != null) {
                    score += ((bpm - 108.0) / 55.0).coerceIn(-0.42, 0.42)
                }
                score += (energyMatches * 0.16).coerceAtMost(0.45)
                score -= (calmMatches * 0.16).coerceAtMost(0.45)
                score.coerceIn(0.0, 1.0)
            }
            else -> null
        }

        val calmness: Double? = when {
            bpm != null || energyMatches > 0 || calmMatches > 0 -> {
                var score = 0.5
                if (bpm != null) {
                    score += ((106.0 - bpm) / 50.0).coerceIn(-0.42, 0.42)
                }
                score += (calmMatches * 0.18).coerceAtMost(0.45)
                score -= (energyMatches * 0.18).coerceAtMost(0.45)
                score.coerceIn(0.0, 1.0)
            }
            else -> null
        }

        val moodScores = buildMap {
            for ((mood, pair) in moodTerms) {
                val (positive, negative) = pair
                val posHits = countTermHits(rawTerms, positive)
                val negHits = countTermHits(rawTerms, negative)
                var score = posHits * 0.28 - negHits * 0.25
                if (bpm != null) {
                    score += when (mood) {
                        WaveMood.BRIGHT -> if (bpm in 104.0..138.0) 0.14 else if (bpm < 75.0) -0.08 else 0.0
                        WaveMood.MELANCHOLY -> if (bpm in 60.0..105.0) 0.12 else if (bpm > 135.0) -0.10 else 0.0
                        WaveMood.FOCUS -> if (bpm in 65.0..116.0) 0.10 else if (bpm > 140.0) -0.08 else 0.0
                        WaveMood.ROMANTIC -> if (bpm in 62.0..106.0) 0.12 else if (bpm > 132.0) -0.10 else 0.0
                        WaveMood.NIGHT -> if (bpm in 78.0..126.0) 0.10 else 0.0
                    }
                }
                if (posHits > 0 || negHits > 0 || bpm != null) {
                    put(mood, score.coerceIn(-1.0, 1.0))
                }
            }
        }

        val brightScore = moodScores[WaveMood.BRIGHT]
        val melancholyScore = moodScores[WaveMood.MELANCHOLY]
        val valence = if (brightScore != null || melancholyScore != null) {
            (0.5 + (brightScore ?: 0.0) * 0.45 - (melancholyScore ?: 0.0) * 0.45).coerceIn(0.0, 1.0)
        } else null

        return TrackMoodSignal(
            bpm = bpm,
            energy = energy,
            valence = valence,
            calmness = calmness,
            tags = rawTerms,
            genre = genreNorm,
            releaseDate = metadata?.releaseDate.orEmpty(),
            releaseTimestampMs = metadata?.releaseTimestampMs ?: 0L,
            moodScores = moodScores,
        )
    }

    fun scoreForSettings(
        candidate: WaveCandidate,
        settings: WaveSettings,
        signal: TrackMoodSignal?,
        config: WaveRankingConfig = WaveRankingConfig(),
    ): Double = when (settings.mode) {
        WaveMode.FOR_YOU -> 0.0
        WaveMode.NEW -> {
            var bonus = 0.0
            if (!candidate.familiar) bonus += 0.35
            if (candidate.category in setOf(WaveCategory.DIRECT, WaveCategory.INDIRECT, WaveCategory.EXPERIMENT)) {
                bonus += 0.15
            }
            if (candidate.familiar) bonus -= 0.45
            bonus
        }
        WaveMode.FAMILIAR -> {
            var bonus = 0.0
            if (candidate.familiar) bonus += 0.40
            if (candidate.track.favorite) bonus += 0.25
            if (candidate.favoriteArtist) bonus += 0.15
            if (candidate.returnReason != null) bonus += 0.10
            bonus
        }
        WaveMode.ENERGY -> {
            var score = if (signal?.energy == null && signal?.bpm == null) -config.unknownModePenalty else 0.0
            if (signal != null) {
                signal.energy?.let { e -> score += (e - 0.5) * 1.1 }
                signal.bpm?.let { bpm ->
                    score += when {
                        bpm >= 120.0 -> 0.35
                        bpm >= 112.0 -> 0.22
                        bpm <= 88.0 -> -0.30
                        else -> 0.0
                    }
                }
            }
            score
        }
        WaveMode.CALM -> {
            var score = if (signal?.calmness == null && signal?.bpm == null) -config.unknownModePenalty else 0.0
            if (signal != null) {
                signal.calmness?.let { c -> score += (c - 0.5) * 1.1 }
                signal.bpm?.let { bpm ->
                    score += when {
                        bpm <= 95.0 -> 0.35
                        bpm <= 105.0 -> 0.22
                        bpm >= 125.0 -> -0.30
                        else -> 0.0
                    }
                }
            }
            score
        }
        WaveMode.MOOD -> {
            signal?.moodScores?.get(settings.mood)?.times(0.85) ?: -config.unknownModePenalty
        }
    }

    fun searchTagsFor(mode: WaveMode, mood: WaveMood): List<String> = when (mode) {
        WaveMode.ENERGY -> listOf("electronic", "dance", "workout", "rock")
        WaveMode.CALM -> listOf("ambient", "chillout", "lo-fi", "acoustic")
        WaveMode.MOOD -> when (mood) {
            WaveMood.BRIGHT -> listOf("pop", "happy", "funk", "indie pop")
            WaveMood.MELANCHOLY -> listOf("melancholy", "sad", "indie", "post-punk")
            WaveMood.FOCUS -> listOf("instrumental", "lo-fi", "ambient", "classical")
            WaveMood.ROMANTIC -> listOf("soul", "rnb", "jazz", "love")
            WaveMood.NIGHT -> listOf("synthwave", "downtempo", "trip-hop", "deep house")
        }
        else -> emptyList()
    }

    private fun extractTextCues(text: String, out: MutableSet<String>) {
        if (text.isBlank()) return
        val norm = normalizeTerm(text)
        if (norm.isBlank()) return
        for (term in textCues) {
            if (term.length >= 3 && containsWholePhrase(norm, term)) {
                out += term
            }
        }
    }

    private fun countTermHits(terms: Set<String>, dictionary: Set<String>): Int =
        terms.count { term -> term in dictionary || dictionary.any { containsWholePhrase(term, it) } }

    private fun containsWholePhrase(haystack: String, needle: String): Boolean {
        var index = haystack.indexOf(needle)
        while (index >= 0) {
            val end = index + needle.length
            if ((index == 0 || !haystack[index - 1].isLetterOrDigit()) &&
                (end == haystack.length || !haystack[end].isLetterOrDigit())) return true
            index = haystack.indexOf(needle, index + 1)
        }
        return false
    }

    internal fun normalizeTerm(raw: String): String =
        splitNonTag.replace(
            Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё', 'е'),
            " ",
        ).replace(Regex("\\s+"), " ").trim()
}
