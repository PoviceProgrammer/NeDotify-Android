package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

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
)

internal fun Track.asCatalogTrack() =
    CatalogTrack(source, sourceId, title, listOf(artist), album, durationMs, coverUrl, sourceUrl)

internal fun playlistPreview(provider: String, title: String, tracks: List<CatalogTrack>, total: Int? = null,
    spotifyPublic: Boolean = false, coverUrl: String = "", author: String = ""): ParsedPlaylistPreview {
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
        coverUrl, CatalogParsers.text(author, 120))
}

internal sealed interface PlaylistLink {
    data class YouTube(val id: String) : PlaylistLink
    data class YouTubeVideo(val id: String) : PlaylistLink
    data class Spotify(val id: String) : PlaylistLink
    data class SoundCloud(val url: HttpUrl) : PlaylistLink
    data class Yandex(val path: String) : PlaylistLink
    data class Vk(val url: HttpUrl, val target: VkLinkTarget) : PlaylistLink

    val platform: PlaylistPlatform get() = when (this) {
        is YouTube, is YouTubeVideo -> PlaylistPlatform.YOUTUBE
        is Spotify -> PlaylistPlatform.SPOTIFY
        is SoundCloud -> PlaylistPlatform.SOUNDCLOUD
        is Yandex -> PlaylistPlatform.YANDEX
        is Vk -> PlaylistPlatform.VK
    }

    companion object {
        private val spotifyId = Regex("[A-Za-z0-9]{22}")
        private val youtubeId = Regex("[A-Za-z0-9_-]{2,128}")
        private val videoId = Regex("[A-Za-z0-9_-]{11}")
        private val youtubeHosts = setOf("youtube.com", "www.youtube.com", "music.youtube.com", "m.youtube.com")
        private val soundCloudHosts = setOf("soundcloud.com", "www.soundcloud.com", "m.soundcloud.com")
        private val soundCloudSegment = Regex("[A-Za-z0-9_-]{1,200}")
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
                url.host == "youtu.be" && parts.singleOrNull()?.matches(videoId) == true ->
                    youtube(url, parts.single())
                url.host == "open.spotify.com" -> {
                    val path = if (parts.firstOrNull()?.matches(Regex("intl-[a-zA-Z-]{2,12}")) == true) parts.drop(1) else parts
                    if (path.size != 2 || path[0] != "playlist" || !spotifyId.matches(path[1])) invalid()
                    Spotify(path[1])
                }
                url.host == "on.soundcloud.com" && parts.isNotEmpty() && parts.all(soundCloudSegment::matches) ->
                    SoundCloud(url.newBuilder().query(null).fragment(null).build())
                url.host in soundCloudHosts && parts.size == 3 && parts[1] == "sets" &&
                    parts.all(soundCloudSegment::matches) ->
                    SoundCloud(url.newBuilder().host("soundcloud.com").query(null).fragment(null).build())
                else -> invalid()
            }
        }

        private fun parseVkLink(url: HttpUrl, parts: List<String>): Vk {
            if (parts.size == 1 && parts[0].startsWith("audios")) {
                val owner = parts[0].removePrefix("audios").takeIf(vkOwnerId::matches) ?: invalid()
                val canonical = url.newBuilder().encodedPath("/audios$owner").query(null).fragment(null).build()
                return Vk(canonical, VkLinkTarget.ProfileAudios(owner, canonical))
            }
            var isAlbum = false
            val rawId = when {
                parts.size == 3 && parts[0] == "music" && parts[1] in setOf("playlist", "album") -> {
                    isAlbum = parts[1] == "album"
                    parts[2]
                }
                parts.size == 2 && parts[0] in setOf("playlist", "album") -> {
                    isAlbum = parts[0] == "album"
                    parts[1]
                }
                else -> extractVkQueryPlaylistId(url)
            }?.takeIf(vkId::matches) ?: invalid()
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
            url.queryParameter("list")?.let { return YouTube(it.takeIf(youtubeId::matches) ?: invalid()) }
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
        val html = try { repository.network.getWithoutRedirects("https://open.spotify.com/embed/playlist/$id", 4 * 1024 * 1024) }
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

private fun spotifyFailure(error: SourceFailure): SourceFailure = SourceFailure(
    when (error.httpCode) {
        404 -> "Плейлист Spotify не найден или удалён"
        401, 403 -> "Плейлист приватный или недоступен без входа в Spotify. Подключите Spotify в Настройках."
        429 -> "Spotify временно ограничил запросы. Попробуйте позже."
        else -> "Не удалось открыть публичный плейлист. Подключите Spotify в Настройках."
    }, error.httpCode,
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
        CatalogParsers.spotifyTrack(row.optJSONObject("track") ?: row)?.let { return@mapNotNull it }
        val uri = row.optText("uri")
        val id = uri.removePrefix("spotify:track:")
        if (id == uri || !id.matches(Regex("[A-Za-z0-9]{22}"))) return@mapNotNull null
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
    val cover = entity.optJSONArray("images")?.objects()?.firstOrNull()?.optText("url").orEmpty().takeIf {
        it.toHttpUrlOrNull()?.isHttps == true
    }.orEmpty()
    return playlistPreview("spotify", entity.optText("name").ifBlank { entity.optText("title") }, tracks, total, spotifyPublic = true,
        coverUrl = cover, author = owner?.optText("display_name")?.ifBlank { owner.optText("name") }.orEmpty())
}
