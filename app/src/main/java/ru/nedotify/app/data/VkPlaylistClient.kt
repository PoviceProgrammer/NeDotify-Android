package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal sealed interface VkLinkTarget {
    val url: HttpUrl

    data class Playlist(
        val ownerId: String,
        val playlistId: String,
        val accessHash: String = "",
        override val url: HttpUrl,
        val isAlbum: Boolean = false,
    ) : VkLinkTarget

    data class ProfileAudios(
        val ownerId: String,
        override val url: HttpUrl,
    ) : VkLinkTarget

    data class ShortLink(
        override val url: HttpUrl,
    ) : VkLinkTarget
}

internal sealed interface VkCollectionResult {
    data class Tracks(val preview: ParsedPlaylistPreview) : VkCollectionResult
    data class Playlists(val title: String, val items: List<CatalogPlaylist>) : VkCollectionResult
}

internal data class VkEndpoints(
    val webBase: HttpUrl = "https://vk.com/".toHttpUrl(),
    val mobileBase: HttpUrl = "https://m.vk.com/".toHttpUrl(),
    val allowedHosts: Set<String> = DEFAULT_ALLOWED_HOSTS,
) {
    init {
        listOf(webBase, mobileBase).forEach {
            require(it.isHttps || it.host in LOCAL_HOSTS) { "VK endpoints require HTTPS" }
            require(it.username.isEmpty() && it.password.isEmpty() && it.fragment == null && it.query == null) {
                "VK origins must not contain credentials or query parameters"
            }
        }
    }

    val isLocalTest: Boolean get() = webBase.host in LOCAL_HOSTS

    fun isAllowedUrl(url: HttpUrl): Boolean {
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        val host = url.host.lowercase(Locale.ROOT)
        if (host in DEFAULT_ALLOWED_HOSTS) return url.isHttps && url.port == 443
        if (!isLocalTest || host !in allowedHosts) return false
        return (url.scheme == webBase.scheme && url.port == webBase.port) ||
            (url.scheme == mobileBase.scheme && url.port == mobileBase.port)
    }

    companion object {
        private val LOCAL_HOSTS = setOf("127.0.0.1", "::1", "localhost")
        val DEFAULT_ALLOWED_HOSTS = setOf(
            "vk.com", "www.vk.com", "m.vk.com",
            "vk.ru", "www.vk.ru", "m.vk.ru",
            "music.vk.com", "vk.cc",
        )
        val AUTH_HOSTS = setOf("id.vk.com", "id.vk.ru", "login.vk.com", "login.vk.ru")
    }
}

internal class VkChallengeFailure(
    message: String,
    retryAfter: String? = "60",
) : SourceFailure(message, httpCode = 403, retryAfter = retryAfter)

private data class CachedVkStream(val url: String, val mimeType: String, val expiresAt: Long)

private class VkMemoryCookieJar(
    private val isAllowedHost: (String) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) : CookieJar {
    private val store = ConcurrentHashMap<String, ConcurrentHashMap<String, Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!isAllowedHost(url.host.lowercase(Locale.ROOT))) return
        val currentTime = now()
        cookies.forEach { cookie ->
            val domain = cookie.domain.lowercase(Locale.ROOT)
            val map = store.computeIfAbsent(domain) { ConcurrentHashMap() }
            val key = "${cookie.name}|${cookie.path}"
            if (cookie.expiresAt <= currentTime) {
                map.remove(key)
            } else {
                if (map.size >= 128 && !map.containsKey(key)) {
                    map.entries.removeIf { it.value.expiresAt <= currentTime }
                    if (map.size >= 128) map.keys.firstOrNull()?.let(map::remove)
                }
                map[key] = cookie
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val host = url.host.lowercase(Locale.ROOT)
        if (!isAllowedHost(host)) return emptyList()
        val currentTime = now()
        val result = mutableListOf<Cookie>()
        store.forEach { (domain, cookies) ->
            val iterator = cookies.entries.iterator()
            while (iterator.hasNext()) {
                val cookie = iterator.next().value
                if (cookie.expiresAt <= currentTime) {
                    iterator.remove()
                } else if (cookie.matches(url) && (host == domain || host.endsWith(".$domain"))) {
                    result += cookie
                }
            }
        }
        return result
    }

    fun hasCookies(): Boolean = store.values.any { it.isNotEmpty() }
}

