package ru.nedotify.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** Audio permission applies to resolution as well as to the final queue admission. */
internal data class WaveSourceAccess(
    val deezer: Boolean = false,
    val audioSources: Set<String> = emptySet(),
)

/** One instance per wave session. The caller supplies the committed queue and its history. */
internal class WaveRecommendations(
    private val repository: LibraryRepository,
    private val access: WaveSourceAccess,
    private val downloadedBytes: (String) -> Long,
    private val cacheRoutes: () -> Map<String, String> = { emptyMap() },
    private val config: WaveRankingConfig = WaveRankingConfig(),
    random: Random = Random.Default,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val catalogue = WaveCatalog(repository.network, config, repository.searchProviderBudget)
    private val dao = repository.dao
    private val confirmed = ConcurrentHashMap<String, WavePlaybackRoute>()
    private val failedUntil = ConcurrentHashMap<String, Long>()
    private val featuredArtistRegex = Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s+""")
    private data class Profile(
        val library: WaveLibrary,
        val taste: WaveTaste,
        val artistFrequencies: Map<String, ArtistTasteFrequency>,
        val activeSessionId: String?,
        val playlistNamesByTrack: Map<String, List<String>> = emptyMap(),
        val favoriteArtists: List<String> = emptyList(),
        val blocked: Set<Long> = emptySet(),
    )
    @Volatile private var profile: Profile? = null
    val timePreferences get() = profile?.taste?.timePreferences.orEmpty()
    val genrePreferences get() = profile?.taste?.genrePreferences.orEmpty()
    private val rotation = WaveAnchors(config)
    private val soundCloudTags = WaveTagRotation()
    private val request = Mutex()
    private val ranking = WaveRanking(config, random)
    private val batch = WaveBatch(ranking, config, clock, ::confirm)

    suspend fun next(
        selection: WaveSelection,
        limit: Int,
        seedTrack: Track? = null,
        seedArtist: String? = null,
        cacheOnly: Boolean = false,
        startWhenReady: Boolean = false,
    ): List<WaveCandidate> = request.withLock { withContext(Dispatchers.IO) {
        if (limit <= 0) return@withContext emptyList()
        val now = clock()
        confirmed.entries.removeAll { it.value.validUntilMs <= now }
        failedUntil.entries.removeAll { it.value <= now }
        val offline = repository.preferences.appearance.first().offline
        val artistFrequencies = repository.preferences.tasteArtistFrequencies.first()
        val favoriteArtists = repository.preferences.favoriteArtists.first()
        val blockedNow = dao.observeWaveBlocked().first().mapTo(mutableSetOf()) { it.id }
        val current = profile?.takeIf {
            it.artistFrequencies == artistFrequencies &&
                it.favoriteArtists == favoriteArtists &&
                it.blocked == blockedNow
        } ?: loadProfile(
            now,
            emptyList(),
            emptyList(),
            artistFrequencies,
            favoriteArtists = favoriteArtists,
        ).also { profile = it }
        val snapshot = current.library
        val taste = current.taste
        val rows = snapshot.rows
        val knownRecordings = snapshot.known
        val shelf = repository.discoveryEngine.cachedRecommendations()?.tracks.orEmpty()
        val mutedArtists = artistFrequencies.filterValues { it == ArtistTasteFrequency.NEVER }.keys
        val seeds = rotation.next(
            taste.anchors.map(::cleanSeedArtist).filter(String::isNotBlank),
            (seedArtist ?: seedTrack?.artist)?.let(::cleanSeedArtist)?.takeIf(String::isNotBlank),
            (shelf + rows.take(24).map { it.track }).map { cleanSeedArtist(it.artist) }.filter(String::isNotBlank),
            waveSignals(selection.feedback, now, config),
            avoid = selection.avoidAnchors,
            muted = mutedArtists,
        )
        val artist = seeds.firstOrNull()
        val artistKey = artist?.let(HomeRecordingIdentity::artistKey).orEmpty()
        val blocked = blockedNow + selection.blocked
        val mode = selection.settings.mode
        val playlistNamesByTrack = current.playlistNamesByTrack
        val signalCache = ConcurrentHashMap<String, TrackMoodSignal>()
        fun analyzeTrack(track: Track): TrackMoodSignal = signalCache.getOrPut(track.id) {
            WaveTrackSignals.analyze(track, playlistNamesByTrack[track.id].orEmpty())
        }
        val library = when (mode) {
            WaveMode.FAMILIAR -> rows
                .sortedWith(
                    compareByDescending<DiscoveryCandidate> { it.track.favorite || it.playlistSaved }
                        .thenByDescending { snapshot.links[it.track.id]?.let { id -> id in knownRecordings } == true }
                        .thenByDescending { it.downloaded || it.track.localUri.isNotBlank() }
                        .thenByDescending { taste.artists[HomeRecordingIdentity.artistKey(it.track)] ?: 0.0 },
                )
                .take(220)
                .map { WaveCatalogTrack(it.track, 0.0, origin = "Медиатека") }
            WaveMode.NEW -> rows
                .sortedWith(
                    compareBy<DiscoveryCandidate> { snapshot.links[it.track.id]?.let { id -> id in knownRecordings } == true }
                        .thenByDescending { it.downloaded || it.track.localUri.isNotBlank() }
                        .thenByDescending { taste.artists[HomeRecordingIdentity.artistKey(it.track)] ?: 0.0 },
                )
                .take(156)
                .map { WaveCatalogTrack(it.track, 0.0, origin = "Медиатека") }
            WaveMode.MOOD, WaveMode.ENERGY, WaveMode.CALM -> rows
                .sortedWith(
                    compareByDescending<DiscoveryCandidate> { row ->
                        val dummy = WaveCandidate(0L, HomeRecordingIdentity.artistKey(row.track), row.track, 0.0, 0.0,
                            familiar = snapshot.links[row.track.id] in knownRecordings)
                        WaveTrackSignals.scoreForSettings(dummy, selection.settings, analyzeTrack(row.track), config)
                    }.thenByDescending { it.downloaded || it.track.localUri.isNotBlank() }
                        .thenByDescending { taste.artists[HomeRecordingIdentity.artistKey(it.track)] ?: 0.0 },
                )
                .take(180)
                .map { WaveCatalogTrack(it.track, 0.0, origin = "Медиатека") }
            WaveMode.FOR_YOU -> rows
                .sortedWith(compareByDescending<DiscoveryCandidate> { it.downloaded || it.track.localUri.isNotBlank() }
                    .thenByDescending { taste.artists[HomeRecordingIdentity.artistKey(it.track)] ?: 0.0 })
                .take(156).map { WaveCatalogTrack(it.track, 0.0, origin = "Медиатека") }
        }
        val home = shelf.map { WaveCatalogTrack(it, config.historyAffinity, origin = "Кеш рекомендаций") }
        val downloads = rows.asSequence().filter { it.downloaded }.map { it.track.id }.toList().chunked(900)
            .flatMap { dao.completedDownloads(it) }.associateBy(OfflineDownload::trackId)

        suspend fun candidates(proposals: List<WaveCatalogTrack>): List<WaveCandidate> {
            val activeProposals = proposals.filterNot {
                DeletedTracks.isDeleted(it.track.id) || repository.availability.isKnownUnavailable(it.track.id)
            }
            if (activeProposals.isEmpty()) return emptyList()
            val plainUnlinked = activeProposals
                .filter { it.mbid == null && it.isrc == null && it.track.id !in snapshot.links }
                .map(WaveCatalogTrack::track)
                .distinctBy(Track::id)
            val links = if (plainUnlinked.isEmpty()) snapshot.links
            else dao.ensureWaveLibraryLinks(plainUnlinked, snapshot.links, now)
            val resolvedClusterIds = activeProposals.map { proposal ->
                val track = proposal.track
                val clusterId = links[track.id]?.takeIf { proposal.mbid == null && proposal.isrc == null }
                    ?: dao.registerWaveRecording(track, now, mbid = proposal.mbid, isrc = proposal.isrc)
                proposal to clusterId
            }
            val canonicals = resolvedClusterIds.map { it.second }.distinct().chunked(900)
                .flatMap { dao.waveRecordings(it) }.associateBy(WaveRecording::id)
            return resolvedClusterIds.map { (proposal, clusterId) ->
                val track = proposal.track
                val canonical = canonicals[clusterId]
                val key = canonical?.artistKey?.ifBlank { HomeRecordingIdentity.artistKey(track) }
                    ?: HomeRecordingIdentity.artistKey(track)
                val stored = when {
                    track.localUri.isNotBlank() -> if (repository.readableLocalAsset(track)) {
                        WavePlaybackRoute("local", Long.MAX_VALUE, true)
                    } else null
                    downloads[track.id]?.let { it.uri.isNotBlank() && it.bytes > 0 && downloadedBytes(track.id) >= it.bytes } == true ->
                        WavePlaybackRoute("offline", Long.MAX_VALUE, false)
                    !offline -> confirmed[track.id]?.takeIf { it.validUntilMs > now }
                    else -> null
                }
                WaveCandidate(clusterId, key, track, 0.0, proposal.affinity, stored, origin = proposal.origin,
                    moodSignal = analyzeTrack(track),
                    familiar = clusterId in knownRecordings, anchor = proposal.anchor, indirect = proposal.indirect)
                    .personalize(taste)
            }.filter {
                it.artistKey !in mutedArtists && (it.route != null || (!offline && it.track.id !in failedUntil.keys))
            }
        }

        val effective = selection.copy(
            blocked = blocked,
            memory = mergeWaveMemory(selection.memory, snapshot.memory),
            artistFrequencies = artistFrequencies,
            trackSignals = signalCache,
            timePreferences = taste.timePreferences,
            genrePreferences = taste.genrePreferences,
            playlistNamesByTrack = playlistNamesByTrack,
        )
        val moodTags = WaveTrackSignals.searchTagsFor(mode, selection.settings.mood)

        suspend fun brainz(name: String) = withTimeoutOrNull(12_000L) {
            homeSourceCall { catalogue.listenBrainz(name) }.map { it.copy(anchor = name) }
        }.orEmpty()
        suspend fun deezer(name: String) = withTimeoutOrNull(10_000L) {
            homeSourceCall { catalogue.deezerRelated(name) }.map { it.copy(anchor = name) }
        }.orEmpty()
        suspend fun moodOnline(): List<WaveCatalogTrack> {
            if (offline || moodTags.isEmpty()) return emptyList()
            return coroutineScope {
                val dz = if (access.deezer) async {
                    withTimeoutOrNull(8_000L) { homeSourceCall { catalogue.deezerMoodTracks(moodTags) } }.orEmpty()
                } else null
                val sc = if ("soundcloud" in access.audioSources) async {
                    withTimeoutOrNull(8_000L) {
                        soundCloudTags.next(moodTags, 2).flatMap { tag ->
                            homeSourceCall { repository.soundCloud.search(tag) }.take(8).map {
                                WaveCatalogTrack(it, config.historyAffinity, origin = "SoundCloud · $tag")
                            }
                        }
                    }.orEmpty()
                } else null
                dz?.await().orEmpty() + sc?.await().orEmpty()
            }
        }
        suspend fun coldStartOnline(): List<WaveCatalogTrack> {
            if (offline) return emptyList()
            return coroutineScope {
                val charts = if (access.deezer) async {
                    withTimeoutOrNull(8_000L) { catalogue.deezerChartTracks(20) }.orEmpty()
                } else null
                val broadSc = if ("soundcloud" in access.audioSources) async {
                    withTimeoutOrNull(8_000L) {
                        val fallbackTags = soundCloudTags.next(moodTags, 2).ifEmpty { listOf("indie", "electronic") }
                        fallbackTags.flatMap { tag ->
                            homeSourceCall { repository.soundCloud.search(tag) }.take(8).map {
                                WaveCatalogTrack(it, config.secondHopAffinity, origin = "SoundCloud · обзор")
                            }
                        }
                    }.orEmpty()
                } else null
                charts?.await().orEmpty() + broadSc?.await().orEmpty()
            }
        }
        val startupSources = buildList<suspend () -> List<WaveCandidate>> {
            if (startWhenReady && !offline) {
                if (moodTags.isNotEmpty()) add { candidates(moodOnline()) }
                for (name in seeds) {
                    add { candidates(brainz(name)) }
                    if (access.deezer) add { candidates(deezer(name)) }
                }
                if (seeds.isEmpty() && moodTags.isEmpty()) {
                    add { candidates(coldStartOnline()) }
                }
            }
        }
        val ready = candidates(listOfNotNull(seedTrack?.let { WaveCatalogTrack(it, config.seedAffinity) }) + library + home)
        val chosen = if (cacheOnly) ranking.next(ready, effective, now, limit, allowFallback = true) else batch.refill(
            ready,
            listenBrainz = {
                if (offline) emptyList() else candidates(coroutineScope {
                    val lb = seeds.map { name -> async { brainz(name) } }
                    val mood = if (moodTags.isNotEmpty()) async { moodOnline() } else null
                    lb.flatMap { it.await() } + mood?.await().orEmpty()
                })
            },
            deezer = {
                if (offline || !access.deezer) emptyList() else candidates(coroutineScope {
                    if (seeds.isNotEmpty()) {
                        seeds.map { name -> async { deezer(name) } }.flatMap { it.await() }
                    } else if (moodTags.isEmpty()) {
                        catalogue.deezerChartTracks(20)
                    } else emptyList()
                })
            },
            reserve = {
                val anchors = (listOfNotNull(seedTrack) + rows.map(DiscoveryCandidate::track))
                    .filter {
                        !DeletedTracks.isDeleted(it.id) &&
                            snapshot.links[it.id] !in blocked &&
                            HomeRecordingIdentity.artistKey(it) == artistKey
                    }.distinctBy { it.id }.take(40)
                val seed = anchors.firstOrNull()
                val local = rows.asSequence().map { it.track }
                    .filter { artistKey in taste.neighbors[HomeRecordingIdentity.artistKey(it)].orEmpty() }
                    .take(40).map { WaveCatalogTrack(it, config.historyAffinity, origin = "История и плейлисты",
                        anchor = artist, indirect = true) }.toList()
                val extra = if (offline) emptyList() else coroutineScope {
                    val related = async {
                        coroutineScope {
                            val youtube = async {
                                if ("youtube" !in access.audioSources) emptyList()
                                else if (seed != null && seed.source == "youtube") {
                                    withTimeoutOrNull(7_000L) { homeSourceCall { repository.youtube.related(seed.sourceId) }
                                        .map { WaveCatalogTrack(it, config.youtubeAffinity, origin = "YouTube related") }
                                    }.orEmpty()
                                } else emptyList()
                            }
                            val soundcloud = async {
                                if ("soundcloud" !in access.audioSources) emptyList()
                                else withTimeoutOrNull(9_000L) {
                                    if (seed != null) {
                                        val anchor = if (seed.source == "soundcloud") seed else homeSourceCall {
                                            repository.soundCloud.search("${seed.artist} ${seed.title}")
                                        }.let { ResolutionIdentity.admitted(seed, it) }
                                        anchor?.let { homeSourceCall { repository.soundCloud.related(it.sourceId) } }.orEmpty()
                                            .map { WaveCatalogTrack(it, config.historyAffinity, origin = "SoundCloud related") }
                                    } else if (artist != null) {
                                        // Onboarding favorite artist with no local tracks yet: discover via SoundCloud search + related.
                                        val found = homeSourceCall { repository.soundCloud.search(artist) }.take(8)
                                        val rel = found.firstOrNull()?.let { first ->
                                            homeSourceCall { repository.soundCloud.related(first.sourceId) }.take(10)
                                        }.orEmpty()
                                        (found + rel).distinctBy(Track::id)
                                            .map { WaveCatalogTrack(it, config.historyAffinity, origin = "SoundCloud · $artist") }
                                    } else emptyList()
                                }.orEmpty()
                            }
                            youtube.await() + soundcloud.await()
                        }
                    }
                    val second = async {
                        if (artist == null) emptyList() else withTimeoutOrNull(7_000L) {
                            homeSourceCall { catalogue.listenBrainz(artist, secondHop = true) }
                        }.orEmpty()
                    }
                    val primaryReserve = related.await().map { it.copy(anchor = artist) } +
                        second.await().map { it.copy(anchor = artist, indirect = true) }
                    if (primaryReserve.isNotEmpty()) primaryReserve else coldStartOnline()
                }
                candidates(local + extra)
            },
            selection = effective,
            limit = limit,
            startWhenReady = startWhenReady,
            startupSources = startupSources,
        )
        val currentBlocks = dao.observeWaveBlocked().first().mapTo(mutableSetOf()) { it.id }
        val checkedAt = clock()
        chosen.filter { it.recordingId !in currentBlocks && !DeletedTracks.isDeleted(it.track.id) &&
            requireNotNull(it.route).validUntilMs > checkedAt }
    } }

    private suspend fun loadProfile(
        now: Long,
        pending: List<ListeningSession>,
        shows: List<WaveEvent>,
        artistFrequencies: Map<String, ArtistTasteFrequency>? = null,
        activeSessionId: String? = profile?.activeSessionId,
        favoriteArtists: List<String>? = null,
        blocked: Set<Long>? = null,
    ): Profile {
        val library = dao.waveLibrary(now, config, pending, shows)
        val frequencies = artistFrequencies ?: repository.preferences.tasteArtistFrequencies.first()
        val favorites = favoriteArtists ?: repository.preferences.favoriteArtists.first()
        val resolvedBlocked = blocked ?: library.blocked
        val playlistsById = dao.allPlaylists().associate { it.id to it.name }
        val playlistNamesByTrack = library.playlistLinks
            .groupBy({ it.trackId }, { playlistsById[it.playlistId] })
            .mapValues { (_, names) -> names.filterNotNull().distinct() }
        return Profile(
            library,
            waveTaste(library, favorites, now, config, frequencies, activeSessionId),
            frequencies,
            activeSessionId,
            playlistNamesByTrack,
            favorites,
            resolvedBlocked,
        )
    }

    private fun cleanSeedArtist(raw: String): String =
        RiffTrackIdentity.stripYoutubeTopic(raw).split(featuredArtistRegex, limit = 2).first().trim()

    private fun mergeWaveMemory(a: WaveMemory, b: WaveMemory): WaveMemory {
        if (a.records.isEmpty()) return b
        if (b.records.isEmpty()) return a
        val merged = HashMap<Long, WaveRecall>(a.records.size + b.records.size)
        merged.putAll(a.records)
        for ((id, other) in b.records) {
            val existing = merged[id]
            merged[id] = if (existing == null) other else {
                val useOtherLoad = other.repeatLoadAt > existing.repeatLoadAt ||
                    (other.repeatLoadAt == existing.repeatLoadAt && other.repeatLoad > existing.repeatLoad)
                WaveRecall(
                    shown = maxOfNullable(existing.shown, other.shown),
                    heard = maxOfNullable(existing.heard, other.heard),
                    waveUntil = maxOf(existing.waveUntil, other.waveUntil),
                    skipUntil = maxOf(existing.skipUntil, other.skipUntil),
                    repeatLoad = if (useOtherLoad) other.repeatLoad else existing.repeatLoad,
                    repeatLoadAt = if (useOtherLoad) other.repeatLoadAt else existing.repeatLoadAt,
                )
            }
        }
        return WaveMemory(merged)
    }

    private fun maxOfNullable(a: Long?, b: Long?): Long? = when {
        a == null -> b
        b == null -> a
        else -> maxOf(a, b)
    }

    private fun WaveCandidate.personalize(tasteProfile: WaveTaste): WaveCandidate {
        val key = artistKey
        val anchorKey = anchor?.let(HomeRecordingIdentity::artistKey)?.takeIf { it.isNotBlank() }
        val neighbors = tasteProfile.neighbors[key].orEmpty()
        val groups = if (anchorKey != null) setOf(anchorKey) else neighbors
        val affinityToGroup = groups.maxOfOrNull { tasteProfile.artists[it] ?: 0.0 } ?: 0.0
        val own = tasteProfile.artists[key] ?: 0.0
        val trackTaste = tasteProfile.recordings[recordingId] ?: 0.0
        val preferred = key in tasteProfile.favorites
        val hint = if (preferred) track.artist else anchor ?: tasteProfile.anchors.firstOrNull {
            HomeRecordingIdentity.artistKey(it) in groups
        } ?: groups.firstOrNull()
        return copy(taste = maxOf(own, trackTaste, affinityToGroup * config.historyAffinity),
            relatedArtists = groups, favoriteArtist = preferred, returnReason = tasteProfile.reasons[recordingId],
            anchor = hint, indirect = indirect || (anchorKey == null && neighbors.isNotEmpty()),
            affinity = maxOf(affinity, if (neighbors.isNotEmpty()) config.historyAffinity else 0.0))
    }

    suspend fun refresh(
        pending: List<ListeningSession>, shows: List<WaveEvent>, activeSessionId: String? = null,
    ): WaveLibrary = withContext(Dispatchers.IO) {
        loadProfile(clock(), pending, shows, activeSessionId = activeSessionId).also { profile = it }.library
    }

    /** Independent of the network refill and its lock. Every route here can open without Internet. */
    suspend fun emergencyPool(): List<WaveCandidate> = withContext(Dispatchers.IO) {
        val now = clock()
        val cached = cacheRoutes()
        val current = profile ?: loadProfile(now, emptyList(), emptyList())
        val snapshot = current.library
        val taste = current.taste
        val rows = snapshot.rows
        val knownRecordings = snapshot.known
        val downloads = rows.filter { it.downloaded }.map { it.track.id }.chunked(900)
            .flatMap { dao.completedDownloads(it) }.associateBy(OfflineDownload::trackId)
        val playable = rows.asSequence().sortedBy { it.lastPlayed }.filterNot { DeletedTracks.isDeleted(it.track.id) }
            .mapNotNull { row ->
                val track = row.track
                val key = cached[mediaNamespace(track.id)]
                val route = when {
                    key != null -> WavePlaybackRoute("cache", Long.MAX_VALUE, true, cacheKey = key)
                    repository.readableLocalAsset(track) -> WavePlaybackRoute("local", Long.MAX_VALUE, true)
                    downloads[track.id]?.let { it.uri.isNotBlank() && it.bytes > 0 && downloadedBytes(track.id) >= it.bytes } == true ->
                        WavePlaybackRoute("offline", Long.MAX_VALUE, true)
                    else -> null
                }
                route?.let { Triple(row, track, it) }
            }.take(160).toList()
        val ids = dao.ensureWaveLibraryLinks(playable.map { it.second }, snapshot.links, now)
        playable.map { (row, track, route) ->
                val id = ids.getValue(track.id)
                WaveCandidate(id, HomeRecordingIdentity.artistKey(track), track, 0.0, 0.0, route,
                    origin = if (route.source == "cache") "Кеш аудио" else "Медиатека", lastPlayed = row.lastPlayed,
                    familiar = id in knownRecordings,
                    moodSignal = WaveTrackSignals.analyze(track, current.playlistNamesByTrack[track.id].orEmpty()))
                    .personalize(taste)
            }.distinctBy { it.recordingId }
    }

    /** Re-open local evidence just before a delayed replacement. Never resolve a new stream here. */
    suspend fun stillAvailable(rows: List<WaveCandidate>): Boolean = withContext(Dispatchers.IO) {
        val offline = rows.filter { it.route?.source == "offline" }.map { it.track.id }
        val assets = if (offline.isEmpty()) emptyMap() else dao.completedDownloads(offline).associateBy { it.trackId }
        val cache = if (rows.any { it.route?.source == "cache" }) cacheRoutes() else emptyMap()
        val blocked = dao.observeWaveBlocked().first().mapTo(hashSetOf()) { it.id }
        rows.all { row ->
            val route = row.route ?: return@all false
            val track = row.track
            row.recordingId !in blocked && route.validUntilMs > clock() && !DeletedTracks.isDeleted(track.id) &&
                when (route.source) {
                    "local" -> repository.readableLocalAsset(track)
                    "cache" -> route.cacheKey != null && cache[mediaNamespace(track.id)] == route.cacheKey
                    "offline" -> assets[track.id]?.let { it.uri.isNotBlank() && it.bytes > 0 &&
                        downloadedBytes(track.id) >= it.bytes } == true
                    else -> route.source in access.audioSources && route.stream != null
                }
        }
    }

    private suspend fun confirm(track: Track): WavePlaybackRoute? {
        if (track.localUri.isNotBlank() || access.audioSources.isEmpty()) return null
        return withTimeoutOrNull(14_000) {
            val streams = homeSourceCall { listOfNotNull(repository.resolveWaveAudio(track, access.audioSources)) }
            val stream = streams.firstOrNull() ?: return@withTimeoutOrNull null
            val source = stream.url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor) ?: return@withTimeoutOrNull null
            if (source !in access.audioSources) return@withTimeoutOrNull null
            val checkedAt = clock()
            val validUntil = if (stream.expiresAt > 0) stream.expiresAt - 5_000 else checkedAt + 5 * 60_000L
            if (validUntil <= checkedAt) return@withTimeoutOrNull null
            WavePlaybackRoute(source, validUntil, ready = true, stream = stream).also { route ->
                confirmed[track.id] = route
            }
        }.also { if (it == null) failedUntil[track.id] = clock() + 30_000L }
    }
}
