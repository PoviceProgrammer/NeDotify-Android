package ru.nedotify.app.data

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Verdict for a catalog artist's track availability and identity reliability
 * in search Best Result resolution.
 */
internal enum class ArtistCatalogVerdict {
    /** Artist page exists and exposes playable tracks (and passed identity checks if fallback). */
    AVAILABLE,
    /** Artist page loaded cleanly but has zero playable tracks. */
    CONFIRMED_EMPTY,
    /** Artist page is missing, deleted, malformed, or has an invalid key. */
    INVALID_PAGE,
    /** Artist page has tracks, but belongs to a different homonym artist. */
    IDENTITY_MISMATCH,
    /** Artist has tracks, but search hits lacked enough corroborating metadata yet (re-checkable if recordings arrive). */
    UNCONFIRMED_IDENTITY,
    /** Could not verify due to network error or temporary provider unavailability. */
    UNCERTAIN,
    ;

    val excludesBestResult: Boolean
        get() = this == CONFIRMED_EMPTY || this == INVALID_PAGE ||
            this == IDENTITY_MISMATCH || this == UNCONFIRMED_IDENTITY

    val isDefinitive: Boolean
        get() = this != UNCERTAIN && this != UNCONFIRMED_IDENTITY
}

internal data class ArtistTrackSignature(
    val title: String,
    val album: String = "",
    val artist: String = "",
)

/**
 * Result of a lightweight catalog availability probe for a single artist key.
 * Distinguishes confirmed-empty catalogs, invalid pages, network failures, and
 * temporary provider unavailability (rate limits, 5xx, timeouts).
 */
internal sealed interface ArtistCatalogProbeResult {
    val key: CatalogKey

    data class Available(
        override val key: CatalogKey,
        val artist: CatalogArtist,
        val trackCount: Int,
        val sampleTracks: List<ArtistTrackSignature>,
        val sampleReleases: List<String> = emptyList(),
        val description: String = "",
        val aliases: Set<String> = emptySet(),
        val crossPlatformRefs: Set<String> = emptySet(),
    ) : ArtistCatalogProbeResult

    data class ConfirmedEmpty(
        override val key: CatalogKey,
        val artist: CatalogArtist? = null,
        val sampleReleases: List<String> = emptyList(),
        val description: String = "",
        val aliases: Set<String> = emptySet(),
        val crossPlatformRefs: Set<String> = emptySet(),
    ) : ArtistCatalogProbeResult

    data class InvalidPage(
        override val key: CatalogKey,
        val reason: String = "",
    ) : ArtistCatalogProbeResult

    data class NetworkError(
        override val key: CatalogKey,
        val message: String = "",
    ) : ArtistCatalogProbeResult

    data class TemporarilyUnavailable(
        override val key: CatalogKey,
        val httpCode: Int? = null,
        val message: String = "",
    ) : ArtistCatalogProbeResult

    fun toVerdict(): ArtistCatalogVerdict = when (this) {
        is Available -> ArtistCatalogVerdict.AVAILABLE
        is ConfirmedEmpty -> ArtistCatalogVerdict.CONFIRMED_EMPTY
        is InvalidPage -> ArtistCatalogVerdict.INVALID_PAGE
        is NetworkError, is TemporarilyUnavailable -> ArtistCatalogVerdict.UNCERTAIN
    }
}

/**
 * Bounded TTL + single-flight cache for lightweight artist catalog probes.
 * Definitive verdicts (available/empty/invalid) are cached for [definitiveTtlMs];
 * temporary provider unavailability is cached briefly for [transientTtlMs];
 * network errors are never cached so immediate retries work once online.
 */
