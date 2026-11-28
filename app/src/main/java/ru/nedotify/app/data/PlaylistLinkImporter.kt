package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import org.jsoup.Jsoup

internal enum class PlaylistPlatform(val label: String) {
    VK("VK Музыка"), SPOTIFY("Spotify"), YOUTUBE("YouTube"), YANDEX("Яндекс Музыка"), SOUNDCLOUD("SoundCloud")
}

private val youTubeTrackId = Regex("youtube:([A-Za-z0-9_-]{11})")

internal fun youtubeWatchPage(trackId: String): String? =
    youTubeTrackId.matchEntire(trackId)?.groupValues?.get(1)?.let { "https://www.youtube.com/watch?v=$it" }

internal data class ParsedPlaylistPreview(
    val provider: String,
    val title: String,
    val tracks: List<CatalogTrack>,
    val warning: String? = null,
)

internal fun Track.asCatalogTrack() =
    CatalogTrack(source, sourceId, title, listOf(artist), album, durationMs, coverUrl, sourceUrl)

internal fun playlistPreview(provider: String, title: String, tracks: List<CatalogTrack>, total: Int? = null,
    spotifyPublic: Boolean = false): ParsedPlaylistPreview {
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
    return ParsedPlaylistPreview(provider, CatalogParsers.text(title, 120).ifBlank { "Импорт" }, selected, warning)
}

internal sealed interface PlaylistLink {
    data class YouTube(val id: String) : PlaylistLink
    data class YouTubeVideo(val id: String) : PlaylistLink
    data class Spotify(val id: String) : PlaylistLink
    data class SoundCloud(val url: HttpUrl) : PlaylistLink
    data class Yandex(val path: String) : PlaylistLink
    data class Vk(val url: HttpUrl) : PlaylistLink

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
                url.host in setOf("vk.com", "m.vk.com", "www.vk.com", "vk.ru", "m.vk.ru", "music.vk.com") -> {
                    val id = when {
                        parts.size == 3 && parts.take(2) == listOf("music", "playlist") -> parts.last()
                        parts.size == 2 && parts.first() == "playlist" -> parts.last()
                        else -> url.queryParameter("z")?.substringBefore('/')?.removePrefix("audio_playlist")
                    }?.takeIf(vkId::matches) ?: invalid()
                    Vk(url.newBuilder().encodedPath("/music/playlist/$id").query(null).fragment(null).build())
                }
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
        val link = PlaylistLink.parse(url)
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
            is PlaylistLink.Vk -> {
                val html = repository.network.getWithoutRedirects(link.url.toString(), 4 * 1024 * 1024)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { parseVkPlaylist(html, report) }
            }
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
            url = (PlaylistLink.parse(target.toString()) as? PlaylistLink.SoundCloud)?.url
                ?: throw SourceFailure("Короткая ссылка SoundCloud не ведёт на плейлист")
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
                    return playlistPreview("spotify", metadata?.title ?: "Плейлист Spotify", tracks, metadata?.count)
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
        playlist.optInt("trackCount").takeIf { it > 0 } ?: rows.size)
}

internal fun parseVkPlaylist(html: String, onExtracted: (Int) -> Unit = {}): ParsedPlaylistPreview {
    val page = Jsoup.parse(html)
    val tracks = linkedMapOf<String, CatalogTrack>()
    for (node in page.select("[data-audio]")) {
        val data = node.attr("data-audio")
        if (data.length !in 2..16_384) continue
        val row = try { ProviderPayload.parse("{\"row\":$data}").optJSONArray("row") } catch (_: SourceFailure) { null } ?: continue
        val id = row.optString(0)
        val owner = row.optString(1)
        if (!id.matches(Regex("[0-9]{1,20}")) || !owner.matches(Regex("-?[0-9]{1,20}"))) continue
        val title = CatalogParsers.text(Jsoup.parse(row.optString(3)).text(), 500)
        val artist = CatalogParsers.text(Jsoup.parse(row.optString(4)).text(), 300)
        if (title.isBlank() || artist.isBlank()) continue
        val trackId = "${owner}_$id"
        if (tracks.putIfAbsent(trackId, CatalogTrack("vk", trackId, title, listOf(artist),
            durationMs = row.optLong(5).coerceIn(0, 86_400) * 1_000L)) == null) onExtracted(tracks.size)
        if (tracks.size > CatalogImportController.MAX_ITEMS) break
    }
    if (tracks.isEmpty()) throw SourceFailure("VK не показал список треков. Проверьте, что плейлист открыт по ссылке без входа.")
    return playlistPreview("vk", page.selectFirst("meta[property=og:title]")?.attr("content")
        ?.ifBlank { null } ?: page.title().ifBlank { "Плейлист VK Музыки" }, tracks.values.toList())
}

internal fun parseVkTrackList(text: String): ParsedPlaylistPreview {
    val tracks = text.lineSequence().take(CatalogImportController.MAX_ITEMS + 1).mapNotNull { line ->
        val parts = line.trim().split(Regex("\\s+[—–-]\\s+"), limit = 2)
        if (parts.size != 2) return@mapNotNull null
        val artist = CatalogParsers.text(parts[0], 300)
        val title = CatalogParsers.text(parts[1], 500)
        if (artist.isBlank() || title.isBlank()) null else artist to title
    }.distinct().mapIndexed { index, (artist, title) ->
        CatalogTrack("vk", "list_$index", title, listOf(artist))
    }.toList()
    if (tracks.isEmpty()) throw SourceFailure("Добавьте треки в формате «Исполнитель — Название», по одному на строку")
    return playlistPreview("vk", "Плейлист VK Музыки", tracks)
}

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
    return playlistPreview("spotify", entity.optText("name").ifBlank { entity.optText("title") }, tracks, total, spotifyPublic = true)
}
