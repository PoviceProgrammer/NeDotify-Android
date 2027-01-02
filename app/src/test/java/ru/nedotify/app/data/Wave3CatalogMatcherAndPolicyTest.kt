package ru.nedotify.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.ui.state.executeDownloadAudioFile

class Wave3CatalogMatcherAndPolicyTest {
    private fun ytTrack(id: String, title: String, artist: String, durationMs: Long = 180_000L) =
        Track("youtube:$id", title, artist, durationMs = durationMs, source = "youtube", sourceId = id)

    private fun scTrack(id: String, title: String, artist: String, durationMs: Long = 180_000L) =
        Track("soundcloud:$id", title, artist, durationMs = durationMs, source = "soundcloud", sourceId = id)

    // -------------------------------------------------------------------------
    // [D-18] CatalogMatcher derivative/uploader/duration/confidence matrix
    // -------------------------------------------------------------------------

    @Test
    fun d18RejectsDerivativeTagsInTitleAndUploaderChannelName() {
        val target = CatalogTrack("spotify", "orig1", "Nightfall Over City", listOf("Aurora"), durationMs = 180_000L)

        val derivativeTitleVariants = listOf(
            "Cover",
            "Covers",
            "Кавер",
            "Каверы",
            "Karaoke",
            "Караоке",
            "Reverb",
            "Реверб",
            "Реверберация",
            "Ускорено",
            "Замедлено",
            "SpedUp",
            "Piano",
            "Пианино",
            "Фортепиано",
            "Guitar",
            "Гитарная версия",
            "8bit",
            "8-bit",
            "Chiptune",
            "Tribute",
            "Трибьют",
            "Parody",
            "Пародия",
        )
        for (variant in derivativeTitleVariants) {
            val candidate = ytTrack("drv00000001", "Nightfall Over City ($variant)", "Aurora", 180_000L)
            assertNull("Title variant '$variant' must be rejected", CatalogMatcher.match(target, listOf(candidate)))
        }

        val derivativeUploaders = listOf(
            "Karaoke Version",
            "Piano Covers",
            "Guitar Tribute",
            "Slowed Reverb",
            "Slowed Reverb - Topic",
            "8bit Chiptune",
            "Parody Central",
            "Кавер Студия",
            "Трибьют Бэнд",
        )
        for (uploader in derivativeUploaders) {
            val candidate = ytTrack("upl00000001", "Aurora - Nightfall Over City", uploader, 180_000L)
            assertNull("Derivative uploader '$uploader' must be rejected", CatalogMatcher.match(target, listOf(candidate)))
        }

        assertTrue(CatalogVersionTags.hasUnrequestedPenalized("nightfall tribute", "nightfall"))
        assertTrue(CatalogVersionTags.hasUnrequestedPenalized("nightfall пародия", "nightfall"))
    }

    @Test
    fun d18AllowsLegitimateRemixAcousticAndLiveTargetsEvenWhenUploaderCarriesMatchingTag() {
        val remixTarget = CatalogTrack("spotify", "r1", "Blue Hour (DJ Alice Remix)", listOf("Aurora"), durationMs = 180_000L)
        val remixCandidate = ytTrack("rem00000001", "Aurora - Blue Hour (DJ Alice Remix)", "Remix Nation", 180_000L)
        assertEquals(remixCandidate, CatalogMatcher.match(remixTarget, listOf(remixCandidate))?.track)

        val acousticArtistTarget = CatalogTrack("spotify", "a1", "Midnight", listOf("Acoustic Alchemy"), durationMs = 180_000L)
        val acousticArtistCandidate = ytTrack("aco00000001", "Midnight", "Acoustic Alchemy", 180_000L)
        assertEquals(acousticArtistCandidate, CatalogMatcher.match(acousticArtistTarget, listOf(acousticArtistCandidate))?.track)

        val liveTitleTarget = CatalogTrack("spotify", "l1", "Blue Hour (Live)", listOf("Aurora"), durationMs = 180_000L)
        val liveTitleCandidate = ytTrack("liv00000001", "Aurora - Blue Hour (Live)", "Live Sessions", 180_000L)
        assertEquals(liveTitleCandidate, CatalogMatcher.match(liveTitleTarget, listOf(liveTitleCandidate))?.track)

        val liveBandTarget = CatalogTrack("spotify", "l2", "Lightning Crashes", listOf("Live"), durationMs = 180_000L)
        val liveBandCandidate = ytTrack("liv00000002", "Lightning Crashes", "Live", 180_000L)
        assertEquals(liveBandCandidate, CatalogMatcher.match(liveBandTarget, listOf(liveBandCandidate))?.track)
    }

