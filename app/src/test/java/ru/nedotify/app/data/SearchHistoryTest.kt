package ru.nedotify.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Pure codec/migration/upsert tests of the typed search history. The
 * DataStore integration of the same paths is covered by the existing
 * PreferencesStoreTest search-history cases, which keep passing against the
 * typed store; copying its temp-DataStore harness here would only duplicate
 * that coverage, so these tests stay on the pure functions.
 */
class SearchHistoryTest {
    private fun track(id: String = "youtube:abc123", title: String = "Песня") = Track(
        id = id, title = title, artist = "Артист", album = "Альбом", durationMs = 197_000,
        source = "youtube", sourceId = "abc123", sourceUrl = "https://youtu.be/abc123",
        coverUrl = "https://img.test/cover.jpg",
    )

    @Test fun legacyStringsDecodeAsQueryEntriesWithLegacyRules() {
        val entries = PreferenceValues.decodeSearchHistoryEntries(
            "[\"Музыка\",null,7,\"музыка\",\"\",\"bad\\nline\",true,{\"bogus\":1}]")
        assertEquals(
            listOf(SearchHistoryEntry(SearchHistoryKind.QUERY, title = "Музыка")),
            entries,
        )
        assertEquals(listOf("Музыка"), PreferenceValues.decodeSearchHistory(
            "[\"Музыка\",null,7,\"музыка\",\"\",\"bad\\nline\"]"))
    }

    @Test fun corruptInputNeverThrowsAndDecodesToEmptyOrSkipsElements() {
        assertTrue(SearchHistoryCodec.decode("").isEmpty())
        assertTrue(SearchHistoryCodec.decode("not json").isEmpty())
        assertTrue(SearchHistoryCodec.decode("{}").isEmpty())
        assertTrue(SearchHistoryCodec.decode("[]").isEmpty())
        assertTrue(SearchHistoryCodec.decode("[123,true,null]").isEmpty())
        assertTrue(SearchHistoryCodec.decode("x".repeat(32_001)).isEmpty())
        // Unknown kind, missing version, blank entity identity: skipped.
        val mixed = """[
            {"v":2,"kind":"NOPE","title":"x"},
            {"kind":"TRACK","title":"x"},
            {"v":2,"kind":"TRACK","title":"Без идентификатора"},
            {"v":2,"kind":"TRACK","source":"youtube","sourceId":"id1","title":"Ок"}
        ]""".trimIndent()
        val entries = SearchHistoryCodec.decode(mixed)
        assertEquals(listOf("Ок"), entries.map { it.title })
    }

    @Test fun entityRoundTripPreservesEveryKind() {
        val now = 1_700_000_000_000L
        val entries = listOf(
            SearchHistoryEntry.fromTrack(track().copy(localUri = "content://media/1", mimeType = "audio/mp4"), now),
            SearchHistoryEntry.fromArtist(
                CatalogArtist(CatalogKey("youtube", "UC12345678901234567890"), "Артист", "https://img/a.jpg", verified = true), now),
            SearchHistoryEntry.fromAlbum(
                CatalogAlbum(CatalogKey("youtube", "MPRE123"), "Релиз", "https://img/b.jpg",
                    artists = listOf(AlbumArtist("Артист"), AlbumArtist("Гость"))), now),
            SearchHistoryEntry.fromPlaylist(
                MusicSearchHit.Playlist("soundcloud", "42", "Микс", "https://img/p.jpg",
                    owner = "Владелец", trackCount = 12, url = "https://soundcloud.com/x/sets/y"), now),
            SearchHistoryEntry.fromPlaylist(
                MusicSearchHit.Playlist("local", "smart-1", "Умный", smart = true), now),
        )
        assertEquals(entries, SearchHistoryCodec.decode(SearchHistoryCodec.encode(entries)))
    }

    @Test fun queriesAreStoredAsLegacyPlainStringsAndEntitiesAsV2Objects() {
        val encoded = SearchHistoryCodec.encode(listOf(
            SearchHistoryEntry.query("ночной город", 10)!!,
            SearchHistoryEntry.fromTrack(track(), 20),
        ))
        val array = JSONArray(encoded)
        assertEquals("ночной город", array.get(0))
        val entity = array.getJSONObject(1)
        assertEquals(2, entity.getInt("v"))
        assertEquals("TRACK", entity.getString("kind"))
        assertEquals("youtube", entity.getString("source"))
        // The legacy decoder sees the query only: the entity object is skipped.
        assertEquals(listOf("ночной город"), PreferenceValues.decodeSearchHistory(encoded))
    }

    @Test fun decodeSearchHistoryIncludesQueryObjectsButNotEntityTitles() {
        val json = """[
            {"v":2,"kind":"TRACK","source":"youtube","sourceId":"id1","title":"Название трека"},
            {"v":2,"kind":"QUERY","title":"запрос объектом"},
            "запрос строкой",
            {"v":2,"kind":"ARTIST","source":"youtube","sourceId":"UC1","title":"Имя артиста"}
        ]""".trimIndent()
        assertEquals(listOf("запрос объектом", "запрос строкой"), PreferenceValues.decodeSearchHistory(json))
        assertEquals(4, SearchHistoryCodec.decode(json).size)
    }

