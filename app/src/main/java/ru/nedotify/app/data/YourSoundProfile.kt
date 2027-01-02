package ru.nedotify.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow
import kotlin.math.roundToInt

/** User-chosen recommendation frequency for a taste shade / artist. */
enum class ArtistTasteFrequency(val wire: String) {
    MORE("more"),
    MEDIUM("medium"),
    LESS("less"),
    NEVER("never");

    companion object {
        fun fromWire(value: String?): ArtistTasteFrequency =
            entries.firstOrNull { it.wire == value } ?: MEDIUM
    }
}

internal fun decodeArtistTasteFrequencies(raw: String): Map<String, ArtistTasteFrequency> {
    if (raw.isBlank()) return emptyMap()
    return runCatching {
        val json = JSONObject(raw)
        buildMap {
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next().trim()
                if (key.isEmpty()) continue
                val frequency = ArtistTasteFrequency.fromWire(json.optString(key))
                if (frequency != ArtistTasteFrequency.MEDIUM) put(key, frequency)
            }
        }
    }.getOrDefault(emptyMap())
}

internal fun encodeArtistTasteFrequencies(map: Map<String, ArtistTasteFrequency>): String {
    val json = JSONObject()
    map.entries
        .filter { (key, value) -> key.isNotBlank() && value != ArtistTasteFrequency.MEDIUM }
        .sortedBy { it.key }
        .forEach { (key, value) -> json.put(key, value.wire) }
    return json.toString()
}

data class DislikedTrackRow(
    val recordingId: Long,
    val title: String,
    val artist: String,
    val artistKey: String,
    val blockedAt: Long,
    val trackId: String?,
    val coverUrl: String,
    val downloaded: Boolean,
)

data class YourSoundArtist(
    val artistKey: String,
    val name: String,
    val sharePercent: Int,
    val shadePercent: Int,
    val score: Double,
    val sampleTrackId: String?,
    val trackCovers: List<String>,
    val frequency: ArtistTasteFrequency = ArtistTasteFrequency.MEDIUM,
)

data class YourSoundProfile(
    val topArtists: List<YourSoundArtist> = emptyList(),
    val shades: List<YourSoundArtist> = emptyList(),
    val totalArtists: Int = 0,
    val totalSessions: Int = 0,
) {
    val isEmpty: Boolean get() = topArtists.isEmpty()
}

data class ResolvedArtistAvatar(
    val avatarUrl: String = "",
    val catalogKey: CatalogKey? = null,
)

/**
 * Pure taste profile calculator driven by the user's real listening sessions,
 * completions, replays, favorites, and playlist saves (excluding early skips
 * and blocked recordings).
 */
internal object YourSoundCalculator {
    private const val DAY_MS = 86_400_000L
    private const val NEIGHBOR_WEIGHT = 0.28
    private const val MAX_SHADES = 5

    private data class MutableArtistStats(
        val key: String,
        var name: String,
        var score: Double = 0.0,
        val trackScores: MutableMap<String, Pair<Track, Double>> = linkedMapOf(),
    )

