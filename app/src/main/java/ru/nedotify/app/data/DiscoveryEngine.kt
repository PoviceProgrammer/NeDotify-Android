package ru.nedotify.app.data

import androidx.room.Embedded
import java.time.LocalDate
import java.util.Locale
import kotlin.math.ln
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

private const val DISCOVERY_CANDIDATES_SELECT = """SELECT t.*,
    COALESCE(SUM(CASE WHEN h.startedAt<=:now AND h.listenedMs>0 THEN h.listenedMs ELSE 0 END),0) AS listenedMs,
    (MAX(t.importedPlayCount, SUM(CASE WHEN h.startedAt<=:now AND h.id LIKE 'desktop:%' THEN 1 ELSE 0 END)) +
        SUM(CASE WHEN h.startedAt<=:now AND h.id NOT LIKE 'desktop:%' AND h.listenedMs>0 THEN 1 ELSE 0 END)) AS playCount,
    MAX(t.importedLastPlayed, MAX(CASE WHEN h.startedAt<=:now AND h.listenedMs>0 THEN h.startedAt ELSE 0 END)) AS lastPlayed,
    EXISTS(SELECT 1 FROM offline_downloads d WHERE d.trackId=t.id AND d.state='complete') AS downloaded
    FROM tracks t LEFT JOIN history h ON h.trackId=t.id"""
private const val DISCOVERY_CANDIDATES_ORDER = " GROUP BY t.id ORDER BY t.favorite DESC, t.addedAt DESC, t.id"
const val DISCOVERY_CANDIDATES_SQL = DISCOVERY_CANDIDATES_SELECT + DISCOVERY_CANDIDATES_ORDER
internal const val FLOW_DISCOVERY_CANDIDATES_SQL = """
    WITH priority AS (
        SELECT id FROM tracks ORDER BY favorite DESC, addedAt DESC, id LIMIT 4000
    ), sample AS (
        SELECT id FROM tracks WHERE id NOT IN (SELECT id FROM priority) ORDER BY RANDOM() LIMIT 1000
    )
    """ + DISCOVERY_CANDIDATES_SELECT +
    " WHERE t.id IN (SELECT id FROM priority UNION ALL SELECT id FROM sample)" + DISCOVERY_CANDIDATES_ORDER

data class DiscoveryCandidate(
    @Embedded val track: Track,
    val listenedMs: Long = 0,
    val playCount: Int = 0,
    val lastPlayed: Long = 0,
    val downloaded: Boolean = false,
)

/** Deterministic personal mix from measured history, favorites and new additions, with artist diversity. */
object DiscoveryRanking {
    fun select(candidates: List<DiscoveryCandidate>, excluding: Set<String>, limit: Int, now: Long, offline: Boolean): List<Track> {
        if (limit <= 0) return emptyList()
        fun artist(track: Track): String = artistKey(track.artist)
        val taste = candidates.filter { it.listenedMs > 0 || it.track.favorite }.groupBy { artist(it.track) }
            .mapValues { (_, rows) -> rows.sumOf { it.listenedMs.coerceAtLeast(0).toDouble() / 60_000 } + rows.count { it.track.favorite } * 4.0 }
        data class Scored(val track: Track, val artist: String, val score: Double)
        val pool = candidates.distinctBy { it.track.id }.filter { row ->
            row.track.id !in excluding && (row.track.localUri.isNotBlank() || row.downloaded ||
                (!offline && row.track.source in playableRemoteTrackSources))
        }.map { row ->
            val name = artist(row.track)
            val affinity = if (name.isBlank() || name == "неизвестный исполнитель") 0.0 else ln(1 + (taste[name] ?: 0.0)) * 8
            val recentPenalty = if (row.lastPlayed > 0 && row.lastPlayed <= now && now - row.lastPlayed < 86_400_000L) 24 else 0
            val fresh = if (row.track.addedAt <= now && now - row.track.addedAt in 0..604_800_000L) 5 else 0
            Scored(row.track, name, (if (row.track.favorite) 38 else 0) + affinity +
                (if (row.listenedMs <= 0) 18.0 else ln(1 + row.playCount.coerceAtLeast(0).toDouble()) * 3) + fresh - recentPenalty)
        }.toMutableList()
        val selected = mutableListOf<Track>()
        val artistCounts = mutableMapOf<String, Int>()
        repeat(limit.coerceAtMost(50).coerceAtMost(pool.size)) {
            val next = pool.maxWithOrNull(compareBy<Scored> { it.score - (artistCounts[it.artist] ?: 0) * 22 }
                .thenByDescending { it.track.id }) ?: return selected
            pool.remove(next); selected += next.track
            artistCounts[next.artist] = (artistCounts[next.artist] ?: 0) + 1
        }
        return selected
    }
}

