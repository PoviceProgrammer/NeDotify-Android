package ru.nedotify.app.data

import org.json.JSONObject
import java.util.Locale

internal data class YouTubeBrowse(val id: String, val params: String)
internal data class YouTubeArtistPage(
    val profile: ArtistPage,
    val releases: List<CatalogAlbum>,
    val discography: List<YouTubeBrowse>,
    val topSongs: YouTubeBrowse?,
    val songsPage: YouTubePage<Track>? = null,
)

internal data class YouTubePage<T>(
    val rows: List<T>,
    val next: String?,
    val allRows: List<T> = rows,
    val availability: Map<String, TrackAvailability> = emptyMap(),
)

internal object YouTubeCatalog {
    private const val ARTIST = "MUSIC_PAGE_TYPE_ARTIST"
    private const val ALBUM = "MUSIC_PAGE_TYPE_ALBUM"
    private val yearPattern = Regex("[12][0-9]{3}")
    private val countPattern = Regex("""(\d[\d\s\u00a0]*)\s*(?:songs?|tracks?|трек\S*|композиц\S*)""", RegexOption.IGNORE_CASE)
    private val videoPattern = Regex("[A-Za-z0-9_-]{11}")
    private val durationPattern = Regex("""\d{1,3}:[0-5]\d(?::[0-5]\d)?""")
    private val trackTypePrefixes = setOf("song", "track", "трек", "песня", "композиция", "видео", "video")
    private val metadataDividers = setOf("•", "·")
    private val viewCountPattern = Regex(
        """(?i)^(?:нет\s+просмотров|no\s+views|\d[\d\s.,\u00a0]*(?:(?:[kmbt]|тыс\.?|млн\.?|млрд\.?)\s*(?:просмотр\S*|прослуш\S*|views?|plays?)?|\s*(?:просмотр\S*|прослуш\S*|views?|plays?)))$"""
    )

    fun searchParams(kind: CatalogKind): String = when (kind) {
        CatalogKind.ARTIST -> "EgWKAQIgAWoMEA4QChADEAQQCRAF"
        CatalogKind.ALBUM -> "EgWKAQIYAWoMEA4QChADEAQQCRAF"
        CatalogKind.PLAYLIST -> "Eg-KAQwIABAAGAAgACgBMABqChAEEAMQCRAFEAo%3D"
    }

    fun search(data: JSONObject, kind: CatalogKind): List<CatalogHit> {
        return searchPage(data, kind, continuing = false).results.filterIsInstance<MusicSearchHit.Catalog>()
            .map { it.entry }.distinctBy { it.key }
    }

    fun searchPage(data: JSONObject, kind: CatalogKind?, continuing: Boolean): SearchPage<MusicSearchHit> {
        val tabs = data.obj("contents", "tabbedSearchResultsRenderer").rows("tabs")
        val sections = tabs.flatMap { it.obj("tabRenderer", "content", "sectionListRenderer").rows("contents") }
        if (!continuing && tabs.isEmpty()) throw SourceFailure("YouTube Music изменил формат результатов поиска")
        val shelves = if (continuing) listOfNotNull(data.obj("continuationContents", "musicShelfContinuation"))
            else sections.mapNotNull { it.obj("musicShelfRenderer") }
        val rows = shelves.flatMap { it.rows("contents") }.ifEmpty { if (continuing) appendedRows(data).orEmpty() else emptyList() }
        val hits = rows.mapNotNull { row ->
            if (kind == null) {
                val renderer = row.obj("musicResponsiveListItemRenderer") ?: return@mapNotNull null
                val playable = if (renderer.opt("isAvailable") == false) false else renderer.opt("isPlayable") as? Boolean
                searchTrack(row)?.let { MusicSearchHit.Recording(it, playable) }
            }
            else {
                val renderer = row.obj("musicResponsiveListItemRenderer")
                    ?: row.obj("musicTwoRowItemRenderer") ?: return@mapNotNull null
                when (kind) {
                    CatalogKind.ARTIST -> artistHit(renderer)?.let { MusicSearchHit.Catalog(it) }
                    CatalogKind.ALBUM -> release(renderer)?.let { MusicSearchHit.Catalog(it) }
                    CatalogKind.PLAYLIST -> playlistHit(renderer)
                }
            }
        }.distinct()
        return SearchPage(hits, shelves.firstNotNullOfOrNull { next(it, it.rows("contents")) } ?: next(null, rows))
    }