    fun compute(
        library: WaveLibrary,
        allCandidates: List<DiscoveryCandidate>,
        frequencies: Map<String, ArtistTasteFrequency>,
        now: Long,
        config: WaveRankingConfig = WaveRankingConfig(),
    ): YourSoundProfile {
        val taste = waveTaste(library, emptyList(), now, config)
        val rowsByTrack = library.rows.associateBy { it.track.id }
        val rowsByRecording = library.rows.mapNotNull { row ->
            library.links[row.track.id]?.takeUnless { it in library.blocked }?.let { it to row }
        }.groupBy({ it.first }, { it.second })

        val since = (now - config.memoryMs).coerceAtLeast(0)
        val sessionEvents = library.events.filter {
            it.sessionId != null && it.occurredAt in since..now &&
                (it.kind == WaveEventKind.FINISH.name || it.kind == WaveEventKind.EARLY_SKIP.name)
        }.groupBy { it.sessionId }

        val firstListen = mutableMapOf<Long, Long>()
        val recordingDayBest = mutableMapOf<Pair<Long, Long>, Double>()
        var countedSessions = 0

        for (session in mergeWaveProgress(library.sessions)) {
            if (session.startedAt !in since..now || session.listenedMs <= 0) continue
            val recording = library.links[session.trackId] ?: continue
            if (recording in library.blocked) continue
            val duration = rowsByTrack[session.trackId]?.track?.durationMs ?: 0L
            val facts = sessionEvents[session.id].orEmpty().filter {
                it.recordingId == recording && it.occurredAt >= session.startedAt
            }
            val skip = config.earlySkip(session.listenedMs) &&
                (session.earlySkip || facts.any { it.kind == WaveEventKind.EARLY_SKIP.name })
            if (skip) continue
            val meaningful = session.listenedMs >= meaningfulWaveMs(duration)
            val finished = (duration > 0 && session.listenedMs >= duration * config.finishRatio) ||
                (meaningful && (session.completed || facts.any { it.kind == WaveEventKind.FINISH.name }))
            val replay = meaningful && session.startedAt >
                firstListen.getOrPut(recording) { session.startedAt } && session.selectedByUser
            val basePoints = when {
                replay -> config.replayPoints
                finished -> config.finishPoints
                meaningful -> config.listenPoints
                else -> continue
            }
            countedSessions++
            val decay = 0.5.pow((now - session.startedAt).toDouble() / config.tasteHalfLifeMs)
            val weighted = basePoints * decay
            val dayKey = recording to (session.startedAt / DAY_MS)
            val previous = recordingDayBest[dayKey] ?: 0.0
            if (weighted > previous) recordingDayBest[dayKey] = weighted
        }

        val dailyByRecording = recordingDayBest.entries.groupBy({ it.key.first }, { it.value })
        val savedRecordings = library.playlistLinks.filter(PlaylistTrack::savedByUser)
            .mapNotNullTo(hashSetOf()) { library.links[it.trackId] }

        val artists = linkedMapOf<String, MutableArtistStats>()
        val blockedRecordingIds = library.blocked
        val trackToRecording = library.links

        fun recordTrack(track: Track, points: Double) {
            if (points <= 0.0) return
            val key = HomeRecordingIdentity.artistKey(track)
            if (key.isBlank()) return
            val display = displayArtistName(track, key) ?: return
            val bucket = artists.getOrPut(key) { MutableArtistStats(key, display) }
            bucket.score += points
            val existing = bucket.trackScores[track.id]
            bucket.trackScores[track.id] = track to ((existing?.second ?: 0.0) + points)
        }

        for ((id, rows) in rowsByRecording) {
            val sessionPoints = dailyByRecording[id].orEmpty().sum()
            var points = sessionPoints
            if (rows.any { it.track.favorite }) points += config.favoritePoints
            if (id in savedRecordings || rows.any { it.playlistSaved }) points += config.playlistPoints
            if (points <= 0.0) continue
            val representative = rows.firstOrNull { it.track.coverUrl.isNotBlank() }?.track ?: rows.first().track
            recordTrack(representative, points)
        }

        // Supplement with all-time listening/favorites when recent 90-day window has little data.
        val allTimeSupplement = artists.isEmpty() || countedSessions < 3
        for (candidate in allCandidates) {
            val recording = trackToRecording[candidate.track.id]
            if (recording != null && recording in blockedRecordingIds) continue
            val key = HomeRecordingIdentity.artistKey(candidate.track)
            if (key.isBlank()) continue
            if (!allTimeSupplement) {
                // Still register track covers for already-ranked artists so 2x2 collages are rich.
                artists[key]?.let { bucket ->
                    if (candidate.track.id !in bucket.trackScores && candidate.track.coverUrl.isNotBlank()) {
                        val tieWeight = candidate.meaningfulPlays * 0.5 + (if (candidate.track.favorite) 2.0 else 0.0) +
                            candidate.listenedMs / 120_000.0
                        bucket.trackScores[candidate.track.id] = candidate.track to tieWeight
                    }
                }
                continue
            }
            val listenPoints = if (candidate.meaningfulPlays > 0) {
                candidate.meaningfulPlays.coerceAtMost(20) * 1.5 + candidate.manualReplays.coerceAtMost(10) * 2.5
            } else if (candidate.track.importedPlayCount > 0) {
                candidate.track.importedPlayCount.coerceAtMost(20) * 0.8
            } else 0.0
            val savedPoints = (if (candidate.track.favorite) 5.0 else 0.0) +
                (if (candidate.playlistSaved) 2.0 else 0.0)
            val skipFactor = when (candidate.recentEarlySkips) {
                0 -> 1.0
                1 -> 0.85
                else -> 0.5
            }
            val fallbackPoints = (listenPoints + savedPoints) * skipFactor
            if (fallbackPoints > 0.0) recordTrack(candidate.track, fallbackPoints)
        }

        val ranked = artists.values
            .filter { it.score > 0.0 }
            .sortedWith(compareByDescending<MutableArtistStats> { it.score }.thenBy { it.name.lowercase() })

        if (ranked.isEmpty()) return YourSoundProfile(totalSessions = countedSessions)

        val totalScore = ranked.sumOf { it.score }.coerceAtLeast(1e-6)
        val scoreByKey = ranked.associate { it.key to it.score }

        val entries = ranked.map { bucket ->
            val rawShare = (bucket.score / totalScore * 100.0).roundToInt().coerceIn(1, 100)
            val neighborKeys = taste.neighbors[bucket.key].orEmpty()
            val neighborScore = neighborKeys.sumOf { key -> (scoreByKey[key] ?: 0.0) * NEIGHBOR_WEIGHT }
            val rawShade = ((bucket.score + neighborScore) / totalScore * 100.0).roundToInt()
                .coerceIn(rawShare, 100)
            val orderedTracks = bucket.trackScores.values
                .sortedWith(compareByDescending<Pair<Track, Double>> { it.second }.thenBy { it.first.id })
                .map { it.first }
            val covers = orderedTracks.map { it.coverUrl.trim() }
                .filter(String::isNotEmpty)
                .distinct()
                .take(4)
            YourSoundArtist(
                artistKey = bucket.key,
                name = bucket.name,
                sharePercent = rawShare,
                shadePercent = rawShade,
                score = bucket.score,
                sampleTrackId = orderedTracks.firstOrNull()?.id,
                trackCovers = covers,
                frequency = frequencies[bucket.key] ?: ArtistTasteFrequency.MEDIUM,
            )
        }

        val top3 = entries.take(3)
        val shades = entries.take(MAX_SHADES).filterIndexed { index, item -> index < 3 || item.sharePercent >= 4 }
        return YourSoundProfile(
            topArtists = top3,
            shades = shades,
            totalArtists = entries.size,
            totalSessions = countedSessions,
        )
    }