    @Test fun upsertMovesToFrontRefreshesFieldsAndDeduplicatesByIdentity() {
        val base = listOf(
            SearchHistoryEntry.query("rock", 1)!!,
            SearchHistoryEntry.fromTrack(track(title = "Старое название"), 2),
            SearchHistoryEntry.query("jazz", 3)!!,
        )
        val refreshed = SearchHistoryEntry.fromTrack(
            track(title = "Новое название").copy(coverUrl = "https://img/new.jpg"), 4)
        val next = SearchHistoryCodec.upsert(base, refreshed, now = 100)
        assertEquals(3, next.size)
        assertEquals(SearchHistoryKind.TRACK, next[0].kind)
        assertEquals("Новое название", next[0].title)
        assertEquals("https://img/new.jpg", next[0].artwork)
        assertEquals(100L, next[0].lastUsedAt)
        assertEquals(listOf("rock", "jazz"), next.drop(1).map { it.title })

        // Same catalog identity under a new title is still the same row.
        val renamed = SearchHistoryEntry.fromArtist(
            CatalogArtist(CatalogKey("youtube", "UC1"), "Старое имя"), 5)
        val renamedAgain = SearchHistoryEntry.fromArtist(
            CatalogArtist(CatalogKey("youtube", "UC1"), "Новое имя", verified = true), 6)
        val artists = SearchHistoryCodec.upsert(listOf(renamed), renamedAgain, now = 7)
        assertEquals(1, artists.size)
        assertEquals("Новое имя", artists[0].title)
        assertTrue(artists[0].verified)
    }

    @Test fun queryUpsertIsCaseInsensitiveAndInvalidEntriesChangeNothing() {
        val base = listOf(SearchHistoryEntry.query("Запрос", 1)!!)
        val next = SearchHistoryCodec.upsert(base, SearchHistoryEntry.query("запрос", 2)!!, now = 3)
        assertEquals(1, next.size)
        assertEquals("запрос", next[0].title)
        assertEquals(3L, next[0].lastUsedAt)

        val invalid = SearchHistoryEntry(SearchHistoryKind.TRACK, title = "Без id")
        assertEquals(base.map { it.sanitizedEntry() }, SearchHistoryCodec.upsert(base, invalid, now = 9))
        assertNull(SearchHistoryEntry.query("   "))
        assertNull(SearchHistoryEntry.query("a\nb"))
        assertEquals("a".repeat(199), SearchHistoryEntry.query("a".repeat(199) + "🎵")!!.title)
    }

    @Test fun removalByQueryTouchesOnlyQueriesAndRemovalByEntryUsesIdentity() {
        val entries = listOf(
            SearchHistoryEntry.query("Город", 1)!!,
            SearchHistoryEntry.fromTrack(track(title = "Город"), 2),
            SearchHistoryEntry.fromArtist(CatalogArtist(CatalogKey("youtube", "UC1"), "Город"), 3),
        )
        assertEquals(listOf("Город", "Город"), SearchHistoryCodec.removeQuery(entries, "город").map { it.title })
        val withoutTrack = SearchHistoryCodec.remove(entries, entries[1])
        assertEquals(listOf(SearchHistoryKind.QUERY, SearchHistoryKind.ARTIST), withoutTrack.map { it.kind })
        assertEquals(entries.map { it.sanitizedEntry() }, SearchHistoryCodec.removeByKey(entries, " "))
    }

    @Test fun capKeepsNewestEntriesAndEncodingDropsOldestOverTheSizeBound() {
        var current = emptyList<SearchHistoryEntry>()
        for (index in 1..35) {
            current = SearchHistoryCodec.upsert(current, SearchHistoryEntry.query("q$index", index.toLong())!!, now = index.toLong())
        }
        assertEquals(SearchHistoryCodec.MAX_ENTRIES, current.size)
        assertEquals("q35", current.first().title)
        assertEquals("q16", current.last().title)

        val heavy = (1..30).map { index ->
            SearchHistoryEntry.fromPlaylist(
                MusicSearchHit.Playlist("youtube", "pl$index", "Плейлист $index",
                    artwork = "https://img.test/" + "a".repeat(2000)), index.toLong())
        }
        val encoded = SearchHistoryCodec.encode(heavy)
        assertTrue(encoded.length <= SearchHistoryCodec.MAX_ENCODED_CHARS)
        val decoded = SearchHistoryCodec.decode(encoded)
        assertTrue(decoded.size < heavy.size)
        assertEquals("Плейлист 1", decoded.first().title)
        assertTrue(decoded.zipWithNext().all { (a, b) -> a.title < b.title || a.title.startsWith("Плейлист") })
    }