    fun artist(data: JSONObject, key: CatalogKey): YouTubeArtistPage {
        val sections = primarySections(data)
        val header = data.obj("header", "musicImmersiveHeaderRenderer")
            ?: data.obj("header", "musicVisualHeaderRenderer")
            ?: sections.firstNotNullOfOrNull { it.obj("musicResponsiveHeaderRenderer") }
            ?: throw SourceFailure("YouTube Music не вернул страницу исполнителя")
        val title = header.text("title").ifBlank { throw SourceFailure("В каталоге отсутствует имя исполнителя") }
        val artist = CatalogArtist(key, title, header.artwork(), header.verified())
        val descriptionShelf = sections.firstNotNullOfOrNull { it.obj("musicDescriptionShelfRenderer") }
        val description = artistBio(descriptionShelf.text("description")).ifBlank { artistBio(header.text("description")) }
        val trackShelf = sections.firstNotNullOfOrNull { section ->
            section.obj("musicShelfRenderer")?.takeIf { it.topSongsBrowse() != null ||
                it.text("title").lowercase() in setOf("top songs", "популярные треки", "популярные песни", "топ треков") }
        } ?: sections.firstOrNull()?.obj("musicShelfRenderer")
        val songRows = trackShelf.rows("contents")
        val songEntries = songRows.mapNotNull { trackEntry(it, title) }
        val allTracks = songEntries.map { it.first }.distinctBy { it.id }
        val availability = LinkedHashMap<String, TrackAvailability>(songEntries.size)
        for ((song, status) in songEntries) {
            if (status != TrackAvailability.UNKNOWN) availability.putIfAbsent(song.id, status)
        }
        val explicitTracks = songRows.filter { row ->
            row.obj("musicResponsiveListItemRenderer").rows("badges").any {
                it.obj("musicInlineBadgeRenderer", "icon").str("iconType") == "MUSIC_EXPLICIT_BADGE"
            }
        }.mapNotNull { trackEntry(it, title)?.first?.id }.toSet()
        val audience = sequenceOf(header.text("monthlyListeners"), header.text("subscriberCountText"), header.text("subtitle"))
            .firstOrNull { text -> text.any(Char::isDigit) &&
                listOf("listener", "subscriber", "слушател", "подписчик").any { text.contains(it, ignoreCase = true) } }.orEmpty()
        val banners = listOf(artist.artwork, header.obj("foregroundThumbnail").artwork())
            .filter(String::isNotBlank).distinctBy { it.substringBefore('=') }
        val shelves = sections.mapNotNull { it.obj("musicCarouselShelfRenderer") }
        val releases = shelves.flatMap { shelf ->
            val label = shelf.obj("header", "musicCarouselShelfBasicHeaderRenderer").text("title")
            val kind = when (label.lowercase()) {
                "albums", "альбомы" -> ReleaseType.ALBUM
                "singles", "singles & eps", "синглы", "синглы и ep", "синглы и выпуски", "синглы и мини-альбомы" -> ReleaseType.SINGLE
                else -> null
            }
            if (kind == null && shelf.discographyBrowse() == null) emptyList()
            else shelf.rows("contents").mapNotNull { releaseRow(it, artist, kind) }
        }.distinctBy { it.key }
        return YouTubeArtistPage(ArtistPage(artist, description, allTracks, banners, audience, explicitTracks, trackAvailability = availability), releases,
            shelves.mapNotNull { it.discographyBrowse() }.distinct(), trackShelf.topSongsBrowse())
    }

