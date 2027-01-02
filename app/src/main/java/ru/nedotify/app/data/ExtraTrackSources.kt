package ru.nedotify.app.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.util.Locale

internal class ExtraTrackSources(
    private val network: MusicNetwork,
    private val connections: ProviderConnections,
) {
    suspend fun search(source: String, query: String): List<Track> = when (source) {
        "deezer" -> catalogue("https://api.deezer.com/search/track", "q", query, "data", ::deezerTrack)
        "spotify" -> if (connections.hasSpotifyConnection()) {
            connections.spotify.search(query).map { entry ->
                Track("spotify:${entry.id}", entry.title, entry.artist, entry.album, entry.durationMs,
                    "spotify", entry.id, entry.pageUrl, coverUrl = extraTrackCover("spotify", entry.coverUrl)).also { track ->
                    SearchRecordingIdentityCache.put(track.id, SearchRecordingIds.from(entry.isrc, entry.mbid))
                }
            }
        } else {
            catalogue("https://itunes.apple.com/search", "term", query, "results", ::itunesTrack,
                mapOf("entity" to "song"))
        }
        "itunes" -> catalogue("https://itunes.apple.com/search", "term", query, "results", ::itunesTrack,
            mapOf("entity" to "song"))
        "hitmos", "lmusic" -> if (query.trim().length < 2) emptyList() else {
            val url = webOrigins.getValue(source).toHttpUrl().newBuilder().addPathSegment("search")
                .addQueryParameter("q", query).build()
            val html = if (source == "lmusic") {
                network.getSameOriginRedirects(url.toString(), WEB_PAGE_BYTES)
            } else {
                network.getWithoutRedirects(url.toString(), WEB_PAGE_BYTES)
            }
            parseWebTrackSearch(source, html)
        }
        else -> error("Unknown track source")
    }

    suspend fun resolveLMusic(
        id: String,
        expectedDurationMs: Long,
        timeoutMs: Long = PLAYBACK_LMUSIC_TIMEOUT_MS,
        probeDuration: suspend (String) -> Mp3DurationProbe = { network.probeMp3DurationDetailed(it, "lmusic") },
    ): ResolvedStream {
        if (!webTrackId.matches(id)) throw TerminalRecordingFailure("Некорректный идентификатор LMusic")
        val url = "https://lmusic.kz/api/stream/$id"
        val probe = withinBudget(timeoutMs, "LMusic не ответил вовремя. Повторите попытку") {
            val detailed = probeDuration(url)
            val audioOk = when {
                detailed.durationMs != null -> true
                detailed.audioVerified -> detailed.validAudio
                else -> network.probeMp3(url, "lmusic")
            }
            if (!audioOk) {
                throw SourceFailure("Аудиофайл LMusic недоступен")
            }
            detailed
        }
        if (expectedDurationMs > 0 && probe.durationMs != null && probe.hasSeekHeader &&
            !matchesLMusicRecordingDuration(expectedDurationMs, probe.durationMs)
        ) {
            throw ru.nedotify.app.downloads.DeterministicAudioDefect("LMusic не предоставил полную запись")
        }
        return ResolvedStream(url, "audio/mpeg", expiresAt = System.currentTimeMillis() + 15 * 60_000L)
    }

    companion object {
        internal const val PLAYBACK_LMUSIC_TIMEOUT_MS = 6_000L
        internal const val DOWNLOAD_LMUSIC_TIMEOUT_MS = 10_000L
    }

    private suspend fun catalogue(
        endpoint: String, parameter: String, query: String, array: String,
        parse: (JSONObject) -> Track?, extra: Map<String, String> = emptyMap(),
    ): List<Track> {
        val url = endpoint.toHttpUrl().newBuilder().addQueryParameter(parameter, query)
            .addQueryParameter("limit", "20").apply {
                extra.forEach { (name, value) -> addQueryParameter(name, value) }
            }.build()
        val root = sourceObject(network.getWithoutRedirects(url.toString()))
        root.optJSONObject("error")?.let { error ->
            val code = error.optInt("code")
            val type = error.optText("type")
            val message = error.optText("message").lowercase(Locale.ROOT)
            if (code == 4 || type.equals("QuotaException", ignoreCase = true) || "quota" in message) {
                throw SourceFailure("Deezer временно ограничил запросы", 429)
            }
            throw SourceFailure("Источник вернул ошибку поиска")
        }
        val items = root.optJSONArray(array)
            ?: throw SourceFailure("Источник вернул некорректный ответ поиска")
        return items.objects().asSequence().mapNotNull(parse).distinctBy(Track::id).take(20).toList()
    }
}

