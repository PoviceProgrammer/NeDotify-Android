package ru.nedotify.app.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal object SoundCloudCatalog {
    fun playlist(row: JSONObject): MusicSearchHit.Playlist? {
        if (row.optText("kind") != "playlist" || album(row) != null) return null
        val id = row.optText("id").takeIf { CatalogKey("soundcloud", it).isValid(CatalogKind.PLAYLIST) } ?: return null
        val url = row.optText("permalink_url")
        if (runCatching { PlaylistLink.parse(url) }.getOrNull() !is PlaylistLink.SoundCloud) return null
        val title = row.optText("title").takeIf(String::isNotBlank) ?: return null
        return MusicSearchHit.Playlist("soundcloud", id, title, artwork(row.optText("artwork_url")),
            row.optJSONObject("user")?.optText("username").orEmpty(),
            row.optInt("track_count", -1).takeIf { it >= 0 }, url)
    }

    fun artist(row: JSONObject): CatalogArtist? {
        if (row.optText("kind").let { it.isNotEmpty() && it != "user" }) return null
        val key = CatalogKey("soundcloud", row.optText("id")).takeIf { it.isValid(CatalogKind.ARTIST) } ?: return null
        val name = row.optText("username").takeIf(String::isNotBlank) ?: return null
        return CatalogArtist(key, name, artwork(row.optText("avatar_url")), row.optBoolean("verified"))
    }

    fun album(row: JSONObject): CatalogAlbum? {
        if (row.optText("kind").let { it.isNotEmpty() && it != "playlist" }) return null
        val type = when (row.optText("set_type").ifBlank { row.optText("playlist_type") }.lowercase()) {
            "single" -> ReleaseType.SINGLE
            "ep" -> ReleaseType.EP
            "album" -> ReleaseType.ALBUM
            else -> if (row.optBoolean("is_album")) ReleaseType.ALBUM else return null
        }
        val key = CatalogKey("soundcloud", row.optText("id")).takeIf { it.isValid(CatalogKind.ALBUM) } ?: return null
        val title = row.optText("title").takeIf(String::isNotBlank) ?: return null
        val owner = row.optJSONObject("user")?.let(::artist)
        val artistName = row.optJSONObject("publisher_metadata")?.optText("artist").orEmpty()
        val credit = if (artistName.isBlank()) owner?.let { AlbumArtist(it.title, it.key) }
            else AlbumArtist(artistName, owner?.takeIf { it.title.equals(artistName, true) }?.key)
        val releaseDate = row.optText("release_date")
        val releaseYear = row.optInt("release_year").takeIf { it in 1000..2999 }
        val parsedDate = if (releaseDate.isNotBlank() || releaseYear != null) {
            WaveReleaseDateParser.parse(releaseDate, releaseYear)
        } else null
        val year = releaseDate.take(4).toIntOrNull()?.takeIf { it in 1000..2999 }
            ?: releaseYear
            ?: parsedDate?.year
        if (parsedDate != null) {
            WaveMetadataCache.putTrack(
                "album:${key}",
                WaveTrackMetadata(
                    releaseDate = parsedDate.formatted,
                    releaseTimestampMs = parsedDate.timestampMs,
                ),
            )
        }
        val trackCount = row.optInt("track_count", -1).takeIf { it >= 0 }
        val availability = when {
            trackCount == 0 -> TrackAvailability.UNAVAILABLE
            row.optText("sharing").equals("private", ignoreCase = true) -> TrackAvailability.UNAVAILABLE
            row.optText("policy").equals("BLOCK", ignoreCase = true) -> TrackAvailability.UNAVAILABLE
            else -> null
        }
        return CatalogAlbum(key, title, artwork(row.optText("artwork_url")), listOfNotNull(credit), year,
            trackCount, type, availability = availability)
    }

    private val artworkSizeSuffix = Regex("-(?:large|t200x200)(?=\\.[a-zA-Z0-9]+(?:\\?|#|$))")

    internal fun artwork(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) return ""
        val upgraded = when {
            trimmed.startsWith("https://", ignoreCase = true) -> "https://${trimmed.substring(8)}"
            trimmed.startsWith("http://", ignoreCase = true) -> "https://${trimmed.substring(7)}"
            else -> return ""
        }
        val parsed = upgraded.toHttpUrlOrNull() ?: return ""
        if (!parsed.isHttps || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return ""
        return upgraded.replace(artworkSizeSuffix, "-t500x500")
    }
}