    fun artistSongs(data: JSONObject, artist: CatalogArtist, continuing: Boolean = false): YouTubePage<Track> {
        val secondary = data.obj("contents", "twoColumnBrowseResultsRenderer", "secondaryContents", "sectionListRenderer")
        val shelf = if (continuing) data.obj("continuationContents", "musicPlaylistShelfContinuation")
            ?: data.obj("continuationContents", "musicShelfContinuation")
        else (secondary?.rows("contents") ?: primarySections(data)).firstNotNullOfOrNull {
            it.obj("musicPlaylistShelfRenderer") ?: it.obj("musicShelfRenderer")
        }
        val rows = shelf?.rows("contents") ?: (if (continuing) appendedRows(data) else null)
            ?: throw SourceFailure("YouTube Music не вернул список треков исполнителя")
        return trackPage(rows, artist.title, null, next(shelf, rows))
    }

    private fun JSONObject?.topSongsBrowse(): YouTubeBrowse? {
        val endpoint = obj("bottomEndpoint", "browseEndpoint")
            ?: runs("title").firstOrNull().obj("navigationEndpoint", "browseEndpoint")
        val id = endpoint.str("browseId")
        return id.takeIf { it.matches(Regex("VL[A-Za-z0-9_-]{8,126}")) }
            ?.let { YouTubeBrowse(it, endpoint.str("params")) }
    }

    fun discography(data: JSONObject, artist: CatalogArtist, continuing: Boolean): YouTubePage<CatalogAlbum> {
        val shelf = if (continuing) data.obj("continuationContents", "gridContinuation")
            ?: data.obj("continuationContents", "musicShelfContinuation")
        else primarySections(data).firstNotNullOfOrNull { it.obj("gridRenderer") ?: it.obj("musicShelfRenderer") }
        val rows = shelf?.let { it.rows("items").ifEmpty { it.rows("contents") } }
            ?: (if (continuing) appendedRows(data) else null)
            ?: throw SourceFailure("YouTube Music не вернул список релизов")
        return YouTubePage(rows.mapNotNull { releaseRow(it, artist) }, next(shelf, rows))
    }

    fun album(data: JSONObject, key: CatalogKey): Pair<CatalogAlbum, YouTubePage<Track>> {
        val header = primarySections(data).firstNotNullOfOrNull { it.obj("musicResponsiveHeaderRenderer") }
            ?: data.obj("header", "musicDetailHeaderRenderer")
            ?: throw SourceFailure("YouTube Music не вернул страницу релиза")
        val title = header.text("title").ifBlank { throw SourceFailure("В каталоге отсутствует название релиза") }
        val subtitle = header.runs("subtitle")
        val strapline = header.runs("straplineTextOne")
        val artists = people(strapline).ifEmpty { people(subtitle) }.ifEmpty {
            header.text("straplineTextOne").takeIf(String::isNotBlank)?.let { listOf(AlbumArtist(it)) }.orEmpty()
        }
        val album = CatalogAlbum(key, title, header.artwork(), artists, year(subtitle),
            count(header.text("secondSubtitle")), releaseType(subtitle.firstOrNull().str("text")))
        val secondary = data.obj("contents", "twoColumnBrowseResultsRenderer", "secondaryContents", "sectionListRenderer")
        val shelf = (secondary?.rows("contents") ?: primarySections(data)).firstNotNullOfOrNull {
            it.obj("musicShelfRenderer") ?: it.obj("musicPlaylistShelfRenderer")
        } ?: throw SourceFailure("YouTube Music не вернул список треков релиза")
        return album to albumTracks(shelf, shelf.rows("contents"), album)
    }

    fun albumContinuation(data: JSONObject, album: CatalogAlbum): YouTubePage<Track> {
        val shelf = data.obj("continuationContents", "musicShelfContinuation")
            ?: data.obj("continuationContents", "musicPlaylistShelfContinuation")
        val rows = shelf?.rows("contents") ?: appendedRows(data)
            ?: throw SourceFailure("YouTube Music не вернул продолжение списка треков")
        return albumTracks(shelf, rows, album)
    }

