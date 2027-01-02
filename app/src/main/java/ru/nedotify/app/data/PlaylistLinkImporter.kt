package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal enum class PlaylistPlatform(val label: String, val importEnabled: Boolean = true) {
    VK("VK Музыка"), SPOTIFY("Spotify"), YOUTUBE("YouTube Music"),
    YANDEX("Яндекс Музыка", importEnabled = false), SOUNDCLOUD("SoundCloud"), DEEZER("Deezer");

    companion object {
        val importOptions = listOf(SPOTIFY, YANDEX, YOUTUBE, SOUNDCLOUD, VK, DEEZER)
            .filter { it.importEnabled }

        fun collectionImportEnabled(provider: String): Boolean = when (provider) {
            "spotify" -> SPOTIFY.importEnabled
            "yandex" -> YANDEX.importEnabled
            "vk" -> VK.importEnabled
            else -> false
        }
    }
}

private val youTubeTrackId = Regex("youtube:([A-Za-z0-9_-]{11})")
private val sharedPlaylistUrl = Regex("""https://[^\s<>"'\[\]()]++""", RegexOption.IGNORE_CASE)

/** Music apps and messengers may copy a title and formatting along with the actual URL. */
internal fun normalizePlaylistShare(raw: String): String {
    val clean = raw.replace(Regex("[\u200B\u200E\u200F\u2060\uFEFF]"), "").trim()
    if (clean.length > 1_000) throw SourceFailure("Ссылка или сообщение слишком длинные")
    val links = sharedPlaylistUrl.findAll(clean).map { it.value.trimEnd('.', ',', ';', '!', '»') }.distinct().toList()
    if (links.size > 1) throw SourceFailure("Вставьте одну ссылку на плейлист")
    return links.singleOrNull() ?: clean
}

internal fun youtubeWatchPage(trackId: String): String? =
    youTubeTrackId.matchEntire(trackId)?.groupValues?.get(1)?.let { "https://www.youtube.com/watch?v=$it" }

internal data class ParsedPlaylistPreview(
    val provider: String,
    val title: String,
    val tracks: List<CatalogTrack>,
    val warning: String? = null,
    val coverUrl: String = "",
    val author: String = "",
    val trackAvailability: Map<String, TrackAvailability> = emptyMap(),
)

internal fun Track.asCatalogTrack() =
    CatalogTrack(source, sourceId, title, listOf(artist), album, durationMs, coverUrl, sourceUrl)

internal fun playlistPreview(provider: String, title: String, tracks: List<CatalogTrack>, total: Int? = null,
    spotifyPublic: Boolean = false, coverUrl: String = "", author: String = "",
    trackAvailability: Map<String, TrackAvailability> = emptyMap()): ParsedPlaylistPreview {
    val limit = CatalogImportController.MAX_ITEMS
    val selected = tracks.distinctBy { it.id }.take(limit)
    if (selected.isEmpty()) throw SourceFailure("В плейлисте нет доступных треков")
    val warning = when {
        spotifyPublic && total != null && total > tracks.size ->
            "Получено ${selected.size} из $total треков. Для полного списка подключите Spotify в Настройках."
        tracks.size > limit || total != null && total > limit && selected.size == limit -> "Будут импортированы первые $limit треков."
        total != null && total > selected.size -> "Доступно ${selected.size} из $total треков."
        else -> null
    }
    return ParsedPlaylistPreview(provider, CatalogParsers.text(title, 120).ifBlank { "Импорт" }, selected, warning,
        coverUrl, CatalogParsers.text(author, 120), trackAvailability)
}

internal sealed interface PlaylistLink {
    data class YouTube(val id: String) : PlaylistLink
    data class YouTubeVideo(val id: String) : PlaylistLink
    data class Spotify(val id: String) : PlaylistLink
    data class SpotifyShortLink(val url: HttpUrl) : PlaylistLink
    data class SoundCloud(val url: HttpUrl) : PlaylistLink
    data class Yandex(val path: String) : PlaylistLink
    data class Vk(val url: HttpUrl, val target: VkLinkTarget) : PlaylistLink

    val platform: PlaylistPlatform get() = when (this) {
        is YouTube, is YouTubeVideo -> PlaylistPlatform.YOUTUBE
        is Spotify, is SpotifyShortLink -> PlaylistPlatform.SPOTIFY
        is SoundCloud -> PlaylistPlatform.SOUNDCLOUD
        is Yandex -> PlaylistPlatform.YANDEX
        is Vk -> PlaylistPlatform.VK
    }