internal class ArtistCatalogProbeCache(
    private val capacity: Int = 128,
    private val definitiveTtlMs: Long = 10 * 60 * 1_000L,
    private val transientTtlMs: Long = 20_000L,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(
        val result: ArtistCatalogProbeResult,
        val expiresAtMs: Long,
    )

    private val lock = Any()
    private val entries = object : LinkedHashMap<CatalogKey, Entry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CatalogKey, Entry>?): Boolean =
            size > capacity
    }
    private val inFlight = ConcurrentHashMap<CatalogKey, CompletableDeferred<ArtistCatalogProbeResult>>()

    fun get(key: CatalogKey): ArtistCatalogProbeResult? {
        val now = clockMs()
        synchronized(lock) {
            val cached = entries[key] ?: return null
            if (cached.expiresAtMs <= now) {
                entries.remove(key)
                return null
            }
            return cached.result
        }
    }

    fun put(result: ArtistCatalogProbeResult) {
        val ttl = when (result) {
            is ArtistCatalogProbeResult.Available,
            is ArtistCatalogProbeResult.ConfirmedEmpty,
            is ArtistCatalogProbeResult.InvalidPage,
            -> definitiveTtlMs
            is ArtistCatalogProbeResult.TemporarilyUnavailable -> transientTtlMs
            is ArtistCatalogProbeResult.NetworkError -> 0L
        }
        if (ttl <= 0L) return
        val expiresAt = clockMs() + ttl
        synchronized(lock) {
            entries[result.key] = Entry(result, expiresAt)
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    /**
     * Returns a cached result or executes [probe] with single-flight deduplication:
     * concurrent callers for the same [key] await the same in-flight request.
     */
    suspend fun getOrProbe(
        key: CatalogKey,
        probe: suspend () -> ArtistCatalogProbeResult,
    ): ArtistCatalogProbeResult {
        while (true) {
            get(key)?.let { return it }
            val created = CompletableDeferred<ArtistCatalogProbeResult>()
            val existing = inFlight.putIfAbsent(key, created)
            if (existing != null) {
                try {
                    return existing.await()
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    // The owning caller was cancelled; retry with our own probe.
                    continue
                } catch (_: Exception) {
                    // The owning caller failed unexpectedly; retry once on our own.
                    continue
                }
            }
            try {
                val result = probe()
                put(result)
                created.complete(result)
                return result
            } catch (cancelled: CancellationException) {
                created.cancel(cancelled)
                throw cancelled
            } catch (error: Throwable) {
                created.completeExceptionally(error)
                throw error
            } finally {
                inFlight.remove(key, created)
            }
        }
    }
}

/** Platform-agnostic catalog source abstraction for artist probing and fallback search. */
internal interface ArtistCatalogSource {
    val name: String
    val isLocal: Boolean get() = false
    suspend fun probeArtist(key: CatalogKey): ArtistCatalogProbeResult
    suspend fun searchArtists(query: String): List<CatalogArtist>
}

internal enum class ArtistNameMatchQuality(val rank: Int) {
    NONE(0),
    SUFFIX_STRIPPED(1),
    TRANSLITERATION_OR_ALIAS(2),
    EXACT(3),
}

internal data class ArtistIdentityReference(
    val sourceKey: CatalogKey,
    val primaryName: String,
    val names: Set<String>,
    val tracks: Set<String>,
    val releases: Set<String>,
    val crossPlatformRefs: Set<String>,
    val bioTokens: Set<String>,
    val originalVerified: Boolean,
) {
    val hasCatalogEvidence: Boolean
        get() = tracks.isNotEmpty() || releases.isNotEmpty()
}

internal data class ArtistIdentityAssessment(
    val confirmed: Boolean,
    val confidence: Double,
    val nameQuality: ArtistNameMatchQuality,
    val crossPlatformIdMatch: Boolean,
    val matchedTracks: Int,
    val matchedReleases: Int,
    val matchedBioTokens: Int,
    val homonymConflict: Boolean,
    val signals: List<String>,
)

/**
 * Pure, deterministic cross-platform artist identity matcher.
 * Prevents homonym substitution by requiring corroborating catalog, release,
 * cross-platform identifier, or metadata evidence beyond a bare name match.
 */
internal object ArtistIdentityMatcher {
    private val creditSeparator = Regex("(?i)\\s*(?:,|&|;|\\b(?:feat(?:uring)?|ft)\\.?\\s+|\\s+x\\s+)\\s*")
    private val artistTitlePrefix = Regex("""\s+[-–—|]\s+|\s*:\s+""")
    private val decorativeTitleSuffix = Regex(
        "(?i)\\s*(?:[\\[(](?:(?:\\d{4}\\s+)?remaster(?:ed)?(?:\\s+\\d{4})?|official(?:\\s+(?:audio|video|music video|lyric video))?|lyrics?|visuali[sz]er|ncs release|hd|hq|4k|explicit|clean|audio|video)[\\])]|[-–—]\\s*(?:\\d{4}\\s+)?remaster(?:ed)?(?:\\s+\\d{4})?)\\s*$"
    )
    private val platformArtistSuffix = Regex(
        "(?i)(?:\\s*[-–—]\\s*topic|\\s+official(?:\\s+music)?|\\s+vevo|\\s+music|\\s+records|\\s+channel)\\s*$"
    )
    private val youtubeChannelUrl = Regex("(?i)(?:music\\.)?youtube\\.com/channel/(UC[A-Za-z0-9_-]{22})")
    private val youtubeHandleUrl = Regex("(?i)(?:music\\.)?youtube\\.com/@([A-Za-z0-9._-]{3,40})")
    private val soundCloudUrl = Regex("(?i)soundcloud\\.com/([A-Za-z0-9_-]{2,64})(?:[/?#\\s]|$)")
    private val spotifyArtistUrl = Regex("(?i)open\\.spotify\\.com/artist/([A-Za-z0-9]{16,32})")
    private val instagramUrl = Regex("(?i)instagram\\.com/([A-Za-z0-9._]{2,40})(?:[/?#\\s]|$)")
    private val vkUrl = Regex("(?i)vk\\.com/([A-Za-z0-9._]{3,40})(?:[/?#\\s]|$)")
    private val tiktokUrl = Regex("(?i)tiktok\\.com/@([A-Za-z0-9._]{2,40})(?:[/?#\\s]|$)")
    private val bandcampUrl = Regex("(?i)([A-Za-z0-9-]{2,40})\\.bandcamp\\.com")

    private val ignoredSoundCloudPaths = setOf(
        "discover", "stream", "search", "sets", "tracks", "likes", "playlists",
        "you", "pages", "terms-of-use", "imprint", "jobs", "upload", "pro",
    )
    private val ignoredSocialPaths = setOf(
        "p", "reel", "reels", "stories", "explore", "accounts", "about", "privacy", "share", "music",
    )
    private val bioStopWords = setOf(
        "music", "artist", "singer", "songwriter", "producer", "official", "channel", "page",
        "tracks", "albums", "singles", "songs", "listen", "follow", "booking", "contact",
        "management", "label", "records", "releases", "release", "world", "since", "based",
        "музыка", "исполнитель", "артист", "певец", "певица", "группа", "официальный", "канал",
        "страница", "треки", "альбомы", "синглы", "песни", "слушать", "подписывайтесь",
        "контакты", "менеджмент", "лейбл", "релизы", "новый", "новая", "новые",
    )

    fun extractCrossPlatformRefs(
        text: String,
        key: CatalogKey? = null,
        soundCloudPermalink: String = "",
    ): Set<String> {
        val refs = linkedSetOf<String>()
        if (key != null && key.source != "local") {
            refs += "${key.source.lowercase(Locale.ROOT)}:${key.id}"
        }
        val cleanPermalink = soundCloudPermalink.trim().lowercase(Locale.ROOT)
        if (cleanPermalink.length >= 2 && cleanPermalink !in ignoredSoundCloudPaths) {
            refs += "sc-handle:$cleanPermalink"
        }
        if (text.isBlank()) return refs
        youtubeChannelUrl.findAll(text).forEach { match ->
            refs += "youtube:${match.groupValues[1]}"
        }
        youtubeHandleUrl.findAll(text).forEach { match ->
            refs += "yt-handle:${match.groupValues[1].lowercase(Locale.ROOT)}"
        }
        soundCloudUrl.findAll(text).forEach { match ->
            val handle = match.groupValues[1].lowercase(Locale.ROOT)
            if (handle !in ignoredSoundCloudPaths) refs += "sc-handle:$handle"
        }
        spotifyArtistUrl.findAll(text).forEach { match ->
            refs += "spotify-artist:${match.groupValues[1]}"
        }
        instagramUrl.findAll(text).forEach { match ->
            val handle = match.groupValues[1].lowercase(Locale.ROOT)
            if (handle !in ignoredSocialPaths) refs += "ig:$handle"
        }
        vkUrl.findAll(text).forEach { match ->
            val handle = match.groupValues[1].lowercase(Locale.ROOT)
            if (handle !in ignoredSocialPaths) refs += "vk:$handle"
        }
        tiktokUrl.findAll(text).forEach { match ->
            val handle = match.groupValues[1].lowercase(Locale.ROOT)
            if (handle !in ignoredSocialPaths) refs += "tt:$handle"
        }
        bandcampUrl.findAll(text).forEach { match ->
            refs += "bc:${match.groupValues[1].lowercase(Locale.ROOT)}"
        }
        return refs
    }

    fun extractBioTokens(description: String): Set<String> {
        if (description.isBlank()) return emptySet()
        val strippedUrls = description.replace(Regex("https?://\\S+", RegexOption.IGNORE_CASE), " ")
        return SmartSearchText.profile(strippedUrls).words
            .filter { it.length >= 5 && it !in bioStopWords && it.any(Char::isLetter) }
            .toSet()
    }

    fun buildReference(
        artist: CatalogArtist,
        query: String,
        hits: List<MusicSearchHit>,
        probe: ArtistCatalogProbeResult?,
    ): ArtistIdentityReference {
        val names = linkedSetOf(artist.title)
        val probeAliases = when (probe) {
            is ArtistCatalogProbeResult.ConfirmedEmpty -> probe.aliases
            is ArtistCatalogProbeResult.Available -> probe.aliases
            else -> emptySet()
        }
        names += probeAliases
        if (query.isNotBlank() && matchName(setOf(artist.title), setOf(query)) != ArtistNameMatchQuality.NONE) {
            names += query.trim()
        }

        val tracks = linkedSetOf<String>()
        val releases = linkedSetOf<String>()

        when (probe) {
            is ArtistCatalogProbeResult.ConfirmedEmpty -> {
                probe.sampleReleases.forEach { title ->
                    normalizeMediaTitle(title, artist.title).takeIf(String::isNotEmpty)?.let(releases::add)
                }
            }
            is ArtistCatalogProbeResult.Available -> {
                probe.sampleTracks.forEach { track ->
                    normalizeMediaTitle(track.title, artist.title).takeIf(String::isNotEmpty)?.let(tracks::add)
                    normalizeMediaTitle(track.album, artist.title).takeIf(String::isNotEmpty)?.let(releases::add)
                }
                probe.sampleReleases.forEach { title ->
                    normalizeMediaTitle(title, artist.title).takeIf(String::isNotEmpty)?.let(releases::add)
                }
            }
            else -> Unit
        }

        for (hit in hits) {
            when (hit) {
                is MusicSearchHit.Recording -> {
                    if (creditsMatchAnyName(hit.track.artist, names)) {
                        normalizeMediaTitle(hit.track.title, hit.track.artist)
                            .takeIf(String::isNotEmpty)?.let(tracks::add)
                        normalizeMediaTitle(hit.track.album, hit.track.artist)
                            .takeIf(String::isNotEmpty)?.let(releases::add)
                    }
                }
                is MusicSearchHit.Catalog -> {
                    val album = hit.entry as? CatalogAlbum ?: continue
                    val albumArtists = buildList {
                        album.artists.forEach { add(it.name) }
                        if (album.artistLabel.isNotBlank()) add(album.artistLabel)
                    }
                    if (albumArtists.any { creditsMatchAnyName(it, names) }) {
                        normalizeMediaTitle(album.title, artist.title)
                            .takeIf(String::isNotEmpty)?.let(releases::add)
                    }
                }
                is MusicSearchHit.Playlist -> Unit
            }
        }

        val description = when (probe) {
            is ArtistCatalogProbeResult.ConfirmedEmpty -> probe.description
            is ArtistCatalogProbeResult.Available -> probe.description
            else -> ""
        }
        val probeRefs = when (probe) {
            is ArtistCatalogProbeResult.ConfirmedEmpty -> probe.crossPlatformRefs
            is ArtistCatalogProbeResult.Available -> probe.crossPlatformRefs
            else -> emptySet()
        }
        val refs = linkedSetOf<String>()
        refs += extractCrossPlatformRefs(description, key = artist.key)
        refs += probeRefs

        return ArtistIdentityReference(
            sourceKey = artist.key,
            primaryName = artist.title,
            names = names.filter(String::isNotBlank).toSet(),
            tracks = tracks,
            releases = releases,
            crossPlatformRefs = refs,
            bioTokens = extractBioTokens(description),
            originalVerified = artist.verified,
        )
    }

    fun matchName(referenceNames: Set<String>, candidateNames: Set<String>): ArtistNameMatchQuality {
        var best = ArtistNameMatchQuality.NONE
        for (ref in referenceNames) {
            if (ref.isBlank()) continue
            val refProfile = SmartSearchText.profile(ref)
            val refVariants = SmartSearchText.variants(ref).map { SmartSearchText.profile(it.text) }
            val refStripped = stripPlatformSuffix(ref)
            for (cand in candidateNames) {
                if (cand.isBlank()) continue
                val candProfile = SmartSearchText.profile(cand)
                val quality = compareNameProfiles(refProfile, refVariants, refStripped, cand, candProfile)
                if (quality.rank > best.rank) best = quality
                if (best == ArtistNameMatchQuality.EXACT) return best
            }
        }
        return best
    }

    fun evaluate(
        reference: ArtistIdentityReference,
        candidate: ArtistCatalogProbeResult.Available,
    ): ArtistIdentityAssessment {
        val candidateNames = linkedSetOf(candidate.artist.title).apply { addAll(candidate.aliases) }
        val nameQuality = matchName(reference.names, candidateNames)
        if (nameQuality == ArtistNameMatchQuality.NONE) {
            return ArtistIdentityAssessment(
                confirmed = false,
                confidence = 0.0,
                nameQuality = ArtistNameMatchQuality.NONE,
                crossPlatformIdMatch = false,
                matchedTracks = 0,
                matchedReleases = 0,
                matchedBioTokens = 0,
                homonymConflict = false,
                signals = listOf("name-mismatch"),
            )
        }

        val signals = mutableListOf("name:${nameQuality.name.lowercase(Locale.ROOT)}")

        val candidateRefs = linkedSetOf<String>().apply {
            addAll(candidate.crossPlatformRefs)
            addAll(extractCrossPlatformRefs(candidate.description, key = candidate.key))
        }
        val crossPlatformIdMatch = reference.sourceKey != candidate.key &&
            reference.crossPlatformRefs.any { ref ->
                ref in candidateRefs && !ref.startsWith("local:")
            }
        if (crossPlatformIdMatch) signals += "cross-platform-id"

        val candidateTracks = linkedSetOf<String>()
        val candidateReleases = linkedSetOf<String>()
        for (track in candidate.sampleTracks) {
            normalizeMediaTitle(track.title, candidate.artist.title)
                .takeIf(String::isNotEmpty)?.let(candidateTracks::add)
            normalizeMediaTitle(track.album, candidate.artist.title)
                .takeIf(String::isNotEmpty)?.let(candidateReleases::add)
        }
        for (release in candidate.sampleReleases) {
            normalizeMediaTitle(release, candidate.artist.title)
                .takeIf(String::isNotEmpty)?.let(candidateReleases::add)
        }

        val matchedTracks = countMediaOverlap(reference.tracks, candidateTracks) +
            // Singles often appear as releases on one platform and tracks on another.
            countMediaOverlap(reference.tracks.filterNot { ref -> candidateTracks.any { titlesMatch(ref, it) } }.toSet(), candidateReleases)
        val matchedReleases = countMediaOverlap(reference.releases, candidateReleases) +
            countMediaOverlap(reference.releases.filterNot { ref -> candidateReleases.any { titlesMatch(ref, it) } }.toSet(), candidateTracks)

        if (matchedTracks > 0) signals += "tracks:$matchedTracks"
        if (matchedReleases > 0) signals += "releases:$matchedReleases"

        val candidateBioTokens = extractBioTokens(candidate.description)
        val matchedBioTokens = if (reference.bioTokens.isEmpty() || candidateBioTokens.isEmpty()) 0
        else reference.bioTokens.intersect(candidateBioTokens).size
        val bioUnion = (reference.bioTokens.size + candidateBioTokens.size - matchedBioTokens).coerceAtLeast(1)
        val bioJaccard = matchedBioTokens.toDouble() / bioUnion.toDouble()
        val bioCorroborated = matchedBioTokens >= 3 || (matchedBioTokens >= 2 && bioJaccard >= 0.25)
        if (bioCorroborated) signals += "bio:$matchedBioTokens"

        if (candidate.artist.verified) signals += "verified"

        val nameFactor = when (nameQuality) {
            ArtistNameMatchQuality.EXACT -> 0.0
            ArtistNameMatchQuality.TRANSLITERATION_OR_ALIAS -> -0.02
            ArtistNameMatchQuality.SUFFIX_STRIPPED -> -0.05
            ArtistNameMatchQuality.NONE -> -1.0
        }

        val confirmedConfidence: Double? = when {
            crossPlatformIdMatch -> (0.98 + nameFactor).coerceIn(0.85, 0.99)
            matchedTracks >= 2 -> (0.95 + nameFactor + if (matchedReleases > 0) 0.02 else 0.0).coerceIn(0.84, 0.98)
            matchedTracks == 1 && matchedReleases >= 1 -> (0.93 + nameFactor).coerceIn(0.82, 0.96)
            matchedTracks == 1 -> (0.86 + nameFactor + if (candidate.artist.verified) 0.03 else 0.0).coerceIn(0.76, 0.92)
            matchedReleases >= 2 -> (0.90 + nameFactor).coerceIn(0.80, 0.95)
            matchedReleases == 1 -> (0.83 + nameFactor + if (candidate.artist.verified) 0.03 else 0.0).coerceIn(0.75, 0.90)
            bioCorroborated -> (0.78 + nameFactor + if (candidate.artist.verified) 0.04 else 0.0).coerceIn(0.72, 0.88)
            !reference.hasCatalogEvidence &&
                candidate.artist.verified &&
                !reference.originalVerified &&
                nameQuality == ArtistNameMatchQuality.EXACT &&
                SmartSearchText.profile(candidate.artist.title).compact.length >= 5 &&
                candidate.trackCount >= 1 -> {
                signals += "verified-over-unverified-empty"
                0.74
            }
            else -> null
        }

        if (confirmedConfidence != null) {
            return ArtistIdentityAssessment(
                confirmed = true,
                confidence = confirmedConfidence,
                nameQuality = nameQuality,
                crossPlatformIdMatch = crossPlatformIdMatch,
                matchedTracks = matchedTracks,
                matchedReleases = matchedReleases,
                matchedBioTokens = matchedBioTokens,
                homonymConflict = false,
                signals = signals,
            )
        }

        val homonymConflict = reference.hasCatalogEvidence && candidate.sampleTracks.isNotEmpty()
        if (homonymConflict) signals += "homonym-catalog-conflict" else signals += "insufficient-corroboration"

        return ArtistIdentityAssessment(
            confirmed = false,
            confidence = 0.0,
            nameQuality = nameQuality,
            crossPlatformIdMatch = false,
            matchedTracks = matchedTracks,
            matchedReleases = matchedReleases,
            matchedBioTokens = matchedBioTokens,
            homonymConflict = homonymConflict,
            signals = signals,
        )
    }

    internal fun creditsMatchAnyName(creditField: String, names: Set<String>): Boolean {
        if (creditField.isBlank() || names.isEmpty()) return false
        val parts = (listOf(creditField) + creditSeparator.split(creditField))
            .map(String::trim).filter(String::isNotEmpty).distinct()
        return parts.any { part -> matchName(names, setOf(part)) != ArtistNameMatchQuality.NONE }
    }

    internal fun normalizeMediaTitle(rawTitle: String, artistName: String = ""): String {
        if (rawTitle.isBlank()) return ""
        var title = rawTitle.trim()
        // Strip leading "Artist - Track" prefix when the prefix matches the artist name.
        if (artistName.isNotBlank()) {
            val parts = artistTitlePrefix.split(title, limit = 2)
            if (parts.size == 2 && parts[1].isNotBlank() && creditsMatchAnyName(parts[0], setOf(artistName))) {
                title = parts[1].trim()
            }
        }
        while (true) {
            val cleaned = decorativeTitleSuffix.replace(title, "").trim()
            if (cleaned == title || cleaned.isBlank()) break
            title = cleaned
        }
        val normalized = SmartSearchText.profile(title).normalized
        return if (normalized.length >= 3) normalized else ""
    }

    private fun countMediaOverlap(referenceTitles: Set<String>, candidateTitles: Set<String>): Int {
        if (referenceTitles.isEmpty() || candidateTitles.isEmpty()) return 0
        var matches = 0
        for (ref in referenceTitles) {
            if (candidateTitles.any { cand -> titlesMatch(ref, cand) }) matches++
        }
        return matches
    }

    private fun titlesMatch(first: String, second: String): Boolean {
        if (first == second) return true
        val a = SmartSearchText.profile(first)
        val b = SmartSearchText.profile(second)
        if (a.normalized == b.normalized) return true
        if (a.compact.length >= 4 && a.compact == b.compact) return true
        if (a.compact.length >= 5 && b.compact.length >= 5) {
            if (a.phonetic.intersect(b.phonetic).isNotEmpty()) return true
            if (kotlin.math.abs(a.compact.length - b.compact.length) <= 1 &&
                boundedDamerauDistance(a.compact, b.compact, 1) <= 1
            ) {
                return true
            }
        }
        return false
    }

    private fun compareNameProfiles(
        refProfile: SmartSearchText.Profile,
        refVariants: List<SmartSearchText.Profile>,
        refStripped: String,
        candRaw: String,
        candProfile: SmartSearchText.Profile,
    ): ArtistNameMatchQuality {
        if (refProfile.normalized.isEmpty() || candProfile.normalized.isEmpty()) return ArtistNameMatchQuality.NONE
        if (refProfile.normalized == candProfile.normalized) return ArtistNameMatchQuality.EXACT
        if (refProfile.compact.length >= 3 && refProfile.compact == candProfile.compact) {
            return ArtistNameMatchQuality.EXACT
        }
        if (refProfile.styled.length >= 4 && refProfile.styled == candProfile.styled) {
            return ArtistNameMatchQuality.TRANSLITERATION_OR_ALIAS
        }
        if (refProfile.compact.length >= 4 && candProfile.compact.length >= 4) {
            if (refProfile.phonetic.intersect(candProfile.phonetic).isNotEmpty()) {
                return ArtistNameMatchQuality.TRANSLITERATION_OR_ALIAS
            }
            if (refVariants.any { variant ->
                    variant.normalized == candProfile.normalized ||
                        (variant.compact.length >= 3 && variant.compact == candProfile.compact) ||
                        variant.phonetic.intersect(candProfile.phonetic).isNotEmpty()
                }
            ) {
                return ArtistNameMatchQuality.TRANSLITERATION_OR_ALIAS
            }
            val minLen = minOf(refProfile.compact.length, candProfile.compact.length)
            if (minLen >= 5 && kotlin.math.abs(refProfile.compact.length - candProfile.compact.length) <= 1 &&
                boundedDamerauDistance(refProfile.compact, candProfile.compact, 1) <= 1
            ) {
                return ArtistNameMatchQuality.TRANSLITERATION_OR_ALIAS
            }
        }
        val candStripped = stripPlatformSuffix(candRaw)
        if (refStripped.isNotEmpty() && candStripped.isNotEmpty()) {
            val rs = SmartSearchText.profile(refStripped)
            val cs = SmartSearchText.profile(candStripped)
            if (rs.compact.length >= 3 && (rs.normalized == cs.normalized || rs.compact == cs.compact)) {
                return ArtistNameMatchQuality.SUFFIX_STRIPPED
            }
        }
        return ArtistNameMatchQuality.NONE
    }

    private fun stripPlatformSuffix(raw: String): String {
        val cleaned = platformArtistSuffix.replace(raw.trim(), "").trim()
        return if (cleaned.equals(raw.trim(), ignoreCase = true)) raw.trim() else cleaned
    }
}

internal data class ArtistResolutionOutcome(
    val verdicts: Map<CatalogKey, ArtistCatalogVerdict> = emptyMap(),
    val addedHits: List<MusicSearchHit> = emptyList(),
) {
    val isEmpty: Boolean get() = verdicts.isEmpty() && addedHits.isEmpty()

    companion object {
        val EMPTY = ArtistResolutionOutcome()
    }
}

/**
 * Verifies track availability for top artist Best Result contenders and performs
 * identity-verified cross-platform fallback when an artist's catalog is empty or invalid.
 *
 * Performance guarantees:
 * - Never probes the full result list: only inspects the Best Result artist contender.
 * - Reuses cached probes & single-flight deduplication via [probeCache].
 * - Reuses existing search hits from other platforms before issuing any fallback searches.
 * - Bounds concurrency ([concurrencyLimit]) and total probe count ([maxTotalProbes]).
 */
internal class ArtistBestResultResolver(
    private val sources: List<ArtistCatalogSource>,
    private val probeCache: ArtistCatalogProbeCache = ArtistCatalogProbeCache(),
    private val concurrencyLimit: Int = 3,
    private val primaryProbeTimeoutMs: Long = 2_800L,
    private val fallbackSearchTimeoutMs: Long = 3_200L,
    private val fallbackProbeTimeoutMs: Long = 2_400L,
    private val totalBudgetMs: Long = 5_500L,
    private val maxFallbackPerPlatform: Int = 2,
    private val maxTotalProbes: Int = 5,
) {
    private val probeSemaphore = Semaphore(concurrencyLimit)
    private val sourceByName = sources.associateBy { it.name.lowercase(Locale.ROOT) }

    suspend fun resolve(
        query: String,
        hits: List<MusicSearchHit>,
        online: Boolean,
        knownVerdicts: Map<CatalogKey, ArtistCatalogVerdict> = emptyMap(),
    ): ArtistResolutionOutcome {
        if (query.isBlank() || hits.isEmpty()) return ArtistResolutionOutcome.EMPTY
        val ranker = SmartSearchRanker(query)
        val ranked = ranker.rank(hits, lyricsOnly = false, artistVerdicts = knownVerdicts)
        val topArtistHit = ranked.firstOrNull() as? MusicSearchHit.Catalog
        val primaryArtist = topArtistHit?.entry as? CatalogArtist
        if (primaryArtist == null) {
            // Re-evaluate previously unconfirmed fallback candidates when new recordings arrive later
            // in the session (reusing already-cached probes with zero extra network calls).
            val unconfirmedKeys = knownVerdicts.filterValues { it == ArtistCatalogVerdict.UNCONFIRMED_IDENTITY }.keys
            if (unconfirmedKeys.isEmpty() || hits.none { it is MusicSearchHit.Recording }) {
                return ArtistResolutionOutcome.EMPTY
            }
            val emptyPrimary = knownVerdicts.entries.firstNotNullOfOrNull { (key, verdict) ->
                if (verdict == ArtistCatalogVerdict.CONFIRMED_EMPTY || verdict == ArtistCatalogVerdict.INVALID_PAGE) {
                    hits.firstNotNullOfOrNull { ((it as? MusicSearchHit.Catalog)?.entry as? CatalogArtist)?.takeIf { a -> a.key == key } }
                } else null
            } ?: return ArtistResolutionOutcome.EMPTY
            val emptyProbe = probeCache.get(emptyPrimary.key)
            val reference = ArtistIdentityMatcher.buildReference(emptyPrimary, query, hits, emptyProbe)
            if (!reference.hasCatalogEvidence) return ArtistResolutionOutcome.EMPTY
            val upgraded = linkedMapOf<CatalogKey, ArtistCatalogVerdict>()
            for (key in unconfirmedKeys) {
                val cached = probeCache.get(key) as? ArtistCatalogProbeResult.Available ?: continue
                val assessment = ArtistIdentityMatcher.evaluate(reference, cached)
                if (assessment.confirmed) {
                    upgraded[key] = ArtistCatalogVerdict.AVAILABLE
                    break
                } else if (assessment.homonymConflict) {
                    upgraded[key] = ArtistCatalogVerdict.IDENTITY_MISMATCH
                }
            }
            return if (upgraded.isEmpty()) ArtistResolutionOutcome.EMPTY else ArtistResolutionOutcome(verdicts = upgraded)
        }
        // Already definitively resolved in this session.
        if (knownVerdicts[primaryArtist.key]?.isDefinitive == true) return ArtistResolutionOutcome.EMPTY
        // In offline mode, only local artist keys can be probed; never mark online keys empty offline.
        if (!online && primaryArtist.key.source != "local") return ArtistResolutionOutcome.EMPTY

        val verdicts = linkedMapOf<CatalogKey, ArtistCatalogVerdict>()
        val addedHits = mutableListOf<MusicSearchHit>()
        val existingKeys = hits.mapNotNull { (it as? MusicSearchHit.Catalog)?.entry?.key }.toMutableSet()
        val probedKeys = mutableSetOf<CatalogKey>()
        var probesUsed = 0

        suspend fun probeBounded(key: CatalogKey, timeoutMs: Long): ArtistCatalogProbeResult {
            probedKeys += key
            val source = sourceByName[key.source.lowercase(Locale.ROOT)]
                ?: return ArtistCatalogProbeResult.InvalidPage(key, "Неизвестный источник")
            if (!online && !source.isLocal) {
                return ArtistCatalogProbeResult.TemporarilyUnavailable(key, message = "Офлайн")
            }
            // Cached probes do not consume network probe budget.
            probeCache.get(key)?.let { return it }
            if (probesUsed >= maxTotalProbes) {
                return ArtistCatalogProbeResult.TemporarilyUnavailable(key, message = "Лимит проверок")
            }
            probesUsed++
            return try {
                withTimeout(timeoutMs) {
                    probeSemaphore.withPermit {
                        probeCache.getOrProbe(key) { source.probeArtist(key) }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                ArtistCatalogProbeResult.TemporarilyUnavailable(key, message = "Таймаут проверки")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                classifyArtistProbeFailure(key, error)
            }
        }

        val completed = withTimeoutOrNull(totalBudgetMs) {
            val primaryProbe = probeBounded(primaryArtist.key, primaryProbeTimeoutMs)
            val primaryReference = ArtistIdentityMatcher.buildReference(primaryArtist, query, hits, primaryProbe)
            val primaryHomonymConflict = primaryProbe is ArtistCatalogProbeResult.Available &&
                hasPrimaryHomonymConflict(primaryArtist, primaryProbe, primaryReference, hits)

            if (primaryHomonymConflict) {
                verdicts[primaryArtist.key] = ArtistCatalogVerdict.IDENTITY_MISMATCH
            } else {
                verdicts[primaryArtist.key] = primaryProbe.toVerdict()
            }

            when {
                primaryProbe is ArtistCatalogProbeResult.Available && !primaryHomonymConflict -> {
                    // Top artist already has verified playable tracks and matches search context.
                    return@withTimeoutOrNull
                }
                primaryProbe is ArtistCatalogProbeResult.NetworkError -> {
                    // Do not trigger fallback search storm on network failure.
                    return@withTimeoutOrNull
                }
                primaryProbe is ArtistCatalogProbeResult.TemporarilyUnavailable -> {
                    // Platform might be temporarily unavailable/rate-limited: check only existing
                    // other-platform candidates already present in hits (zero extra search calls).
                    val existingCross = collectExistingCandidates(
                        hits = hits,
                        reference = primaryReference,
                        excludeKey = primaryArtist.key,
                        excludeSameSource = true,
                        online = online,
                        probedKeys = probedKeys,
                        maxCount = 2,
                    )
                    val best = probeAndSelectBestMatch(
                        candidates = existingCross,
                        reference = primaryReference,
                        timeoutMs = fallbackProbeTimeoutMs,
                        verdicts = verdicts,
                        probe = ::probeBounded,
                    )
                    if (best != null) {
                        verdicts[best.key] = ArtistCatalogVerdict.AVAILABLE
                    }
                    return@withTimeoutOrNull
                }
                primaryHomonymConflict ||
                    primaryProbe is ArtistCatalogProbeResult.ConfirmedEmpty ||
                    primaryProbe is ArtistCatalogProbeResult.InvalidPage -> {
                    val reference = if (primaryHomonymConflict) {
                        // Exclude the homonym's own probe tracks/releases from the reference so we
                        // match against the search query's recordings/albums instead.
                        ArtistIdentityMatcher.buildReference(primaryArtist, query, hits, probe = null)
                    } else {
                        primaryReference
                    }

                    // Phase A: reuse existing artist hits already returned by search
                    // (both other platforms and any same-platform duplicate channel with same name).
                    val existingCandidates = collectExistingCandidates(
                        hits = hits,
                        reference = reference,
                        excludeKey = primaryArtist.key,
                        excludeSameSource = false,
                        online = online,
                        probedKeys = probedKeys,
                        maxCount = 3,
                    )
                    val matchedExisting = probeAndSelectBestMatch(
                        candidates = existingCandidates,
                        reference = reference,
                        timeoutMs = fallbackProbeTimeoutMs,
                        verdicts = verdicts,
                        probe = ::probeBounded,
                    )
                    if (matchedExisting != null) {
                        verdicts[matchedExisting.key] = ArtistCatalogVerdict.AVAILABLE
                        return@withTimeoutOrNull
                    }

                    // Phase B: targeted cross-platform search on other supported sources.
                    val fallbackSources = orderedFallbackSources(
                        excludedSource = primaryArtist.key.source,
                        reference = reference,
                        hits = hits,
                        online = online,
                    )
                    if (fallbackSources.isEmpty()) return@withTimeoutOrNull

                    val discovered = supervisorScope {
                        fallbackSources.map { source ->
                            async {
                                val candidates = searchFallbackCandidates(
                                    source = source,
                                    reference = reference,
                                    query = query,
                                    timeoutMs = fallbackSearchTimeoutMs,
                                )
                                candidates.filter { candidate ->
                                    candidate.key !in probedKeys &&
                                        ArtistIdentityMatcher.matchName(reference.names, setOf(candidate.title)) !=
                                        ArtistNameMatchQuality.NONE
                                }.take(maxFallbackPerPlatform)
                            }
                        }.awaitAll().flatten().distinctBy { it.key }
                    }

                    val matchedDiscovered = probeAndSelectBestMatch(
                        candidates = discovered,
                        reference = reference,
                        timeoutMs = fallbackProbeTimeoutMs,
                        verdicts = verdicts,
                        probe = ::probeBounded,
                    )
                    if (matchedDiscovered != null) {
                        verdicts[matchedDiscovered.key] = ArtistCatalogVerdict.AVAILABLE
                        if (matchedDiscovered.key !in existingKeys) {
                            addedHits += MusicSearchHit.Catalog(matchedDiscovered.artist)
                            existingKeys += matchedDiscovered.key
                        }
                    }
                }
            }
        }
        if (completed == null && primaryArtist.key !in verdicts) {
            verdicts[primaryArtist.key] = ArtistCatalogVerdict.UNCERTAIN
        }
        return ArtistResolutionOutcome(verdicts = verdicts, addedHits = addedHits)
    }

    /**
     * Detects when the #1 ranked artist (e.g. chosen by platform tie-break) belongs to a
     * homonym whose catalog completely contradicts all top recordings in the search results.
     * Fires only when zero recordings from the artist's own platform match, >= 2 recordings
     * from other platforms match the artist name, and zero tracks/releases overlap.
     */
    private fun hasPrimaryHomonymConflict(
        primaryArtist: CatalogArtist,
        primaryProbe: ArtistCatalogProbeResult.Available,
        primaryReference: ArtistIdentityReference,
        hits: List<MusicSearchHit>,
    ): Boolean {
        if (primaryProbe.sampleTracks.isEmpty()) return false
        val countsBySource = recordingCountsBySource(hits, primaryReference.names)
        val primarySource = primaryArtist.key.source.lowercase(Locale.ROOT)
        val sameSourceRecordings = countsBySource[primarySource] ?: 0
        if (sameSourceRecordings > 0) return false
        val otherSourceRecordings = countsBySource.entries.sumOf { (source, count) ->
            if (source == primarySource) 0 else count
        }
        if (otherSourceRecordings < 2) return false
        val queryCatalogReference = ArtistIdentityMatcher.buildReference(
            artist = primaryArtist,
            query = primaryReference.primaryName,
            hits = hits,
            probe = null,
        ).copy(crossPlatformRefs = emptySet())
        if (!queryCatalogReference.hasCatalogEvidence) return false
        val assessment = ArtistIdentityMatcher.evaluate(queryCatalogReference, primaryProbe)
        return assessment.homonymConflict
    }

    private fun collectExistingCandidates(
        hits: List<MusicSearchHit>,
        reference: ArtistIdentityReference,
        excludeKey: CatalogKey,
        excludeSameSource: Boolean,
        online: Boolean,
        probedKeys: Set<CatalogKey>,
        maxCount: Int,
    ): List<CatalogArtist> {
        val recordingSourceCounts = recordingCountsBySource(hits, reference.names)
        return hits.asSequence()
            .filterIsInstance<MusicSearchHit.Catalog>()
            .mapNotNull { it.entry as? CatalogArtist }
            .filter { candidate ->
                candidate.key != excludeKey &&
                    candidate.key !in probedKeys &&
                    (!excludeSameSource || !candidate.key.source.equals(excludeKey.source, ignoreCase = true)) &&
                    (online || candidate.key.source == "local") &&
                    sourceByName.containsKey(candidate.key.source.lowercase(Locale.ROOT)) &&
                    ArtistIdentityMatcher.matchName(reference.names, setOf(candidate.title)) != ArtistNameMatchQuality.NONE
            }
            .distinctBy { it.key }
            .sortedWith(
                compareByDescending<CatalogArtist> { !it.key.source.equals(excludeKey.source, ignoreCase = true) }
                    .thenByDescending { recordingSourceCounts[it.key.source.lowercase(Locale.ROOT)] ?: 0 }
                    .thenByDescending { ArtistIdentityMatcher.matchName(reference.names, setOf(it.title)).rank }
                    .thenByDescending { it.verified }
                    .thenBy { it.key.toString() },
            )
            .take(maxCount)
            .toList()
    }

    private fun orderedFallbackSources(
        excludedSource: String,
        reference: ArtistIdentityReference,
        hits: List<MusicSearchHit>,
        online: Boolean,
    ): List<ArtistCatalogSource> {
        val recordingSourceCounts = recordingCountsBySource(hits, reference.names)
        return sources.filter { source ->
            !source.name.equals(excludedSource, ignoreCase = true) && (online || source.isLocal)
        }.sortedWith(
            compareByDescending<ArtistCatalogSource> { recordingSourceCounts[it.name.lowercase(Locale.ROOT)] ?: 0 }
                .thenBy { it.isLocal },
        )
    }

    private fun recordingCountsBySource(hits: List<MusicSearchHit>, names: Set<String>): Map<String, Int> {
        val counts = mutableMapOf<String, Int>()
        for (hit in hits) {
            if (hit !is MusicSearchHit.Recording) continue
            if (hit.externalOnly || hit.cataloguePlayable == false) continue
            if (ArtistIdentityMatcher.creditsMatchAnyName(hit.track.artist, names)) {
                val source = hit.track.source.lowercase(Locale.ROOT)
                counts[source] = (counts[source] ?: 0) + 1
            }
        }
        return counts
    }

    private suspend fun searchFallbackCandidates(
        source: ArtistCatalogSource,
        reference: ArtistIdentityReference,
        query: String,
        timeoutMs: Long,
    ): List<CatalogArtist> {
        suspend fun runSearch(term: String): List<CatalogArtist> = try {
            withTimeout(timeoutMs) { source.searchArtists(term) }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            emptyList()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }

        val primaryResults = runSearch(reference.primaryName)
        if (primaryResults.any { ArtistIdentityMatcher.matchName(reference.names, setOf(it.title)) != ArtistNameMatchQuality.NONE }) {
            return primaryResults
        }
        val altTerm = query.trim()
        if (altTerm.isNotEmpty() && !altTerm.equals(reference.primaryName, ignoreCase = true)) {
            return (primaryResults + runSearch(altTerm)).distinctBy { it.key }
        }
        return primaryResults
    }

    private suspend fun probeAndSelectBestMatch(
        candidates: List<CatalogArtist>,
        reference: ArtistIdentityReference,
        timeoutMs: Long,
        verdicts: MutableMap<CatalogKey, ArtistCatalogVerdict>,
        probe: suspend (CatalogKey, Long) -> ArtistCatalogProbeResult,
    ): ArtistCatalogProbeResult.Available? {
        if (candidates.isEmpty()) return null
        val results = supervisorScope {
            candidates.map { candidate ->
                async { candidate to probe(candidate.key, timeoutMs) }
            }.awaitAll()
        }

        data class VerifiedCandidate(
            val available: ArtistCatalogProbeResult.Available,
            val assessment: ArtistIdentityAssessment,
        )

        val verified = mutableListOf<VerifiedCandidate>()
        for ((candidate, result) in results) {
            when (result) {
                is ArtistCatalogProbeResult.Available -> {
                    val assessment = ArtistIdentityMatcher.evaluate(reference, result)
                    if (assessment.confirmed) {
                        verified += VerifiedCandidate(result, assessment)
                    } else {
                        // Prevent unconfirmed / homonym candidates already present in hits
                        // from hijacking the Best Result once the empty artist is demoted.
                        verdicts[candidate.key] = if (assessment.homonymConflict) {
                            ArtistCatalogVerdict.IDENTITY_MISMATCH
                        } else {
                            ArtistCatalogVerdict.UNCONFIRMED_IDENTITY
                        }
                    }
                }
                is ArtistCatalogProbeResult.ConfirmedEmpty -> {
                    verdicts[candidate.key] = ArtistCatalogVerdict.CONFIRMED_EMPTY
                }
                is ArtistCatalogProbeResult.InvalidPage -> {
                    verdicts[candidate.key] = ArtistCatalogVerdict.INVALID_PAGE
                }
                is ArtistCatalogProbeResult.NetworkError,
                is ArtistCatalogProbeResult.TemporarilyUnavailable,
                -> {
                    verdicts.putIfAbsent(candidate.key, ArtistCatalogVerdict.UNCERTAIN)
                }
            }
        }

        return verified.sortedWith(
            compareByDescending<VerifiedCandidate> { it.assessment.confidence }
                .thenByDescending { it.assessment.crossPlatformIdMatch }
                .thenByDescending { it.assessment.matchedTracks + it.assessment.matchedReleases }
                .thenByDescending { it.available.artist.verified }
                .thenByDescending { it.assessment.nameQuality.rank }
                .thenByDescending { it.available.trackCount.coerceAtMost(50) }
                .thenBy { it.available.key.toString() },
        ).firstOrNull()?.available
    }
}

/**
 * Classifies exceptions thrown during artist catalog probing so that broken/missing
 * pages, temporary provider unavailability, and network errors are never conflated
 * with confirmed-empty artist catalogs.
 */
internal fun classifyArtistProbeFailure(key: CatalogKey, error: Throwable): ArtistCatalogProbeResult {
    if (error is TimeoutCancellationException) {
        return ArtistCatalogProbeResult.TemporarilyUnavailable(key, message = "Таймаут источника")
    }
    if (error is SourceFailure) {
        val code = error.httpCode
        val msg = error.message.orEmpty()
        return when {
            code in setOf(404, 410) -> ArtistCatalogProbeResult.InvalidPage(key, msg)
            msg.contains("не вернул страницу исполнителя", ignoreCase = true) ||
                msg.contains("отсутствует имя исполнителя", ignoreCase = true) ||
                msg.contains("не вернул выбранного исполнителя", ignoreCase = true) ||
                msg.contains("некорректный идентификатор", ignoreCase = true) ||
                msg.contains("отсутствует на устройстве", ignoreCase = true) ->
                ArtistCatalogProbeResult.InvalidPage(key, msg)
            code in setOf(401, 403, 408, 429) || (code != null && code in 500..599) ||
                msg.contains("вовремя", ignoreCase = true) ||
                msg.contains("ограничил", ignoreCase = true) ||
                msg.contains("офлайн", ignoreCase = true) ||
                msg.contains("изменил формат", ignoreCase = true) ->
                ArtistCatalogProbeResult.TemporarilyUnavailable(key, code, msg)
            else -> ArtistCatalogProbeResult.TemporarilyUnavailable(key, code, msg)
        }
    }
    if (error is java.io.IOException) {
        return ArtistCatalogProbeResult.NetworkError(key, error.message.orEmpty())
    }
    return ArtistCatalogProbeResult.TemporarilyUnavailable(key, message = error.message.orEmpty())
}

/** Normalizes a label for consistent artist verdict merging across search batches. */
internal fun mergeArtistVerdicts(
    target: MutableMap<CatalogKey, ArtistCatalogVerdict>,
    incoming: Map<CatalogKey, ArtistCatalogVerdict>,
): Boolean {
    var changed = false
    for ((key, verdict) in incoming) {
        val current = target[key]
        if (current == verdict) continue
        // Never downgrade a definitive verdict to UNCERTAIN.
        if (current != null && current.isDefinitive && !verdict.isDefinitive) continue
        target[key] = verdict
        changed = true
    }
    return changed
}