    private fun albumTracks(shelf: JSONObject?, rows: List<JSONObject>, album: CatalogAlbum) =
        trackPage(rows, album.artistLabel, album, next(shelf, rows), deduplicate = false)

    data class PlaylistPage(val title: String, val count: Int?, val tracks: YouTubePage<Track>, val cover: String, val author: String)

    fun playlist(data: JSONObject): PlaylistPage {
        val secondary = data.obj("contents", "twoColumnBrowseResultsRenderer", "secondaryContents", "sectionListRenderer")
        val shelf = (secondary?.rows("contents").orEmpty() + primarySections(data)).firstNotNullOfOrNull {
            it.obj("musicPlaylistShelfRenderer") ?: it.obj("musicShelfRenderer")
        } ?: throw SourceFailure("YouTube Music не вернул треки плейлиста")
        val header = primarySections(data).firstNotNullOfOrNull { it.obj("musicResponsiveHeaderRenderer") }
            ?: data.obj("header", "musicDetailHeaderRenderer")
            ?: data.obj("header", "musicEditablePlaylistDetailHeaderRenderer", "header", "musicDetailHeaderRenderer")
        val title = header.text("title").ifBlank { "Плейлист YouTube Music" }
        val rows = shelf.rows("contents")
        val author = header.text("straplineTextOne").ifBlank {
            header.runs("subtitle").firstOrNull { it.obj("navigationEndpoint", "browseEndpoint").str("browseId").startsWith("UC") }
                .str("text")
        }
        return PlaylistPage(title, count(header.text("secondSubtitle")), trackPage(rows, "", null, next(shelf, rows), deduplicate = false),
            header.artwork(), author)
    }

    fun playlistContinuation(data: JSONObject): YouTubePage<Track> {
        val shelf = data.obj("continuationContents", "musicPlaylistShelfContinuation")
            ?: data.obj("continuationContents", "musicShelfContinuation")
        val rows = shelf?.rows("contents") ?: appendedRows(data)
            ?: throw SourceFailure("YouTube Music не вернул продолжение плейлиста")
        return trackPage(rows, "", null, next(shelf, rows), deduplicate = false)
    }

    private fun trackPage(
        rows: List<JSONObject>,
        fallbackArtist: String,
        album: CatalogAlbum?,
        nextToken: String?,
        deduplicate: Boolean = true,
    ): YouTubePage<Track> {
        val entries = rows.mapNotNull { trackEntry(it, fallbackArtist, album) }
        val allOrdered = if (deduplicate) entries.map { it.first }.distinctBy { it.id } else entries.map { it.first }
        val playable = entries.filter { it.second != TrackAvailability.UNAVAILABLE }.map { it.first }
            .let { if (deduplicate) it.distinctBy { track -> track.id } else it }
        val availability = LinkedHashMap<String, TrackAvailability>(entries.size)
        for ((track, status) in entries) {
            if (status != TrackAvailability.UNKNOWN) availability.putIfAbsent(track.id, status)
        }
        return YouTubePage(playable, nextToken, allRows = allOrdered, availability = availability)
    }

    private fun artistHit(row: JSONObject): CatalogArtist? {
        val endpoint = row.obj("navigationEndpoint", "browseEndpoint")
        val id = youtubeArtistId(endpoint.str("browseId")) ?: return null
        if (endpoint.pageType().let { it.isNotEmpty() && it != ARTIST }) return null
        val title = row.flex(0).text("text").ifBlank { row.text("title") }.takeIf(String::isNotBlank) ?: return null
        return CatalogArtist(CatalogKey("youtube", id), title, row.artwork(), row.verified())
    }