    companion object {
        private val spotifyId = Regex("[A-Za-z0-9]{22}")
        private val spotifyUser = Regex("[A-Za-z0-9._-]{1,128}")
        private val spotifyLocaleSegment = Regex("intl-[a-zA-Z-]{2,12}")
        private val spotifyShortHosts = setOf("spotify.link", "spoti.fi")
        private val spotifyShortSegment = Regex("[A-Za-z0-9_-]{1,128}")
        private val youtubeId = Regex("[A-Za-z0-9_-]{2,128}")
        private val videoId = Regex("[A-Za-z0-9_-]{11}")
        private val youtubeHosts = setOf("youtube.com", "www.youtube.com", "music.youtube.com", "m.youtube.com")
        private val soundCloudHosts = setOf("soundcloud.com", "www.soundcloud.com", "m.soundcloud.com")
        private val soundCloudSegment = Regex("[A-Za-z0-9_-]{1,200}")
        private val soundCloudSetSegment = Regex("[A-Za-z0-9_:-]{1,200}")
        private val vkId = Regex("-?[0-9]{1,20}_[0-9]{1,20}(?:_[A-Za-z0-9_-]{1,80})?")
        private val vkHosts = setOf("vk.com", "m.vk.com", "www.vk.com", "vk.ru", "m.vk.ru", "www.vk.ru", "music.vk.com")
        private val vkShortSlug = Regex("[A-Za-z0-9_-]{1,64}")
        private val vkOwnerId = Regex("-?[0-9]{1,20}")
        private val vkAccessHash = Regex("[A-Za-z0-9_-]{1,80}")
        private val yandexOwner = Regex("[A-Za-z0-9_-]{1,80}(?:\\.[A-Za-z0-9_-]{1,80})*")
        private val yandexUuid = Regex("[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")

        fun parse(raw: String): PlaylistLink {
            val value = raw.trim()
            if (value.length > 1_000 || value.any(Char::isISOControl)) invalid()
            if (value.startsWith("spotify:playlist:")) {
                return Spotify(value.removePrefix("spotify:playlist:").takeIf(spotifyId::matches) ?: invalid())
            }
            if (value.startsWith("spotify:user:")) {
                val segments = value.split(':')
                if (segments.size != 5 || segments[0] != "spotify" || segments[1] != "user" ||
                    segments[3] != "playlist" || !spotifyUser.matches(segments[2]) || !spotifyId.matches(segments[4])) {
                    invalid()
                }
                return Spotify(segments[4])
            }
            val url = value.toHttpUrlOrNull() ?: invalid()
            if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) invalid()
            val parts = url.pathSegments.filter(String::isNotEmpty)
            return when {
                url.host == "vk.cc" && parts.size == 1 && vkShortSlug.matches(parts[0]) -> {
                    val clean = url.newBuilder().query(null).fragment(null).build()
                    Vk(clean, VkLinkTarget.ShortLink(clean))
                }
                url.host in vkHosts -> parseVkLink(url, parts)
                url.host in setOf("music.yandex.ru", "music.yandex.com", "music.yandex.kz", "music.yandex.by") -> when {
                    parts.size == 4 && parts[0] == "users" && parts[2] == "playlists" &&
                        yandexOwner.matches(parts[1]) && parts[3].matches(Regex("[0-9]{1,24}")) -> Yandex(parts.joinToString("/"))
                    parts.size == 2 && parts[0] == "playlists" && yandexUuid.matches(parts[1]) -> Yandex("playlist/${parts[1]}")
                    else -> invalid()
                }
                url.host in youtubeHosts && parts.singleOrNull() in setOf("watch", "playlist") ->
                    youtube(url, url.queryParameter("v").takeIf { parts.single() == "watch" })
                url.host in youtubeHosts && parts.size == 2 && parts[0] == "shorts" && videoId.matches(parts[1]) ->
                    YouTubeVideo(parts[1])
                url.host == "youtu.be" && parts.singleOrNull()?.matches(videoId) == true ->
                    youtube(url, parts.single())
                url.host == "open.spotify.com" -> {
                    val path = if (parts.firstOrNull()?.matches(spotifyLocaleSegment) == true) parts.drop(1) else parts
                    when {
                        path.size == 2 && path[0] == "playlist" && spotifyId.matches(path[1]) -> Spotify(path[1])
                        path.size == 3 && path[0] == "embed" && path[1] == "playlist" && spotifyId.matches(path[2]) -> Spotify(path[2])
                        path.size == 4 && path[0] == "user" && path[2] == "playlist" &&
                            spotifyUser.matches(path[1]) && spotifyId.matches(path[3]) -> Spotify(path[3])
                        else -> invalid()
                    }
                }
                url.host in spotifyShortHosts && parts.size in 1..4 && parts.all(spotifyShortSegment::matches) ->
                    SpotifyShortLink(url.newBuilder().query(null).fragment(null).build())
                url.host == "on.soundcloud.com" && parts.isNotEmpty() && parts.all(soundCloudSegment::matches) ->
                    SoundCloud(url.newBuilder().query(null).fragment(null).build())
                url.host in soundCloudHosts && parts.size == 3 && parts[1] == "sets" &&
                    soundCloudSegment.matches(parts[0]) && soundCloudSetSegment.matches(parts[2]) ->
                    SoundCloud(url.newBuilder().host("soundcloud.com").query(null).fragment(null).build())
                else -> invalid()
            }
        }

