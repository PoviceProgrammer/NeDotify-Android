package ru.nedotify.app.data

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.Locale

/**
 * Public Deezer playlist catalog (no auth needed for public data):
 * `GET /search/playlist?q=&limit=&index=`, `GET /playlist/{id}` and
 * `GET /playlist/{id}/tracks?index=&limit=` on api.deezer.com.
 *
 * Search rows expose `picture_big/medium` artwork and the owner under
 * `user.name`; the detail object uses `creator.name`. Both spellings (plus the
 * `cover_*` track-album names) are accepted. All failures are thrown as
 * [SourceFailure] (quota -> HTTP 429, mirroring [ExtraTrackSources]) — this
 * client never swallows an error into an empty list. The only silent cases
 * are a blank query / malformed playlist id, which cost no request.
 */
internal class DeezerPlaylists(
    private val network: MusicNetwork,
    private val budget: SearchProviderBudget,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun search(query: String, limit: Int = 20, index: Int = 0): List<MusicSearchHit.Playlist> =
        searchPage(query, limit, index).items

    suspend fun searchPage(query: String, limit: Int = 20, index: Int = 0): DeezerPage<MusicSearchHit.Playlist> {
        val term = query.trim().take(MAX_QUERY_LENGTH)
        if (term.isEmpty()) return DeezerPage(emptyList())
        val pageLimit = limit.coerceIn(1, MAX_PAGE_LIMIT)
        val pageIndex = index.coerceAtLeast(0)
        val key = "search:${searchText(term)}:$pageIndex:$pageLimit"
        cacheGet<DeezerPage<MusicSearchHit.Playlist>>(key)?.let { return it }
        val url = SEARCH_ENDPOINT.toHttpUrl().newBuilder()
            .addQueryParameter("q", term)
            .addQueryParameter("limit", pageLimit.toString())
            .addQueryParameter("index", pageIndex.toString())
            .build()
        val page = parseDeezerPlaylistSearch(fetch(url.toString(), SEARCH_RESPONSE_BYTES), pageIndex, pageLimit)
        cachePut(key, page)
        return page
    }

    /** Playlist metadata, or null for a malformed id / a playlist Deezer does not know (error code 800). */
    suspend fun playlist(id: String): DeezerPlaylist? {
        val clean = id.trim().takeIf { validExtraTrackId("deezer", it) } ?: return null
        cacheGet<DeezerPlaylist>("playlist:$clean")?.let { return it }
        val root = try {
            fetch("https://api.deezer.com/playlist/$clean", DETAIL_RESPONSE_BYTES)
        } catch (_: DeezerPlaylistNotFound) {
            return null
        }
        val info = parseDeezerPlaylistRow(root)?.takeIf { it.id == clean } ?: return null
        cachePut("playlist:$clean", info)
        return info
    }

    suspend fun tracks(id: String, limit: Int = 50, index: Int = 0): List<Track> =
        tracksPage(id, limit, index).items

    /**
     * One page of catalogue tracks via [deezerTrack]. Tracks stay source
     * "deezer"; playback resolution falls back to YouTube/SoundCloud through
     * DownloadAndPlaybackPolicy, so no substitute song is inserted here.
     */
    suspend fun tracksPage(id: String, limit: Int = 50, index: Int = 0): DeezerPage<Track> {
        val clean = id.trim().takeIf { validExtraTrackId("deezer", it) } ?: return DeezerPage(emptyList())
        val pageLimit = limit.coerceIn(1, MAX_PAGE_LIMIT)
        val pageIndex = index.coerceAtLeast(0)
        val key = "tracks:$clean:$pageIndex:$pageLimit"
        cacheGet<DeezerPage<Track>>(key)?.let { return it }
        val url = "https://api.deezer.com/playlist/$clean/tracks".toHttpUrl().newBuilder()
            .addQueryParameter("limit", pageLimit.toString())
            .addQueryParameter("index", pageIndex.toString())
            .build()
        val page = parseDeezerTrackPage(fetch(url.toString(), TRACKS_RESPONSE_BYTES), pageIndex, pageLimit)
        cachePut(key, page)
        return page
    }

    /**
     * Fetches inside the shared provider budget (single "deezer" permit, so
     * playlist calls serialize against track catalogue calls) and maps the
     * Deezer error object to a thrown [SourceFailure]. Budget timeouts become
     * [SourceConnectionFailure] while real coroutine cancellation propagates.
     */
    private suspend fun fetch(url: String, maxBytes: Int): JSONObject = try {
        budget.request("deezer", timeoutMs = REQUEST_TIMEOUT_MS) {
            val root = sourceObject(network.get(url, maxBytes = maxBytes))
            root.optJSONObject("error")?.let { error ->
                if (error.optInt("code") == DEEZER_NO_DATA_CODE) throw DeezerPlaylistNotFound()
                throw deezerFailureFor(error)
            }
            root
        }
    } catch (timeout: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        throw SourceConnectionFailure("Deezer не ответил вовремя. Повторите попытку", timeout)
    }

    // In-memory LRU only, successful results only, 5-minute TTL.
    private class CacheEntry(val value: Any, val expiresAt: Long)

    private val cacheLock = Any()
    private val cache = LinkedHashMap<String, CacheEntry>(16, 0.75f, true)

    private fun <T> cacheGet(key: String): T? = synchronized(cacheLock) {
        val entry = cache[key] ?: return null
        if (now() >= entry.expiresAt) {
            cache.remove(key)
            return null
        }
        @Suppress("UNCHECKED_CAST")
        entry.value as T
    }

    private fun <T> cachePut(key: String, value: T) {
        synchronized(cacheLock) {
            cache[key] = CacheEntry(value as Any, now() + CACHE_TTL_MS)
            while (cache.size > MAX_CACHE_ENTRIES) cache.remove(cache.keys.first())
        }
    }

    private companion object {
        const val REQUEST_TIMEOUT_MS = 6_000L
        const val MAX_QUERY_LENGTH = 200
        const val MAX_PAGE_LIMIT = 100
        const val SEARCH_RESPONSE_BYTES = 2 * 1024 * 1024
        const val TRACKS_RESPONSE_BYTES = 2 * 1024 * 1024
        const val DETAIL_RESPONSE_BYTES = 4 * 1024 * 1024
        const val CACHE_TTL_MS = 300_000L
        const val MAX_CACHE_ENTRIES = 48
        const val SEARCH_ENDPOINT = "https://api.deezer.com/search/playlist"
        const val DEEZER_NO_DATA_CODE = 800
    }
}