    private fun playlistHit(row: JSONObject): MusicSearchHit.Playlist? {
        val browse = row.obj("navigationEndpoint", "browseEndpoint")
            ?: row.runs("title").firstOrNull().obj("navigationEndpoint", "browseEndpoint")
        val browseId = browse.str("browseId")
        if (!browseId.startsWith("VL")) return null
        val id = browseId.removePrefix("VL")
        val url = "https://music.youtube.com/playlist?list=$id"
        if (runCatching { PlaylistLink.parse(url) }.getOrNull() != PlaylistLink.YouTube(id)) return null
        val title = row.flex(0).text("text").ifBlank { row.text("title") }.takeIf(String::isNotBlank) ?: return null
        val metadata = row.flex(1).runs("text").ifEmpty { row.runs("subtitle") }
        val owner = metadata.map { it.str("text") }.firstOrNull {
            it.isNotBlank() && it !in setOf("•", "Плейлист", "Playlist") && count(it) == null
        }.orEmpty()
        return MusicSearchHit.Playlist("youtube", id, title, row.artwork(), owner,
            metadata.firstNotNullOfOrNull { count(it.str("text")) }, url)
    }

    private fun releaseRow(row: JSONObject, owner: CatalogArtist, type: ReleaseType? = null): CatalogAlbum? =
        (row.obj("musicTwoRowItemRenderer") ?: row.obj("musicResponsiveListItemRenderer"))?.let { release(it, owner, type) }

    private fun release(row: JSONObject, owner: CatalogArtist? = null, type: ReleaseType? = null): CatalogAlbum? {
        val endpoint = row.obj("navigationEndpoint", "browseEndpoint")
            ?: row.runs("title").firstOrNull().obj("navigationEndpoint", "browseEndpoint")
        val key = CatalogKey("youtube", endpoint.str("browseId")).takeIf { it.isValid(CatalogKind.ALBUM) } ?: return null
        if (endpoint.pageType().let { it.isNotEmpty() && it != ALBUM }) return null
        val title = row.text("title").ifBlank { row.flex(0).text("text") }.takeIf(String::isNotBlank) ?: return null
        val metadata = row.runs("subtitle").ifEmpty { row.flex(1).runs("text") }
        val releaseType = releaseType(metadata.firstOrNull().str("text")) ?: type
        val credited = people(metadata)
        if (owner != null && credited.isNotEmpty() && credited.none { it.key == owner.key }) return null
        val artists = credited.ifEmpty {
            owner?.let { listOf(AlbumArtist(it.title, it.key)) } ?: metadata
                .drop(if (releaseType != null) 1 else 0)
                .map { it.str("text") }
                .firstOrNull { it.isNotBlank() && it != "•" && !yearPattern.matches(it) && count(it) == null }
                ?.let { listOf(AlbumArtist(it)) }.orEmpty()
        }
        return CatalogAlbum(key, title, row.artwork(), artists, year(metadata),
            metadata.firstNotNullOfOrNull { count(it.str("text")) }, releaseType)
    }

    fun searchTrack(wrapper: JSONObject): Track? = track(wrapper, "")

    private fun track(wrapper: JSONObject, fallbackArtist: String, album: CatalogAlbum? = null): Track? =
        trackEntry(wrapper, fallbackArtist, album)
            ?.takeIf { it.second != TrackAvailability.UNAVAILABLE }
            ?.first