        private fun parseVkLink(url: HttpUrl, parts: List<String>): Vk {
            val queryPlaylistId = extractVkQueryPlaylistId(url)
            if (queryPlaylistId == null && parts.size == 1 && parts[0].startsWith("audios")) {
                val owner = parts[0].removePrefix("audios").takeIf(vkOwnerId::matches) ?: invalid()
                val canonical = url.newBuilder().encodedPath("/audios$owner").query(null).fragment(null).build()
                return Vk(canonical, VkLinkTarget.ProfileAudios(owner, canonical))
            }
            var isAlbum = false
            val baseAndPathHash = when {
                parts.size == 3 && parts[0] == "music" && parts[1] in setOf("playlist", "album") -> {
                    isAlbum = parts[1] == "album"
                    parts[2] to null
                }
                parts.size == 4 && parts[0] == "music" && parts[1] in setOf("playlist", "album") -> {
                    isAlbum = parts[1] == "album"
                    val hash = parts[3].takeIf(vkAccessHash::matches) ?: invalid()
                    parts[2] to hash
                }
                parts.size == 2 && parts[0] in setOf("playlist", "album") -> {
                    isAlbum = parts[0] == "album"
                    parts[1] to null
                }
                parts.size == 3 && parts[0] in setOf("playlist", "album") -> {
                    isAlbum = parts[0] == "album"
                    val hash = parts[2].takeIf(vkAccessHash::matches) ?: invalid()
                    parts[1] to hash
                }
                else -> queryPlaylistId?.let { it to null }
            }
            val (baseId, pathHash) = baseAndPathHash ?: invalid()
            val queryHash = url.queryParameter("access_hash")?.takeIf(vkAccessHash::matches)
            val extraHash = pathHash ?: queryHash
            val baseSegments = baseId.split('_')
            val rawId = (if (baseSegments.size == 2 && extraHash != null) "${baseId}_$extraHash" else baseId)
                .takeIf(vkId::matches) ?: invalid()
            val segments = rawId.split('_', limit = 3)
            val ownerId = segments[0]
            val playlistId = segments[1]
            val accessHash = segments.getOrNull(2).orEmpty()
            val segment = if (isAlbum) "album" else "playlist"
            val canonical = url.newBuilder().encodedPath("/music/$segment/$rawId").query(null).fragment(null).build()
            return Vk(canonical, VkLinkTarget.Playlist(ownerId, playlistId, accessHash, canonical, isAlbum))
        }

        private fun extractVkQueryPlaylistId(url: HttpUrl): String? {
            val fromQuery = url.queryParameter("z")?.takeIf { it.startsWith("audio_playlist") }
                ?.removePrefix("audio_playlist")
                ?: url.queryParameter("act")?.takeIf { it.startsWith("audio_playlist") }
                    ?.removePrefix("audio_playlist")
                ?: return null
            val slashParts = fromQuery.split('/', limit = 2)
            val base = slashParts[0]
            val slashHash = slashParts.getOrNull(1)?.substringBefore('/')?.takeIf(vkAccessHash::matches)
            val queryHash = url.queryParameter("access_hash")?.takeIf(vkAccessHash::matches)
            val extraHash = slashHash ?: queryHash
            val basePieces = base.split('_')
            return if (basePieces.size == 2 && extraHash != null) "${base}_$extraHash" else base
        }

