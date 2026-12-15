package ru.nedotify.app.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

class MusicCatalogRepository internal constructor(
    private val context: Context,
    private val dao: LibraryDao,
    private val preferences: Preferences,
    private val soundCloud: SoundCloudClient,
    private val youtube: InnerTubeClient,
) {
    private data class Cached<T>(val value: T, val storedAt: Long = android.os.SystemClock.elapsedRealtime())
    private val youtubeArtists = LruCache<CatalogKey, Cached<YouTubeArtistPage>>(32)
    private val soundCloudArtists = LruCache<CatalogKey, Cached<ArtistPage>>(32)
    private val releases = LruCache<CatalogKey, Cached<List<CatalogAlbum>>>(32)
    private val artistRecordings = LruCache<CatalogKey, Cached<List<Track>>>(32)
    private val albums = LruCache<CatalogKey, Cached<AlbumPage>>(64)
    private val artistAvatars = ArtistAvatarCache(File(context.cacheDir, "artist-avatar-cache-v1.json"))
    internal val artistProbeCache = ArtistCatalogProbeCache()

    suspend fun search(
        query: String,
        source: String,
        kind: CatalogKind,
        partial: suspend (String) -> Unit,
    ): List<CatalogHit> = withContext(Dispatchers.IO) {
        val term = query.trim()
        if (term.isBlank() || term.length > 200 || term.any(Char::isISOControl))
            throw SourceFailure("Укажите поисковый запрос до 200 символов")
        if (source != "local") requireOnline()
        when (source) {
            "local" -> searchDevice(term, kind)
            "youtube" -> bounded { youtube.searchCatalog(term, kind) }
            "soundcloud" -> bounded { soundCloud.searchCatalog(term, kind) }
            "all" -> aggregateBy(listOf({ searchDevice(term, kind) }, { youtube.searchCatalog(term, kind) },
                { soundCloud.searchCatalog(term, kind) }), timeoutExemptIndices = setOf(0),
                onPartialFailure = partial, key = CatalogHit::key)
            else -> throw SourceFailure("Неизвестный источник поиска")
        }.distinctBy { it.key }
    }

    suspend fun artist(key: CatalogKey): ArtistPage = withContext(Dispatchers.IO) {
        validate(key, CatalogKind.ARTIST)
        when (key.source) {
            "youtube" -> youtubeArtist(key).profile
            "soundcloud" -> soundCloudArtists.cached(key) { bounded { soundCloud.artistPage(key) } }
            else -> {
                val (identity, rows) = deviceArtist(key)
                ArtistPage(CatalogArtist(key, identity.displayName), "", tracks(rows))
            }
        }
    }

    internal suspend fun probeArtistCatalog(key: CatalogKey): ArtistCatalogProbeResult = withContext(Dispatchers.IO) {
        if (!key.isValid(CatalogKind.ARTIST)) {
            return@withContext ArtistCatalogProbeResult.InvalidPage(key, "Некорректный идентификатор каталога")
        }
        if (key.source == "local") return@withContext probeArtistDirect(key)
        artistProbeCache.getOrProbe(key) { probeArtistDirect(key) }
    }

    private suspend fun probeArtistDirect(
        key: CatalogKey,
        budget: SearchProviderBudget? = null,
    ): ArtistCatalogProbeResult = withContext(Dispatchers.IO) {
        if (!key.isValid(CatalogKind.ARTIST)) {
            return@withContext ArtistCatalogProbeResult.InvalidPage(key, "Некорректный идентификатор каталога")
        }
        when (key.source) {
            "local" -> try {
                val (identity, rows) = deviceArtist(key)
                val deviceTracks = tracks(rows)
                if (deviceTracks.isEmpty()) {
                    ArtistCatalogProbeResult.ConfirmedEmpty(key, CatalogArtist(key, identity.displayName))
                } else {
                    ArtistCatalogProbeResult.Available(
                        key = key,
                        artist = CatalogArtist(
                            key,
                            identity.displayName,
                            deviceTracks.firstNotNullOfOrNull { it.coverUrl.takeIf(String::isNotBlank) }.orEmpty(),
                        ),
                        trackCount = deviceTracks.size,
                        sampleTracks = deviceTracks.take(12).map { ArtistTrackSignature(it.title, it.album, it.artist) },
                        sampleReleases = deviceTracks.mapNotNull { it.album.takeIf(::knownAlbum) }.distinct(),
                    )
                }
            } catch (error: Exception) {
                classifyArtistProbeFailure(key, error)
            }
            "youtube" -> {
                youtubeArtists.get(key)
                    ?.takeIf { android.os.SystemClock.elapsedRealtime() - it.storedAt < 600_000 }
                    ?.value
                    ?.let { cached ->
                        val releases = cached.releases.map { it.title }.filter(String::isNotBlank).distinct()
                        val refs = ArtistIdentityMatcher.extractCrossPlatformRefs(cached.profile.description, key = key)
                        return@withContext if (cached.profile.tracks.isEmpty()) {
                            ArtistCatalogProbeResult.ConfirmedEmpty(
                                key = key,
                                artist = cached.profile.artist,
                                sampleReleases = releases,
                                description = cached.profile.description,
                                crossPlatformRefs = refs,
                            )
                        } else {
                            ArtistCatalogProbeResult.Available(
                                key = key,
                                artist = cached.profile.artist,
                                trackCount = cached.profile.tracks.size,
                                sampleTracks = cached.profile.tracks.take(12).map { ArtistTrackSignature(it.title, it.album, it.artist) },
                                sampleReleases = releases,
                                description = cached.profile.description,
                                crossPlatformRefs = refs,
                            )
                        }
                    }
                if (preferences.appearance.first().offline) {
                    return@withContext ArtistCatalogProbeResult.TemporarilyUnavailable(key, message = "Офлайн")
                }
                if (budget != null) budget.request("youtube") { youtube.probeArtist(key) }
                else youtube.probeArtist(key)
            }
            "soundcloud" -> {
                soundCloudArtists.get(key)
                    ?.takeIf { android.os.SystemClock.elapsedRealtime() - it.storedAt < 600_000 }
                    ?.value
                    ?.let { cached ->
                        val refs = ArtistIdentityMatcher.extractCrossPlatformRefs(cached.description, key = key)
                        return@withContext if (cached.tracks.isEmpty()) {
                            ArtistCatalogProbeResult.ConfirmedEmpty(
                                key = key,
                                artist = cached.artist,
                                description = cached.description,
                                crossPlatformRefs = refs,
                            )
                        } else {
                            ArtistCatalogProbeResult.Available(
                                key = key,
                                artist = cached.artist,
                                trackCount = cached.tracks.size,
                                sampleTracks = cached.tracks.take(12).map { ArtistTrackSignature(it.title, it.album, it.artist) },
                                sampleReleases = cached.tracks.mapNotNull { it.album.takeIf(String::isNotBlank) }.distinct(),
                                description = cached.description,
                                crossPlatformRefs = refs,
                            )
                        }
                    }
                if (preferences.appearance.first().offline) {
                    return@withContext ArtistCatalogProbeResult.TemporarilyUnavailable(key, message = "Офлайн")
                }
                if (budget != null) budget.request("soundcloud") { soundCloud.probeArtist(key) }
                else soundCloud.probeArtist(key)
            }
            else -> ArtistCatalogProbeResult.InvalidPage(key, "Неизвестный источник")
        }
    }

    internal fun artistCatalogSources(budget: SearchProviderBudget): List<ArtistCatalogSource> = listOf(
        object : ArtistCatalogSource {
            override val name = "youtube"
            override suspend fun probeArtist(key: CatalogKey): ArtistCatalogProbeResult =
                probeArtistDirect(key, budget)
            override suspend fun searchArtists(query: String): List<CatalogArtist> =
                budget.request("youtube") { youtube.searchCatalog(query, CatalogKind.ARTIST) }
                    .filterIsInstance<CatalogArtist>()
        },
        object : ArtistCatalogSource {
            override val name = "soundcloud"
            override suspend fun probeArtist(key: CatalogKey): ArtistCatalogProbeResult =
                probeArtistDirect(key, budget)
            override suspend fun searchArtists(query: String): List<CatalogArtist> =
                budget.request("soundcloud") { soundCloud.searchCatalog(query, CatalogKind.ARTIST) }
                    .filterIsInstance<CatalogArtist>()
        },
        object : ArtistCatalogSource {
            override val name = "local"
            override val isLocal = true
            override suspend fun probeArtist(key: CatalogKey): ArtistCatalogProbeResult =
                probeArtistDirect(key)
            override suspend fun searchArtists(query: String): List<CatalogArtist> =
                withContext(Dispatchers.IO) { searchDevice(query, CatalogKind.ARTIST).filterIsInstance<CatalogArtist>() }
        },
    )

    internal suspend fun artistKeyForTrack(trackId: String, name: String): CatalogKey? = withContext(Dispatchers.IO) {
        val source = dao.track(trackId)?.source ?: trackId.substringBefore(':')
        val nameKey = normalizeTagKey(name)
        if (source != "local" && !preferences.appearance.first().offline) {
            val catalogSource = if (source == "soundcloud") "soundcloud" else "youtube"
            val match = try {
                withTimeoutOrNull(6_000) {
                    search(name, catalogSource, CatalogKind.ARTIST) {}
                        .firstOrNull { normalizeTagKey(it.title) == nameKey }?.key
                }
            } catch (_: IOException) {
                null
            }
            if (match != null) return@withContext match
        }
        val key = deviceKey(source, nameKey)
        try {
            deviceArtist(key)
            key
        } catch (_: SourceFailure) {
            null
        }
    }

    internal fun cachedArtistAvatar(artistName: String): ResolvedArtistAvatar? {
        val key = HomeRecordingIdentity.artistKey(artistName)
        return artistAvatars.get(key)
    }

    internal suspend fun clearArtistAvatarCache() = artistAvatars.clear()

    /**
     * Resolves an artist's avatar (and catalog key) using Soneth's existing
     * Artist Search providers (YouTube Music, then SoundCloud), caching hits
     * on disk and in memory so «Твой звук» opens immediately on repeat visits.
     */
    internal suspend fun resolveArtistAvatar(
        artistName: String,
        forceRefresh: Boolean = false,
    ): ResolvedArtistAvatar = withContext(Dispatchers.IO) {
        val term = artistName.trim()
        val cacheKey = HomeRecordingIdentity.artistKey(term)
        if (term.isEmpty() || cacheKey.isEmpty()) return@withContext ResolvedArtistAvatar()
        if (!forceRefresh) {
            artistAvatars.get(cacheKey)?.let { return@withContext it }
        }
        if (preferences.appearance.first().offline) {
            return@withContext artistAvatars.get(cacheKey) ?: ResolvedArtistAvatar()
        }
        val nameKey = normalizeTagKey(term)
        fun pickBest(hits: List<CatalogHit>): CatalogArtist? {
            val artists = hits.filterIsInstance<CatalogArtist>()
            val exact = artists.filter { normalizeTagKey(it.title) == nameKey }
            val candidates = exact.ifEmpty {
                artists.filter {
                    val normalized = normalizeTagKey(it.title)
                    normalized.startsWith(nameKey) || nameKey.startsWith(normalized) || normalized.contains(nameKey)
                }
            }.ifEmpty { artists.take(2) }
            return candidates.firstOrNull { it.artwork.isNotBlank() && it.verified }
                ?: candidates.firstOrNull { it.artwork.isNotBlank() }
                ?: exact.firstOrNull()
                ?: candidates.firstOrNull()
        }
        suspend fun queryProvider(source: String): CatalogArtist? = try {
            withTimeoutOrNull(6_000) { pickBest(search(term, source, CatalogKind.ARTIST) {}) }
        } catch (_: Exception) {
            null
        }

        val ytHit = queryProvider("youtube")
        var bestKey = ytHit?.key
        var bestUrl = ytHit?.artwork.orEmpty().trim()

        if (bestUrl.isEmpty()) {
            val scHit = queryProvider("soundcloud")
            if (scHit != null) {
                if (bestKey == null) bestKey = scHit.key
                if (scHit.artwork.isNotBlank()) bestUrl = scHit.artwork.trim()
            }
        }
        if (bestUrl.isEmpty() && bestKey != null) {
            bestUrl = try {
                withTimeoutOrNull(4_500) { artist(bestKey).artist.artwork.trim() }.orEmpty()
            } catch (_: Exception) {
                ""
            }
        }

        val resolved = ResolvedArtistAvatar(bestUrl, bestKey)
        artistAvatars.put(cacheKey, resolved)
        resolved
    }

    suspend fun artistReleases(key: CatalogKey): List<CatalogAlbum> = withContext(Dispatchers.IO) {
        validate(key, CatalogKind.ARTIST)
        when (key.source) {
            "youtube" -> releases.cached(key) { bounded { youtube.artistReleases(youtubeArtist(key)) } }
            "soundcloud" -> releases.cached(key) { bounded { soundCloud.artistReleases(key) } }
            else -> deviceArtist(key).second.filter { knownAlbum(it.album) }
                .groupBy { it.albumIdentity() }.entries.map { (identity, rows) -> deviceRelease(identity, rows) }
                .sortedBy { it.title.lowercase(Locale.ROOT) }
        }
    }

    suspend fun artistTracks(key: CatalogKey): List<Track> = withContext(Dispatchers.IO) {
        validate(key, CatalogKind.ARTIST)
        when (key.source) {
            "youtube" -> artistRecordings.cached(key) { bounded { youtube.artistTracks(youtubeArtist(key)) } }
            "soundcloud" -> artistRecordings.cached(key) { bounded { soundCloud.artistTracks(key) } }
            else -> tracks(deviceArtist(key).second)
        }
    }

    suspend fun album(key: CatalogKey): AlbumPage = withContext(Dispatchers.IO) {
        validate(key, CatalogKind.ALBUM)
        when (key.source) {
            "youtube" -> albums.cached(key) { bounded { youtube.albumPage(key) } }
            "soundcloud" -> albums.cached(key) { bounded { soundCloud.albumPage(key) } }
            else -> deviceAlbum(key)
        }
    }

    private suspend fun youtubeArtist(key: CatalogKey): YouTubeArtistPage =
        youtubeArtists.cached(key) { bounded { youtube.artistPage(key) } }

    private suspend fun requireOnline() {
        if (preferences.appearance.first().offline) throw SourceFailure("В офлайн-режиме доступна музыка на устройстве")
    }

    private suspend fun validate(key: CatalogKey, kind: CatalogKind) {
        if (!key.isValid(kind)) throw SourceFailure("Некорректный идентификатор каталога")
        if (key.source != "local") requireOnline()
    }

    private suspend fun <T : Any> bounded(load: suspend () -> T): T =
        withTimeoutOrNull(20_000) { load() } ?: throw SourceFailure("Источник не ответил вовремя. Повторите попытку")

    private suspend fun <T : Any> LruCache<CatalogKey, Cached<T>>.cached(key: CatalogKey, load: suspend () -> T): T {
        get(key)?.takeIf { android.os.SystemClock.elapsedRealtime() - it.storedAt < 600_000 }?.let { return it.value }
        val value = load()
        currentCoroutineContext().ensureActive()
        put(key, Cached(value))
        return value
    }

    // Device rows have tags but may lack catalog IDs. Their keys stay in the device
    // namespace, scoped to the original source, normalized artist/collaborator tag and album tag.
    private data class DeviceArtist(val source: String, val keyName: String, val displayName: String) {
        fun key() = deviceKey(source, keyName)
        override fun equals(other: Any?): Boolean =
            other is DeviceArtist && source == other.source && keyName == other.keyName
        override fun hashCode(): Int = 31 * source.hashCode() + keyName.hashCode()
    }

    private data class DeviceAlbum(val owner: DeviceArtist, val keyTitle: String, val displayTitle: String) {
        fun key() = deviceKey(owner.source, owner.keyName, keyTitle)
        override fun equals(other: Any?): Boolean =
            other is DeviceAlbum && owner == other.owner && keyTitle == other.keyTitle
        override fun hashCode(): Int = 31 * owner.hashCode() + keyTitle.hashCode()
    }

    private fun SearchTrack.artistIdentity(): DeviceArtist {
        val display = artist.trim().replace(tagWhitespaceRegex, " ")
        return DeviceArtist(source, normalizeTagKey(display), display)
    }

    private fun SearchTrack.albumIdentity(): DeviceAlbum {
        val primary = primaryArtistName(artist)
        val owner = DeviceArtist(source, normalizeTagKey(primary), primary)
        val displayTitle = album.trim().replace(tagWhitespaceRegex, " ")
        return DeviceAlbum(owner, normalizeTagKey(displayTitle), displayTitle)
    }

    private fun SearchTrack.collaboratorIdentities(): List<DeviceArtist> =
        collaboratorNames(artist).map { name -> DeviceArtist(source, normalizeTagKey(name), name) }

    private suspend fun deviceRows(accept: (SearchTrack) -> Boolean): List<SearchTrack> =
        dao.playableSearchTracks().filter(accept)

    private suspend fun searchDevice(term: String, kind: CatalogKind): List<CatalogHit> = when (kind) {
        CatalogKind.ARTIST -> deviceRows { knownArtist(it.artist) && matchesLocalSearch(term, it.artist) }
            .map { it.artistIdentity() }.distinct().take(100).map { CatalogArtist(it.key(), it.displayName) }
        CatalogKind.ALBUM -> deviceRows { knownAlbum(it.album) && matchesLocalSearch(term, it.album, it.artist) }
            .groupBy { it.albumIdentity() }.entries.take(100).map { (identity, rows) -> deviceRelease(identity, rows) }
        CatalogKind.PLAYLIST -> emptyList()
    }

    internal fun deviceSearchHits(artists: Collection<SearchTrack>, albums: Collection<SearchTrack>): List<CatalogHit> =
        artists.filter { knownArtist(it.artist) }.map { row ->
            val artist = row.artistIdentity()
            CatalogArtist(artist.key(), artist.displayName, row.coverUrl)
        } + albums.filter { knownAlbum(it.album) }.map { row ->
            deviceRelease(row.albumIdentity(), listOf(row)).copy(trackCount = null)
        }

    private suspend fun deviceArtist(key: CatalogKey): Pair<DeviceArtist, List<SearchTrack>> {
        val all = deviceRows { knownArtist(it.artist) }
        val matching = all.filter { row ->
            row.artistIdentity().key() == key ||
                row.albumIdentity().owner.key() == key ||
                row.collaboratorIdentities().any { it.key() == key }
        }
        if (matching.isEmpty()) throw SourceFailure("Исполнитель отсутствует на устройстве")
        val exact = matching.firstOrNull { it.artistIdentity().key() == key }?.artistIdentity()
            ?: matching.firstOrNull { it.albumIdentity().owner.key() == key }?.albumIdentity()?.owner
            ?: matching.firstNotNullOf { row -> row.collaboratorIdentities().firstOrNull { it.key() == key } }
        return exact to matching
    }

    private suspend fun deviceAlbum(key: CatalogKey): AlbumPage {
        val entries = deviceRows { knownAlbum(it.album) }.groupBy { it.albumIdentity() }
        val (identity, rows) = entries.entries.firstOrNull { it.key.key() == key }
            ?: throw SourceFailure("Альбом отсутствует на устройстве")
        val tracks = tracks(rows)
        val tagged = tracks.map { track ->
            currentCoroutineContext().ensureActive()
            track to deviceOrder(track)
        }
        val order = sortDeviceAlbumTracks(tagged)
        val year = tagged.mapNotNull { it.second?.year }.distinct().singleOrNull()
        val album = deviceRelease(identity, rows).copy(year = year)
        return AlbumPage(album, order.map { it.copy(coverUrl = it.coverUrl.ifBlank { album.artwork }) })
    }

    private fun deviceRelease(identity: DeviceAlbum, rows: List<SearchTrack>): CatalogAlbum {
        val art = rows.firstNotNullOfOrNull { it.coverUrl.takeIf(String::isNotBlank) }.orEmpty()
        val title = rows.firstNotNullOfOrNull { it.album.trim().replace(tagWhitespaceRegex, " ").takeIf(String::isNotBlank) }
            ?: identity.displayTitle
        val artist = identity.owner.takeIf { knownArtist(it.displayName) }?.let { AlbumArtist(it.displayName, it.key()) }
        return CatalogAlbum(identity.key(), title, art, listOfNotNull(artist), trackCount = rows.size, type = ReleaseType.ALBUM)
    }

    private suspend fun tracks(rows: List<SearchTrack>): List<Track> = rows.chunked(500).flatMap { batch ->
        val found = dao.tracks(batch.map { it.id }).associateBy { it.id }
        batch.mapNotNull { found[it.id] }
    }

    private fun deviceOrder(track: Track): DeviceTrackOrder? {
        if (track.localUri.isBlank()) return null
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(context, track.localUri.toUri())
            fun number(tag: Int) = reader.extractMetadata(tag)?.substringBefore('/')?.toIntOrNull()?.takeIf { it > 0 }
            DeviceTrackOrder(number(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER),
                number(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER), number(MediaMetadataRetriever.METADATA_KEY_YEAR))
        } catch (_: Exception) {
            null
        } finally {
            runCatching { reader.release() }
        }
    }

    companion object {
        private val tagWhitespaceRegex = Regex("\\s+")
        private val collaboratorSeparator = Regex("(?i)\\s*(?:,|;|&|\\bfeat(?:uring)?\\.?\\s+|\\bft\\.?\\s+)\\s*")

        internal fun normalizeTagKey(value: String): String =
            Normalizer.normalize(value, Normalizer.Form.NFKC).trim().replace(tagWhitespaceRegex, " ")
                .lowercase(Locale.ROOT).replace('ё', 'е')

        internal fun primaryArtistName(artist: String): String {
            val cleaned = artist.trim().replace(tagWhitespaceRegex, " ")
            return collaboratorNames(cleaned).firstOrNull() ?: cleaned
        }

        internal fun collaboratorNames(artist: String): List<String> =
            collaboratorSeparator.split(artist.trim().replace(tagWhitespaceRegex, " "))
                .map { it.trim() }.filter(String::isNotEmpty)

        private fun knownArtist(value: String) = normalizeTagKey(value) !in
            setOf("", "неизвестный исполнитель", "unknown artist", "<unknown>")
        private fun knownAlbum(value: String) = normalizeTagKey(value) !in
            setOf("", "неизвестный альбом", "unknown album", "<unknown>", "—", "-")

        internal fun deviceKey(vararg tags: String): CatalogKey {
            val bytes = tags.joinToString("") { "${it.length}:$it" }.toByteArray()
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).toHexStringCompat()
            return CatalogKey("local", hash)
        }
    }
}

internal data class DeviceTrackOrder(val track: Int?, val disc: Int?, val year: Int?)

internal fun <T> sortDeviceAlbumTracks(tagged: List<Pair<T, DeviceTrackOrder?>>): List<T> {
    if (tagged.none { it.second?.track != null }) return tagged.map { it.first }
    return tagged.mapIndexed { index, pair -> Triple(pair.first, pair.second, index) }
        .sortedWith(
            compareBy<Triple<T, DeviceTrackOrder?, Int>, Int?>(nullsLast()) {
                it.second?.disc ?: if (it.second?.track != null) 1 else null
            }
                .thenBy(nullsLast()) { it.second?.track }
                .thenBy { it.third }
        )
        .map { it.first }
}

private fun ByteArray.toHexStringCompat(): String {
    val hex = "0123456789abcdef"
    return buildString(size * 2) {
        for (byte in this@toHexStringCompat) {
            val value = byte.toInt() and 0xff
            append(hex[value ushr 4])
            append(hex[value and 15])
        }
    }
}
