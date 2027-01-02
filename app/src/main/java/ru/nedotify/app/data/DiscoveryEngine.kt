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
    fun select(
        candidates: List<DiscoveryCandidate>,
        excluding: Set<String>,
        limit: Int,
        now: Long,
        offline: Boolean,
        artistFrequencies: Map<String, ArtistTasteFrequency> = emptyMap(),
        unavailableIds: Set<String> = emptySet(),
    ): List<Track> {
        if (limit <= 0) return emptyList()
        fun artist(track: Track): String = artistKey(track.artist)
        val taste = candidates.filter { it.listenedMs > 0 || it.track.favorite }.groupBy { artist(it.track) }
            .mapValues { (_, rows) -> rows.sumOf { it.listenedMs.coerceAtLeast(0).toDouble() / 60_000 } + rows.count { it.track.favorite } * 4.0 }
        data class Scored(val track: Track, val artist: String, val score: Double)
        val pool = candidates.distinctBy { it.track.id }.filter { row ->
            val waveKey = HomeRecordingIdentity.artistKey(row.track)
            artistFrequencies[waveKey] != ArtistTasteFrequency.NEVER &&
                row.track.id !in excluding &&
                row.track.id !in unavailableIds &&
                (row.track.localUri.isNotBlank() || row.downloaded ||
                (!offline && row.track.source in playableRemoteTrackSources))
        }.map { row ->
            val name = artist(row.track)
            val waveKey = HomeRecordingIdentity.artistKey(row.track)
            val frequencyBonus = when (artistFrequencies[waveKey]) {
                ArtistTasteFrequency.MORE -> 16.0
                ArtistTasteFrequency.LESS -> -18.0
                else -> 0.0
            }
            val affinity = if (name.isBlank() || name == "неизвестный исполнитель") 0.0 else ln(1 + (taste[name] ?: 0.0)) * 8
            val recentPenalty = if (row.lastPlayed > 0 && row.lastPlayed <= now && now - row.lastPlayed < 86_400_000L) 24 else 0
            val fresh = if (row.track.addedAt <= now && now - row.track.addedAt in 0..604_800_000L) 5 else 0
            Scored(row.track, name, (if (row.track.favorite) 38 else 0) + affinity + frequencyBonus +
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
    private val artistFrequencies: suspend () -> Map<String, ArtistTasteFrequency> = { emptyMap() },
    private val isTrackUnavailable: (String) -> Boolean = { false },
) {
    constructor(repository: LibraryRepository) : this(
        loadCandidates = { now -> repository.dao.allDiscoveryCandidates(now) },
        loadBoundedCandidates = { now -> repository.dao.discoveryCandidates(now) },
        isOffline = { repository.preferences.appearance.first().offline },
        gateway = RepositoryDiscoveryGateway(repository, repository.searchProviderBudget),
        favoriteArtists = { repository.preferences.favoriteArtists.first() },
        shelfCache = HomeShelfCache(java.io.File(repository.context.cacheDir, "home-recommendations-v1.json")),
        hasTaste = { repository.dao.observeHomeTasteAvailable().first() },
        artistFrequencies = { repository.preferences.tasteArtistFrequencies.first() },
        isTrackUnavailable = repository.availability::isKnownUnavailable,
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
        val candidates = loadBoundedCandidates(now).filterNot { isTrackUnavailable(it.track.id) }
        val frequencies = artistFrequencies()
        val local = DiscoveryRanking.select(candidates, excluding, limit, now, offline, frequencies)
        if (local.isNotEmpty() || offline || limit <= 0) return@withContext local
        val artists = favoriteArtists()
        if (artists.isEmpty()) return@withContext local
        val known = KnownRecordings(candidates)
        starterTracks(artists).filterNot { it.id in excluding || known.contains(it) || isTrackUnavailable(it.id) }.take(limit)
    }

    internal suspend fun cachedRecommendations(): DiscoveryState? = withContext(Dispatchers.IO) {
        homeCacheLock.withLock { readShelf()?.state?.withoutUnavailable() }
    }

    private fun DiscoveryState.withoutUnavailable(): DiscoveryState = copy(
        tracks = tracks.filterNot { isTrackUnavailable(it.id) },
        discoveries = discoveries.filterNot { it.track != null && isTrackUnavailable(it.track.id) },
        dailyMixes = dailyMixes.map { mix ->
            val available = mix.tracks.filterNot { isTrackUnavailable(it.id) }
            if (available.size == mix.tracks.size || available.isEmpty()) mix else mix.copy(tracks = available)
        },
        forYouCollections = forYouCollections.map { col ->
            val available = col.tracks.filterNot { isTrackUnavailable(it.id) }
            if (available.size == col.tracks.size || available.isEmpty()) col else col.copy(tracks = available)
        },
    )

    private fun readShelf(): HomeShelf? = shelf ?: shelfCache?.read()?.also { shelf = it }

    suspend fun recommendations(forceRefresh: Boolean = false): DiscoveryState = withContext(Dispatchers.IO) {
        homeCacheLock.withLock {
            val previous = readShelf()
            val offline = isOffline()
            if (offline && previous != null) return@withLock previous.state.withoutUnavailable().copy(
                description = "Сохранённая подборка. Для треков без загрузки нужен интернет.",
            )
            val day = todayKey()
            val artists = favoriteArtists()
            if (!offline && !forceRefresh && previous?.day == day && previous.artistSettings == artists) {
                val tasteAvailable = hasTaste()
                if (tasteAvailable == null || tasteAvailable == (previous.state.basis == RecommendationBasis.LISTENING))
                    return@withLock previous.state.withoutUnavailable()
            }

            val now = clockNow()
            val rows = loadCandidates(now)
            val frequencies = artistFrequencies()
            val heard = rows.filter { it.track.favorite || it.meaningfulPlays > 0 || it.track.importedPlayCount > 0 }.map { it.track }
            val recentPlayed = rows.filter { it.lastPlayed > 0L || it.listenedMs > 0L || it.playCount > 0 }.map { it.track }
            val recentPlayedIndex = HomeRecordingIndex(recentPlayed)
            val skipped = rows.filter { it.recentEarlySkips >= 2 }.map { it.track }
            val hasData = heard.isNotEmpty() || artists.isNotEmpty() || rows.any { it.playlistLinked }
            fun local(): DiscoveryState {
                val excluded = HomeRecordingIndex(heard + skipped)
                val eligible = rows.filterNot { excluded.contains(it.track) || isTrackUnavailable(it.track.id) }
                val tracks = DiscoveryRanking.select(eligible, emptySet(), 40, now, offline, frequencies).filter { track ->
                    excluded.add(track)
                }.take(20)
                val localCollections = if (tracks.isEmpty()) emptyList() else {
                    val covers = tracks.map { it.coverUrl }.filter(String::isNotBlank).distinct()
                    listOf(
                        HomeCollection(
                            id = "local-taste-pick",
                            title = if (hasData) "Из вашей коллекции" else "Музыка на устройстве",
                            subtitle = if (tracks.size >= 3) "Непрослушанные треки" else "Доступно офлайн",
                            coverUrl = covers.firstOrNull().orEmpty(),
                            secondaryCoverUrl = covers.drop(1).firstOrNull().orEmpty(),
                            tracks = tracks.take(12),
                            kind = HomeCollectionKind.TASTE_PICK,
                        ),
                    )
                }
                val usedInLocalCollections = HomeRecordingIndex(localCollections.flatMap { it.tracks })
                val localDiscoveries = eligible.asSequence()
                    .filter { row ->
                        val waveKey = HomeRecordingIdentity.artistKey(row.track)
                        frequencies[waveKey] != ArtistTasteFrequency.NEVER &&
                            row.lastPlayed <= 0L && row.listenedMs <= 0L && row.playCount <= 0 &&
                            (row.track.localUri.isNotBlank() || row.downloaded ||
                                (!offline && row.track.source in playableRemoteTrackSources))
                    }
                    .map { it.track }
                    .filterNot { usedInLocalCollections.contains(it) || recentPlayedIndex.contains(it) }
                    .take(12)
                    .map { tr ->
                        HomeDiscoveryItem(
                            id = "local-disc:${tr.id}",
                            title = tr.title,
                            subtitle = tr.artist,
                            coverUrl = tr.coverUrl,
                            track = tr,
                            tracks = listOf(tr),
                            isNewArtist = false,
                        )
                    }.toList()
                return DiscoveryState(
                    tracks = tracks,
                    basis = RecommendationBasis.LIBRARY,
                    description = when {
                        tracks.isNotEmpty() -> "Непрослушанные треки"
                        offline -> "Пока нет сохранённой подборки. Добавьте музыку для офлайн-прослушивания."
                        else -> "Найдите музыку или попробуйте обновить подборку позже."
                    },
                    error = if (tracks.isEmpty() && !offline) "Не удалось загрузить рекомендации" else null,
                    forYouCollections = localCollections,
                    discoveries = localDiscoveries,
                    isColdStart = !hasData,
                    hasPersonalizationData = hasData,
                )
            }
            if (offline) return@withLock local()

            val blocked = heard + rows.filter { it.playlistLinked || it.downloaded || it.track.localUri.isNotBlank() }.map { it.track }
            val shown = previous?.state?.tracks.orEmpty()
            val earlier = previous?.earlierWave.orEmpty()
            val edition = previous?.let { it.edition + 1 } ?: 0L
            val profile = homeTaste(rows, now, frequencies)
            val seeds = profile.seeds
            val knownArtistKeys = (heard.map { HomeRecordingIdentity.artistKey(it) } +
                artists.map { HomeRecordingIdentity.artistKey(it) }).filter { it.isNotBlank() }.toSet()
            val state = if (seeds.isEmpty() && artists.isEmpty()) {
                val deezer = homeSourceCall { gateway.popular() }
                val chart = deezer.ifEmpty { homeSourceCall { gateway.appleChart() } }
                val origin = RiffTasteSeed("chart", "", "", "", "", 1.0, false)
                val ranked = HomeRanking.select(chart.filterNot { isTrackUnavailable(it.id) }.mapIndexed { i, t -> HomeCandidate(t, origin, i, HomeRelation.RADIO) },
                    blocked, shown, skipped, earlierShown = earlier)
                val chartPickTracks = ranked.take(10)
                val chartCovers = chartPickTracks.map { it.coverUrl }.filter(String::isNotBlank).distinct()
                val coldCollections = if (chartPickTracks.size < 3) emptyList() else listOf(
                    HomeCollection(
                        id = "cold-chart-$day",
                        title = if (deezer.isEmpty()) "Чарт iTunes" else "Популярное сейчас",
                        subtitle = "Популярные треки, пока мы изучаем ваш вкус",
                        coverUrl = chartCovers.firstOrNull().orEmpty(),
                        secondaryCoverUrl = chartCovers.drop(1).firstOrNull().orEmpty(),
                        tracks = chartPickTracks,
                        kind = HomeCollectionKind.THEMATIC,
                    ),
                )
                val coldUsed = HomeRecordingIndex(coldCollections.flatMap { it.tracks })
                val coldBlocked = HomeRecordingIndex(blocked + skipped + recentPlayed)
                val coldDiscoveries = (chart + ranked)
                    .filterNot { coldUsed.contains(it) || coldBlocked.contains(it) || isTrackUnavailable(it.id) }
                    .distinctBy { HomeRecordingIdentity.artistKey(it).ifBlank { it.id } }
                    .take(10)
                    .map { tr ->
                        HomeDiscoveryItem(
                            id = "cold-disc:${tr.id}",
                            title = tr.title,
                            subtitle = tr.artist,
                            coverUrl = tr.coverUrl,
                            track = tr,
                            tracks = listOf(tr),
                            isNewArtist = true,
                        )
                    }
                val chartArtists = ranked.map { it.artist }.filter { it.isNotBlank() }.distinct().take(3)
                val coldReleases = fetchNewReleases(chartArtists, emptySet(), ranked, coldStart = true)
                DiscoveryState(
                    tracks = ranked,
                    basis = RecommendationBasis.CHART,
                    description = if (deezer.isEmpty()) "Треки из чарта iTunes (США)" else "Треки из чарта Deezer",
                    forYouCollections = coldCollections,
                    discoveries = coldDiscoveries,
                    newReleases = coldReleases,
                    isColdStart = true,
                    hasPersonalizationData = false,
                )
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
                personalizedShelf(
                    anchors, starters, blocked, skipped, shown, earlier, day, seeds.isEmpty(),
                    frequencies, knownArtistKeys,
                    libraryTracks = rows.map { it.track },
                    recentPlayedTracks = recentPlayed,
                )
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
        artistFrequencies: Map<String, ArtistTasteFrequency> = emptyMap(),
        knownArtistKeys: Set<String> = emptySet(),
        libraryTracks: List<Track> = emptyList(),
        recentPlayedTracks: List<Track> = emptyList(),
    ): DiscoveryState {
        val known = HomeRecordingIndex(blocked)
        val rejected = HomeRecordingIndex(skipped)
        val recentPlayed = HomeRecordingIndex(recentPlayedTracks)
        val muted = artistFrequencies.filterValues { it == ArtistTasteFrequency.NEVER }.keys
        fun isMuted(track: Track) = muted.isNotEmpty() && HomeRecordingIdentity.artistKey(track) in muted
        val pool = collectHomeCandidates(gateway, seeds).filterNot { known.contains(it.track) || isMuted(it.track) || isTrackUnavailable(it.track.id) }.toMutableList()
        val origins = seeds.distinctBy { artistKey(it.artist) }
        val basis = if (chosenArtistsOnly) RecommendationBasis.CHOSEN_ARTISTS else RecommendationBasis.LISTENING
        val description = if (chosenArtistsOnly) "По выбранным артистам" else "По вашим прослушиваниям и сохранённой музыке"
        if (chosenArtistsOnly && pool.isEmpty() && starters.isNotEmpty()) {
            val recent = HomeRecordingIndex(shown)
            val fallbackTracks = starters.filterNot { known.contains(it) || rejected.contains(it) || isTrackUnavailable(it.id) }
                .sortedBy(recent::contains).take(20)
            val fallbackCovers = fallbackTracks.map { it.coverUrl }.filter(String::isNotBlank).distinct()
            val fallbackCollections = if (fallbackTracks.size < 3) emptyList() else listOf(
                HomeCollection(
                    id = "starter-taste-$day",
                    title = "По выбранным артистам",
                    subtitle = origins.take(3).joinToString(", ") { it.artist }.ifBlank { "Персональная подборка" },
                    coverUrl = fallbackCovers.firstOrNull().orEmpty(),
                    secondaryCoverUrl = fallbackCovers.drop(1).firstOrNull().orEmpty(),
                    tracks = fallbackTracks.take(12),
                    kind = HomeCollectionKind.FAVORITE_ARTIST,
                ),
            )
            val newReleases = fetchNewReleases(
                origins.take(4).map { it.artist },
                knownArtistKeys,
                libraryTracks + starters + fallbackTracks,
                coldStart = false,
            )
            return DiscoveryState(
                tracks = fallbackTracks,
                description = description,
                basis = basis,
                forYouCollections = fallbackCollections,
                newReleases = newReleases,
                isColdStart = false,
                hasPersonalizationData = true,
            )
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
        artistHits.filterNot { known.contains(it) || isTrackUnavailable(it.id) }.forEachIndexed { index, track ->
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

        val forYouCollections = mutableListOf<HomeCollection>()
        for (mix in mixes) {
            val covers = mix.tracks.map { it.coverUrl }.filter(String::isNotBlank).distinct()
            forYouCollections += HomeCollection(
                id = mix.id,
                title = mix.title,
                subtitle = mix.subtitle,
                coverUrl = covers.firstOrNull().orEmpty(),
                secondaryCoverUrl = covers.drop(1).firstOrNull().orEmpty(),
                tracks = mix.tracks,
                kind = HomeCollectionKind.DAILY_MIX,
                mixId = mix.id,
            )
        }
        val forYouTrackIndex = HomeRecordingIndex(forYouCollections.flatMap { it.tracks })
        for (origin in origins.take(3)) {
            val artistSeedKey = HomeRecordingIdentity.artistKey(origin.artist)
            val artistCandidates = pool.filter {
                artistKey(it.seed.artist) == artistSeedKey || HomeRecordingIdentity.artistKey(it.track) == artistSeedKey
            }
            val artistTracks = HomeRanking.select(
                artistCandidates,
                forYouCollections.flatMap { it.tracks },
                shown,
                skipped,
                limit = 10,
            )
            if (artistTracks.size >= 3) {
                val covers = artistTracks.map { it.coverUrl }.filter(String::isNotBlank).distinct()
                forYouCollections += HomeCollection(
                    id = "fav-artist-$day-${artistSeedKey.ifBlank { origin.trackId }}",
                    title = "Вокруг ${origin.artist}",
                    subtitle = if (origin.favorite) "По любимому исполнителю" else "На основе прослушиваний",
                    coverUrl = covers.firstOrNull().orEmpty(),
                    secondaryCoverUrl = covers.drop(1).firstOrNull().orEmpty(),
                    tracks = artistTracks,
                    kind = HomeCollectionKind.FAVORITE_ARTIST,
                )
                artistTracks.forEach { forYouTrackIndex.add(it) }
            }
        }
        if (forYouCollections.isEmpty() && wave.size >= 3) {
            val covers = wave.map { it.coverUrl }.filter(String::isNotBlank).distinct()
            forYouCollections += HomeCollection(
                id = "taste-pick-$day",
                title = if (chosenArtistsOnly) "По выбранным артистам" else "Персональная подборка",
                subtitle = description,
                coverUrl = covers.firstOrNull().orEmpty(),
                secondaryCoverUrl = covers.drop(1).firstOrNull().orEmpty(),
                tracks = wave.take(12),
                kind = HomeCollectionKind.TASTE_PICK,
            )
            wave.take(12).forEach { forYouTrackIndex.add(it) }
        }

        val discoveryCandidates = pool
            .asSequence()
            .filterNot { candidate ->
                known.contains(candidate.track) ||
                    rejected.contains(candidate.track) ||
                    recentPlayed.contains(candidate.track) ||
                    forYouTrackIndex.contains(candidate.track) ||
                    RiffTrackIdentity.isSpamOrUnofficial(candidate.track.title, candidate.track.durationMs, candidate.track.artist)
            }
            .sortedWith(
                compareByDescending<HomeCandidate> { HomeRecordingIdentity.artistKey(it.track) !in knownArtistKeys }
                    .thenBy { it.relation != HomeRelation.RADIO && it.relation != HomeRelation.ARTIST_RADIO }
                    .thenBy { it.providerRank },
            )
            .toList()
        val discoveryTrackIndex = HomeRecordingIndex()
        val discoveryArtistCounts = HashMap<String, Int>()
        val discoveries = mutableListOf<HomeDiscoveryItem>()
        for (candidate in discoveryCandidates) {
            if (discoveries.size >= 12) break
            val tr = candidate.track
            val trArtistKey = HomeRecordingIdentity.artistKey(tr).ifBlank { artistKey(tr.artist) }
            if ((discoveryArtistCounts[trArtistKey] ?: 0) >= 1) continue
            if (!discoveryTrackIndex.add(tr)) continue
            discoveryArtistCounts[trArtistKey] = 1
            val isNewArtist = trArtistKey.isNotBlank() && trArtistKey !in knownArtistKeys
            val subtitle = if (isNewArtist && candidate.seed.artist.isNotBlank()) {
                "Похоже на ${candidate.seed.artist}"
            } else if (candidate.seed.artist.isNotBlank()) {
                "Новое от ${candidate.seed.artist}"
            } else {
                tr.artist
            }
            discoveries += HomeDiscoveryItem(
                id = "disc:${tr.id}",
                title = tr.title,
                subtitle = "${tr.artist} · $subtitle",
                coverUrl = tr.coverUrl,
                track = tr,
                tracks = listOf(tr),
                isNewArtist = isNewArtist,
            )
        }

        val releaseArtists = (origins.take(4).map { it.artist } +
            discoveries.take(2).mapNotNull { it.track?.artist }).distinctBy(::artistKey).take(5)
        val newReleases = fetchNewReleases(
            artists = releaseArtists,
            favoriteArtistKeys = knownArtistKeys,
            poolTracks = libraryTracks + starters + pool.map { it.track } + wave,
            coldStart = false,
        )

        return DiscoveryState(
            tracks = wave,
            description = description,
            basis = basis,
            dailyMixes = mixes,
            forYouCollections = forYouCollections,
            discoveries = discoveries,
            newReleases = newReleases,
            isColdStart = false,
            hasPersonalizationData = true,
        )
    }

    private suspend fun fetchNewReleases(
        artists: List<String>,
        favoriteArtistKeys: Set<String>,
        poolTracks: List<Track>,
        coldStart: Boolean,
    ): List<HomeReleaseItem> {
        if (artists.isEmpty()) return emptyList()
        val slots = Semaphore(4)
        val raw = coroutineScope {
            artists.map { artist ->
                async {
                    slots.withPermit {
                        try {
                            withTimeoutOrNull(6_000L) { gateway.artistReleases(artist) }.orEmpty()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }
            }.awaitAll().flatten()
        }
        val poolByAlbum = poolTracks.filter { it.album.isNotBlank() }
            .groupBy { RiffTrackIdentity.normalizedKey(it.artist, it.album) }
        val poolByArtist = poolTracks.groupBy { HomeRecordingIdentity.artistKey(it) }
        val dedup = linkedMapOf<String, HomeReleaseItem>()
        val idToKey = hashMapOf<String, String>()
        for (item in raw) {
            if (item.releaseDate.isBlank() || item.releaseTimestampMs <= 0L) continue
            val key = RiffTrackIdentity.normalizedKey(item.artist, item.title)
            if (key == "::") continue
            val existingKey = when {
                dedup.containsKey(key) -> key
                item.id.isNotBlank() -> idToKey[item.id]
                else -> null
            }
            val existing = existingKey?.let { dedup[it] }
            val betterDate = existing == null ||
                (item.releaseDate.length > existing.releaseDate.length) ||
                (item.releaseDate.length == existing.releaseDate.length && existing.coverUrl.isBlank() && item.coverUrl.isNotBlank())
            if (betterDate) {
                val targetKey = existingKey ?: key
                val itemArtistKey = HomeRecordingIdentity.artistKey(item.artist)
                val reason = when {
                    coldStart -> "Актуальный релиз"
                    itemArtistKey in favoriteArtistKeys -> "Новый релиз любимого исполнителя"
                    else -> "По вашему вкусу"
                }
                val sample = item.sampleTrack?.takeUnless { isTrackUnavailable(it.id) }
                    ?: existing?.sampleTrack?.takeUnless { isTrackUnavailable(it.id) }
                    ?: poolByAlbum[key]?.firstOrNull { !isTrackUnavailable(it.id) }
                    ?: poolByArtist[itemArtistKey]?.firstOrNull { !isTrackUnavailable(it.id) }
                val merged = if (existingKey != null && existingKey != key && existing != null) {
                    item.copy(
                        artist = existing.artist,
                        reason = existing.reason.ifBlank { reason },
                        sampleTrack = sample,
                    )
                } else {
                    item.copy(
                        reason = item.reason.ifBlank { reason },
                        sampleTrack = sample,
                    )
                }
                dedup[targetKey] = merged
                if (item.id.isNotBlank()) idToKey[item.id] = targetKey
            } else if (item.id.isNotBlank()) {
                idToKey.putIfAbsent(item.id, existingKey ?: key)
            }
        }
        return dedup.values
            .sortedByDescending { it.releaseTimestampMs }
            .take(12)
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
                    !isTrackUnavailable(t.id) &&
                    RiffTrackIdentity.normalizedKey(t.artist, t.title) !in heardKeys &&
                    heardTracks.none { RiffTrackIdentity.isDuplicateOrVariant(it, t) }
            }
            return@withContext localCandidates + filtered
        }
        val combined = riff.expandSmartCandidates(rules, localCandidates, evaluatedAt, offline = false)
        val additions = combined.drop(localCandidates.size).filterNot { isTrackUnavailable(it.track.id) }
        if (additions.isNotEmpty()) {
            smartCacheLock.withLock {
                smartOnlineCache[key] = additions
                while (smartOnlineCache.size > 24) smartOnlineCache.remove(smartOnlineCache.keys.first())
            }
        }
        localCandidates + additions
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