    private fun trackEntry(
        wrapper: JSONObject,
        fallbackArtist: String,
        album: CatalogAlbum? = null,
    ): Pair<Track, TrackAvailability>? {
        val row = wrapper.obj("musicResponsiveListItemRenderer") ?: return null
        val explicitlyUnavailable = row.str("musicItemRendererDisplayPolicy").endsWith("GREY_OUT") ||
            row.opt("isAvailable") == false ||
            row.opt("isPlayable") == false
        val title = row.flex(0).text("text").takeIf(String::isNotBlank) ?: return null
        val rawId = sequenceOf(row.obj("playlistItemData").str("videoId"),
            row.flex(0).runs("text").firstOrNull().obj("navigationEndpoint", "watchEndpoint").str("videoId"),
            row.obj("navigationEndpoint", "watchEndpoint").str("videoId"),
            row.obj("overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer",
                "playNavigationEndpoint", "watchEndpoint").str("videoId"))
            .firstOrNull(videoPattern::matches)
        val rawRuns = row.flex(1).runs("text")
        val metadata = if (rawRuns.size >= 2 &&
            rawRuns.first().str("text").lowercase(Locale.ROOT) in trackTypePrefixes &&
            rawRuns[1].str("text") in metadataDividers &&
            people(listOf(rawRuns.first())).isEmpty()
        ) rawRuns.drop(2) else rawRuns
        val artist = people(metadata).joinToString(", ") { it.name }.ifBlank {
            fallbackTrackArtist(metadata).ifBlank { fallbackArtist }
        }
        val id = rawId ?: if (explicitlyUnavailable) {
            val hash = kotlin.math.abs("${album?.key?.toString().orEmpty()}|$title|$artist".hashCode())
            "unavailable_$hash"
        } else return null
        val duration = row.rows("fixedColumns").firstNotNullOfOrNull {
            duration(it.obj("musicResponsiveListItemFixedColumnRenderer").text("text"))
        } ?: metadata.firstNotNullOfOrNull { duration(it.str("text")) } ?: 0
        val albumTitle = album?.title ?: row.rows("flexColumns").asSequence()
            .flatMap { it.obj("musicResponsiveListItemFlexColumnRenderer").runs("text").asSequence() }
            .firstOrNull { it.obj("navigationEndpoint", "browseEndpoint").pageType() == ALBUM }.str("text")
        val track = Track(
            id = "youtube:$id",
            title = title,
            artist = artist,
            album = albumTitle,
            durationMs = duration,
            source = "youtube",
            sourceId = id,
            sourceUrl = if (rawId != null) "https://music.youtube.com/watch?v=$rawId" else "",
            coverUrl = row.artwork().ifBlank { album?.artwork.orEmpty() },
        )
        val status = when {
            explicitlyUnavailable -> TrackAvailability.UNAVAILABLE
            row.opt("isPlayable") == true -> TrackAvailability.AVAILABLE
            else -> TrackAvailability.UNKNOWN
        }
        return track to status
    }

    internal fun artistFromRuns(runs: List<JSONObject>): String =
        people(runs).joinToString(", ") { it.name }
            .ifBlank { fallbackTrackArtist(runs) }
            .ifBlank { "Неизвестный исполнитель" }

    private fun fallbackTrackArtist(runs: List<JSONObject>): String {
        val segments = mutableListOf<String>()
        val current = StringBuilder()
        for (run in runs) {
            val text = run.optText("text")
            if (text.trim() in metadataDividers) {
                if (current.isNotEmpty()) {
                    segments += current.toString()
                    current.setLength(0)
                }
            } else {
                current.append(text)
            }
        }
        if (current.isNotEmpty()) segments += current.toString()
        return segments
            .flatMap { it.split("•", "·") }
            .map(String::trim)
            .firstOrNull { token -> !isNonArtistToken(token) }
            .orEmpty()
    }

    private fun isNonArtistToken(token: String): Boolean {
        val clean = token.trim()
        if (clean.isBlank()) return true
        if (clean.lowercase(Locale.ROOT) in trackTypePrefixes) return true
        if (durationPattern.matches(clean)) return true
        return viewCountPattern.matches(clean)
    }

    private fun primarySections(data: JSONObject): List<JSONObject> {
        val contents = data.obj("contents")
        val column = contents.obj("singleColumnBrowseResultsRenderer") ?: contents.obj("twoColumnBrowseResultsRenderer")
        return column.rows("tabs").flatMap { it.obj("tabRenderer", "content", "sectionListRenderer").rows("contents") }
    }

    private fun JSONObject.discographyBrowse(): YouTubeBrowse? {
        val header = obj("header", "musicCarouselShelfBasicHeaderRenderer")
        val endpoint = header.obj("moreContentButton", "buttonRenderer", "navigationEndpoint", "browseEndpoint")
            ?: header.runs("title").firstOrNull().obj("navigationEndpoint", "browseEndpoint")
        val id = endpoint.str("browseId")
        val params = endpoint.str("params")
        if (endpoint.pageType() != "MUSIC_PAGE_TYPE_ARTIST_DISCOGRAPHY" && youtubeArtistId(id) == null) return null
        return if (id.matches(Regex("[A-Za-z0-9_-]{4,128}")) && params.isNotBlank()) YouTubeBrowse(id, params) else null
    }

