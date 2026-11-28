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
import java.security.MessageDigest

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
    private val albums = LruCache<CatalogKey, Cached<AlbumPage>>(64)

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
                ArtistPage(CatalogArtist(key, identity.artist), "", tracks(rows))
            }
        }
    }

    suspend fun artistReleases(key: CatalogKey): List<CatalogAlbum> = withContext(Dispatchers.IO) {
        validate(key, CatalogKind.ARTIST)
        when (key.source) {
            "youtube" -> releases.cached(key) { bounded { youtube.artistReleases(youtubeArtist(key)) } }
            "soundcloud" -> releases.cached(key) { bounded { soundCloud.artistReleases(key) } }
            else -> deviceArtist(key).second.filter { knownAlbum(it.album) }
                .groupBy { it.albumIdentity() }.entries.map { (identity, rows) -> deviceRelease(identity, rows) }
                .sortedBy { it.title.lowercase() }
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
    // namespace, scoped to the original source, artist tag and (for releases) album tag.
    private data class DeviceArtist(val source: String, val artist: String) {
        fun key() = deviceKey(source, artist)
    }
    private data class DeviceAlbum(val owner: DeviceArtist, val title: String) {
        fun key() = deviceKey(owner.source, owner.artist, title)
    }

    private fun SearchTrack.artistIdentity() = DeviceArtist(source, artist.trim())
    private fun SearchTrack.albumIdentity() = DeviceAlbum(artistIdentity(), album.trim())

    private suspend fun deviceRows(accept: (SearchTrack) -> Boolean): List<SearchTrack> {
        val rows = mutableListOf<SearchTrack>()
        var offset = 0
        do {
            currentCoroutineContext().ensureActive()
            val page = dao.searchPage(500, offset)
            rows += page.filter(accept)
            offset += page.size
        } while (page.size == 500)
        return rows
    }

    private suspend fun searchDevice(term: String, kind: CatalogKind): List<CatalogHit> = when (kind) {
        CatalogKind.ARTIST -> deviceRows { knownArtist(it.artist) && it.artist.contains(term, true) }
            .map { it.artistIdentity() }.distinct().take(100).map { CatalogArtist(it.key(), it.artist) }
        CatalogKind.ALBUM -> deviceRows { knownAlbum(it.album) && it.album.contains(term, true) }
            .groupBy { it.albumIdentity() }.entries.take(100).map { (identity, rows) -> deviceRelease(identity, rows) }
    }

    internal fun deviceSearchHits(artists: Collection<SearchTrack>, albums: Collection<SearchTrack>): List<CatalogHit> =
        artists.filter { knownArtist(it.artist) }.map { row ->
            val artist = row.artistIdentity()
            CatalogArtist(artist.key(), artist.artist, row.coverUrl)
        } + albums.filter { knownAlbum(it.album) }.map { row ->
            deviceRelease(row.albumIdentity(), listOf(row)).copy(trackCount = null)
        }

    private suspend fun deviceArtist(key: CatalogKey): Pair<DeviceArtist, List<SearchTrack>> {
        val matches = deviceRows { knownArtist(it.artist) }.groupBy { it.artistIdentity() }
        val entry = matches.entries.firstOrNull { it.key.key() == key } ?: throw SourceFailure("Исполнитель отсутствует на устройстве")
        return entry.key to entry.value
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
        val order = if (tagged.all { it.second?.track != null }) tagged.sortedWith(
            compareBy<Pair<Track, DeviceOrder?>> { it.second?.disc ?: 1 }.thenBy { it.second?.track }
        ).map { it.first } else tracks
        val year = tagged.mapNotNull { it.second?.year }.distinct().singleOrNull()
        val album = deviceRelease(identity, rows).copy(year = year)
        return AlbumPage(album, order.map { it.copy(coverUrl = it.coverUrl.ifBlank { album.artwork }) })
    }

    private fun deviceRelease(identity: DeviceAlbum, rows: List<SearchTrack>): CatalogAlbum {
        val art = rows.firstNotNullOfOrNull { it.coverUrl.takeIf(String::isNotBlank) }.orEmpty()
        val artist = identity.owner.takeIf { knownArtist(it.artist) }?.let { AlbumArtist(it.artist, it.key()) }
        return CatalogAlbum(identity.key(), identity.title, art, listOfNotNull(artist), trackCount = rows.size, type = ReleaseType.ALBUM)
    }

    private suspend fun tracks(rows: List<SearchTrack>): List<Track> = rows.chunked(500).flatMap { batch ->
        val found = dao.tracks(batch.map { it.id }).associateBy { it.id }
        batch.mapNotNull { found[it.id] }
    }

    private data class DeviceOrder(val track: Int?, val disc: Int?, val year: Int?)

    private fun deviceOrder(track: Track): DeviceOrder? {
        if (track.localUri.isBlank()) return null
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(context, track.localUri.toUri())
            fun number(tag: Int) = reader.extractMetadata(tag)?.substringBefore('/')?.toIntOrNull()?.takeIf { it > 0 }
            DeviceOrder(number(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER),
                number(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER), number(MediaMetadataRetriever.METADATA_KEY_YEAR))
        } catch (_: Exception) {
            null
        } finally {
            runCatching { reader.release() }
        }
    }

    companion object {
        private fun knownArtist(value: String) = value.trim().lowercase() !in
            setOf("", "неизвестный исполнитель", "unknown artist", "<unknown>")
        private fun knownAlbum(value: String) = value.trim().lowercase() !in
            setOf("", "неизвестный альбом", "unknown album", "<unknown>", "—", "-")

        private fun deviceKey(vararg tags: String): CatalogKey {
            val bytes = tags.joinToString("") { "${it.length}:$it" }.toByteArray()
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).toHexStringCompat()
            return CatalogKey("local", hash)
        }
    }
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
