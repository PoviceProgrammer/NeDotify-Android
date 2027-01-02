package ru.nedotify.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MusicCatalogTest {
    private val artistId = "UCnAcxgRZ065f_eXK1o85c1w"
    private val secondArtist = "UCTLXD_eAdt1TUKpO_pyLXSw"
    private val album = CatalogKey("youtube", "MPREb_first")

    @Test fun contactLinesDoNotBecomeTheArtistBio() {
        assertEquals("", artistBio("artist@example.com"))
        assertEquals("Electronic duo from Kazan.\n\nSecond paragraph.",
            artistBio("Bookings: artist@example.com\r\n\r\nElectronic duo from Kazan.\n\nSecond paragraph."))
    }

    @Test fun youtubeArtistUsesTheHeaderBioWhenTheDescriptionShelfIsOnlyAnEmail() {
        val header = JSONObject().put("title", text(run("Artist")))
        val shelf = JSONObject().put("description", text(run("artist@example.com")))
        val response = JSONObject().put("header", JSONObject().put("musicImmersiveHeaderRenderer", header))
            .put("contents", JSONObject().put("singleColumnBrowseResultsRenderer",
                tabs(JSONObject().put("musicDescriptionShelfRenderer", shelf))))
        val key = CatalogKey("youtube", artistId)
        assertEquals("", YouTubeCatalog.artist(response, key).profile.description)
        header.put("description", text(run("Electronic duo from Kazan.")))
        assertEquals("Electronic duo from Kazan.", YouTubeCatalog.artist(response, key).profile.description)
    }

    @Test fun filteredSearchRetainsSameNamedAlbumsAndExcludesPlaylists() {
        val first = listItem("Ocean", "MPREb_first", "ALBUM", listOf(run("Album"), run(" • "),
            run("Artist A", artistId, "ARTIST"), run(" • "), run("2025")))
        val second = listItem("Ocean", "MPREb_second", "ALBUM", listOf(run("Single"), run(" • "),
            run("Artist B", secondArtist, "ARTIST")))
        val playlist = listItem("Ocean", "VLOLAK_other", "PLAYLIST", emptyList())
        val rows = YouTubeCatalog.search(search(first, second, playlist, first), CatalogKind.ALBUM).filterIsInstance<CatalogAlbum>()
        assertEquals(listOf("MPREb_first", "MPREb_second"), rows.map { it.key.id })
        assertEquals(listOf("Artist A", "Artist B"), rows.map { it.artistLabel })
        assertEquals(2025, rows[0].year)
        assertEquals(ReleaseType.SINGLE, rows[1].type)
        assertNull(rows[1].year)
        assertNull(rows[1].trackCount)
    }

    @Test fun artistSongsKeepTheirContinuationForTheFullList() {
        val next = JSONObject().put("nextContinuationData", JSONObject().put("continuation", "next-artist-page"))
        val shelf = sections(track("aaaaaaaaaaa", "First song", "2:00")).put("continuations", JSONArray(listOf(next)))
        val response = JSONObject().put("contents", JSONObject().put("singleColumnBrowseResultsRenderer",
            tabs(JSONObject().put("musicPlaylistShelfRenderer", shelf))))
        val artist = CatalogArtist(CatalogKey("youtube", artistId), "Artist")
        val first = YouTubeCatalog.artistSongs(response, artist)
        assertEquals("First song", first.rows.single().title)
        assertEquals("next-artist-page", first.next)

        val continuation = JSONObject().put("continuationContents", JSONObject().put("musicPlaylistShelfContinuation",
            sections(track("bbbbbbbbbbb", "Last song", "3:00"))))
        val last = YouTubeCatalog.artistSongs(continuation, artist, continuing = true)
        assertEquals("Last song", last.rows.single().title)
        assertNull(last.next)
    }

    @Test fun filteredSearchRetainsVerifiedIdentityAndNormalizesTheSameArtistId() {
        val first = listItem("Artist", artistId, "ARTIST", emptyList())
        val alias = listItem("Artist", "MPLA$artistId", "ARTIST", emptyList())
        val second = listItem("Artist", secondArtist, "ARTIST", emptyList())
        val rows = YouTubeCatalog.search(search(first, alias, second), CatalogKind.ARTIST).filterIsInstance<CatalogArtist>()
        assertEquals(listOf(artistId, secondArtist), rows.map { it.key.id })
        assertFalse(rows.first().verified)
    }

    @Test fun albumUsesTheSelectedHeaderAndOrderedShelfWithDurationAndContinuation() {
        val header = JSONObject().put("title", text(run("Ocean")))
            .put("subtitle", text(run("Альбом"), run(" • "), run("2025")))
            .put("straplineTextOne", text(run("Artist A", artistId, "ARTIST")))
            .put("secondSubtitle", text(run("3\u00a0трека"), run(" • "), run("9 минут")))
        val rows = JSONArray(listOf(track("bbbbbbbbbbb", "Second", "2:01"), track("aaaaaaaaaaa", "First", "3:12"),
            track("ccccccccccc", "Unavailable", "1:00", disabled = true)))
        val continuation = JSONObject().put("nextContinuationData", JSONObject().put("continuation", "next-page"))
        val shelf = JSONObject().put("contents", rows).put("continuations", JSONArray(listOf(continuation)))
        val primary = tabs(JSONObject().put("musicResponsiveHeaderRenderer", header))
        val secondary = JSONObject().put("sectionListRenderer", sections(JSONObject().put("musicShelfRenderer", shelf)))
        val response = JSONObject().put("contents", JSONObject().put("twoColumnBrowseResultsRenderer",
            primary.put("secondaryContents", secondary)))
        val (metadata, firstPage) = YouTubeCatalog.album(response, album)
        assertEquals(album, metadata.key)
        assertEquals(3, metadata.trackCount)
        assertEquals(CatalogKey("youtube", artistId), metadata.artists.single().key)
        assertEquals(listOf("Second", "First"), firstPage.rows.map { it.title })
        assertEquals(listOf(121_000L, 192_000L), firstPage.rows.map { it.durationMs })
        assertTrue(firstPage.rows.all { it.album == "Ocean" && it.artist == "Artist A" })
        assertEquals("next-page", firstPage.next)

        val nextResponse = JSONObject().put("continuationContents", JSONObject().put("musicShelfContinuation",
            JSONObject().put("contents", JSONArray(listOf(track("ddddddddddd", "Next", "2:00"))))))
        val nextPage = YouTubeCatalog.albumContinuation(nextResponse, metadata)
        assertEquals("Next", nextPage.rows.single().title)
        assertNull(nextPage.next)
    }

    @Test fun soundCloudRequiresReleaseEvidenceAndDoesNotTreatAnUploaderAsACreditedArtist() {
        val user = JSONObject().put("kind", "user").put("id", 10).put("username", "Label")
        val row = JSONObject().put("kind", "playlist").put("id", 23).put("title", "Ocean").put("user", user)
            .put("created_at", "2024-03-10T00:00:00Z")
        assertNull(SoundCloudCatalog.album(row))
        row.put("set_type", "single").put("track_count", 1)
            .put("publisher_metadata", JSONObject().put("artist", "Artist A"))
        val album = SoundCloudCatalog.album(row)!!
        assertEquals(ReleaseType.SINGLE, album.type)
        assertEquals(1, album.trackCount)
        assertNull(album.year)
        assertEquals(listOf(AlbumArtist("Artist A")), album.artists)
        assertEquals(2025, SoundCloudCatalog.album(row.put("release_date", "2025-02-01T00:00:00Z"))?.year)
    }

    private fun search(vararg rows: JSONObject) = JSONObject().put("contents", JSONObject().put("tabbedSearchResultsRenderer",
        tabs(JSONObject().put("musicShelfRenderer", sections(*rows)))))

    private fun tabs(vararg rows: JSONObject) = JSONObject().put("tabs", JSONArray(listOf(
        JSONObject().put("tabRenderer", JSONObject().put("content", JSONObject().put("sectionListRenderer", sections(*rows))))
    )))
    private fun sections(vararg rows: JSONObject) = JSONObject().put("contents", JSONArray(rows.toList()))
    private fun text(vararg runs: JSONObject) = JSONObject().put("runs", JSONArray(runs.toList()))
    private fun run(value: String, id: String? = null, type: String = "") = JSONObject().put("text", value).apply {
        if (id != null) put("navigationEndpoint", browse(id, type))
    }
    private fun browse(id: String, type: String) = JSONObject().put("browseEndpoint", JSONObject().put("browseId", id)
        .put("browseEndpointContextSupportedConfigs", JSONObject().put("browseEndpointContextMusicConfig",
            JSONObject().put("pageType", "MUSIC_PAGE_TYPE_$type"))))
    private fun column(vararg runs: JSONObject) = JSONObject().put("musicResponsiveListItemFlexColumnRenderer",
        JSONObject().put("text", text(*runs)))
    private fun listItem(title: String, id: String, type: String, subtitle: List<JSONObject>) =
        JSONObject().put("musicResponsiveListItemRenderer", JSONObject().put("navigationEndpoint", browse(id, type))
            .put("flexColumns", JSONArray(listOf(column(run(title)), column(*subtitle.toTypedArray())))))
    private fun track(id: String, title: String, duration: String, disabled: Boolean = false): JSONObject {
        val row = JSONObject().put("playlistItemData", JSONObject().put("videoId", id))
            .put("flexColumns", JSONArray(listOf(column(run(title)), column())))
            .put("fixedColumns", JSONArray(listOf(JSONObject().put("musicResponsiveListItemFixedColumnRenderer",
                JSONObject().put("text", text(run(duration)))))))
        if (disabled) row.put("musicItemRendererDisplayPolicy", "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT")
        return JSONObject().put("musicResponsiveListItemRenderer", row)
    }
}