internal class VkPlaylistClient(
    private val network: MusicNetwork,
    private val endpoints: VkEndpoints = VkEndpoints(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val flightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sharedCookieJar = VkMemoryCookieJar({ it in endpoints.allowedHosts }, now)
    private val sharedHttp: OkHttpClient by lazy {
        network.http.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(sharedCookieJar)
            .build()
    }
    private data class FetchedPlaylistPage(val url: HttpUrl, val parsed: ParsedVkPage)
    private val playlistPageFlights = ConcurrentHashMap<String, Deferred<FetchedPlaylistPage?>>()

    private val streamCache = object : LinkedHashMap<String, CachedVkStream>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedVkStream>?): Boolean = size > 200
    }
    private val reloadKeys = object : LinkedHashMap<String, VkAudioReloadKeys>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VkAudioReloadKeys>?): Boolean = size > 500
    }
    private val trackAccessKeys = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 500
    }
    private val trackOffsets = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > 500
    }

    private fun newSession(): VkSession = VkSession(sharedHttp)

    private fun cacheParsedTrack(entry: ParsedVkTrack) {
        extractTrackAccessKey(entry.track.pageUrl)?.let { accessKey ->
            synchronized(trackAccessKeys) { trackAccessKeys[entry.track.id] = accessKey }
        }
        entry.reloadKeys?.let { keys ->
            synchronized(reloadKeys) { reloadKeys[entry.track.id] = keys }
        }
        entry.stream?.let { cachedStream ->
            if (cachedStream.expiresAt > now() + 60_000L && MediaUrlPolicy.accepts("vk", cachedStream.url)) {
                synchronized(streamCache) { streamCache[entry.track.key] = cachedStream }
            }
        }
    }

    private suspend fun fetchPlaylistPageCoalesced(
        playlist: VkLinkTarget.Playlist,
        origin: HttpUrl,
    ): FetchedPlaylistPage? {
        val flightKey = "${origin.host}:${origin.port}|${playlist.ownerId}_${playlist.playlistId}_${playlist.accessHash}|${playlist.isAlbum}"
        var created = false
        val deferred = playlistPageFlights.compute(flightKey) { _, existing ->
            if (existing != null && existing.isActive) {
                existing
            } else {
                created = true
                flightScope.async(start = CoroutineStart.LAZY) {
                    val session = newSession()
                    session.initOrigin(origin)
                    val page = session.get(buildPlaylistPageUrl(session.activeOrigin, playlist))
                    val parsed = parseVkPageData(page.body, playlist.ownerId, playlist.playlistId, page.url)
                    for (entry in parsed.tracks) {
                        cacheParsedTrack(entry)
                    }
                    FetchedPlaylistPage(page.url, parsed)
                }
            }
        }!!
        if (created) {
            deferred.invokeOnCompletion { playlistPageFlights.remove(flightKey, deferred) }
            deferred.start()
        }
        return deferred.await()
    }

    suspend fun playlistPreview(target: VkLinkTarget, onExtracted: (Int) -> Unit = {}): ParsedPlaylistPreview =
        withContext(Dispatchers.IO) {
            when (val collection = loadCollection(target, preferTracks = true, onExtracted = onExtracted)) {
                is VkCollectionResult.Tracks -> collection.preview
                is VkCollectionResult.Playlists -> {
                    val first = collection.items.firstOrNull()
                        ?: throw SourceFailure("VK не показал доступные треки или плейлисты на этой странице")
                    val sub = PlaylistLink.parse(first.pageUrl) as? PlaylistLink.Vk
                        ?: throw SourceFailure("VK не вернул ссылку на плейлист")
                    playlistPreview(sub.target, onExtracted)
                }
            }
        }

    suspend fun loadCollection(
        target: VkLinkTarget,
        preferTracks: Boolean = false,
        onExtracted: (Int) -> Unit = {},
    ): VkCollectionResult = withContext(Dispatchers.IO) {
        val session = newSession()
        val resolved = resolveShortLink(session, target)
        when (resolved) {
            is VkLinkTarget.Playlist -> VkCollectionResult.Tracks(fetchPlaylist(session, resolved, onExtracted))
            is VkLinkTarget.ProfileAudios -> fetchProfileCollection(session, resolved, preferTracks, onExtracted)
            is VkLinkTarget.ShortLink -> throw SourceFailure("Короткая ссылка VK не ведёт на плейлист")
        }
    }

    internal fun invalidateStream(id: String) {
        synchronized(streamCache) { streamCache.remove(id) }
    }

    suspend fun resolve(track: Track): ResolvedStream = withContext(Dispatchers.IO) {
        if (!vkTrackIdRegex.matches(track.sourceId)) {
            throw TerminalRecordingFailure("Трек VK не содержит идентификатора аудио")
        }
        synchronized(streamCache) {
            val cached = streamCache[track.id]
            if (cached != null) {
                if (cached.expiresAt > now() + 60_000L && MediaUrlPolicy.accepts("vk", cached.url)) {
                    cached
                } else {
                    streamCache.remove(track.id)
                    null
                }
            } else null
        }?.let { return@withContext ResolvedStream(it.url, it.mimeType, it.expiresAt) }

        val session = newSession()
        val sourceHttpUrl = track.sourceUrl.toHttpUrlOrNull()
        val playlist = (runCatching { PlaylistLink.parse(track.sourceUrl) }.getOrNull() as? PlaylistLink.Vk)
            ?.target as? VkLinkTarget.Playlist
        session.initOrigin(playlist?.url ?: sourceHttpUrl)

        var effectivePlaylist = playlist
        var referer = playlist?.let { buildPlaylistPageUrl(session.activeOrigin, it) } ?: session.activeOrigin
        var stream: CachedVkStream? = null
        var terminalFailure: SourceFailure? = null

        fun noteTerminal(failure: SourceFailure) {
            if (terminalFailure == null && (failure is TerminalRecordingFailure || failure.httpCode in setOf(404, 410))) {
                terminalFailure = failure
            }
        }

        // Try cached reloadKeys BEFORE downloading the playlist HTML page again ([D-15]).
        var triedReloadKey: VkAudioReloadKeys? = null
        val initialRemembered = synchronized(reloadKeys) { reloadKeys[track.sourceId] }
        if (initialRemembered != null) {
            if (playlist == null && !sharedCookieJar.hasCookies()) {
                val warmupPage = try {
                    session.get(session.activeOrigin)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: SourceFailure) {
                    if (failure.httpCode in setOf(401, 403, 429, 503)) throw failure
                    noteTerminal(failure)
                    null
                } catch (_: IOException) {
                    null
                }
                if (warmupPage != null) {
                    referer = warmupPage.url
                }
            }
            triedReloadKey = initialRemembered
            val reloaded = reloadAudioStream(session, track.sourceId, initialRemembered.requestId(track.sourceId), referer)
            stream = reloaded.stream
            reloaded.terminalFailure?.let(::noteTerminal)
        }

        if (stream == null && playlist != null) {
            val fetched = try {
                fetchPlaylistPageCoalesced(playlist, session.activeOrigin)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: SourceFailure) {
                if (failure.httpCode in setOf(401, 403, 429, 503)) throw failure
                noteTerminal(failure)
                null
            } catch (_: IOException) {
                null
            }
            if (fetched != null) {
                referer = fetched.url
                val parsed = fetched.parsed
                val effectiveHash = parsed.accessHash.ifBlank { playlist.accessHash }
                if (effectiveHash != playlist.accessHash) {
                    effectivePlaylist = playlist.copy(accessHash = effectiveHash)
                }
                for (entry in parsed.tracks) {
                    cacheParsedTrack(entry)
                    if (entry.track.id == track.sourceId) {
                        if (entry.stream != null) {
                            stream = entry.stream
                        } else if (entry.restricted || entry.isPreview || entry.hasDrm) {
                            noteTerminal(TerminalRecordingFailure("VK ограничил доступ к этой записи"))
                        }
                    }
                }
            }
        }

        val remembered = synchronized(reloadKeys) { reloadKeys[track.sourceId] }
        if (stream == null && remembered != null && remembered != triedReloadKey) {
            if (playlist == null && !sharedCookieJar.hasCookies()) {
                val warmupPage = try {
                    session.get(session.activeOrigin)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: SourceFailure) {
                    if (failure.httpCode in setOf(401, 403, 429, 503)) throw failure
                    noteTerminal(failure)
                    null
                } catch (_: IOException) {
                    null
                }
                if (warmupPage != null) {
                    referer = warmupPage.url
                }
            }
            val reloaded = reloadAudioStream(session, track.sourceId, remembered.requestId(track.sourceId), referer)
            stream = reloaded.stream
            reloaded.terminalFailure?.let(::noteTerminal)
        }
        if (stream == null && effectivePlaylist != null) {
            val fromPlaylist = resolveFromPlaylist(session, effectivePlaylist, track.sourceId, referer)
            stream = fromPlaylist.stream
            fromPlaylist.terminalFailure?.let(::noteTerminal)
        }
        if (stream == null) {
            val fromTrackPage = resolveFromTrackPage(session, track)
            stream = fromTrackPage.stream
            fromTrackPage.terminalFailure?.let(::noteTerminal)
        }
        if (stream == null) {
            throw (terminalFailure ?: SourceFailure("VK не предоставил доступный поток аудио"))
        }

        val validated = MediaUrlPolicy.requireAccepted("vk", stream.url)
        val result = ResolvedStream(validated, stream.mimeType, stream.expiresAt)
        synchronized(streamCache) {
            streamCache[track.id] = CachedVkStream(result.url, result.mimeType.orEmpty(), result.expiresAt)
        }
        result
    }

    suspend fun playableOrNull(item: CatalogTrack): Track? {
        if (item.provider != "vk" || !vkTrackIdRegex.matches(item.id)) return null
        val track = Track(
            id = item.key,
            title = item.title,
            artist = item.artist.ifBlank { "Неизвестный исполнитель" },
            album = item.album,
            durationMs = item.durationMs,
            source = "vk",
            sourceId = item.id,
            sourceUrl = item.pageUrl.ifBlank { "https://vk.com/audio${item.id}" },
            coverUrl = item.coverUrl,
        )
        return try {
            val stream = resolve(track)
            val valid = when {
                stream.mimeType == "audio/mpeg" -> {
                    if (!network.probeMp3(stream.url, "vk")) false
                    else if (item.durationMs > 0) {
                        val probed = try {
                            network.probeMp3Duration(stream.url, "vk")
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: SourceFailure) {
                            if (failure.httpCode in setOf(429, 503)) throw failure
                            null
                        } catch (_: Exception) {
                            null
                        }
                        probed == null || matchesRecordingDuration(item.durationMs, probed)
                    } else true
                }
                stream.mimeType.equals("application/x-mpegURL", ignoreCase = true) ->
                    probeHlsManifest(stream.url, item.durationMs)
                else -> true
            }
            if (valid) track else null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SourceFailure) {
            if (failure is VkChallengeFailure || failure.httpCode in setOf(429, 503)) throw failure
            null
        } catch (_: Exception) {
            null
        }
    }

    internal suspend fun probeHlsManifest(url: String, expectedDurationMs: Long, depth: Int = 0): Boolean {
        val request = Request.Builder()
            .url(url)
            .tag(MediaSourceTag::class.java, MediaSourceTag("vk"))
            .build()
        val (finalUrl, body) = ProviderHttp(network.mediaHttp).textResponse(request, 512 * 1024)
        val lines = body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.firstOrNull()?.startsWith("#EXTM3U") != true) return false
        val hasUnsupportedDrm = lines.any { line ->
            (line.startsWith("#EXT-X-KEY:", ignoreCase = true) ||
                line.startsWith("#EXT-X-SESSION-KEY:", ignoreCase = true)) &&
                !line.contains("METHOD=NONE", ignoreCase = true) &&
                !line.contains("METHOD=AES-128", ignoreCase = true)
        }
        if (hasUnsupportedDrm) return false
        val isMaster = lines.any {
            it.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) ||
                it.startsWith("#EXT-X-MEDIA:", ignoreCase = true)
        }
        if (isMaster) {
            if (depth >= 2) return false
            val audioMediaUris = mutableListOf<String>()
            val otherMediaUris = mutableListOf<String>()
            val variantUris = mutableListOf<String>()
            for (line in lines) {
                if (line.startsWith("#EXT-X-MEDIA:", ignoreCase = true)) {
                    val uri = vkHlsUriPattern.find(line)?.groupValues?.get(1)?.takeIf(String::isNotBlank) ?: continue
                    if (line.contains("TYPE=AUDIO", ignoreCase = true)) audioMediaUris += uri
                    else otherMediaUris += uri
                } else if (!line.startsWith("#")) {
                    variantUris += line
                }
            }
            val candidates = (audioMediaUris + variantUris + otherMediaUris)
                .mapNotNull { finalUrl.resolve(it) }
                .filter { MediaUrlPolicy.accepts("vk", it) }
                .distinctBy { it.toString() }
                .take(3)
            if (candidates.isEmpty()) return false
            return candidates.any { candidate ->
                try {
                    probeHlsManifest(candidate.toString(), expectedDurationMs, depth + 1)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
            }
        }
        if (lines.none { it.startsWith("#EXT-X-ENDLIST", ignoreCase = true) }) return false
        var totalSeconds = 0.0
        var segments = 0
        for (line in lines) {
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                val sec = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: continue
                if (sec > 0.0) {
                    totalSeconds += sec
                    segments++
                }
            }
        }
        if (segments == 0 || totalSeconds <= 0.0) return false
        val durationMs = (totalSeconds * 1_000.0).toLong()
        return expectedDurationMs <= 0 || matchesRecordingDuration(expectedDurationMs, durationMs)
    }

    private suspend fun resolveShortLink(session: VkSession, target: VkLinkTarget): VkLinkTarget {
        if (target !is VkLinkTarget.ShortLink) return target
        val landing = session.resolveRedirectTarget(target.url)
        val parseCandidate = if (endpoints.isLocalTest && endpoints.isAllowedUrl(landing)) {
            landing.newBuilder().scheme("https").host("vk.com").port(443).build()
        } else {
            landing
        }
        val parsed = PlaylistLink.parse(parseCandidate.toString()) as? PlaylistLink.Vk
            ?: throw SourceFailure("Короткая ссылка VK не ведёт на поддерживаемый плейлист")
        return when (val resolved = parsed.target) {
            is VkLinkTarget.ShortLink -> throw SourceFailure("Слишком много перенаправлений короткой ссылки VK")
            is VkLinkTarget.Playlist -> resolved.copy(url = landing)
            is VkLinkTarget.ProfileAudios -> resolved.copy(url = landing)
        }
    }

    private suspend fun fetchPlaylist(
        session: VkSession,
        target: VkLinkTarget.Playlist,
        onExtracted: (Int) -> Unit,
    ): ParsedPlaylistPreview {
        session.initOrigin(target.url)
        val primaryUrl = buildPlaylistPageUrl(session.activeOrigin, target)
        val page = session.get(primaryUrl)
        val parsed = parseVkPageData(page.body, target.ownerId, target.playlistId, page.url)
        val effectiveHash = parsed.accessHash.ifBlank { target.accessHash }
        val canonicalPageUrl = if (effectiveHash.isNotBlank()) {
            val pageOrigin = if (endpoints.isLocalTest) target.url.toOrigin() else session.activeOrigin
            buildPlaylistPageUrl(pageOrigin, target.copy(accessHash = effectiveHash)).toString()
        } else {
            target.url.toString()
        }

        val tracks = linkedMapOf<String, CatalogTrack>()
        fun addTracks(items: List<ParsedVkTrack>, pageOffset: Int) {
            for (entry in items) {
                extractTrackAccessKey(entry.track.pageUrl)?.let { accessKey ->
                    synchronized(trackAccessKeys) { trackAccessKeys[entry.track.id] = accessKey }
                }
                synchronized(trackOffsets) {
                    trackOffsets[offsetKey(target.ownerId, target.playlistId, entry.track.id)] = pageOffset
                }
                val track = entry.track.copy(pageUrl = canonicalPageUrl)
                if (tracks.putIfAbsent(track.id, track) == null) {
                    onExtracted(tracks.size)
                }
                entry.reloadKeys?.let { keys -> synchronized(reloadKeys) { reloadKeys[track.id] = keys } }
                entry.stream?.let { stream ->
                    synchronized(streamCache) { streamCache[entry.track.key] = stream }
                }
                if (tracks.size >= CatalogImportController.MAX_ITEMS) break
            }
        }

        addTracks(parsed.tracks, 0)
        var title = parsed.title
        var coverUrl = parsed.coverUrl
        var totalCount = parsed.totalCount
        var nextOffset = parsed.nextOffset
        var hasMore = parsed.hasMore

        if (tracks.isEmpty() || (hasMore && tracks.size < CatalogImportController.MAX_ITEMS)) {
            val seenOffsets = mutableSetOf<Int>()
            var offset = if (tracks.isEmpty()) 0 else (nextOffset ?: tracks.size)
            var pages = 0
            while (tracks.size < CatalogImportController.MAX_ITEMS && pages < 25 && seenOffsets.add(offset)) {
                pages++
                currentCoroutineContext().ensureActive()
                val ajax = postLoadSection(
                    session = session,
                    type = "playlist",
                    ownerId = target.ownerId,
                    playlistId = target.playlistId,
                    accessHash = effectiveHash,
                    offset = offset,
                    referer = page.url.toString(),
                ) ?: break
                // The public landing page can use a generic site title.
                if (ajax.title.isNotBlank() && (title.isBlank() || offset == 0)) title = ajax.title
                if (coverUrl.isBlank()) coverUrl = ajax.coverUrl
                if (totalCount == null) totalCount = ajax.totalCount
                val before = tracks.size
                addTracks(ajax.tracks, offset)
                val next = ajax.nextOffset
                if (!ajax.hasMore || next == null || next <= offset || (tracks.size == before && ajax.tracks.isEmpty())) {
                    break
                }
                offset = next
            }
        }

        if (tracks.isEmpty()) {
            throw SourceFailure("VK не показал список треков. Проверьте, что плейлист открыт по ссылке без входа.")
        }

        val resolvedCover = coverUrl.ifBlank { tracks.values.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty() }
        return playlistPreview(
            provider = "vk",
            title = title.ifBlank { "Плейлист VK Музыки" },
            tracks = tracks.values.toList(),
            total = totalCount,
            coverUrl = resolvedCover,
        )
    }

    private suspend fun fetchProfileCollection(
        session: VkSession,
        target: VkLinkTarget.ProfileAudios,
        preferTracks: Boolean,
        onExtracted: (Int) -> Unit,
    ): VkCollectionResult {
        session.initOrigin(target.url)
        val pageUrl = buildProfilePageUrl(session.activeOrigin, target.ownerId)
        val page = session.get(pageUrl)
        val parsed = parseVkPageData(page.body, target.ownerId, "-1", page.url)

        if (!preferTracks && parsed.playlists.isNotEmpty()) {
            return VkCollectionResult.Playlists(
                title = parsed.title.ifBlank { "Плейлисты VK Музыки" },
                items = parsed.playlists,
            )
        }

        val tracks = linkedMapOf<String, CatalogTrack>()
        fun addTracks(items: List<ParsedVkTrack>) {
            for (entry in items) {
                extractTrackAccessKey(entry.track.pageUrl)?.let { accessKey ->
                    synchronized(trackAccessKeys) { trackAccessKeys[entry.track.id] = accessKey }
                }
                if (tracks.putIfAbsent(entry.track.id, entry.track) == null) onExtracted(tracks.size)
                entry.reloadKeys?.let { keys -> synchronized(reloadKeys) { reloadKeys[entry.track.id] = keys } }
                entry.stream?.let { stream -> synchronized(streamCache) { streamCache[entry.track.key] = stream } }
                if (tracks.size >= CatalogImportController.MAX_ITEMS) break
            }
        }

        addTracks(parsed.tracks)
        var title = parsed.title
        var coverUrl = parsed.coverUrl
        var totalCount = parsed.totalCount

        if (tracks.isEmpty() || (parsed.hasMore && tracks.size < CatalogImportController.MAX_ITEMS)) {
            val seenOffsets = mutableSetOf<Int>()
            var offset = if (tracks.isEmpty()) 0 else (parsed.nextOffset ?: tracks.size)
            var pages = 0
            while (tracks.size < CatalogImportController.MAX_ITEMS && pages < 20 && seenOffsets.add(offset)) {
                pages++
                currentCoroutineContext().ensureActive()
                val ajax = postLoadSection(
                    session = session,
                    type = "all",
                    ownerId = target.ownerId,
                    playlistId = "-1",
                    accessHash = "",
                    offset = offset,
                    referer = page.url.toString(),
                ) ?: break
                if (title.isBlank()) title = ajax.title
                if (coverUrl.isBlank()) coverUrl = ajax.coverUrl
                if (totalCount == null) totalCount = ajax.totalCount
                val before = tracks.size
                addTracks(ajax.tracks)
                val next = ajax.nextOffset
                if (!ajax.hasMore || next == null || next <= offset || (tracks.size == before && ajax.tracks.isEmpty())) {
                    break
                }
                offset = next
            }
        }

        if (tracks.isEmpty() && parsed.playlists.isNotEmpty()) {
            return VkCollectionResult.Playlists(title.ifBlank { "Плейлисты VK Музыки" }, parsed.playlists)
        }
        if (tracks.isEmpty()) {
            throw SourceFailure("VK не показал аудиозаписи по этой ссылке. Возможно, раздел закрыт настройками приватности.")
        }

        val resolvedCover = coverUrl.ifBlank { tracks.values.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty() }
        return VkCollectionResult.Tracks(
            playlistPreview("vk", title.ifBlank { "Аудиозаписи VK Музыки" }, tracks.values.toList(), totalCount, coverUrl = resolvedCover)
        )
    }

    private suspend fun postLoadSection(
        session: VkSession,
        type: String,
        ownerId: String,
        playlistId: String,
        accessHash: String,
        offset: Int,
        referer: String,
    ): ParsedVkPage? {
        val url = session.activeOrigin.newBuilder().encodedPath("/al_audio.php").build()
        val form = FormBody.Builder()
            .add("al", "1")
            .add("act", "load_section")
            .add("owner_id", ownerId)
            .add("playlist_id", playlistId)
            .add("type", type)
            .add("offset", offset.toString())
            .apply { if (accessHash.isNotBlank()) add("access_hash", accessHash) }
            .build()
        val response = try {
            session.post(url, form, referer)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SourceFailure) {
            if (failure.httpCode in setOf(401, 403, 429, 503)) throw failure
            return null
        } catch (_: IOException) {
            return null
        }
        return parseVkAjaxResponse(response.body, ownerId, playlistId, session.activeOrigin)
    }

    private data class VkResolveStep(
        val stream: CachedVkStream? = null,
        val terminalFailure: SourceFailure? = null,
    )

    private suspend fun reloadAudioStream(
        session: VkSession, trackId: String, requestId: String, referer: HttpUrl,
    ): VkResolveStep {
        val url = session.activeOrigin.newBuilder().encodedPath("/al_audio.php")
            .addQueryParameter("act", "reload_audio").build()
        val form = FormBody.Builder().add("al", "1").add("ids", requestId).build()
        val response = try {
            session.post(url, form, referer.toString())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SourceFailure) {
            if (failure.httpCode in setOf(401, 403, 429, 503)) throw failure
            return VkResolveStep(terminalFailure = failure.takeIf { it.httpCode in setOf(404, 410) })
        } catch (_: Exception) {
            return VkResolveStep()
        }
        val parsed = parseVkAjaxResponse(response.body, "", "", session.activeOrigin) ?: return VkResolveStep()
        parsed.tracks.forEach(::cacheParsedTrack)
        val matched = parsed.tracks.firstOrNull { it.track.id == trackId } ?: return VkResolveStep()
        if (matched.stream != null) return VkResolveStep(stream = matched.stream)
        val terminal = if (matched.restricted || matched.isPreview || matched.hasDrm) {
            TerminalRecordingFailure("VK ограничил доступ к этой записи")
        } else null
        return VkResolveStep(terminalFailure = terminal)
    }

    private fun buildPlaylistPageUrl(base: HttpUrl, target: VkLinkTarget.Playlist): HttpUrl {
        val suffix = if (target.accessHash.isBlank()) "" else "_${target.accessHash}"
        val segment = if (target.isAlbum) "album" else "playlist"
        return base.newBuilder()
            .encodedPath("/music/$segment/${target.ownerId}_${target.playlistId}$suffix")
            .query(null)
            .fragment(null)
            .build()
    }

    private fun buildProfilePageUrl(base: HttpUrl, ownerId: String): HttpUrl =
        base.newBuilder().encodedPath("/audios$ownerId").query(null).fragment(null).build()

    private suspend fun resolveFromPlaylist(
        session: VkSession, playlist: VkLinkTarget.Playlist, trackId: String, referer: HttpUrl,
    ): VkResolveStep {
        suspend fun inspectPage(page: ParsedVkPage, pageOffset: Int): VkResolveStep {
            for (entry in page.tracks) {
                cacheParsedTrack(entry)
                synchronized(trackOffsets) {
                    trackOffsets[offsetKey(playlist.ownerId, playlist.playlistId, entry.track.id)] = pageOffset
                }
            }
            val track = page.tracks.firstOrNull { it.track.id == trackId } ?: return VkResolveStep()
            track.stream?.let { return VkResolveStep(stream = it) }
            if (track.restricted || track.isPreview || track.hasDrm) {
                return VkResolveStep(terminalFailure = TerminalRecordingFailure("VK ограничил доступ к этой записи"))
            }
            val keys = track.reloadKeys ?: return VkResolveStep()
            synchronized(reloadKeys) { reloadKeys[trackId] = keys }
            return reloadAudioStream(session, trackId, keys.requestId(trackId), referer)
        }

        var terminalFailure: SourceFailure? = null
        val rememberedOffset = synchronized(trackOffsets) {
            trackOffsets[offsetKey(playlist.ownerId, playlist.playlistId, trackId)]
        }
        if (rememberedOffset != null && rememberedOffset > 0) {
            val page = postLoadSection(
                session, "playlist", playlist.ownerId, playlist.playlistId,
                playlist.accessHash, rememberedOffset, referer.toString(),
            )
            if (page != null) {
                val step = inspectPage(page, rememberedOffset)
                if (step.stream != null) return step
                if (terminalFailure == null) terminalFailure = step.terminalFailure
            }
        }

        var offset = 0
        repeat(25) {
            val page = postLoadSection(session, "playlist", playlist.ownerId, playlist.playlistId,
                playlist.accessHash, offset, referer.toString()) ?: return VkResolveStep(terminalFailure = terminalFailure)
            val step = inspectPage(page, offset)
            if (step.stream != null) return step
            if (terminalFailure == null) terminalFailure = step.terminalFailure
            if (page.tracks.any { it.track.id == trackId }) return VkResolveStep(terminalFailure = terminalFailure)
            val next = page.nextOffset ?: return VkResolveStep(terminalFailure = terminalFailure)
            if (!page.hasMore || next <= offset || next >= CatalogImportController.MAX_ITEMS) {
                return VkResolveStep(terminalFailure = terminalFailure)
            }
            offset = next
        }
        return VkResolveStep(terminalFailure = terminalFailure)
    }

    private suspend fun resolveFromTrackPage(session: VkSession, track: Track): VkResolveStep {
        val accessKey = extractTrackAccessKey(track.sourceUrl) ?: synchronized(trackAccessKeys) {
            trackAccessKeys[track.sourceId]
        }
        val directId = if (accessKey.isNullOrBlank()) track.sourceId else "${track.sourceId}_$accessKey"
        val url = session.activeOrigin.newBuilder().encodedPath("/audio$directId").build()
        var referer = session.activeOrigin
        var terminalFailure: SourceFailure? = null
        val entry = try {
            val page = session.get(url)
            referer = page.url
            val parsed = parseVkPageData(page.body, "", "", page.url)
            parsed.tracks.forEach(::cacheParsedTrack)
            parsed.tracks.firstOrNull { it.track.id == track.sourceId }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SourceFailure) {
            if (failure.httpCode in setOf(401, 403, 429, 503)) throw failure
            if (failure.httpCode in setOf(404, 410)) terminalFailure = failure
            null
        } catch (_: IOException) {
            null
        }
        if (entry?.stream != null) return VkResolveStep(stream = entry.stream)
        if (entry != null && (entry.restricted || entry.isPreview || entry.hasDrm)) {
            terminalFailure = TerminalRecordingFailure("VK ограничил доступ к этой записи")
        }
        val reloaded = reloadAudioStream(session, track.sourceId,
            entry?.reloadKeys?.requestId(track.sourceId) ?: directId, referer)
        if (reloaded.stream != null) return reloaded
        return VkResolveStep(terminalFailure = terminalFailure ?: reloaded.terminalFailure)
    }

    internal fun parseHtmlPreview(html: String, onExtracted: (Int) -> Unit = {}): ParsedPlaylistPreview {
        val parsed = parseVkPageData(html, "", "", endpoints.webBase)
        val tracks = linkedMapOf<String, CatalogTrack>()
        for (entry in parsed.tracks) {
            if (tracks.putIfAbsent(entry.track.id, entry.track) == null) onExtracted(tracks.size)
            if (tracks.size >= CatalogImportController.MAX_ITEMS) break
        }
        if (tracks.isEmpty()) {
            throw SourceFailure("VK не показал список треков. Проверьте, что плейлист открыт по ссылке без входа.")
        }
        val cover = parsed.coverUrl.ifBlank { tracks.values.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty() }
        return playlistPreview(
            provider = "vk",
            title = parsed.title.ifBlank { "Плейлист VK Музыки" },
            tracks = tracks.values.toList(),
            total = parsed.totalCount,
            coverUrl = cover,
        )
    }

    private fun parseVkAjaxResponse(
        raw: String,
        ownerId: String,
        playlistId: String,
        pageUrl: HttpUrl = endpoints.webBase,
    ): ParsedVkPage? {
        val clean = raw.trim().removePrefix("<!--").removeSuffix("-->").trim()
        if (clean.isEmpty()) return null
        if (!clean.startsWith("{") && !clean.startsWith("[")) {
            if (isVkBlockedBody(clean)) checkVkBlockedBody(clean)
            return parseVkPageData(clean, ownerId, playlistId, pageUrl)
        }
        val json = parseBoundedJson(clean) ?: return null
        val page = ParsedVkPageBuilder(ownerId, playlistId, endpoints, now)
        page.visitJson(json, depth = 0)
        // VK al_audio responses sometimes embed an HTML fragment inside payload strings.
        page.embeddedHtml.forEach { html -> page.mergeHtml(html) }
        return page.build()
    }

    private fun parseVkPageData(html: String, ownerId: String, playlistId: String, pageUrl: HttpUrl): ParsedVkPage {
        checkVkBlockedLanding(pageUrl, html)
        val document = Jsoup.parse(html)
        val builder = ParsedVkPageBuilder(ownerId, playlistId, endpoints, now)
        builder.title = document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?.takeIf(String::isNotBlank)
            ?: document.selectFirst(".AudioPlaylistSnippet__title, .audio_playlist_title, .AudioPlaylistRoot__title")
                ?.text()?.trim()?.takeIf(String::isNotBlank)
            ?: document.title().trim()
        builder.coverUrl = document.selectFirst("meta[property=og:image]")?.attr("content")
            ?.let { sanitizeVkCover(it, endpoints) }.orEmpty()

        for (node in document.select("[data-audio]")) {
            builder.parseDataAudio(node.attr("data-audio"))
        }

        for (script in document.select("script")) {
            val content = script.data()
            if (content.isBlank() || content.length > 2 * 1024 * 1024) continue
            extractScriptJsonCandidates(content).forEach { json -> builder.visitJson(json, depth = 0) }
        }

        if (builder.tracks.isEmpty()) {
            builder.parseDomAudioRows(document)
        }
        return builder.build()
    }

    private fun checkVkBlockedLanding(url: HttpUrl, body: String) {
        val host = url.host.lowercase(Locale.ROOT)
        val path = url.encodedPath.lowercase(Locale.ROOT)
        if (host in VkEndpoints.AUTH_HOSTS || path == "/login" || path.startsWith("/login/")) {
            throw SourceFailure("VK требует вход для этого плейлиста. Вставьте список треков текстом или выберите файл M3U/TXT.", 401)
        }
        if (path == "/challenge.html" || path.startsWith("/challenge")) {
            throw VkChallengeFailure("VK включил защитную проверку для этой страницы. Вставьте список треков текстом или выберите файл M3U/TXT.")
        }
        checkVkBlockedBody(body)
    }

    private fun isVkBlockedBody(body: String): Boolean {
        val sample = body.take(8_192).lowercase(Locale.ROOT)
        return "challenge.html" in sample || "hash429" in sample ||
            ("id.vk.com/auth" in sample && "data-audio" !in sample)
    }

    private fun checkVkBlockedBody(body: String) {
        val sample = body.take(8_192).lowercase(Locale.ROOT)
        if ("challenge.html" in sample || "hash429" in sample) {
            throw VkChallengeFailure("VK включил защитную проверку для этой страницы. Вставьте список треков текстом или выберите файл M3U/TXT.")
        }
    }

    private inner class VkSession(private val client: OkHttpClient) {
        var activeOrigin: HttpUrl = endpoints.webBase.toOrigin()

        fun initOrigin(url: HttpUrl?) {
            if (url == null) return
            val host = url.host.lowercase(Locale.ROOT)
            if (host == "vk.cc") return
            if (endpoints.isLocalTest) {
                if (host !in VkEndpoints.DEFAULT_ALLOWED_HOSTS && endpoints.isAllowedUrl(url)) {
                    activeOrigin = url.toOrigin()
                }
                return
            }
            if (host in VK_ORIGIN_HOSTS && endpoints.isAllowedUrl(url)) {
                activeOrigin = url.toOrigin()
            }
        }

        private fun updateOrigin(url: HttpUrl) {
            val host = url.host.lowercase(Locale.ROOT)
            if (host == "vk.cc" || !endpoints.isAllowedUrl(url)) return
            if (endpoints.isLocalTest && host in VkEndpoints.DEFAULT_ALLOWED_HOSTS) return
            activeOrigin = url.toOrigin()
        }

        suspend fun get(startUrl: HttpUrl): HttpResult =
            executeWithRedirects(startUrl, form = null, referer = null).also { updateOrigin(it.url) }

        suspend fun post(url: HttpUrl, form: FormBody, referer: String): HttpResult {
            if (!endpoints.isAllowedUrl(url)) throw SourceFailure("Недопустимый адрес VK")
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", MediaUrlPolicy.USER_AGENT)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", referer)
                .post(form)
                .build()
            val response = executeCall(request)
            if (response.isRedirect) {
                val target = response.location?.let(url::resolve)
                if (target != null) classifyRedirectUrl(target)
                throw SourceFailure("VK перенаправил запрос. Попробуйте вставить список треков текстом или файлом M3U/TXT.", 403)
            }
            return response
        }

        suspend fun resolveRedirectTarget(startUrl: HttpUrl): HttpUrl {
            var current = startUrl
            repeat(5) {
                if (!endpoints.isAllowedUrl(current)) throw SourceFailure("Короткая ссылка ведёт на сторонний сайт")
                val request = Request.Builder()
                    .url(current)
                    .header("User-Agent", MediaUrlPolicy.USER_AGENT)
                    .build()
                val result = executeCall(request)
                if (!result.isRedirect) {
                    updateOrigin(result.url)
                    return result.url
                }
                val target = result.location?.let(current::resolve)
                    ?: throw SourceFailure("Короткая ссылка VK недоступна")
                classifyRedirectUrl(target)
                if (!endpoints.isAllowedUrl(target)) throw SourceFailure("Короткая ссылка VK ведёт за пределы VK")
                current = target
            }
            throw SourceFailure("Слишком много перенаправлений VK")
        }

        private suspend fun executeWithRedirects(startUrl: HttpUrl, form: FormBody?, referer: String?): HttpResult {
            var current = startUrl
            repeat(6) {
                if (!endpoints.isAllowedUrl(current)) {
                    throw SourceFailure("Перенаправление на сторонний домен запрещено")
                }
                val builder = Request.Builder()
                    .url(current)
                    .header("User-Agent", MediaUrlPolicy.USER_AGENT)
                    .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
                if (referer != null) builder.header("Referer", referer)
                if (form != null && it == 0) builder.post(form)
                val result = executeCall(builder.build())
                if (!result.isRedirect) return result
                val next = result.location?.let(current::resolve)
                    ?: throw SourceFailure("VK вернул пустое перенаправление")
                classifyRedirectUrl(next)
                current = next
            }
            throw SourceFailure("Слишком много перенаправлений VK")
        }

        private fun classifyRedirectUrl(url: HttpUrl) {
            val host = url.host.lowercase(Locale.ROOT)
            val path = url.encodedPath.lowercase(Locale.ROOT)
            if (host in VkEndpoints.AUTH_HOSTS || path == "/login" || path.startsWith("/login/")) {
                throw SourceFailure("VK требует вход для этого плейлиста. Вставьте список треков текстом или выберите файл M3U/TXT.", 401)
            }
            if (path == "/challenge.html" || path.startsWith("/challenge")) {
                throw VkChallengeFailure("VK включил защитную проверку для этой страницы. Вставьте список треков текстом или выберите файл M3U/TXT.")
            }
        }

        private suspend fun executeCall(request: Request): HttpResult = suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            if (e is SourceFailure) e else SourceConnectionFailure("VK недоступен. Проверьте подключение и повторите", e)
                        )
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val outcome = runCatching {
                        response.use { res ->
                            if (res.isRedirect) {
                                return@use HttpResult(res.request.url, "", isRedirect = true, location = res.header("Location"))
                            }
                            if (!res.isSuccessful) {
                                val message = when (res.code) {
                                    401 -> "VK требует вход для этого плейлиста"
                                    403 -> "VK ограничил доступ к этому плейлисту"
                                    404 -> "Плейлист VK не найден или удалён"
                                    429 -> "VK временно ограничил запросы. Попробуйте позже."
                                    else -> "VK ответил HTTP ${res.code}"
                                }
                                throw SourceFailure(message, res.code, res.retryAfterHeader())
                            }
                            val body = res.body ?: throw SourceFailure("VK вернул пустой ответ")
                            if (body.contentLength() > MAX_VK_BYTES) throw SourceFailure("Ответ VK слишком большой")
                            val bytes = ByteArrayOutputStream()
                            body.byteStream().use { input ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    if (bytes.size().toLong() + count > MAX_VK_BYTES) throw SourceFailure("Ответ VK слишком большой")
                                    bytes.write(buffer, 0, count)
                                }
                            }
                            val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                            HttpResult(res.request.url, bytes.toString(charset.name()), isRedirect = false, location = null)
                        }
                    }
                    if (continuation.isActive) {
                        outcome.fold(continuation::resume) { error ->
                            continuation.resumeWithException(when (error) {
                                is SourceFailure -> error
                                is IOException -> SourceConnectionFailure("Не удалось прочитать ответ VK", error)
                                else -> error
                            })
                        }
                    }
                }
            })
        }
    }

    private data class HttpResult(
        val url: HttpUrl,
        val body: String,
        val isRedirect: Boolean,
        val location: String?,
    )

    companion object {
        private const val MAX_VK_BYTES = 8 * 1024 * 1024
        private val VK_ORIGIN_HOSTS = setOf("vk.ru", "vk.com", "m.vk.ru", "m.vk.com")
        internal val vkTrackIdRegex = Regex("-?[0-9]{1,20}_[0-9]{1,20}")

        private fun HttpUrl.toOrigin(): HttpUrl =
            newBuilder().encodedPath("/").query(null).fragment(null).build()

        private fun offsetKey(ownerId: String, playlistId: String, trackId: String): String =
            "${ownerId}_${playlistId}:$trackId"

        private fun extractTrackAccessKey(sourceUrl: String): String? {
            if (sourceUrl.isBlank()) return null
            val match = Regex("audio-?[0-9]{1,20}_[0-9]{1,20}_([A-Za-z0-9_-]{1,80})").find(sourceUrl)
            return match?.groupValues?.get(1)
        }
    }
}

