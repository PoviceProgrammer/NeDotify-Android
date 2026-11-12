package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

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

    companion object {
        private val spotifyId = Regex("[A-Za-z0-9]{22}")
        private val youtubeId = Regex("[A-Za-z0-9_-]{2,128}")
        private val videoId = Regex("[A-Za-z0-9_-]{11}")
        private val youtubeHosts = setOf("youtube.com", "www.youtube.com", "music.youtube.com", "m.youtube.com")
        private val soundCloudHosts = setOf("soundcloud.com", "www.soundcloud.com", "m.soundcloud.com")
        private val soundCloudSegment = Regex("[A-Za-z0-9_-]{1,200}")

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
            throw SourceFailure("Вставьте ссылку на плейлист YouTube, YouTube Music, SoundCloud или Spotify")
    }
}

internal class PlaylistLinkImporter(private val repository: LibraryRepository) {
    suspend fun preview(url: String): ParsedPlaylistPreview {
        val link = PlaylistLink.parse(url)
        if (repository.preferences.appearance.first().offline) throw SourceFailure("Для проверки ссылки отключите офлайн-режим")
        return when (link) {
            is PlaylistLink.YouTube -> repository.youtube.playlist(link.id)
            is PlaylistLink.YouTubeVideo -> repository.youtube.singleVideoPlaylist(link.id)
            is PlaylistLink.SoundCloud -> repository.soundCloud.playlist(resolveSoundCloud(link).toString())
            is PlaylistLink.Spotify -> spotify(link.id)
        }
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

    private suspend fun spotify(id: String): ParsedPlaylistPreview {
        repository.providers.initialize()
        if (repository.providers.status.value.spotifyConnected) {
            try {
                val catalog = repository.providers.spotify
                val tracks = catalog.playlistPreviewTracks(id)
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
        return parseSpotifyEmbed(html)
    }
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

internal fun parseSpotifyEmbed(html: String): ParsedPlaylistPreview {
    val error = "Не удалось прочитать публичную страницу Spotify. Подключите Spotify в Настройках."
    val state = spotifyScript.find(html)?.groupValues?.get(1) ?: throw SourceFailure(error)
    val json = try { sourceObject(state) } catch (_: SourceFailure) { throw SourceFailure(error) }
    val entity = json.optJSONObject("props")?.optJSONObject("pageProps")
        ?.optJSONObject("state")?.optJSONObject("data")?.optJSONObject("entity") ?: throw SourceFailure(error)
    val rows = entity.optJSONArray("trackList")?.objects() ?: throw SourceFailure(error)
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
    }
    if (rows.isNotEmpty() && tracks.isEmpty()) throw SourceFailure(error)
    val total = listOf("totalCount", "trackCount", "total").maxOf { entity.optInt(it) }.takeIf { it > 0 }
        ?: entity.optJSONObject("tracks")?.optInt("total")?.takeIf { it > 0 }
    return playlistPreview("spotify", entity.optText("name").ifBlank { entity.optText("title") }, tracks, total, spotifyPublic = true)
}
