package ru.nedotify.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
    private val catalogue = WaveCatalog(repository.network, config)
    private val dao = repository.dao
    private val confirmed = LinkedHashMap<String, WavePlaybackRoute>()
    private val request = Mutex()
    private val ranking = WaveRanking(config, random)
    private val batch = WaveBatch(ranking, config, clock, ::confirm)

    suspend fun next(
        selection: WaveSelection,
        limit: Int,
        seedTrack: Track? = null,
        seedArtist: String? = null,
        cacheOnly: Boolean = false,
    ): List<WaveCandidate> = request.withLock { withContext(Dispatchers.IO) {
        if (limit <= 0) return@withContext emptyList()
        val now = clock()
        val offline = repository.preferences.appearance.first().offline
        val rows = dao.discoveryCandidates(now)
        val artistTaste = rows.groupBy { HomeRecordingIdentity.artistKey(it.track) }
            .mapValues { (_, tracks) -> tracks.maxOf(config::taste) }
        val explicitArtist = seedArtist?.takeIf(String::isNotBlank) ?: seedTrack?.artist
        val artist = explicitArtist ?: rows.asSequence().filter { it.track.artist.isNotBlank() }
            .filter { config.taste(it) > 0.0 }
            .maxWithOrNull(compareBy<DiscoveryCandidate>(config::taste).thenBy { it.lastPlayed }
                .thenByDescending { it.track.id })?.track?.artist
            ?: repository.preferences.favoriteArtists.first().firstOrNull()
            ?: rows.firstNotNullOfOrNull { it.track.artist.takeIf(String::isNotBlank) }
        val artistKey = artist?.let(HomeRecordingIdentity::artistKey).orEmpty()
        val blocked = dao.observeWaveBlocked().first().mapTo(mutableSetOf()) { it.id } + selection.blocked
        val effective = selection.copy(blocked = blocked)
        val library = rows.sortedWith(compareByDescending<DiscoveryCandidate> { it.downloaded || it.track.localUri.isNotBlank() }
            .thenByDescending(config::taste)).take(156).map { WaveCatalogTrack(it.track,
            if (HomeRecordingIdentity.artistKey(it.track) == artistKey && artistKey.isNotEmpty()) config.historyAffinity else 0.0,
            origin = "Медиатека") }
        val shelf = repository.discoveryEngine.cachedRecommendations()?.tracks.orEmpty()
            .map { WaveCatalogTrack(it, config.historyAffinity, origin = "Кеш рекомендаций") }
        val downloads = rows.asSequence().filter { it.downloaded }.map { it.track.id }.toList().chunked(900)
            .flatMap { dao.completedDownloads(it) }.associateBy(OfflineDownload::trackId)

        suspend fun candidates(proposals: List<WaveCatalogTrack>): List<WaveCandidate> =
            proposals.distinctBy { it.track.id }.filterNot { DeletedTracks.isDeleted(it.track.id) }.map { proposal ->
                val track = proposal.track
                val clusterId = dao.registerWaveRecording(track, now, mbid = proposal.mbid, isrc = proposal.isrc)
                val canonical = dao.waveRecording(clusterId)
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
                WaveCandidate(clusterId, key, track, artistTaste[key] ?: 0.0, proposal.affinity, stored,
                    setOf(artistKey).takeIf { proposal.affinity > 0 && artistKey.isNotBlank() }.orEmpty(), origin = proposal.origin)
            }.filter { !offline || it.route != null }

        val ready = candidates(listOfNotNull(seedTrack?.let { WaveCatalogTrack(it, config.seedAffinity) }) + library + shelf)
        val chosen = if (cacheOnly) ranking.next(ready, effective, now, limit) else batch.refill(
            ready,
            listenBrainz = {
                if (offline || artist == null) emptyList() else candidates(withTimeoutOrNull(12_000) {
                    catalogue.listenBrainz(artist)
                }.orEmpty())
            },
            deezer = {
                if (offline || !access.deezer || artist == null) emptyList()
                else candidates(homeSourceCall { catalogue.deezerRelated(artist) })
            },
            reserve = {
                val anchors = (listOfNotNull(seedTrack) + rows.map(DiscoveryCandidate::track))
                    .filter { HomeRecordingIdentity.artistKey(it) == artistKey }.distinctBy { it.id }.take(40)
                val seed = anchors.firstOrNull()
                val local = if (artistKey.isBlank()) emptyList() else historyReserve(artistKey, anchors.map(Track::id), now)
                val related = if (!offline && seed?.source == "youtube" && "youtube" in access.audioSources) {
                    homeSourceCall { repository.youtube.related(seed.sourceId) }
                        .map { WaveCatalogTrack(it, config.youtubeAffinity, origin = "YouTube related") }
                } else emptyList()
                val second = if (!offline && artist != null) homeSourceCall { catalogue.listenBrainz(artist, secondHop = true) }
                    else emptyList()
                candidates(local + related + second)
            },
            selection = effective,
            limit = limit,
        )
        val currentBlocks = dao.observeWaveBlocked().first().mapTo(mutableSetOf()) { it.id }
        val checkedAt = clock()
        chosen.filter { it.recordingId !in currentBlocks && !DeletedTracks.isDeleted(it.track.id) &&
            requireNotNull(it.route).validUntilMs > checkedAt }
    } }

    private suspend fun historyReserve(artist: String, anchors: List<String>, now: Long): List<WaveCatalogTrack> {
        val history = dao.reportHistory(now - 30L * 24 * 60 * 60_000, now).sortedBy { it.session.startedAt }
        val near = history.indices.filter { index ->
            history[index].track?.let(HomeRecordingIdentity::artistKey) == artist
        }.flatMap { i ->
            val anchor = history[i].session.startedAt
            history.subList((i - 5).coerceAtLeast(0), (i + 6).coerceAtMost(history.size))
                .filter { it.session.startedAt in anchor - 30 * 60_000L..anchor + 30 * 60_000L }.mapNotNull { it.track }
        }
        val playlist = if (anchors.isEmpty()) emptyList() else dao.wavePlaylistNeighbors(anchors)
        return (near + playlist)
            .filter { HomeRecordingIdentity.artistKey(it) != artist }.distinctBy { it.id }.take(40)
            .map { WaveCatalogTrack(it, config.historyAffinity, origin = "История и плейлисты") }
    }

    /** Independent of the network refill and its lock. Every route here can open without Internet. */
    suspend fun emergencyPool(): List<WaveCandidate> = withContext(Dispatchers.IO) {
        val now = clock()
        val cached = cacheRoutes()
        val rows = dao.discoveryCandidates(now)
        val downloads = rows.filter { it.downloaded }.map { it.track.id }.chunked(900)
            .flatMap { dao.completedDownloads(it) }.associateBy(OfflineDownload::trackId)
        rows.asSequence().sortedBy { it.lastPlayed }.filterNot { DeletedTracks.isDeleted(it.track.id) }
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
            }.take(160).toList().map { (row, track, route) ->
                val id = dao.registerWaveRecording(track, now)
                WaveCandidate(id, HomeRecordingIdentity.artistKey(track), track, config.taste(row), 0.0, route,
                    origin = if (route.source == "cache") "Кеш аудио" else "Медиатека", lastPlayed = row.lastPlayed)
            }.distinctBy { it.recordingId }
    }

    private suspend fun confirm(track: Track): WavePlaybackRoute? {
        if (track.localUri.isNotBlank() || access.audioSources.isEmpty()) return null
        return withTimeoutOrNull(14_000) {
            val stream = repository.resolveWaveAudio(track, access.audioSources) ?: return@withTimeoutOrNull null
            val source = stream.url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor) ?: return@withTimeoutOrNull null
            if (source !in access.audioSources) return@withTimeoutOrNull null
            val checkedAt = clock()
            val validUntil = if (stream.expiresAt > 0) stream.expiresAt - 5_000 else checkedAt + 30_000
            if (validUntil <= checkedAt) return@withTimeoutOrNull null
            WavePlaybackRoute(source, validUntil, ready = true, stream = stream).also { route ->
                if (confirmed.size >= 24) confirmed.remove(confirmed.keys.first())
                confirmed[track.id] = route
            }
        }
    }
}