/** Deezer error code 800 ("no data"): the playlist id does not exist. */
internal class DeezerPlaylistNotFound : SourceFailure("Плейлист Deezer не найден", httpCode = 404)

internal data class DeezerPlaylist(
    val id: String,
    val title: String,
    val artwork: String = "",
    val owner: String = "",
    val trackCount: Int? = null,
    val url: String,
) {
    fun toHit(): MusicSearchHit.Playlist =
        MusicSearchHit.Playlist("deezer", id, title, artwork, owner, trackCount, url, smart = false)
}

internal data class DeezerPage<T>(
    val items: List<T>,
    val total: Int? = null,
    val nextIndex: Int? = null,
) {
    val hasMore: Boolean get() = nextIndex != null
}

internal fun deezerPlaylistUrl(id: String): String = "https://www.deezer.com/playlist/$id"

/** Maps a Deezer error object: quota (code 4 / QuotaException) -> 429 like ExtraTrackSources, else generic. */
internal fun deezerFailureFor(error: JSONObject): SourceFailure {
    val code = error.optInt("code")
    val type = error.optText("type")
    val message = error.optText("message").lowercase(Locale.ROOT)
    return if (code == 4 || type.equals("QuotaException", ignoreCase = true) || "quota" in message) {
        SourceFailure("Deezer временно ограничил запросы", 429)
    } else {
        SourceFailure("Deezer вернул ошибку")
    }
}

internal fun parseDeezerPlaylistRow(row: JSONObject): DeezerPlaylist? {
    val id = row.optText("id").trim().takeIf { validExtraTrackId("deezer", it) } ?: return null
    val title = CommonSourceUtils.sanitizeText(row.optText("title"), 500).takeIf(String::isNotBlank) ?: return null
    val artwork = listOf("picture_big", "cover_big", "picture_medium", "cover_medium")
        .firstNotNullOfOrNull { field ->
            row.optText(field).takeIf(String::isNotBlank)?.let { extraTrackCover("deezer", it) }
                ?.takeIf(String::isNotBlank)
        }.orEmpty()
    val owner = CommonSourceUtils.sanitizeText(
        (row.optJSONObject("creator") ?: row.optJSONObject("user"))?.optText("name").orEmpty(), 300)
    val trackCount = row.optInt("nb_tracks", -1).takeIf { it > 0 }
    // The URL is built from the validated id; the payload "link" is never trusted.
    return DeezerPlaylist(id, title, artwork, owner, trackCount, deezerPlaylistUrl(id))
}

internal fun deezerPlaylistHit(row: JSONObject): MusicSearchHit.Playlist? = parseDeezerPlaylistRow(row)?.toHit()

internal fun parseDeezerPlaylistSearch(root: JSONObject, index: Int, limit: Int): DeezerPage<MusicSearchHit.Playlist> {
    val rows = root.optJSONArray("data")?.objects()
        ?: throw SourceFailure("Deezer вернул некорректный ответ поиска")
    val hits = rows.mapNotNull(::deezerPlaylistHit).distinctBy { it.id }.take(limit.coerceIn(1, 100))
    return DeezerPage(hits, deezerTotal(root), deezerNextIndex(root, index, limit, rows.size))
}

internal fun parseDeezerTrackPage(root: JSONObject, index: Int, limit: Int): DeezerPage<Track> {
    val rows = root.optJSONArray("data")?.objects()
        ?: throw SourceFailure("Deezer вернул некорректный ответ")
    val tracks = rows.mapNotNull(::deezerTrack).distinctBy { it.id }.take(limit.coerceIn(1, 100))
    return DeezerPage(tracks, deezerTotal(root), deezerNextIndex(root, index, limit, rows.size))
}

private fun deezerTotal(root: JSONObject): Int? = root.optInt("total", -1).takeIf { it >= 0 }

internal fun deezerNextIndex(root: JSONObject, index: Int, limit: Int, rawCount: Int): Int? {
    root.optText("next").trim().toHttpUrlOrNull()?.queryParameter("index")?.toIntOrNull()
        ?.takeIf { it > index }?.let { return it }
    if (rawCount <= 0) return null
    val advanced = index + rawCount
    val total = deezerTotal(root)
    if (total != null) return advanced.takeIf { advanced < total }
    return advanced.takeIf { root.optText("next").isNotBlank() && rawCount >= limit.coerceAtLeast(1) }
}