        private fun youtube(url: HttpUrl, video: String?): PlaylistLink {
            val list = url.queryParameter("list")?.takeIf(String::isNotBlank)
            if (list != null) {
                if (list.startsWith("RD", ignoreCase = true)) {
                    val candidate = video?.takeIf(videoId::matches)
                        ?: list.removePrefix("RDAMVM").takeIf { list.startsWith("RDAMVM") && videoId.matches(it) }
                        ?: invalid()
                    return YouTubeVideo(candidate)
                }
                return YouTube(list.takeIf(youtubeId::matches) ?: invalid())
            }
            return YouTubeVideo(video?.takeIf(videoId::matches) ?: invalid())
        }

        private fun invalid(): Nothing =
            throw SourceFailure("Вставьте ссылку на плейлист поддерживаемой платформы")
    }
}

internal class PlaylistLinkImporter(private val repository: LibraryRepository) {
    suspend fun preview(url: String, platform: PlaylistPlatform? = null, onExtracted: (Int) -> Unit = {}): ParsedPlaylistPreview {
        if (platform?.importEnabled == false) throw SourceFailure("Импорт из этой платформы временно недоступен")
        val shared = normalizePlaylistShare(url)
        // Deezer links are deliberately not part of PlaylistLink.parse (see deezerPreview);
        // a URL pasted into any other platform's field is still recognised as Deezer.
        if (deezerPlaylistIdFromUrl(shared) != null) {
            if (platform != null && platform != PlaylistPlatform.DEEZER) {
                throw SourceFailure("Ссылка относится к платформе ${PlaylistPlatform.DEEZER.label}")
            }
            return deezerPreview(shared, onExtracted)
        }
        deezerShortLinkUrl(shared)?.let { shortUrl ->
            if (platform != null && platform != PlaylistPlatform.DEEZER) {
                throw SourceFailure("Ссылка относится к платформе ${PlaylistPlatform.DEEZER.label}")
            }
            if (repository.preferences.appearance.first().offline) {
                throw SourceFailure("Для проверки ссылки отключите офлайн-режим")
            }
            val resolved = resolveDeezerShortLink(shortUrl)
            return deezerPreview(resolved, onExtracted)
        }
        if (platform == PlaylistPlatform.DEEZER && validExtraTrackId("deezer", shared)) {
            return deezerPreview(shared, onExtracted)
        }
        val link = PlaylistLink.parse(shared)
        if (!link.platform.importEnabled) throw SourceFailure("Импорт из этой платформы временно недоступен")
        if (platform != null && link.platform != platform) throw SourceFailure("Ссылка относится к платформе ${link.platform.label}")
        if (repository.preferences.appearance.first().offline) throw SourceFailure("Для проверки ссылки отключите офлайн-режим")
        var count = 0
        val report: (Int) -> Unit = { value ->
            val next = value.coerceAtMost(CatalogImportController.MAX_ITEMS)
            if (next > count) { count = next; onExtracted(count) }
        }
        return when (link) {
            is PlaylistLink.YouTube -> repository.youtube.playlist(link.id, report)
            is PlaylistLink.YouTubeVideo -> repository.youtube.singleVideoPlaylist(link.id)
            is PlaylistLink.SoundCloud -> repository.soundCloud.playlist(resolveSoundCloud(link).toString(), report)
            is PlaylistLink.Spotify -> spotify(link.id, report)
            is PlaylistLink.SpotifyShortLink -> spotify(resolveSpotifyShortLink(link.url), report)
            is PlaylistLink.Yandex -> yandex(link.path, report)
            is PlaylistLink.Vk -> repository.vk.playlistPreview(link.target, report)
        }.also { report(it.tracks.size) }
    }

    private suspend fun yandex(path: String, onExtracted: (Int) -> Unit): ParsedPlaylistPreview {
        repository.providers.initialize()
        if (repository.providers.status.value.yandexConnected)
            return repository.providers.yandex.playlistLinkPreview(path, onExtracted)
        val raw = try { repository.network.getWithoutRedirects("https://api.music.yandex.net/$path", 8 * 1024 * 1024) }
        catch (e: SourceFailure) {
            if (e.httpCode in setOf(401, 403, 404))
                throw SourceFailure("Яндекс Музыка не открыла плейлист. Проверьте ссылку или подключите аккаунт в настройках.", e.httpCode)
            throw e
        }
        return parsePublicYandexPlaylist(raw, onExtracted)
    }