private data class ParsedVkTrack(
    val track: CatalogTrack,
    val stream: CachedVkStream?,
    val reloadKeys: VkAudioReloadKeys? = null,
    val restricted: Boolean = false,
    val isPreview: Boolean = false,
    val hasDrm: Boolean = false,
)

private val vkHlsUriPattern = Regex("""URI="([^"]+)"""")

private data class VkAudioReloadKeys(val action: String, val url: String) {
    fun requestId(trackId: String): String = "${trackId}_${action}_$url"
}

private val vkTrackKey = Regex("[A-Za-z0-9_-]{1,80}")

private data class ParsedVkPage(
    val title: String,
    val coverUrl: String,
    val totalCount: Int?,
    val nextOffset: Int?,
    val hasMore: Boolean,
    val accessHash: String,
    val tracks: List<ParsedVkTrack>,
    val playlists: List<CatalogPlaylist>,
)

private class ParsedVkPageBuilder(
    private val defaultOwnerId: String,
    private val defaultPlaylistId: String,
    private val endpoints: VkEndpoints,
    private val now: () -> Long,
) {
    var title: String = ""
    var coverUrl: String = ""
    var totalCount: Int? = null
    var nextOffset: Int? = null
    var hasMore: Boolean = false
    var accessHash: String = ""
    val tracks = linkedMapOf<String, ParsedVkTrack>()
    val playlists = linkedMapOf<String, CatalogPlaylist>()
    val embeddedHtml = mutableListOf<String>()

    fun build(): ParsedVkPage = ParsedVkPage(
        title = title,
        coverUrl = coverUrl,
        totalCount = totalCount,
        nextOffset = nextOffset,
        hasMore = hasMore,
        accessHash = accessHash,
        tracks = tracks.values.toList(),
        playlists = playlists.values.toList(),
    )

    fun mergeHtml(html: String) {
        val doc = Jsoup.parse(html)
        if (title.isBlank()) {
            title = doc.selectFirst(".AudioPlaylistSnippet__title, .audio_playlist_title")?.text()?.trim().orEmpty()
        }
        for (node in doc.select("[data-audio]")) {
            parseDataAudio(node.attr("data-audio"))
        }
        if (tracks.isEmpty()) parseDomAudioRows(doc)
    }

    fun parseDataAudio(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.length !in 2..32_768) return
        val parsed = parseBoundedJson(trimmed) ?: return
        when (parsed) {
            is JSONArray -> parseArrayTrack(parsed)?.let(::addTrack)
            is JSONObject -> parseObjectTrack(parsed)?.let(::addTrack)
        }
    }

    fun parseDomAudioRows(doc: org.jsoup.nodes.Document) {
        doc.select(".audio_item, .ai_body").forEachIndexed { index, row ->
            val rawId = row.attr("data-full-id").ifBlank { row.attr("data-id") }
                .takeIf { VkPlaylistClient.vkTrackIdRegex.matches(it) }
                ?: "dom_$index"
            val rowTitle = CatalogParsers.text(
                row.selectFirst(".ai_title, .audio_row__title_inner, .audio_row_content .audio_row__title")?.text().orEmpty(),
                500,
            )
            val rowArtist = CatalogParsers.text(
                row.selectFirst(".ai_artist, .audio_row__performers, .audio_row__performer")?.text().orEmpty(),
                300,
            )
            if (rowTitle.isBlank() || rowArtist.isBlank()) return@forEachIndexed
            val durText = row.selectFirst(".ai_dur, .audio_row__duration")?.text().orEmpty()
            val durationMs = parseClockDurationMs(durText)
            addTrack(
                ParsedVkTrack(
                    track = CatalogTrack(
                        provider = "vk",
                        id = rawId,
                        title = rowTitle,
                        artists = listOf(rowArtist),
                        durationMs = durationMs,
                        pageUrl = if (VkPlaylistClient.vkTrackIdRegex.matches(rawId)) "https://vk.com/audio$rawId" else "",
                    ),
                    stream = null,
                )
            )
        }
    }

    fun visitJson(node: Any?, depth: Int) {
        CommonSourceUtils.walkBoundedJson(node, maxDepth = 28, maxNodes = 40_000) { current, currentDepth ->
            if (depth + currentDepth > 28) return@walkBoundedJson false
            when (current) {
                is JSONArray -> {
                    // VK appends fields to audio rows. The leading fields identify the row.
                    if (current.length() >= 5 && current.opt(0) is Number && current.opt(1) is Number &&
                        current.opt(3) is String && current.opt(4) is String
                    ) {
                        parseArrayTrack(current)?.let(::addTrack)
                        false
                    } else true
                }
                is JSONObject -> {
                    if (current.has("owner_id") && current.has("id") && current.has("title") && current.has("artist")) {
                        parseObjectTrack(current)?.let(::addTrack)
                    }
                    if (current.has("owner_id") && current.has("id") && (current.has("count") || current.has("access_hash")) && !current.has("artist")) {
                        parsePlaylistObject(current)?.let { playlists.putIfAbsent(it.id, it) }
                    }
                    if (isMatchingPlaylistMeta(current)) {
                        if (title.isBlank()) title = CatalogParsers.text(current.optText("title"), 120)
                        if (coverUrl.isBlank()) {
                            coverUrl = sanitizeVkCover(
                                current.optText("coverUrl").ifBlank { current.optJSONObject("photo")?.optText("photo_300").orEmpty() },
                                endpoints,
                            )
                        }
                        current.optInt("totalCount").takeIf { it > 0 }?.let { if (totalCount == null) totalCount = it }
                        current.optInt("count").takeIf { it > 0 }?.let { if (totalCount == null) totalCount = it }
                        current.optInt("nextOffset").takeIf { it > 0 }?.let { nextOffset = maxOf(nextOffset ?: 0, it) }
                        // Guest load_section responses encode this flag as 1 or 0.
                        if (current.optBoolean("hasMore") || current.optInt("hasMore") == 1) hasMore = true
                        current.optText("accessHash").ifBlank { current.optText("access_hash") }
                            .takeIf { it.isNotBlank() && accessHash.isBlank() }?.let { accessHash = it }
                    }
                    current.keys().forEach { key ->
                        val value = current.opt(key)
                        if (value is String && (key == "html" || (value.contains("data-audio") && value.length < 512 * 1024))) {
                            embeddedHtml += value
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun isMatchingPlaylistMeta(node: JSONObject): Boolean {
        val owner = node.optText("ownerId").ifBlank { node.optText("owner_id") }
        val id = node.optText("id").ifBlank { node.optText("playlistId") }
        if (defaultOwnerId.isNotBlank() && owner.isNotBlank() && owner != defaultOwnerId) return false
        if (defaultPlaylistId.isNotBlank() && id.isNotBlank() && id != defaultPlaylistId) return false
        return node.has("list") || node.has("totalCount") || node.has("hasMore") || node.has("nextOffset")
    }

    private fun parsePlaylistObject(item: JSONObject): CatalogPlaylist? {
        val owner = item.optText("owner_id").takeIf { it.matches(Regex("-?[0-9]{1,20}")) } ?: return null
        val id = item.optText("id").takeIf { it.matches(Regex("[0-9]{1,20}")) } ?: return null
        val playlistTitle = CatalogParsers.text(item.optText("title"), 120).ifBlank { return null }
        val hash = item.optText("access_hash").takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,80}")) }.orEmpty()
        val fullId = if (hash.isBlank()) "${owner}_$id" else "${owner}_${id}_$hash"
        val cover = sanitizeVkCover(
            item.optJSONObject("photo")?.optText("photo_300").orEmpty()
                .ifBlank { item.optText("coverUrl") },
            endpoints,
        )
        return CatalogPlaylist(
            provider = "vk",
            id = fullId,
            title = playlistTitle,
            count = item.optInt("count").coerceAtLeast(0),
            coverUrl = cover,
            pageUrl = "https://vk.com/music/playlist/$fullId",
        )
    }

    private fun parseArrayTrack(row: JSONArray): ParsedVkTrack? {
        val id = row.optString(0)
        val owner = row.optString(1)
        if (!id.matches(Regex("[0-9]{1,20}")) || !owner.matches(Regex("-?[0-9]{1,20}"))) return null
        val rawTitle = CatalogParsers.text(Jsoup.parse(row.optString(3)).text(), 500)
        val subtitle = CatalogParsers.text(Jsoup.parse(row.optString(16)).text(), 120)
        val title = if (subtitle.isBlank() || rawTitle.contains(subtitle, ignoreCase = true)) rawTitle else "$rawTitle ($subtitle)"
        val artist = CatalogParsers.text(Jsoup.parse(row.optString(4)).text(), 300)
        if (title.isBlank() || artist.isBlank()) return null
        val trackId = "${owner}_$id"
        val durationMs = row.optLong(5).coerceIn(0, 86_400) * 1_000L
        val cover = extractCoverFromArrayRow(row)
        val rawUrl = row.optString(2)
        val restricted = row.optInt(21) != 0 ||
            row.optJSONObject(15)?.let { it.optInt("content_restricted", 0) != 0 || it.optBoolean("content_restricted", false) } == true
        val isPreview = row.optJSONObject(15)?.optBoolean("is_preview", false) == true ||
            rawUrl.contains("/preview/", ignoreCase = true) || rawUrl.contains("is_preview=1", ignoreCase = true)
        val hasDrm = row.optJSONObject(15)?.let { it.optBoolean("has_drm", false) || it.optBoolean("drm", false) } == true
        val stream = if (restricted) null else buildVkStream(rawUrl, isPreview = isPreview, hasDrm = hasDrm)
        val accessKey = row.optString(24).takeIf(vkTrackKey::matches)
        val pageSuffix = if (accessKey == null) "" else "_$accessKey"
        val hashes = row.optString(13).split('/')
        val actionKey = hashes.getOrNull(2)?.takeIf(vkTrackKey::matches)
        val urlKey = hashes.getOrNull(5)?.takeIf(vkTrackKey::matches)
        val keys = if (!restricted && !isPreview && !hasDrm && actionKey != null && urlKey != null) {
            VkAudioReloadKeys(actionKey, urlKey)
        } else null
        return ParsedVkTrack(
            track = CatalogTrack(
                provider = "vk",
                id = trackId,
                title = title,
                artists = listOf(artist),
                durationMs = durationMs,
                coverUrl = cover,
                pageUrl = "https://vk.com/audio$trackId$pageSuffix",
            ),
            stream = stream,
            reloadKeys = keys,
            restricted = restricted,
            isPreview = isPreview,
            hasDrm = hasDrm,
        )
    }

    private fun parseObjectTrack(obj: JSONObject): ParsedVkTrack? {
        val id = obj.optText("id").takeIf { it.matches(Regex("[0-9]{1,20}")) } ?: return null
        val owner = obj.optText("owner_id").takeIf { it.matches(Regex("-?[0-9]{1,20}")) } ?: return null
        val rawTitle = CatalogParsers.text(Jsoup.parse(obj.optText("title")).text(), 500)
        val subtitle = CatalogParsers.text(Jsoup.parse(obj.optText("subtitle")).text(), 120)
        val title = if (subtitle.isBlank() || rawTitle.contains(subtitle, ignoreCase = true)) rawTitle else "$rawTitle ($subtitle)"
        val artist = CatalogParsers.text(Jsoup.parse(obj.optText("artist")).text(), 300)
        if (title.isBlank() || artist.isBlank()) return null
        val trackId = "${owner}_$id"
        val durationMs = obj.optLong("duration").coerceIn(0, 86_400) * 1_000L
        val albumObj = obj.optJSONObject("album")
        val albumTitle = CatalogParsers.text(albumObj?.optText("title").orEmpty(), 500)
        val thumb = albumObj?.optJSONObject("thumb")
        val rawCover = thumb?.optText("photo_600").orEmpty()
            .ifBlank { thumb?.optText("photo_300").orEmpty() }
            .ifBlank { obj.optText("coverUrl") }
        val cover = sanitizeVkCover(rawCover, endpoints)
        val restricted = obj.optInt("content_restricted", 0) != 0 || obj.optBoolean("content_restricted", false)
        val isPreview = obj.optBoolean("is_preview", false)
        val hasDrm = obj.optBoolean("has_drm", false) || obj.optBoolean("drm", false)
        val stream = if (restricted) null else buildVkStream(obj.optText("url"), isPreview, hasDrm)
        val accessKey = obj.optText("access_key").takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,80}")) }
        val pageSuffix = if (accessKey.isNullOrBlank()) "" else "_$accessKey"
        return ParsedVkTrack(
            track = CatalogTrack(
                provider = "vk",
                id = trackId,
                title = title,
                artists = listOf(artist),
                album = albumTitle,
                durationMs = durationMs,
                coverUrl = cover,
                pageUrl = "https://vk.com/audio$trackId$pageSuffix",
            ),
            stream = stream,
            restricted = restricted,
            isPreview = isPreview,
            hasDrm = hasDrm,
        )
    }

    private fun extractCoverFromArrayRow(row: JSONArray): String {
        val raw = row.optString(14)
        if (raw.isBlank()) return ""
        val first = raw.split(',').firstOrNull()?.trim().orEmpty()
        return sanitizeVkCover(first, endpoints)
    }

    private fun buildVkStream(rawUrl: String, isPreview: Boolean, hasDrm: Boolean): CachedVkStream? {
        if (isPreview || hasDrm || rawUrl.isBlank()) return null
        val source = rawUrl.toHttpUrlOrNull() ?: return null
        val parsed = if (source.encodedPath == "/mp3/audio_api_unavailable.mp3")
            decodeVkGuestAudioUrl(source) ?: return null else source
        if (!MediaUrlPolicy.accepts("vk", parsed)) return null
        val url = parsed.toString()
        val mime = if (parsed.encodedPath.endsWith(".m3u8", ignoreCase = true)) {
            "application/x-mpegURL"
        } else {
            "audio/mpeg"
        }
        return CachedVkStream(url, mime, streamExpiry(url, now()))
    }

    private fun addTrack(entry: ParsedVkTrack) {
        val existing = tracks[entry.track.id]
        if (existing == null || (existing.stream == null && entry.stream != null)) {
            tracks[entry.track.id] = entry
        }
    }
}

internal fun sanitizeVkCover(raw: String, endpoints: VkEndpoints = VkEndpoints()): String {
    val parsed = raw.trim().toHttpUrlOrNull() ?: return ""
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty() || raw.length > 2048) return ""
    val host = parsed.host.lowercase(Locale.ROOT)
    val allowedCdn = host == "userapi.com" || host.endsWith(".userapi.com") ||
        host == "vk.me" || host.endsWith(".vk.me") ||
        host == "vk-cdn.net" || host.endsWith(".vk-cdn.net") ||
        host == "mycdn.me" || host.endsWith(".mycdn.me")
    if (allowedCdn) {
        return if (parsed.isHttps && parsed.port == 443) parsed.toString() else ""
    }
    return if (endpoints.isLocalTest && endpoints.isAllowedUrl(parsed)) parsed.toString() else ""
}

private fun parseBoundedJson(raw: String): Any? =
    CommonSourceUtils.parseBoundedJsonOrNull(raw, maxDepth = ProviderPayload.MAX_DEPTH)

private fun extractScriptJsonCandidates(script: String): List<Any> {
    val results = mutableListOf<Any>()
    val markers = listOf("window.__INITIAL_STATE__", "audioPlaylist", "cur.playlist")
    if (markers.none { it in script }) return results
    val assign = Regex("""(?:window\.__INITIAL_STATE__|cur\.playlist)\s*=\s*(\{)""")
    assign.findAll(script).forEach { match ->
        val start = match.range.last
        extractBalancedJsonObject(script, start)?.let { parseBoundedJson(it)?.let(results::add) }
    }
    if (results.isEmpty() && script.trimStart().startsWith("{")) {
        parseBoundedJson(script.trim())?.let(results::add)
    }
    return results
}

private fun extractBalancedJsonObject(source: String, startIndex: Int): String? {
    if (startIndex < 0 || startIndex >= source.length || source[startIndex] != '{') return null
    var depth = 0
    var quoted = false
    var escaped = false
    for (i in startIndex until minOf(source.length, startIndex + 2 * 1024 * 1024)) {
        val c = source[i]
        if (quoted) {
            if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false
        } else when (c) {
            '"' -> quoted = true
            '{' -> depth++
            '}' -> {
                depth--
                if (depth == 0) return source.substring(startIndex, i + 1)
            }
        }
    }
    return null
}

private fun parseClockDurationMs(raw: String): Long =
    CommonSourceUtils.parseClockDurationMs(raw, entire = false)