internal val extraSearchSources = listOf("deezer", "spotify", "hitmos", "lmusic")

internal fun catalogueAudioSources(source: String): List<String> =
    DownloadAndPlaybackPolicy.catalogueFallbackSources(source)

internal fun canDownloadTrack(track: Track): Boolean {
    if (track.localUri.isNotBlank() || track.sourceId.isBlank() || track.source == "local") return false
    if (track.source == "youtube" && track.sourceId.startsWith("unavailable_")) return false
    if (track.source == "musicbrainz" && !musicBrainzUuid.matches(track.sourceId)) return false
    if (!DownloadAndPlaybackPolicy.isKnownSource(track.source, track.sourceId)) return false
    return DownloadAndPlaybackPolicy.route(
        track.source,
        DownloadAndPlaybackPolicy.Scenario.DOWNLOAD,
        track.sourceId,
    ).orderedSources.isNotEmpty()
}

private val webOrigins = mapOf("hitmos" to "https://rus.hitmos.fm", "lmusic" to "https://lmusic.kz")
private val webTrackId = Regex("[0-9]{1,12}")
private val hitmosSongPath = Regex("/song/[0-9]{1,12}")
private val musicBrainzUuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private val numericTrackId = Regex("[1-9][0-9]{0,23}")
private val spotifyTrackId = Regex("[A-Za-z0-9]{22}")
private const val WEB_PAGE_BYTES = 1024 * 1024

internal fun validExtraTrackId(source: String, id: String): Boolean = when (source) {
    "deezer" -> numericTrackId.matches(id)
    "spotify" -> spotifyTrackId.matches(id) || (id.startsWith("itunes_") && numericTrackId.matches(id.removePrefix("itunes_")))
    "itunes" -> numericTrackId.matches(id)
    "lmusic", "hitmos" -> webTrackId.matches(id)
    else -> false
}

internal fun extraTrackPage(source: String, id: String, url: String): String {
    if (!validExtraTrackId(source, id)) return ""
    return when (source) {
        "deezer" -> "https://www.deezer.com/track/$id"
        "spotify" -> if (id.startsWith("itunes_")) "https://music.apple.com/song/${id.removePrefix("itunes_")}"
            else "https://open.spotify.com/track/$id"
        "itunes" -> "https://music.apple.com/song/$id"
        "hitmos" -> "https://rus.hitmos.fm/song/$id"
        "lmusic" -> {
            val origin = webOrigins.getValue(source).toHttpUrl()
            val page = origin.resolve(url) ?: return ""
            if (!page.isHttps || page.host != origin.host || page.port != 443 || page.username.isNotEmpty() ||
                page.password.isNotEmpty() || page.fragment != null || page.query != null || page.encodedPath.length > 2_000 ||
                !Regex("/mp3/[^/]+/$id/?").matches(page.encodedPath)
            ) "" else page.toString()
        }
        else -> ""
    }
}

internal fun extraTrackCover(source: String, value: String): String {
    val url = value.toHttpUrlOrNull() ?: return ""
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.encodedPath.length > 2_000 || url.encodedPath == "/") return ""
    val allowed = when (source) {
        "deezer" -> url.host.endsWith(".dzcdn.net")
        "spotify" -> url.host == "i.scdn.co" || url.host.endsWith(".mzstatic.com")
        "itunes" -> url.host.endsWith(".mzstatic.com")
        "hitmos" -> url.host == "static-c1.hitmos.fm"
        "lmusic" -> url.host == "s3.rs-cont.ru"
        else -> false
    }
    return if (allowed) url.newBuilder().query(null).fragment(null).build().toString() else ""
}

internal fun isDeezerTrackReadable(item: JSONObject): Boolean =
    !item.has("readable") || item.optBoolean("readable", true)

internal fun deezerTrack(item: JSONObject): Track? {
    val readable = isDeezerTrackReadable(item)
    val durationSec = item.optLong("duration").coerceIn(0, 86_400)
    // Deezer is a metadata-only catalogue with YouTube/SoundCloud playback fallback:
    // drop unreadable stripped stubs without duration, but keep full metadata for region-locked tracks.
    if (!readable && durationSec <= 0L) return null
    val album = item.optJSONObject("album")
    val track = catalogueTrack("deezer", item.optText("id"), item.optText("title"),
        item.optJSONObject("artist")?.optText("name").orEmpty(), album?.optText("title").orEmpty(),
        durationSec * 1000,
        cover = album?.let { it.optText("cover_big").ifBlank { it.optText("cover_medium") } }.orEmpty())
    if (track != null) {
        SearchRecordingIdentityCache.put(track.id, SearchRecordingIds.from(item.optText("isrc"), item.optText("mbid")))
        val bpm = item.optDouble("bpm").takeIf { it.isFinite() && it in 30.0..260.0 }
        val gain = item.optDouble("gain").takeIf { it.isFinite() }
        val parsedDate = WaveReleaseDateParser.parse(
            item.optText("release_date").ifBlank { album?.optText("release_date").orEmpty() },
        )
        if (bpm != null || gain != null || parsedDate != null) {
            WaveMetadataCache.putTrack(
                track.id,
                WaveTrackMetadata(
                    bpm = bpm,
                    gainDb = gain,
                    releaseDate = parsedDate?.formatted.orEmpty(),
                    releaseTimestampMs = parsedDate?.timestampMs ?: 0L,
                ),
            )
        }
    }
    return track
}