    private suspend fun resolveSoundCloud(link: PlaylistLink.SoundCloud): HttpUrl {
        var url = link.url
        repeat(4) {
            if (url.host == "soundcloud.com") return url
            val target = repository.network.redirectLocation(url)?.let(url::resolve)
                ?: throw SourceFailure("Короткая ссылка SoundCloud недоступна")
            url = try {
                (PlaylistLink.parse(target.toString()) as? PlaylistLink.SoundCloud)?.url
                    ?: throw SourceFailure("Короткая ссылка SoundCloud не ведёт на плейлист")
            } catch (error: SourceFailure) {
                throw SourceFailure("Короткая ссылка SoundCloud не ведёт на доступный плейлист. Скопируйте полную ссылку.").also { it.initCause(error) }
            }
        }
        throw SourceFailure("Слишком много перенаправлений SoundCloud")
    }

    private suspend fun resolveDeezerShortLink(start: HttpUrl): String =
        resolveDeezerShortLinkUrl(repository.network, start)

    private suspend fun resolveSpotifyShortLink(url: HttpUrl): String =
        resolveSpotifyShortLinkId(repository.network, url)

    private val spotifyEmbedHttp by lazy {
        repository.network.http.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .build()
    }

    private suspend fun getSpotifyEmbed(id: String): String =
        fetchSpotifyEmbedHtml(spotifyEmbedHttp, id)