    private fun people(runs: List<JSONObject>): List<AlbumArtist> = runs.mapNotNull { run ->
        val endpoint = run.obj("navigationEndpoint", "browseEndpoint")
        val id = youtubeArtistId(endpoint.str("browseId")) ?: return@mapNotNull null
        if (endpoint.pageType().let { it.isNotEmpty() && it != ARTIST }) return@mapNotNull null
        run.str("text").takeIf(String::isNotBlank)?.let { AlbumArtist(it, CatalogKey("youtube", id)) }
    }.distinctBy { it.key }

    private fun year(runs: List<JSONObject>) = runs.lastOrNull { yearPattern.matches(it.str("text")) }.str("text").toIntOrNull()
    private fun count(value: String) = countPattern.find(value)?.groupValues?.get(1)?.filter(Char::isDigit)?.toIntOrNull()
    private fun duration(value: String) = value.takeIf(durationPattern::matches)
        ?.let(::parseYouTubeDurationMs)?.takeIf { it > 0 }

    private fun releaseType(value: String) = when (value.lowercase()) {
        "album", "альбом" -> ReleaseType.ALBUM
        "single", "сингл" -> ReleaseType.SINGLE
        "ep", "мини-альбом" -> ReleaseType.EP
        else -> null
    }

    private fun next(shelf: JSONObject?, rows: List<JSONObject>): String? =
        shelf.rows("continuations").firstOrNull().obj("nextContinuationData").str("continuation").takeIf(String::isNotBlank)
            ?: rows.firstNotNullOfOrNull {
                it.obj("continuationItemRenderer", "continuationEndpoint", "continuationCommand")
                    .str("token").takeIf(String::isNotBlank)
            }

    private fun appendedRows(data: JSONObject): List<JSONObject>? =
        (data.rows("onResponseReceivedActions") + data.rows("onResponseReceivedCommands"))
            .firstNotNullOfOrNull { it.obj("appendContinuationItemsAction", "continuationItemsPlaceholder")?.rows("contents")
                ?: it.obj("appendContinuationItemsAction")?.optJSONArray("continuationItems")?.objects() }

    private fun JSONObject?.verified(): Boolean = (rows("badges") + rows("titleBadges")).any {
        it.obj("musicInlineBadgeRenderer", "icon").str("iconType") in setOf("MUSIC_VERIFIED_BADGE", "CHECK_CIRCLE_THICK")
    }

    private fun JSONObject?.artwork(): String {
        val thumb = obj("thumbnail") ?: obj("thumbnailRenderer") ?: this
        return (thumb.obj("musicThumbnailRenderer", "thumbnail") ?: thumb.obj("croppedSquareThumbnailRenderer", "thumbnail") ?: thumb)
            .rows("thumbnails").lastOrNull { it.str("url").startsWith("https://") }.str("url")
    }

    private fun JSONObject?.pageType() =
        obj("browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig").str("pageType")

    private fun JSONObject?.flex(index: Int) =
        rows("flexColumns").getOrNull(index).obj("musicResponsiveListItemFlexColumnRenderer")

    private fun JSONObject?.obj(vararg path: String): JSONObject? = path.fold(this) { node, key -> node?.optJSONObject(key) }
    private fun JSONObject?.rows(key: String): List<JSONObject> = this?.optJSONArray(key)?.objects().orEmpty()
    private fun JSONObject?.runs(key: String): List<JSONObject> = obj(key).rows("runs")
    private fun JSONObject?.text(key: String): String = runs(key).joinToString("") { it.optText("text") }.trim()
    private fun JSONObject?.str(key: String): String = this?.optText(key).orEmpty().trim()
}
