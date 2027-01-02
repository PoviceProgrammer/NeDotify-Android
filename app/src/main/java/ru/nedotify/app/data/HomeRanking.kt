package ru.nedotify.app.data

import java.text.Normalizer
import java.util.Locale
import kotlin.math.ln1p
import kotlin.math.sqrt

/** Identity for Home recommendations. Provider IDs are exact, while metadata matches are conservative. */
internal object HomeRecordingIdentity {
    private const val mediaLabel = "official(?: music video| video| audio)?|lyrics?|lyric video|visuali[sz]er|4k|hd|hq"
    private val videoDecoration = Regex(
        """(?i)\s*(?:\((?:$mediaLabel)\)|\[(?:$mediaLabel)\]|(?:\s+|[-–—|]\s*)(?:official (?:music video|video|audio)|lyric video|visuali[sz]er))\s*$""",
    )
    private val remasteredLabel = Regex("""(?i)\s*(?:\(remastered\)|\[remastered\]|[-–—]\s*remastered)\s*$""")
    private val embeddedCredit = Regex("""\s+[-–—|]\s+""")
    private val featuring = Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s+""")
    private val punctuation = Regex("""[^\p{L}\p{N}]+""")
    private val uploadSources = setOf("youtube", "soundcloud")
    private val unknownArtists = setOf("", "unknown", "unknown artist", "various artists", "неизвестный исполнитель", "soundcloud")

    internal data class Name(val artist: String, val title: String)
    internal data class Credit(val name: Name, val inferred: Boolean)

    fun artistKey(artist: String): String = normalize(
        RiffTrackIdentity.stripYoutubeTopic(artist).split(featuring, limit = 2).first(),
    ).takeUnless { it in unknownArtists }.orEmpty()

    fun artistKey(track: Track): String = credits(track).firstOrNull()?.name?.artist.orEmpty()

    fun credits(track: Track): List<Credit> {
        val artist = artistKey(track.artist)
        var title = track.title.trim()
        var removedVideoLabel = false
        var embedded: Credit? = null
        val upload = track.source in uploadSources
        while (true) {
            val undecorated = if (upload) videoDecoration.replace(title, "") else title
            removedVideoLabel = removedVideoLabel || undecorated != title
            val clean = remasteredLabel.replace(undecorated, "")
            if (clean == title) break
            title = clean
        }
        if (upload) {
            val split = title.split(embeddedCredit, limit = 2)
            if (split.size == 2) {
                val embeddedArtist = artistKey(split[0])
                val embeddedTitle = normalize(split[1])
                if (embeddedArtist.isNotEmpty() && embeddedTitle.isNotEmpty()) {
                    embedded = Credit(Name(embeddedArtist, embeddedTitle), inferred = embeddedArtist != artist)
                }
            }
        }
        val normalizedTitle = normalize(title)
        val metadata = if (artist.isNotEmpty() && normalizedTitle.isNotEmpty()) Credit(Name(artist, normalizedTitle), inferred = false) else null
        // Keep the full title for songs with a dash. An embedded artist differing from the reported
        // credit can match a reupload when the duration corroborates it.
        return if (embedded?.inferred == false || removedVideoLabel) listOfNotNull(embedded, metadata)
        else listOfNotNull(metadata, embedded)
    }

    private fun normalize(value: String): String = punctuation.replace(
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё', 'е'), " ",
    ).trim()
}

internal class HomeRecordingIndex(tracks: Iterable<Track> = emptyList()) {
    private data class Metadata(val durationMs: Long, val inferred: Boolean) {
        fun matches(other: Metadata): Boolean {
            if (durationMs <= 0L || other.durationMs <= 0L) return !inferred && !other.inferred
            // Video intros and outros can add seconds. Full and abbreviated recordings stay separate.
            val tolerance = (minOf(durationMs, other.durationMs) * 0.03).toLong().coerceIn(3_000L, 8_000L)
            return maxOf(durationMs, other.durationMs) - minOf(durationMs, other.durationMs) <= tolerance
        }
    }

    private val ids = HashSet<String>()
    private val providerIds = HashSet<Pair<String, String>>()
    private val byName = HashMap<HomeRecordingIdentity.Name, MutableList<Metadata>>()

    init { tracks.forEach { remember(it, HomeRecordingIdentity.credits(it)) } }

    fun contains(track: Track): Boolean = contains(track, HomeRecordingIdentity.credits(track))

    fun add(track: Track): Boolean {
        val credits = HomeRecordingIdentity.credits(track)
        if (contains(track, credits)) return false
        remember(track, credits)
        return true
    }

    private fun contains(track: Track, credits: List<HomeRecordingIdentity.Credit>): Boolean =
        track.id in ids || providerId(track) in providerIds || credits.any { credit ->
            byName[credit.name].orEmpty().any { it.matches(Metadata(track.durationMs, credit.inferred)) }
        }

    private fun remember(track: Track, credits: List<HomeRecordingIdentity.Credit>) {
        ids += track.id
        providerId(track)?.let { providerIds += it }
        for (credit in credits) {
            byName.getOrPut(credit.name) { mutableListOf() } += Metadata(track.durationMs, credit.inferred)
        }
    }

    private fun providerId(track: Track): Pair<String, String>? =
        track.sourceId.takeIf { it.isNotBlank() && track.source != "local" }?.let { track.source to it }
}

/** Rank playable provider results by seed evidence, coverage and bounded repetition. */
internal object HomeRanking {
    private data class Entry(
        val candidate: HomeCandidate,
        val artist: String,
        val seedArtist: String,
        val score: Double,
        val shown: Boolean,
        val skipped: Boolean,
    )

    fun select(
        candidates: List<HomeCandidate>,
        blocked: List<Track>,
        recentlyShown: List<Track> = emptyList(),
        repeatedlySkipped: List<Track> = emptyList(),
        limit: Int = 20,
        earlierShown: List<Track> = emptyList(),
    ): List<Track> {
        if (limit <= 0) return emptyList()
        val excluded = HomeRecordingIndex(blocked)
        val shown = HomeRecordingIndex(recentlyShown)
        val earlier = HomeRecordingIndex(earlierShown)
        val skipped = HomeRecordingIndex(repeatedlySkipped)
        val pool = candidates.asSequence().filter { (track) ->
            !excluded.contains(track) && !RiffTrackIdentity.isSpamOrUnofficial(track.title, track.durationMs, track.artist)
        }.map { candidate ->
            val (track, seed, rank, relation) = candidate
            val artist = HomeRecordingIdentity.artistKey(track)
            val seedArtist = HomeRecordingIdentity.artistKey(seed.artist).ifBlank { seed.trackId }
            val relationScore = when (relation) {
                HomeRelation.RADIO -> 2.0
                HomeRelation.RELEASE_OR_CREDIT -> 1.8
                HomeRelation.ARTIST_RADIO -> 1.65
                HomeRelation.ARTIST -> 1.2
            }
            // Count the provider's first few positions and use diminishing returns for strong seeds.
            val artistMatch = if (artist == seedArtist) 0.35 else 0.0
            val earlierPenalty = if (earlier.contains(track)) 0.45 else 0.0
            val score = relationScore + 1.2 / sqrt(1.0 + rank.coerceAtLeast(0)) +
                0.5 * ln1p(seed.weight.coerceAtLeast(0.0)) + artistMatch - earlierPenalty
            Entry(candidate, artist, seedArtist, score, shown.contains(track), skipped.contains(track))
        }.toMutableList()

        val result = mutableListOf<Track>()
        val picked = HomeRecordingIndex()
        val artistCounts = HashMap<String, Int>()
        val seedCounts = HashMap<String, Int>()
        val order = compareBy<Entry> {
            // Discount slots already covered by this artist or seed to keep other interests competitive.
            it.score - (artistCounts[it.artist] ?: 0) * 0.65 - (seedCounts[it.seedArtist] ?: 0) * 0.5 -
                (if (it.shown) 0.6 else 0.0)
        }.thenByDescending { it.candidate.track.id }.thenByDescending { it.candidate.seed.trackId }

        fun fill(artistLimit: Int, allowShown: Boolean, allowSkipped: Boolean = false) {
            while (result.size < limit) {
                val next = pool.asSequence().filter { entry ->
                    (allowShown || !entry.shown) && (allowSkipped || !entry.skipped) &&
                        (artistCounts[entry.artist] ?: 0) < artistLimit
                }.maxWithOrNull(order) ?: return

                val track = next.candidate.track
                result += track
                artistCounts[next.artist] = (artistCounts[next.artist] ?: 0) + 1
                seedCounts[next.seedArtist] = (seedCounts[next.seedArtist] ?: 0) + 1
                picked.add(track)
                pool.removeAll { picked.contains(it.candidate.track) }
            }
        }

        fill(2, allowShown = false)
        fill(3, allowShown = false)
        fill(3, allowShown = true)
        fill(Int.MAX_VALUE, allowShown = true)
        fill(Int.MAX_VALUE, allowShown = true, allowSkipped = true)
        return result
    }
}