    private suspend fun spotify(id: String, onExtracted: (Int) -> Unit): ParsedPlaylistPreview {
        repository.providers.initialize()
        if (repository.providers.status.value.spotifyConnected) {
            try {
                val catalog = repository.providers.spotify
                val tracks = catalog.playlistPreviewTracks(id, onExtracted)
                if (tracks.isNotEmpty()) {
                    val metadata = try { catalog.playlist(id) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                    return playlistPreview("spotify", metadata?.title ?: "Плейлист Spotify", tracks, metadata?.count,
                        coverUrl = metadata?.coverUrl.orEmpty(), author = metadata?.author.orEmpty())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: SourceFailure) {
                if (error.httpCode == 429) throw spotifyFailure(error)
            } catch (_: IOException) {
                // The public endpoint can still be available if the account API is unreachable.
            }
        }
        val html = try { getSpotifyEmbed(id) }
        catch (error: SourceFailure) { throw spotifyFailure(error) }
        return parseSpotifyEmbed(html, onExtracted)
    }

    // The repository's shared client: one budget permit/cooldown and cache
    // across search and preview, instead of a second isolated budget.
    private val deezerPlaylists by lazy { repository.deezerPlaylists }

    /**
     * Preview for a public Deezer playlist URL or bare numeric id, resolved to
     * catalogue tracks the import controller then matches to playable audio.
     * Not routed through [PlaylistLink.parse]: the strict deezer URL parser
     * above is the only accepted shape. Search hits reach this via
     * [preview]'s DEEZER short-circuit and the "deezer" source mapping in
     * ConnectionsViewModel.previewSearchPlaylist.
     */
    internal suspend fun deezerPreview(raw: String, onExtracted: (Int) -> Unit = {}): ParsedPlaylistPreview {
        if (repository.preferences.appearance.first().offline) throw SourceFailure("Для проверки ссылки отключите офлайн-режим")
        val id = deezerPlaylistIdFromUrl(raw) ?: raw.trim().takeIf { validExtraTrackId("deezer", it) }
            ?: throw SourceFailure("Вставьте ссылку на плейлист Deezer")
        val metadata = deezerPlaylists.playlist(id)
            ?: throw SourceFailure("Плейлист Deezer не найден или недоступен")
        val tracks = linkedMapOf<String, Track>()
        var index = 0
        while (true) {
            val page = try {
                deezerPlaylists.tracksPage(id, limit = 100, index = index)
            } catch (timeout: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                throw SourceFailure("Deezer не ответил вовремя. Повторите попытку")
            }
            for (track in page.items) {
                if (tracks.putIfAbsent(track.id, track) == null) onExtracted(tracks.size)
                if (tracks.size >= CatalogImportController.MAX_ITEMS) break
            }
            val next = page.nextIndex ?: break
            if (tracks.size >= CatalogImportController.MAX_ITEMS || next <= index) break
            index = next
        }
        return playlistPreview("deezer", metadata.title, tracks.values.map(Track::asCatalogTrack), metadata.trackCount,
            coverUrl = metadata.artwork, author = metadata.owner)
    }
}

private val deezerShortSlug = Regex("[A-Za-z0-9_-]{1,128}")

/** Accepts https://link.deezer.com/s/{slug} (strictly HTTPS on port 443, no credentials). */
internal suspend fun resolveDeezerShortLinkUrl(network: MusicNetwork, start: HttpUrl): String {
    var current = start
    repeat(4) {
        val location = network.redirectLocation(current)
            ?: throw SourceFailure("Короткая ссылка Deezer недоступна")
        val next = current.resolve(location)
            ?: throw SourceFailure("Короткая ссылка Deezer не ведёт на плейлист")
        if (!next.isHttps || next.port != 443 || next.username.isNotEmpty() || next.password.isNotEmpty()) {
            throw SourceFailure("Короткая ссылка Deezer не ведёт на доступный плейлист. Скопируйте полную ссылку.")
        }
        if (next.host in setOf("deezer.com", "www.deezer.com")) {
            if (deezerPlaylistIdFromUrl(next.toString()) != null) return next.toString()
            throw SourceFailure("Короткая ссылка Deezer не ведёт на плейлист")
        }
        if (next.host != "link.deezer.com") {
            throw SourceFailure("Короткая ссылка Deezer не ведёт на доступный плейлист. Скопируйте полную ссылку.")
        }
        current = next
    }
    throw SourceFailure("Слишком много перенаправлений Deezer")
}

internal suspend fun resolveSpotifyShortLinkId(network: MusicNetwork, url: HttpUrl): String {
    var current = url
    repeat(4) {
        val location = network.redirectLocation(current)
            ?: throw SourceFailure("Короткая ссылка Spotify недоступна")
        val next = current.resolve(location)
            ?: throw SourceFailure("Короткая ссылка Spotify не ведёт на плейлист")
        if (!next.isHttps || next.port != 443 || next.username.isNotEmpty() || next.password.isNotEmpty()) {
            throw SourceFailure("Короткая ссылка Spotify не ведёт на доступный плейлист. Скопируйте полную ссылку.")
        }
        if (next.host == "open.spotify.com") {
            val parsed = try {
                PlaylistLink.parse(next.toString()) as? PlaylistLink.Spotify
            } catch (_: SourceFailure) {
                null
            }
            if (parsed != null) return parsed.id
            throw SourceFailure("Короткая ссылка Spotify не ведёт на плейлист")
        } else if (next.host in setOf("spotify.link", "spoti.fi")) {
            current = next
        } else {
            throw SourceFailure("Короткая ссылка Spotify не ведёт на доступный плейлист. Скопируйте полную ссылку.")
        }
    }
    throw SourceFailure("Слишком много перенаправлений Spotify")
}

private val spotifyEmbedPlaylistId = Regex("[A-Za-z0-9]{22}")
private val spotifyEmbedLocaleSegment = Regex("intl-[a-zA-Z-]{2,12}")

private sealed interface SpotifyEmbedStep {
    data class Body(val html: String) : SpotifyEmbedStep
    data class Redirect(val url: HttpUrl) : SpotifyEmbedStep
}

private fun isAllowedSpotifyEmbedUrl(url: HttpUrl): Boolean {
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return false
    if (url.host != "open.spotify.com") return false
    val parts = url.pathSegments.filter(String::isNotEmpty)
    val path = if (parts.firstOrNull()?.matches(spotifyEmbedLocaleSegment) == true) parts.drop(1) else parts
    return path.size == 3 && path[0] == "embed" && path[1] == "playlist" && path[2].matches(spotifyEmbedPlaylistId)
}

internal suspend fun fetchSpotifyEmbedHtml(http: OkHttpClient, id: String): String {
    if (!spotifyEmbedPlaylistId.matches(id)) throw SourceFailure("Неверная ссылка плейлиста Spotify")
    val embedHttp = if (!http.followRedirects && !http.followSslRedirects && http.cookieJar === CookieJar.NO_COOKIES) {
        http
    } else {
        http.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .build()
    }
    var current = "https://open.spotify.com/embed/playlist/$id".toHttpUrlOrNull()
        ?: throw SourceFailure("Неверная ссылка плейлиста Spotify")
    val maxBytes = 4 * 1024 * 1024
    repeat(4) { hop ->
        val request = Request.Builder()
            .url(current)
            .header("User-Agent", MediaUrlPolicy.USER_AGENT)
            .build()
        val step = suspendCancellableCoroutine<SpotifyEmbedStep> { continuation ->
            val call = embedHttp.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            if (e is SourceFailure) e else SourceConnectionFailure("Spotify недоступен. Проверьте подключение и повторите", e)
                        )
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use { res ->
                            if (res.isRedirect) {
                                val location = res.header("Location")
                                    ?: throw SourceFailure("Источник ответил HTTP ${res.code}", res.code, res.retryAfterHeader())
                                if (hop >= 3) {
                                    throw SourceFailure("Источник ответил HTTP ${res.code}", res.code, res.retryAfterHeader())
                                }
                                val next = current.resolve(location)
                                    ?: throw SourceFailure("Источник ответил HTTP ${res.code}", res.code, res.retryAfterHeader())
                                if (!isAllowedSpotifyEmbedUrl(next)) {
                                    throw SourceFailure("Источник ответил HTTP ${res.code}", res.code, res.retryAfterHeader())
                                }
                                SpotifyEmbedStep.Redirect(next)
                            } else {
                                if (!res.isSuccessful) {
                                    throw SourceFailure("Источник ответил HTTP ${res.code}", res.code, res.retryAfterHeader())
                                }
                                val body = res.body ?: throw SourceFailure("Источник вернул пустой ответ")
                                if (body.contentLength() > maxBytes) throw SourceFailure("Ответ источника слишком большой")
                                val bytes = java.io.ByteArrayOutputStream()
                                body.byteStream().use { input ->
                                    val buffer = ByteArray(8192)
                                    while (true) {
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        if (bytes.size().toLong() + count > maxBytes) throw SourceFailure("Ответ источника слишком большой")
                                        bytes.write(buffer, 0, count)
                                    }
                                }
                                SpotifyEmbedStep.Body(bytes.toString(Charsets.UTF_8.name()))
                            }
                        }
                    }
                    if (continuation.isActive) result.fold(continuation::resume, continuation::resumeWithException)
                }
            })
        }
        when (step) {
            is SpotifyEmbedStep.Body -> return step.html
            is SpotifyEmbedStep.Redirect -> current = step.url
        }
    }
    throw SourceFailure("Не удалось открыть публичный плейлист. Подключите Spotify в Настройках.")
}