class DiscoveryEngine internal constructor(
    private val loadCandidates: suspend (Long) -> List<DiscoveryCandidate>,
    private val loadBoundedCandidates: suspend (Long) -> List<DiscoveryCandidate> = loadCandidates,
    private val isOffline: suspend () -> Boolean,
    private val gateway: RiffDiscoveryGateway,
    private val clockNow: () -> Long = System::currentTimeMillis,
    private val todayKey: () -> String = { LocalDate.now().toString() },
    private val favoriteArtists: suspend () -> List<String> = { emptyList() },
) {
    constructor(repository: LibraryRepository) : this(
        loadCandidates = { now -> repository.dao.allDiscoveryCandidates(now) },
        loadBoundedCandidates = { now -> repository.dao.discoveryCandidates(now) },
        isOffline = { repository.preferences.appearance.first().offline },
        gateway = RepositoryDiscoveryGateway(repository),
        favoriteArtists = { repository.preferences.favoriteArtists.first() },
    )

    private val riff = RiffDiscoveryEngine(gateway)
    private val homeCacheLock = Mutex()
    private val smartCacheLock = Mutex()
    private var cachedHomeKey: String? = null
    private var cachedHomeState: DiscoveryState? = null
    private val smartOnlineCache = LinkedHashMap<String, List<DiscoveryCandidate>>(16, 0.75f, true)
    private val starterLock = Mutex()
    private var starterCache: Triple<String, List<String>, List<Track>>? = null

    /** The wizard and Home share this cache, including a request still in progress. */
    internal suspend fun warmStarterRecommendations(artists: List<String>) {
        if (artists.isNotEmpty() && !isOffline()) starterTracks(artists)
    }

    private suspend fun starterTracks(artists: List<String>, forceRefresh: Boolean = false): List<Track> =
        starterLock.withLock {
            val today = todayKey()
            val names = normalizeFavoriteArtists(artists)
            if (!forceRefresh) starterCache?.let { (day, cached, tracks) ->
                if (day == today && cached == names) return@withLock tracks
            }
            val slots = Semaphore(6)
            val groups = coroutineScope {
                names.take(8).map { artist ->
                    async {
                        val expected = RiffTrackIdentity.normalizedPrimaryArtist(artist)
                        listOf("youtube", "soundcloud").map { source ->
                            async {
                                slots.withPermit {
                                    val rows = try { withTimeoutOrNull(6_000) { gateway.search(source, artist) }.orEmpty() }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { emptyList() }
                                    rows.filter { track ->
                                        track.source == source && expected.isNotBlank() &&
                                            RiffTrackIdentity.normalizedPrimaryArtist(track.artist) == expected &&
                                            !RiffTrackIdentity.isSpamOrUnofficial(track.title, track.durationMs, track.artist)
                                    }.take(6)
                                }
                            }
                        }.awaitAll().flatten().distinctBy { RiffTrackIdentity.normalizedKey(it.artist, it.title) }
                    }
                }.awaitAll()
            }
            val tracks = (0 until 8).flatMap { rank -> groups.mapNotNull { it.getOrNull(rank) } }
                .distinctBy { it.id }.take(24)
            if (tracks.isNotEmpty()) starterCache = Triple(today, names, tracks)
            tracks
        }

    /** Never resolves playback URLs. The caller owns the queue and supplies played/skipped IDs. */
    suspend fun selectFlow(excluding: Set<String>, limit: Int): List<Track> = withContext(Dispatchers.IO) {
        val now = clockNow()
        val offline = isOffline()
        val candidates = loadBoundedCandidates(now)
        val local = DiscoveryRanking.select(candidates, excluding, limit, now, offline)
        if (local.isNotEmpty() || offline || limit <= 0) return@withContext local
        val artists = favoriteArtists()
        if (artists.isEmpty()) return@withContext local
        val known = KnownRecordings(candidates)
        starterTracks(artists).filterNot { it.id in excluding || known.contains(it) }.take(limit)
    }

    /**
     * Port of Riff's "For you" + Daily Mixes pipeline:
     * builds a weighted taste profile, excludes already-heard tracks and variants,
     * discovers fresh tracks across providers, and organizes up to 5 non-overlapping Daily Mixes.
     */
    suspend fun recommendations(forceRefresh: Boolean = false): DiscoveryState = withContext(Dispatchers.IO) {
        val now = clockNow()
        val offline = isOffline()
        val candidates = loadCandidates(now)
        val known = KnownRecordings(candidates)
        fun localDiscoveries(): List<Track> {
            val excluded = candidates.asSequence().map { it.track }.filter(known::contains).map { it.id }.toSet()
            return DiscoveryRanking.select(candidates, excluded, 20, now, offline)
        }
        if (offline) {
            val local = localDiscoveries()
            return@withContext DiscoveryState(
                tracks = local,
                description = if (local.isEmpty()) "Офлайн сейчас нет непрослушанных треков." else "Непрослушанные треки, доступные офлайн",
            )
        }
        val artists = favoriteArtists()
        val measured = riff.computeTasteProfile(candidates, now, maxSeeds = 40)
        val profile = measured.copy(topArtists = (measured.topArtists + artists).distinctBy(::artistKey))
        if (profile.seeds.isEmpty() && artists.isEmpty()) {
            return@withContext DiscoveryState(
                tracks = localDiscoveries(),
                description = "Добавьте музыку и отмечайте любимые треки — подборка станет точнее",
            )
        }
        val dayKey = todayKey()
        val cacheKey = "$dayKey|${candidates.size}|${profile.seeds.firstOrNull()?.trackId.orEmpty()}|${artists.joinToString("\n")}"
        if (!forceRefresh) {
            homeCacheLock.withLock {
                if (cachedHomeKey == cacheKey) cachedHomeState?.let { cached ->
                    if (cached.tracks.none(known::contains) && cached.dailyMixes.none { mix -> mix.tracks.any(known::contains) })
                        return@withContext cached
                }
            }
        }

        if (profile.seeds.isEmpty()) {
            val starter = starterTracks(artists, forceRefresh).filterNot(known::contains).take(16)
            val local = if (starter.isEmpty()) localDiscoveries() else emptyList()
            return@withContext DiscoveryState(
                tracks = starter.ifEmpty { local },
                description = if (starter.isNotEmpty()) "Треки выбранных артистов" else "",
                error = if (starter.isEmpty() && local.isEmpty()) "Не удалось загрузить треки выбранных артистов. Попробуйте обновить подборку." else null,
            )
        }
        val chosenWaveSeeds = riff.pickWeightedSeeds(profile.seeds, 4)
        val discovered = try {
            riff.recommendVibeTracks(candidates, profile, chosenWaveSeeds, limit = 16)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }

        if (discovered.isEmpty()) {
            val local = localDiscoveries()
            val fallback = DiscoveryState(
                tracks = local,
                error = if (local.isEmpty()) "Не удалось обновить подборку из сети. Проверьте подключение." else null,
                description = if (local.isNotEmpty()) "Непрослушанные треки из вашей коллекции" else "",
            )
            return@withContext fallback
        }

        val wave = discovered
        val mixes = try {
            riff.generateDailyMixes(candidates, profile, wave, dayKey)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }

        val state = DiscoveryState(
            tracks = wave,
            description = "Новые треки и миксы дня на основе вашего вкуса",
            dailyMixes = mixes,
        )
        homeCacheLock.withLock {
            cachedHomeKey = cacheKey
            cachedHomeState = state
        }
        state
    }

    /** Combine library candidates with new online discoveries matching [rules], avoiding heard duplicates. */
    suspend fun smartCandidates(
        rules: SmartRules,
        localCandidates: List<DiscoveryCandidate>,
        evaluatedAt: Long,
        refreshNonce: Int = 0,
    ): List<DiscoveryCandidate> = withContext(Dispatchers.IO) {
        val offline = isOffline()
        if (offline || !rules.supportsOnlineDiscovery()) return@withContext localCandidates
        val key = "${rules.encode()}|$refreshNonce"
        val cachedAdditions = smartCacheLock.withLock { smartOnlineCache[key] }
        if (cachedAdditions != null) {
            val existingIds = localCandidates.mapTo(HashSet()) { it.track.id }
            val heardTracks = localCandidates.filter { it.playCount > 0 || it.listenedMs > 0 || it.track.favorite }.map { it.track }
            val heardKeys = heardTracks.mapNotNullTo(HashSet()) {
                RiffTrackIdentity.normalizedKey(it.artist, it.title).takeIf { k -> k != "::" }
            }
            val filtered = cachedAdditions.filter { row ->
                val t = row.track
                t.id !in existingIds &&
                    RiffTrackIdentity.normalizedKey(t.artist, t.title) !in heardKeys &&
                    heardTracks.none { RiffTrackIdentity.isDuplicateOrVariant(it, t) }
            }
            return@withContext localCandidates + filtered
        }
        val combined = riff.expandSmartCandidates(rules, localCandidates, evaluatedAt, offline = false)
        val additions = combined.drop(localCandidates.size)
        if (additions.isNotEmpty()) {
            smartCacheLock.withLock {
                smartOnlineCache[key] = additions
                while (smartOnlineCache.size > 24) smartOnlineCache.remove(smartOnlineCache.keys.first())
            }
        }
        combined
    }
}

