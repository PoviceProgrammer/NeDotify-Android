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

// A seek changes playhead position only. The history clock records actual time played.
internal const val MEANINGFUL_LISTEN_DURATION_SQL = """h.listenedMs>=CASE
    WHEN t.durationMs>0 THEN MIN(30000, MAX(3000, t.durationMs/2)) ELSE 30000 END"""
private const val MEANINGFUL_LISTEN = "h.startedAt<=:now AND " + MEANINGFUL_LISTEN_DURATION_SQL
private const val DISCOVERY_CANDIDATES_SELECT = """SELECT t.*,
    COALESCE(SUM(CASE WHEN h.startedAt<=:now AND h.listenedMs>0 THEN h.listenedMs ELSE 0 END),0) AS listenedMs,
    (MAX(t.importedPlayCount, SUM(CASE WHEN h.startedAt<=:now AND h.id LIKE 'desktop:%' THEN 1 ELSE 0 END)) +
        SUM(CASE WHEN h.startedAt<=:now AND h.id NOT LIKE 'desktop:%' AND h.listenedMs>0 THEN 1 ELSE 0 END)) AS playCount,
    MAX(t.importedLastPlayed, MAX(CASE WHEN h.startedAt<=:now AND h.listenedMs>0 THEN h.startedAt ELSE 0 END)) AS lastPlayed,
    EXISTS(SELECT 1 FROM offline_downloads d WHERE d.trackId=t.id AND d.state='complete') AS downloaded,
    COUNT(CASE WHEN """ + MEANINGFUL_LISTEN + """ THEN 1 END) AS meaningfulPlays,
    COUNT(DISTINCT CASE WHEN """ + MEANINGFUL_LISTEN + """ THEN date(h.startedAt/1000,'unixepoch','localtime') END) AS listeningDays,
    COUNT(CASE WHEN """ + MEANINGFUL_LISTEN + """ AND h.startedAt>=:now-604800000 THEN 1 END) AS recentMeaningfulPlays,
    MAX(CASE WHEN """ + MEANINGFUL_LISTEN + """ THEN h.startedAt ELSE 0 END) AS lastMeaningfulPlay,
    COUNT(CASE WHEN """ + MEANINGFUL_LISTEN + """ AND h.selectedByUser=1 THEN 1 END) -
        CASE WHEN MIN(CASE WHEN """ + MEANINGFUL_LISTEN + """ THEN h.startedAt END) =
            MIN(CASE WHEN """ + MEANINGFUL_LISTEN + """ AND h.selectedByUser=1 THEN h.startedAt END)
            THEN 1 ELSE 0 END AS manualReplays,
    COUNT(CASE WHEN h.earlySkip=1 AND h.startedAt BETWEEN :now-2592000000 AND :now
        AND NOT (""" + MEANINGFUL_LISTEN + """) THEN 1 END) AS recentEarlySkips,
    EXISTS(SELECT 1 FROM playlist_tracks pt WHERE pt.trackId=t.id AND pt.savedByUser=1) AS playlistSaved,
    EXISTS(SELECT 1 FROM playlist_tracks pt WHERE pt.trackId=t.id) AS playlistLinked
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
    val meaningfulPlays: Int = 0,
    val listeningDays: Int = 0,
    val recentMeaningfulPlays: Int = 0,
    val lastMeaningfulPlay: Long = 0,
    val manualReplays: Int = 0,
    val recentEarlySkips: Int = 0,
    val playlistSaved: Boolean = false,
    val playlistLinked: Boolean = false,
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
    private val shelfCache: HomeShelfCache? = null,
    private val hasTaste: suspend () -> Boolean? = { null },
) {
    constructor(repository: LibraryRepository) : this(
        loadCandidates = { now -> repository.dao.allDiscoveryCandidates(now) },
        loadBoundedCandidates = { now -> repository.dao.discoveryCandidates(now) },
        isOffline = { repository.preferences.appearance.first().offline },
        gateway = RepositoryDiscoveryGateway(repository),
        favoriteArtists = { repository.preferences.favoriteArtists.first() },
        shelfCache = HomeShelfCache(java.io.File(repository.context.cacheDir, "home-recommendations-v1.json")),
        hasTaste = { repository.dao.observeHomeTasteAvailable().first() },
    )

    private val riff = RiffDiscoveryEngine(gateway)
    private val homeCacheLock = Mutex()
    private val smartCacheLock = Mutex()
    private var shelf: HomeShelf? = null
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
                        }.awaitAll().flatten()
                    }
                }.awaitAll()
            }
            val seen = HomeRecordingIndex()
            val tracks = (0 until 12).flatMap { rank -> groups.mapNotNull { it.getOrNull(rank) } }
                .filter(seen::add).take(24)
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

    internal suspend fun cachedRecommendations(): DiscoveryState? = withContext(Dispatchers.IO) {
        homeCacheLock.withLock { readShelf()?.state }
    }

    private fun readShelf(): HomeShelf? = shelf ?: shelfCache?.read()?.also { shelf = it }

    suspend fun recommendations(forceRefresh: Boolean = false): DiscoveryState = withContext(Dispatchers.IO) {
        homeCacheLock.withLock {
            val previous = readShelf()
            val offline = isOffline()
            if (offline && previous != null) return@withLock previous.state.copy(
                description = "Сохранённая подборка. Для треков без загрузки нужен интернет.",
            )
            val day = todayKey()
            val artists = favoriteArtists()
            if (!offline && !forceRefresh && previous?.day == day && previous.artistSettings == artists) {
                val tasteAvailable = hasTaste()
                if (tasteAvailable == null || tasteAvailable == (previous.state.basis == RecommendationBasis.LISTENING))
                    return@withLock previous.state
            }

            val now = clockNow()
            val rows = loadCandidates(now)
            val heard = rows.filter { it.track.favorite || it.meaningfulPlays > 0 || it.track.importedPlayCount > 0 }.map { it.track }
            val skipped = rows.filter { it.recentEarlySkips >= 2 }.map { it.track }
            fun local(): DiscoveryState {
                val excluded = HomeRecordingIndex(heard + skipped)
                val eligible = rows.filterNot { excluded.contains(it.track) }
                val tracks = DiscoveryRanking.select(eligible, emptySet(), 40, now, offline).filter { track ->
                    excluded.add(track)
                }.take(20)
                return DiscoveryState(tracks, basis = RecommendationBasis.LIBRARY, description = when {
                    tracks.isNotEmpty() -> "Непрослушанные треки"
                    offline -> "Пока нет сохранённой подборки. Добавьте музыку для офлайн-прослушивания."
                    else -> "Найдите музыку или попробуйте обновить подборку позже."
                }, error = if (tracks.isEmpty() && !offline) "Не удалось загрузить рекомендации" else null)
            }
            if (offline) return@withLock local()

            val blocked = heard + rows.filter { it.playlistLinked || it.downloaded || it.track.localUri.isNotBlank() }.map { it.track }
            val shown = previous?.state?.tracks.orEmpty()
            val earlier = previous?.earlierWave.orEmpty()
            val edition = previous?.let { it.edition + 1 } ?: 0L
            val profile = homeTaste(rows, now)
            val seeds = profile.seeds
            val state = if (seeds.isEmpty() && artists.isEmpty()) {
                val deezer = homeSourceCall { gateway.popular() }
                val chart = deezer.ifEmpty { homeSourceCall { gateway.appleChart() } }
                val origin = RiffTasteSeed("chart", "", "", "", "", 1.0, false)
                val ranked = HomeRanking.select(chart.mapIndexed { i, t -> HomeCandidate(t, origin, i, HomeRelation.RADIO) },
                    blocked, shown, skipped, earlierShown = earlier)
                DiscoveryState(ranked, basis = RecommendationBasis.CHART, description =
                    if (deezer.isEmpty()) "Треки из чарта iTunes (США)" else "Треки из чарта Deezer")
            } else {
                val starters = if (seeds.isEmpty()) starterTracks(artists, forceRefresh) else emptyList()
                val represented = seeds.take(4).mapTo(HashSet()) { artistKey(it.artist) }
                val chosen = artists.filter { artistKey(it) !in represented }.take(if (seeds.isEmpty()) 6 else 2).map { name ->
                    val anchor = starters.firstOrNull { it.sourceId.isNotBlank() &&
                        RiffTrackIdentity.normalizedPrimaryArtist(it.artist) == RiffTrackIdentity.normalizedPrimaryArtist(name) }
                    RiffTasteSeed(anchor?.id ?: "artist:$name", anchor?.title.orEmpty(), name, anchor?.source.orEmpty(),
                        anchor?.sourceId.orEmpty(), weight = 2.5, favorite = true, durationMs = anchor?.durationMs ?: 0)
                }
                val anchors = homeAnchors(seeds, chosen, edition)
                personalizedShelf(anchors, starters, blocked, skipped, shown, earlier, day, seeds.isEmpty())
            }
            if (state.tracks.isEmpty()) return@withLock previous?.state?.copy(
                error = "Не удалось обновить подборку. Показана сохранённая версия.",
            ) ?: local()
            val next = HomeShelf(day, artists, state, earlierWave = shown, edition = edition)
            shelf = next
            try { shelfCache?.write(next) } catch (_: java.io.IOException) { /* Memory still holds the successful shelf. */ }
            state
        }
    }

    private suspend fun personalizedShelf(
        seeds: List<RiffTasteSeed>, starters: List<Track>, blocked: List<Track>, skipped: List<Track>,
        shown: List<Track>, earlier: List<Track>, day: String, chosenArtistsOnly: Boolean,
    ): DiscoveryState {
        val known = HomeRecordingIndex(blocked)
        val rejected = HomeRecordingIndex(skipped)
        val pool = collectHomeCandidates(gateway, seeds).filterNot { known.contains(it.track) }.toMutableList()
        val origins = seeds.distinctBy { artistKey(it.artist) }
        val basis = if (chosenArtistsOnly) RecommendationBasis.CHOSEN_ARTISTS else RecommendationBasis.LISTENING
        val description = if (chosenArtistsOnly) "По выбранным артистам" else "По вашим прослушиваниям и сохранённой музыке"
        if (chosenArtistsOnly && pool.isEmpty() && starters.isNotEmpty()) {
            val recent = HomeRecordingIndex(shown)
            return DiscoveryState(starters.filterNot { known.contains(it) || rejected.contains(it) }
                .sortedBy(recent::contains).take(20), description = description, basis = basis)
        }
        // Keep verified artist results as a fallback for an interest whose radio returned very little.
        val sparse = origins.filter { seed ->
            pool.asSequence().filter { artistKey(it.seed.artist) == artistKey(seed.artist) && !rejected.contains(it.track) }
                .map { it.track.id }.distinct().take(3).count() < 3
        }
        val artistHits = when {
            starters.isNotEmpty() || chosenArtistsOnly -> starters
            sparse.isEmpty() -> emptyList()
            else -> starterTracks(sparse.map { it.artist })
        }
        val byArtist = origins.associateBy { RiffTrackIdentity.normalizedPrimaryArtist(it.artist) }
        artistHits.filterNot(known::contains).forEachIndexed { index, track ->
            byArtist[RiffTrackIdentity.normalizedPrimaryArtist(track.artist)]?.let { seed ->
                pool += HomeCandidate(track, seed, index, HomeRelation.ARTIST)
            }
        }
        val wave = HomeRanking.select(pool, emptyList(), shown, skipped, earlierShown = earlier)
        val used = ArrayList(wave)
        val mixes = mutableListOf<DailyMix>()
        fun addMix(candidates: List<HomeCandidate>, artists: List<String>) {
            val tracks = HomeRanking.select(candidates, used, shown, skipped, limit = 16)
            if (tracks.size < 3) return
            used += tracks
            val index = mixes.size + 1
            mixes += DailyMix("daily-mix-$day-$index", "Микс дня $index", riff.formatMixArtistSubtitle(tracks, artists),
                artists, tracks, mixCovers(tracks))
        }
        for (origin in origins.take(5)) {
            addMix(pool.filter { artistKey(it.seed.artist) == artistKey(origin.artist) }, listOf(origin.artist))
        }
        if (mixes.isEmpty() && origins.size > 1) addMix(pool, origins.map { it.artist })
        return DiscoveryState(wave, description = description, basis = basis, dailyMixes = mixes)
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
