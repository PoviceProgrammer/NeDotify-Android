package ru.nedotify.app.data

import org.json.JSONObject

internal object SoundCloudCatalog {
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
        val year = row.optText("release_date").takeIf { it.matches(Regex("[12][0-9]{3}-.*")) }?.take(4)?.toIntOrNull()
            ?: row.optInt("release_year").takeIf { it in 1000..2999 }
        return CatalogAlbum(key, title, artwork(row.optText("artwork_url")), listOfNotNull(credit), year,
            row.optInt("track_count", -1).takeIf { it >= 0 }, type)
    }

    private fun artwork(url: String): String = url.takeIf { it.startsWith("https://") }
        ?.replace(Regex("-large(?=\\.[a-zA-Z]+(?:\\?|$))"), "-t500x500").orEmpty()
}