    @Test fun migrationAppliesLegacyValidityAndDeduplication() {
        val migrated = PreferenceValues.migrateLegacySearchHistory(
            listOf(" Rock ", "rock", "", "bad\nline", "Jazz", "x".repeat(201)))
        assertEquals(listOf("Rock", "Jazz"), migrated.map { it.title })
        assertTrue(migrated.all { it.kind == SearchHistoryKind.QUERY })
    }

    @Test fun legacyStringListApiKeepsItsOwnCapAndRoundTrip() {
        val history = PreferenceValues.rememberSearch((1..25).map { "Запрос $it" }, "  запрос 20  ")
        assertEquals(20, history.size)
        assertEquals(history, PreferenceValues.decodeSearchHistory(PreferenceValues.encodeSearchHistory(history)))
        // The same legacy file migrated to the typed store keeps the queries.
        assertEquals(history, SearchHistoryCodec.migrateLegacy(history).map { it.title })
    }

    @Test fun factoriesSanitizeAndBoundTheirFields() {
        val entry = SearchHistoryEntry.fromTrack(
            track(title = "A\\u0000B" + "x".repeat(300)).copy(artist = "Б" + "y".repeat(300)), now = 5)
        assertEquals(200, entry.title.length)
        assertFalse(entry.title.any { it.isISOControl() })
        assertEquals(200, entry.artist.length)
        assertEquals("youtube", entry.source)
        assertEquals("abc123", entry.sourceId)
        assertEquals("youtube:abc123", entry.appId)
    }

    @Test fun reconstructionRebuildsTrackCatalogAndPlaylist() {
        val trackEntry = SearchHistoryEntry.fromTrack(
            track().copy(localUri = "content://media/9", mimeType = "audio/mpeg"), now = 1)
        val restored = trackEntry.toTrack()!!
        assertEquals("youtube:abc123", restored.id)
        assertEquals("Песня", restored.title)
        assertEquals("Артист", restored.artist)
        assertEquals("content://media/9", restored.localUri)
        assertEquals(197_000L, restored.durationMs)
        assertNull(SearchHistoryEntry.query("q", 1)!!.toTrack())

        val albumEntry = SearchHistoryEntry.fromAlbum(
            CatalogAlbum(CatalogKey("youtube", "MPRE123"), "Релиз",
                artists = listOf(AlbumArtist("Артист", CatalogKey("youtube", "UC1")), AlbumArtist("Гость"))), now = 2)
        val album = albumEntry.toCatalogHit() as CatalogAlbum
        assertEquals(CatalogKey("youtube", "MPRE123"), album.key)
        assertEquals(listOf("Артист", "Гость"), album.artists.map { it.name })
        assertTrue(album.artists.all { it.key == null })

        // A deezer-sourced artist reconstructs as stored; key validity is
        // the downstream catalog screen's concern, not the history's.
        val deezer = SearchHistoryEntry.fromArtist(
            CatalogArtist(CatalogKey("deezer", "42"), "Не-Каталожный"), now = 3)
        val hit = deezer.toCatalogHit() as CatalogArtist
        assertEquals("deezer", hit.key.source)
        assertFalse(hit.key.isValid(CatalogKind.ARTIST))

        val playlistEntry = SearchHistoryEntry.fromPlaylist(
            MusicSearchHit.Playlist("local", "smart-1", "Умный", owner = "", smart = true), now = 4)
        val playlist = playlistEntry.toPlaylistHit()!!
        assertTrue(playlist.smart)
        assertEquals("smart-1", playlist.id)
        assertNull(SearchHistoryEntry.fromTrack(track(), 5).toPlaylistHit())
        assertNull(SearchHistoryEntry.fromTrack(track(), 5).toCatalogHit())
    }

    @Test fun fromHitMapsEverySearchHitKind() {
        val now = 10L
        assertEquals(SearchHistoryKind.TRACK, SearchHistoryEntry.fromHit(MusicSearchHit.Recording(track()), now).kind)
        assertEquals(
            SearchHistoryKind.ARTIST,
            SearchHistoryEntry.fromHit(
                MusicSearchHit.Catalog(CatalogArtist(CatalogKey("youtube", "UC1"), "A")), now).kind)
        assertEquals(
            SearchHistoryKind.PLAYLIST,
            SearchHistoryEntry.fromHit(MusicSearchHit.Playlist("youtube", "pl1", "P"), now).kind)
    }

    @Test fun encodedJsonIsBoundedJsonWithVersionMarkerForEntities() {
        val entries = listOf(SearchHistoryEntry.fromTrack(track(), 42))
        val node = JSONArray(SearchHistoryCodec.encode(entries)).getJSONObject(0)
        assertEquals(2, node.getInt("v"))
        assertTrue(node.getLong("lastUsedAt") > 0)
        assertEquals(JSONObject::class.java, node.javaClass)
    }
}