    @Test
    fun d18UnknownDurationGuardsAndEmbeddedArtistAuthorScoring() {
        val unknownDurationTarget = CatalogTrack("spotify", "u1", "Midnight", listOf("Aurora"), durationMs = 0L)
        // Narrowed unknown-duration window: < 60s and > 12m rejected unless marked.
        assertNull(CatalogMatcher.match(unknownDurationTarget, listOf(scTrack("1", "Midnight", "Aurora", 16_000L))))
        assertNull(CatalogMatcher.match(unknownDurationTarget, listOf(scTrack("2", "Midnight", "Aurora", 1_800_000L))))
        assertNotNull(CatalogMatcher.match(unknownDurationTarget, listOf(scTrack("3", "Midnight", "Aurora", 180_000L))))
        assertNotNull(
            CatalogMatcher.match(
                unknownDurationTarget.copy(title = "Midnight (Intro)"),
                listOf(scTrack("4", "Midnight (Intro)", "Aurora", 16_000L)),
            ),
        )
        assertNotNull(
            CatalogMatcher.match(
                unknownDurationTarget.copy(title = "Midnight DJ Set"),
                listOf(scTrack("5", "Midnight DJ Set", "Aurora", 1_800_000L)),
            ),
        )

        // Unknown duration + random uploader (embedded artist only -> 0.60 + 0.72*0.30 + 0.05 = 0.866 < 0.87) rejected.
        val unknownDurationRandomUploader = ytTrack("rnd00000001", "Aurora - Midnight", "Music Channel", 180_000L)
        assertNull(CatalogMatcher.match(unknownDurationTarget, listOf(unknownDurationRandomUploader)))

        // Known duration: official artist (1.0) outranks random uploader (0.916).
        val knownDurationTarget = CatalogTrack("spotify", "k1", "Midnight", listOf("Aurora"), durationMs = 180_000L)
        val official = ytTrack("off00000001", "Aurora - Midnight", "Aurora", 180_000L)
        val uploader = ytTrack("upl00000002", "Aurora - Midnight", "Music Channel", 180_000L)
        val officialMatch = CatalogMatcher.match(knownDurationTarget, listOf(official))!!
        val uploaderMatch = CatalogMatcher.match(knownDurationTarget, listOf(uploader))!!
        assertEquals(1.0, officialMatch.confidence, 1e-6)
        assertTrue("Uploader confidence should be < 1.0 and >= 0.87, got ${uploaderMatch.confidence}", uploaderMatch.confidence in 0.87..0.95)
        assertEquals(official, CatalogMatcher.match(knownDurationTarget, listOf(uploader, official))?.track)
        assertEquals(official, CatalogMatcher.match(knownDurationTarget, listOf(official, uploader))?.track)

        // Noisy title (Dice 8/9 = 0.8889) + random uploader (0.849 < 0.87) rejected, while official artist still matches.
        val noisyTarget = CatalogTrack("spotify", "n1", "Keep Dancing Through Night", listOf("Aurora"), durationMs = 180_000L)
        val noisyUploader = ytTrack("noi00000001", "Aurora - Keep Dancing Through Night Forever", "Music Channel", 180_000L)
        val noisyOfficial = ytTrack("noi00000002", "Aurora - Keep Dancing Through Night Forever", "Aurora", 180_000L)
        assertNull(CatalogMatcher.match(noisyTarget, listOf(noisyUploader)))
        assertEquals(noisyOfficial, CatalogMatcher.match(noisyTarget, listOf(noisyOfficial))?.track)
    }