/** Match a played or saved recording across provider aliases and known variants. */
internal class KnownRecordings(candidates: List<DiscoveryCandidate>) {
    private val tracks = candidates.asSequence().filter {
        it.track.favorite || it.listenedMs > 0 || it.playCount > 0 || it.lastPlayed > 0
    }.map { it.track }.toList()
    private val ids = tracks.mapTo(HashSet()) { it.id }
    private val sourceIds = tracks.mapNotNullTo(HashSet(), ::providerIdentity)
    private val keys = tracks.mapTo(HashSet()) { RiffTrackIdentity.normalizedKey(it.artist, it.title) }
    private val byArtist = tracks.groupBy { RiffTrackIdentity.normalizedPrimaryArtist(it.artist) }

    fun contains(track: Track): Boolean = track.id in ids || providerIdentity(track) in sourceIds ||
        RiffTrackIdentity.normalizedKey(track.artist, track.title) in keys ||
        byArtist[RiffTrackIdentity.normalizedPrimaryArtist(track.artist)].orEmpty().any {
            RiffTrackIdentity.isDuplicateOrVariant(it, track)
        }

    private fun providerIdentity(track: Track) = track.sourceId.takeIf { it.isNotBlank() && track.source != "local" }
        ?.let { track.source to it }
}

internal fun artistKey(value: String): String =
    value.trim().lowercase(Locale.ROOT).replace('ё', 'е').replace(Regex("\\s+"), " ")