internal fun isDeezerShortLink(raw: String): Boolean = deezerShortLinkUrl(raw) != null

private fun deezerShortLinkUrl(raw: String): HttpUrl? {
    val value = raw.trim()
    if (value.length > 1_000 || value.any(Char::isISOControl)) return null
    val url = value.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (url.host != "link.deezer.com") return null
    val parts = url.pathSegments.filter(String::isNotEmpty)
    if (parts.size != 2 || parts[0] != "s" || !deezerShortSlug.matches(parts[1])) return null
    return url.newBuilder().query(null).fragment(null).build()
}

/** Accepts https://www.deezer.com/playlist/{id} (optional locale segment, query/fragment ignored). */
internal fun deezerPlaylistIdFromUrl(raw: String): String? {
    val value = raw.trim()
    if (value.length > 1_000 || value.any(Char::isISOControl)) return null
    val url = value.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (url.host !in setOf("www.deezer.com", "deezer.com")) return null
    val parts = url.pathSegments.filter(String::isNotEmpty)
    val rest = if (parts.firstOrNull()?.matches(Regex("[a-zA-Z]{2}(?:-[a-zA-Z]{2})?")) == true) parts.drop(1) else parts
    if (rest.size != 2 || rest[0] != "playlist") return null
    return rest[1].takeIf { validExtraTrackId("deezer", it) }
}

internal fun parsePublicYandexPlaylist(raw: String, onExtracted: (Int) -> Unit = {}): ParsedPlaylistPreview {
    val playlist = ProviderPayload.parse(raw).optJSONObject("result") ?: throw SourceFailure("Яндекс Музыка не вернула плейлист")
    val rows = playlist.optJSONArray("tracks")?.objects() ?: throw SourceFailure("Яндекс Музыка не вернула список треков")
    val tracks = linkedMapOf<String, CatalogTrack>()
    for (row in rows) {
        val track = CatalogParsers.yandexTrack(row.optJSONObject("track") ?: row) ?: continue
        if (tracks.putIfAbsent(track.id, track.copy(provider = "yandex-public")) == null) onExtracted(tracks.size)
        if (tracks.size > CatalogImportController.MAX_ITEMS) break
    }
    return playlistPreview("yandex-public", playlist.optText("title"), tracks.values.toList(),
        playlist.optInt("trackCount").takeIf { it > 0 } ?: rows.size,
        coverUrl = CatalogParsers.yandexCover(playlist.optJSONObject("cover")?.optText("uri").orEmpty()),
        author = playlist.optJSONObject("owner")?.optText("name").orEmpty())
}