    // -------------------------------------------------------------------------
    // [D-18] enrichAppleChartTracks
    // -------------------------------------------------------------------------

    @Test
    fun d18EnrichAppleChartTracksPopulatesDurationAndAlbumAndFallsBackOnError(): Unit = runBlocking {
        val chartTracks = listOf(
            appleCatalogTrack("101", "Song One", "Artist One", "https://is1-ssl.mzstatic.com/100x100bb.jpg")!!,
            appleCatalogTrack("202", "Song Two", "Artist Two", "https://is1-ssl.mzstatic.com/100x100bb.jpg")!!,
        )
        assertTrue(chartTracks.all { it.durationMs == 0L && it.album.isBlank() })

        var requestedUrl = ""
        val okNetwork = MusicNetwork(
            http = OkHttpClient.Builder().addInterceptor { chain ->
                requestedUrl = chain.request().url.toString()
                val body = """
                    {
                      "resultCount": 2,
                      "results": [
                        {"trackId": 101, "trackTimeMillis": 215000, "collectionName": "Album One"},
                        {"trackId": 202, "trackTimeMillis": 189500, "collectionName": "Album Two"}
                      ]
                    }
                """.trimIndent()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }.build(),
        )

        val enriched = enrichAppleChartTracks(chartTracks, okNetwork)
        assertEquals("https://itunes.apple.com/lookup?id=101,202", requestedUrl)
        assertEquals(215_000L, enriched[0].durationMs)
        assertEquals("Album One", enriched[0].album)
        assertEquals(189_500L, enriched[1].durationMs)
        assertEquals("Album Two", enriched[1].album)

        val errorNetwork = MusicNetwork(
            http = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("error".toResponseBody("text/plain".toMediaType()))
                    .build()
            }.build(),
        )
        val fallback = enrichAppleChartTracks(chartTracks, errorNetwork)
        assertEquals(chartTracks, fallback)
    }

    // -------------------------------------------------------------------------
    // [D-27] Title/collaborator/edition normalization
    // -------------------------------------------------------------------------

    @Test
    fun d27NormalizesFeatAliasesCollaboratorsAndEditionDecorationsWithoutBreakingArtistNames() {
        val featTarget = CatalogTrack("spotify", "f1", "Midnight (feat. Killa)", listOf("Connor Price"), durationMs = 180_000L)
        val ftCandidate = scTrack("1", "Midnight (ft. Killa)", "Connor Price", 180_000L)
        val featuringCandidate = scTrack("2", "Midnight (featuring Killa)", "Connor Price", 180_000L)
        assertEquals(ftCandidate, CatalogMatcher.match(featTarget, listOf(ftCandidate))?.track)
        assertEquals(featuringCandidate, CatalogMatcher.match(featTarget, listOf(featuringCandidate))?.track)
        assertEquals(
            ftCandidate,
            CatalogMatcher.match(featTarget.copy(title = "Midnight (featuring Killa)"), listOf(ftCandidate))?.track,
        )

        // Collaborator separators: x, ×, /, with
        for (collab in listOf("Alice x Bruno", "Alice × Bruno", "Alice / Bruno", "Alice/Bruno", "Alice with Bruno")) {
            val target = CatalogTrack("spotify", "c1", "Duet", listOf(collab), durationMs = 180_000L)
            val cand = scTrack("10", "Duet", "Bruno", 180_000L)
            assertEquals("Collaborator '$collab' should match", cand, CatalogMatcher.match(target, listOf(cand))?.track)
        }

        // Guest credit with `(with Guest)`
        val withGuestTarget = CatalogTrack("spotify", "wg1", "Violet", listOf("Connor Price", "Killa"), durationMs = 180_000L)
        val withGuestCandidate = scTrack("11", "Violet (with Killa)", "Connor Price", 180_000L)
        assertEquals(withGuestCandidate, CatalogMatcher.match(withGuestTarget, listOf(withGuestCandidate))?.track)

        // Must NOT split "Lil Nas X", "X Ambassadors", or "AC/DC"
        val lilNasTarget = CatalogTrack("spotify", "lnx", "Montero", listOf("Lil Nas X"), durationMs = 180_000L)
        val lilNasOfficial = ytTrack("lnx00000001", "Lil Nas X - Montero", "Lil Nas X", 180_000L)
        assertEquals(lilNasOfficial, CatalogMatcher.match(lilNasTarget, listOf(lilNasOfficial))?.track)
        assertNull(CatalogMatcher.match(lilNasTarget, listOf(scTrack("12", "Montero", "X", 180_000L))))

        val xAmbassadorsTarget = CatalogTrack("spotify", "xa", "Renegades", listOf("X Ambassadors"), durationMs = 180_000L)
        assertNull(CatalogMatcher.match(xAmbassadorsTarget, listOf(scTrack("13", "Renegades", "Ambassadors", 180_000L))))

        val acdcTarget = CatalogTrack("spotify", "acdc", "Back in Black", listOf("AC/DC"), durationMs = 180_000L)
        val acdcOfficial = ytTrack("acdc0000001", "AC/DC - Back in Black", "AC/DC", 180_000L)
        assertEquals(acdcOfficial, CatalogMatcher.match(acdcTarget, listOf(acdcOfficial))?.track)
        assertNull(CatalogMatcher.match(acdcTarget, listOf(scTrack("14", "Back in Black", "AC", 180_000L))))

        // Edition decorations & Remastered
        val plain = CatalogTrack("spotify", "e1", "Neon Lights", listOf("Artist"), durationMs = 180_000L)
        val decoratedTitles = listOf(
            "Neon Lights (Explicit)",
            "Neon Lights (Clean)",
            "Neon Lights [Clean]",
            "Neon Lights (Album Version)",
            "Neon Lights - Album Version",
            "Neon Lights (Original Mix)",
            "Neon Lights - Original Mix",
            "Neon Lights (Remastered 2011)",
        )
        for (title in decoratedTitles) {
            val candidate = scTrack("20", title, "Artist", 180_000L)
            assertEquals("Decorated title '$title' should match plain", candidate, CatalogMatcher.match(plain, listOf(candidate))?.track)
            val reverseCandidate = scTrack("21", "Neon Lights", "Artist", 180_000L)
            assertEquals(
                "Plain candidate should match decorated target '$title'",
                reverseCandidate,
                CatalogMatcher.match(plain.copy(title = title), listOf(reverseCandidate))?.track,
            )
        }

        // "Mr. Clean" must remain intact and never strip "Clean"
        val mrClean = CatalogTrack("spotify", "mc1", "Mr. Clean", listOf("Yung Gravy"), durationMs = 180_000L)
        assertEquals("Mr. Clean", CatalogMatcher.cleanMatchingTitle("Mr. Clean"))
        assertNull(CatalogMatcher.match(mrClean, listOf(scTrack("22", "Mr.", "Yung Gravy", 180_000L))))
    }

    // -------------------------------------------------------------------------
    // [D-27] executeDownloadAudioFile offline-safe export
    // -------------------------------------------------------------------------

    @Test
    fun d27ExecuteDownloadAudioFileSkipsEnqueueAndToastWhenAlreadyComplete() = runTest {
        val track = ytTrack("abc12345678", "Saved Track", "Artist")
        val events = mutableListOf<String>()

        executeDownloadAudioFile(
            track = track,
            isAlreadyComplete = { true },
            enqueueDownload = { events += "enqueue:${it.id}" },
            requestExport = { events += "export:$it" },
            postMessage = { events += "toast:$it" },
        )
        assertEquals(listOf("export:${track.id}"), events)

        events.clear()
        executeDownloadAudioFile(
            track = track,
            isAlreadyComplete = { false },
            enqueueDownload = { events += "enqueue:${it.id}" },
            requestExport = { events += "export:$it" },
            postMessage = { events += "toast:$it" },
        )
        assertEquals(3, events.size)
        assertEquals("enqueue:${track.id}", events[0])
        assertEquals("export:${track.id}", events[1])
        assertTrue(events[2].startsWith("toast:"))
    }

    // -------------------------------------------------------------------------
    // [D-28] & [D-21] canDownloadTrack + literal "itunes" policy & BackupCodec
    // -------------------------------------------------------------------------

    @Test
    fun d21AndD28CanDownloadTrackAndItunesBackupRoundTrip() {
        val itunesTrack = Track(
            id = "itunes:1440935467",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationMs = 200_040L,
            source = "itunes",
            sourceId = "1440935467",
            sourceUrl = "https://music.apple.com/song/1440935467",
            coverUrl = "https://is1-ssl.mzstatic.com/image/thumb/Music125/v4/cover.jpg",
            addedAt = 1_700_000_000_000L,
        )
        assertTrue(DownloadAndPlaybackPolicy.isKnownSource("itunes", "1440935467"))
        assertFalse(DownloadAndPlaybackPolicy.isKnownSource("unknown-source", "123"))
        assertFalse("itunes must not be added to UI extraSearchSources", "itunes" in extraSearchSources)

        assertTrue(canDownloadTrack(itunesTrack))
        assertTrue(canDownloadTrack(ytTrack("abc12345678", "Playable", "Artist")))
        assertFalse(canDownloadTrack(ytTrack("unavailable_99", "Unavailable", "Artist")))
        assertFalse(canDownloadTrack(Track("hitmos:79", "Song", "Artist", source = "hitmos", sourceId = "79")))
        assertFalse(canDownloadTrack(Track("local:1", "Local", "Artist", source = "local", sourceId = "1")))
        assertFalse(canDownloadTrack(Track("musicbrainz:not-a-uuid", "MB", "Artist", source = "musicbrainz", sourceId = "not-a-uuid")))
        assertTrue(
            canDownloadTrack(
                Track(
                    id = "musicbrainz:11111111-2222-4333-8444-555555555555",
                    title = "MB",
                    artist = "Artist",
                    source = "musicbrainz",
                    sourceId = "11111111-2222-4333-8444-555555555555",
                ),
            ),
        )
        assertFalse(canDownloadTrack(Track("mystery:1", "Unknown", "Artist", source = "mystery", sourceId = "1")))
        assertFalse(canDownloadTrack(itunesTrack.copy(localUri = "content://media/external/audio/1")))
        assertFalse(canDownloadTrack(itunesTrack.copy(sourceId = "")))

        assertTrue(validExtraTrackId("itunes", "1440935467"))
        assertFalse(validExtraTrackId("itunes", "itunes_1440935467"))
        assertEquals("https://music.apple.com/song/1440935467", canonicalTrackPage(itunesTrack))
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Music125/v4/cover.jpg",
            extraTrackCover("itunes", "https://is1-ssl.mzstatic.com/image/thumb/Music125/v4/cover.jpg?foo=bar"),
        )
        assertEquals("", extraTrackCover("itunes", "https://evil.example/cover.jpg"))

        val backup = LibraryBackup(
            libraryId = "11111111-2222-4333-8444-555555555555",
            exportedAt = 1_700_000_000_000L,
            tracks = listOf(itunesTrack),
            playlists = emptyList(),
            history = emptyList(),
        )
        val decoded = BackupCodec.decode(BackupCodec.encode(backup))
        assertEquals(1, decoded.tracks.size)
        val roundTripped = decoded.tracks.single()
        assertEquals("itunes:1440935467", roundTripped.id)
        assertEquals("itunes", roundTripped.source)
        assertEquals("1440935467", roundTripped.sourceId)
        assertEquals("https://music.apple.com/song/1440935467", roundTripped.sourceUrl)
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/Music125/v4/cover.jpg", roundTripped.coverUrl)
    }
}