internal fun itunesTrack(item: JSONObject): Track? = appleCatalogTrack(
    item.optText("trackId"), item.optText("trackName"), item.optText("artistName"), item.optText("artworkUrl100"),
    item.optText("collectionName"), item.optLong("trackTimeMillis"),
)?.also { track ->
    val genre = item.optText("primaryGenreName")
    val parsedDate = WaveReleaseDateParser.parse(item.optText("releaseDate"))
    if (genre.isNotBlank() || parsedDate != null) {
        WaveMetadataCache.putTrack(
            track.id,
            WaveTrackMetadata(
                genre = genre,
                releaseDate = parsedDate?.formatted.orEmpty(),
                releaseTimestampMs = parsedDate?.timestampMs ?: 0L,
            ),
        )
    }
}

internal fun appleCatalogTrack(id: String, title: String, artist: String, cover: String, album: String = "",
    duration: Long = 0): Track? = catalogueTrack("spotify", "itunes_$id", title, artist, album, duration,
        cover = cover.replace("100x100bb", "600x600bb"))

internal fun parseWebTrackSearch(source: String, html: String): List<Track> {
    val document = Jsoup.parse(html)
    val tracks = when (source) {
        "hitmos" -> {
            val originUrl = webOrigins.getValue(source).toHttpUrl()
            document.select(".track-item").asSequence().mapNotNull { row ->
                val link = row.selectFirst("a.track-item__title") ?: return@mapNotNull null
                val rawHref = link.attr("href").trim()
                if (rawHref.isEmpty()) return@mapNotNull null
                val resolved = originUrl.resolve(rawHref) ?: return@mapNotNull null
                if (!resolved.isHttps || resolved.port != 443 || resolved.host != originUrl.host ||
                    resolved.username.isNotEmpty() || resolved.password.isNotEmpty()
                ) return@mapNotNull null
                val path = resolved.encodedPath.trimEnd('/')
                if (!hitmosSongPath.matches(path)) return@mapNotNull null
                val cover = row.selectFirst("img[data-src]")?.attr("data-src")?.trim()?.takeIf(String::isNotBlank)
                    ?: row.selectFirst("img[src]")?.attr("src")?.trim().orEmpty()
                catalogueTrack(
                    source, path.substringAfterLast('/'), link.text(),
                    row.selectFirst(".track-item__artist")?.text().orEmpty(),
                    duration = row.trackDuration(),
                    cover = cover,
                )
            }
        }
        "lmusic" -> document.select(".c-card-mp3").asSequence().mapNotNull { row ->
            catalogueTrack(source, row.attr("data-mp3_id"), row.attr("data-song_name"),
                row.attr("data-artist_name"), duration = row.trackDuration(), page = row.attr("data-url"),
                cover = row.attr("data-cover_url"))
        }
        else -> error("Unknown web track source")
    }
    return tracks.distinctBy(Track::id).take(12).toList()
}

private fun Element.trackDuration(): Long {
    val text = selectFirst("[class$=__duration], [class$=__time]")?.text().orEmpty()
    return CommonSourceUtils.parseClockDurationMs(text, entire = true)
}

private fun catalogueTrack(
    source: String, id: String, title: String, artist: String, album: String = "",
    duration: Long = 0, page: String = "", cover: String = "",
): Track? {
    val sourceUrl = extraTrackPage(source, id, page)
    if (sourceUrl.isEmpty() || title.isBlank() || source in setOf("deezer", "spotify") && artist.isBlank()) return null
    fun clean(text: String) = CommonSourceUtils.sanitizeText(text, 500)
    val name = clean(title).takeIf(String::isNotBlank) ?: return null
    return Track("$source:$id", name, clean(artist), clean(album), duration.coerceIn(0, 86_400_000),
        source, id, sourceUrl, coverUrl = extraTrackCover(source, cover))
}