internal fun parseVkPlaylist(html: String, onExtracted: (Int) -> Unit = {}): ParsedPlaylistPreview =
    VkPlaylistClient(MusicNetwork()).parseHtmlPreview(html, onExtracted)

internal fun parseVkTrackList(text: String, customTitle: String = "", defaultTitle: String = "Плейлист VK Музыки"): ParsedPlaylistPreview =
    PlaylistTextAndFileParser.parse(text, customTitle, defaultTitle)

internal fun spotifyFailure(error: SourceFailure): SourceFailure = SourceFailure(
    when (error.httpCode) {
        404 -> "Плейлист Spotify не найден или удалён"
        401, 403 -> "Плейлист приватный или недоступен без входа в Spotify. Подключите Spotify в Настройках."
        429 -> "Spotify временно ограничил запросы. Попробуйте позже."
        else -> "Не удалось открыть публичный плейлист. Подключите Spotify в Настройках."
    }, error.httpCode, error.retryAfter,
)

private val spotifyScript = Regex("""<script\b(?=[^>]*\bid=["']__NEXT_DATA__["'])[^>]*>(.*?)</script>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

internal fun parseSpotifyEmbed(html: String, onExtracted: (Int) -> Unit = {}): ParsedPlaylistPreview {
    val error = "Не удалось прочитать публичную страницу Spotify. Подключите Spotify в Настройках."
    val state = spotifyScript.find(html)?.groupValues?.get(1) ?: throw SourceFailure(error)
    val json = try { sourceObject(state) } catch (_: SourceFailure) { throw SourceFailure(error) }
    val entity = json.optJSONObject("props")?.optJSONObject("pageProps")
        ?.optJSONObject("state")?.optJSONObject("data")?.optJSONObject("entity") ?: throw SourceFailure(error)
    val rows = entity.optJSONArray("trackList")?.objects() ?: throw SourceFailure(error)
    val ids = hashSetOf<String>()
    val tracks = rows.mapNotNull { row ->
        val nested = row.optJSONObject("track")
        val rowUri = row.optText("uri")
        val nestedUri = nested?.optText("uri").orEmpty()
        if (row.optBoolean("isLocal") || row.optBoolean("is_local") ||
            nested?.optBoolean("isLocal") == true || nested?.optBoolean("is_local") == true ||
            rowUri.startsWith("spotify:local:", ignoreCase = true) ||
            nestedUri.startsWith("spotify:local:", ignoreCase = true)
        ) {
            return@mapNotNull null
        }
        CatalogParsers.spotifyTrack(nested ?: row)?.let { return@mapNotNull it }
        val id = rowUri.removePrefix("spotify:track:")
        if (id == rowUri || !id.matches(Regex("[A-Za-z0-9]{22}"))) return@mapNotNull null
        val title = CatalogParsers.text(row.optText("title"), 500)
        val artist = CatalogParsers.text(row.optText("subtitle"), 300)
        if (title.isBlank() || artist.isBlank()) return@mapNotNull null
        CatalogTrack("spotify", id, title, listOf(artist), durationMs = row.optLong("duration").coerceIn(0, 86_400_000),
            pageUrl = "https://open.spotify.com/track/$id")
    }.onEach { if (ids.add(it.id)) onExtracted(ids.size) }
    if (rows.isNotEmpty() && tracks.isEmpty()) throw SourceFailure(error)
    val total = listOf("totalCount", "trackCount", "total").maxOf { entity.optInt(it) }.takeIf { it > 0 }
        ?: entity.optJSONObject("tracks")?.optInt("total")?.takeIf { it > 0 }
    val owner = entity.optJSONObject("owner")
    val cover = listOfNotNull(
        entity.optJSONArray("images")?.objects()?.firstOrNull()?.optText("url"),
        entity.optJSONObject("coverArt")?.optJSONArray("sources")?.objects()?.firstOrNull()?.optText("url"),
    ).firstOrNull { it.toHttpUrlOrNull()?.isHttps == true }.orEmpty()
    return playlistPreview("spotify", entity.optText("name").ifBlank { entity.optText("title") }, tracks, total, spotifyPublic = true,
        coverUrl = cover, author = owner?.optText("display_name")?.ifBlank { owner.optText("name") }.orEmpty())
}