    private val featuredPattern = Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s+""")
    private val embeddedPattern = Regex("""\s+[-–—|]\s+""")

    private fun displayArtistName(track: Track, expectedKey: String): String? {
        val primary = RiffTrackIdentity.stripYoutubeTopic(track.artist)
            .split(featuredPattern, limit = 2).first().trim()
        val embedded = track.title.split(embeddedPattern, limit = 2).first().trim()
        return sequenceOf(primary, embedded)
            .firstOrNull { it.isNotBlank() && HomeRecordingIdentity.artistKey(it) == expectedKey }
            ?: primary.takeIf { it.isNotBlank() }
    }
}

/**
 * Lightweight disk + memory cache for artist avatars resolved via Artist Search,
 * so the «Твой звук» screen opens instantly without repeated network lookups.
 */
internal class ArtistAvatarCache(private val file: File) {
    private data class Entry(
        val avatarUrl: String,
        val catalogKey: String?,
        val storedAt: Long,
    )

    private val entries = ConcurrentHashMap<String, Entry>()
    @Volatile private var loaded = false
    private val ioLock = Any()

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(ioLock) {
            if (loaded) return
            runCatching {
                if (file.exists()) {
                    val root = JSONObject(file.readText())
                    val keys = root.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val obj = root.optJSONObject(key) ?: continue
                        entries[key] = Entry(
                            avatarUrl = obj.optString("url", ""),
                            catalogKey = obj.optString("key", "").takeIf(String::isNotBlank),
                            storedAt = obj.optLong("at", 0L),
                        )
                    }
                }
            }
            loaded = true
        }
    }

    fun get(artistKey: String, now: Long = System.currentTimeMillis()): ResolvedArtistAvatar? {
        if (artistKey.isBlank()) return null
        ensureLoaded()
        val entry = entries[artistKey] ?: return null
        val ttl = if (entry.avatarUrl.isNotBlank()) FOUND_TTL_MS else MISS_TTL_MS
        if (now - entry.storedAt > ttl) return null
        val parsedKey = entry.catalogKey?.let { CatalogKey.parse(it, CatalogKind.ARTIST) }
        return ResolvedArtistAvatar(entry.avatarUrl, parsedKey)
    }

    suspend fun put(
        artistKey: String,
        value: ResolvedArtistAvatar,
        now: Long = System.currentTimeMillis(),
    ) = withContext(Dispatchers.IO) {
        if (artistKey.isBlank()) return@withContext
        ensureLoaded()
        entries[artistKey] = Entry(value.avatarUrl, value.catalogKey?.toString(), now)
        persist()
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            entries.clear()
            loaded = true
            runCatching { if (file.exists()) file.delete() }
        }
    }

    private fun persist() {
        synchronized(ioLock) {
            runCatching {
                if (entries.size > MAX_ENTRIES) {
                    val toRemove = entries.entries.sortedBy { it.value.storedAt }.take(entries.size - MAX_ENTRIES)
                    toRemove.forEach { entries.remove(it.key) }
                }
                val root = JSONObject()
                entries.forEach { (key, entry) ->
                    root.put(key, JSONObject().apply {
                        put("url", entry.avatarUrl)
                        if (!entry.catalogKey.isNullOrBlank()) put("key", entry.catalogKey)
                        put("at", entry.storedAt)
                    })
                }
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(root.toString())
                if (!tmp.renameTo(file)) {
                    file.writeText(root.toString())
                    tmp.delete()
                }
            }
        }
    }

    companion object {
        private const val FOUND_TTL_MS = 7L * 86_400_000L
        private const val MISS_TTL_MS = 6L * 3_600_000L
        private const val MAX_ENTRIES = 120
    }
}
