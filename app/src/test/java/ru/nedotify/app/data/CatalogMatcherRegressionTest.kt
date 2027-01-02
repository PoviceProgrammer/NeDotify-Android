package ru.nedotify.app.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogMatcherRegressionTest {
    private fun ytTrack(id: String, title: String, artist: String, durationMs: Long = 180_000) =
        Track("youtube:$id", title, artist, durationMs = durationMs, source = "youtube", sourceId = id)

    private fun scTrack(id: String, title: String, artist: String, durationMs: Long = 180_000) =
        Track("soundcloud:$id", title, artist, durationMs = durationMs, source = "soundcloud", sourceId = id)

    @Test fun matchesGuestCreditInTitleWhenTheOriginalListsTheSameArtist() {
        val original = ytTrack("jioq9wc57fE", "Violet", "Connor Price, Killa", 122_000)
        val official = scTrack("42", "Violet (feat. Killa)", "Connor Price, Killa", 122_926)
        val remix = official.copy(title = "Violet (feat. Killa) (Remix)")
        val differentGuest = official.copy(title = "Violet (feat. Someone Else)")
        val differentArtist = official.copy(artist = "Someone Else")

        assertNull(ResolutionIdentity.admitted(original, listOf(remix, differentGuest, differentArtist)))
        assertEquals(official, ResolutionIdentity.admitted(original, listOf(official)))
    }

    @Test fun dl02TitleStartingWithArtistNameMatchesExactAndDecoratedCandidates() {
        val aliceCatalog = CatalogTrack("spotify", "alice1", "Alice in Wonderland", listOf("Alice"), durationMs = 180_000)
        val exact = ytTrack("exact000001", "Alice in Wonderland", "Alice", 180_000)
        val exactMatch = CatalogMatcher.match(aliceCatalog, listOf(exact))
        assertNotNull(exactMatch)
        assertEquals(exact, exactMatch!!.track)
        assertEquals(1.0, exactMatch.confidence, 1e-6)

        val decorated = ytTrack("decor000001", "Alice in Wonderland (Official Audio)", "Alice", 180_000)
        assertEquals(decorated, CatalogMatcher.match(aliceCatalog, listOf(decorated))?.track)

        val channelWithDash = ytTrack("dash0000001", "Alice - Alice in Wonderland", "Music Channel", 180_000)
        val dashMatch = CatalogMatcher.match(aliceCatalog, listOf(channelWithDash))
        assertNotNull(dashMatch)
        assertEquals(channelWithDash, dashMatch!!.track)
        assertTrue("Embedded-artist upload should score in 0.87..0.95, got ${dashMatch.confidence}", dashMatch.confidence in 0.87..0.95)

        val artistTitleCatalog = CatalogTrack("spotify", "at1", "Artist Title", listOf("Artist"), durationMs = 180_000)
        val artistDashArtistTitle = scTrack("42", "Artist - Artist Title", "Uploader", 180_000)
        val atMatch = CatalogMatcher.match(artistTitleCatalog, listOf(artistDashArtistTitle))
        assertNotNull(atMatch)
        assertEquals(artistDashArtistTitle, atMatch!!.track)
        assertTrue("Embedded-artist upload should score in 0.87..0.95, got ${atMatch.confidence}", atMatch.confidence in 0.87..0.95)

        val skyHighCatalog = CatalogTrack("spotify", "sh1", "Sky High", listOf("Elektronomia"), durationMs = 180_000)
        val spacePrefixed = ytTrack("space000001", "Elektronomia Sky High", "Elektronomia", 180_000)
        val spaceMatch = CatalogMatcher.match(skyHighCatalog, listOf(spacePrefixed))
        assertNotNull(spaceMatch)
        assertEquals(spacePrefixed, spaceMatch!!.track)
        assertEquals(1.0, spaceMatch.confidence, 1e-6)

        val possessive = CatalogTrack("spotify", "al2", "Alice's Song", listOf("Alice"), durationMs = 180_000)
        val possessiveCandidate = scTrack("43", "Alice's Song", "Alice", 180_000)
        assertEquals(1.0, CatalogMatcher.match(possessive, listOf(possessiveCandidate))!!.confidence, 1e-6)
    }

    @Test fun dl02RejectsDifferentArtistsAndTruncatedOrDistinctTitles() {
        val aliceCatalog = CatalogTrack("spotify", "alice1", "Alice in Wonderland", listOf("Alice"), durationMs = 180_000)
        assertNull(CatalogMatcher.match(aliceCatalog, listOf(ytTrack("other000001", "Alice in Wonderland", "Other Artist"))))
        assertNull(CatalogMatcher.match(aliceCatalog, listOf(ytTrack("other000002", "Alice in Wonderland (Official Video)", "Music Channel"))))
        assertNull(CatalogMatcher.match(aliceCatalog, listOf(ytTrack("trunc000001", "In Wonderland", "Alice"))))
        assertNull(CatalogMatcher.match(aliceCatalog, listOf(ytTrack("trunc000002", "Alice - Wonderland", "Alice"))))
        assertNull(CatalogMatcher.match(aliceCatalog, listOf(ytTrack("remix000001", "Alice in Wonderland (Remix)", "Alice"))))

        val aliceShort = CatalogTrack("spotify", "al3", "Alice", listOf("Alice"), durationMs = 180_000)
        assertNull(CatalogMatcher.match(aliceShort, listOf(ytTrack("longer00001", "Alice in Wonderland", "Alice"))))

        val poisonCatalog = CatalogTrack("spotify", "p1", "Poison", listOf("Alice"), durationMs = 180_000)
        assertNull(CatalogMatcher.match(poisonCatalog, listOf(ytTrack("cooper00001", "Alice Cooper - Poison", "Alice Cooper"))))
        assertNull(CatalogMatcher.match(poisonCatalog, listOf(ytTrack("cooper00002", "Alice Cooper - Poison", "Vevo"))))
    }

    @Test fun dl03SingleCharacterTokensDistinguishNumberedPartsAndLetters() {
        val part1 = CatalogTrack("spotify", "p1", "Symphony Part 1", listOf("DJ A"), durationMs = 180_000)
        val part2OtherArtist = scTrack("2", "Symphony Part 2", "DJ B", 180_000)
        val part2SameArtist = scTrack("3", "Symphony Part 2", "DJ A", 180_000)
        val exactPart1 = scTrack("1", "Symphony Part 1", "DJ A", 180_000)

        assertNull(CatalogMatcher.match(part1, listOf(part2OtherArtist)))
        assertNull(CatalogMatcher.match(part1, listOf(part2SameArtist)))
        val matched = CatalogMatcher.match(part1, listOf(part2OtherArtist, exactPart1))
        assertNotNull(matched)
        assertEquals(exactPart1, matched!!.track)
        assertEquals(1.0, matched.confidence, 1e-6)

        val track1 = CatalogTrack("spotify", "t1", "Track 1", listOf("Artist"), durationMs = 180_000)
        assertNull(CatalogMatcher.match(track1, listOf(ytTrack("t2000000001", "Track 2", "Artist"))))

        val songX = CatalogTrack("spotify", "sx", "Song X", listOf("Artist"), durationMs = 180_000)
        assertNull(CatalogMatcher.match(songX, listOf(ytTrack("sy000000001", "Song Y", "Artist"))))

        assertNull(ResolutionIdentity.admitted(
            Track("spotify:1", "Symphony Part 1", "DJ A", durationMs = 180_000, source = "spotify", sourceId = "1"),
            listOf(part2OtherArtist, part2SameArtist),
        ))
    }

    @Test fun dl04DerivativeVersionsDoNotReplaceAnOriginal() {
        val title = "Keep Dancing Through The Night Forever"
        val original = CatalogTrack("spotify", "original", title, listOf("Artist"), durationMs = 180_000)
        val versions = listOf("Nightcore", "VIP", "8D", "Reverb", "Минус", "Ускоренный", "Замедленный",
            "Инструментальная версия", "Bootleg", "Mashup", "Bass Boosted", "Edit", "A Cappella")
        for (version in versions) {
            val derivative = scTrack("42", "$title ($version)", "Artist")
            assertNull(version, CatalogMatcher.match(original, listOf(derivative)))
            assertEquals(derivative, CatalogMatcher.match(original.copy(title = derivative.title), listOf(derivative))?.track)
        }
    }

    @Test fun dl04SecondaryVersionSuffixDoesNotHideTheRemixer() {
        val title = "Keep Dancing Through The Night Forever"
        val remix = CatalogTrack("spotify", "remix", "$title (DJ Alice Remix) [VIP]", listOf("Artist"), durationMs = 180_000)
        val other = scTrack("42", "$title (DJ Bruno Remix) [VIP]", "Artist")
        val exact = scTrack("43", "$title (DJ Alice Remix) [VIP] [Official Audio]", "Artist")
        assertNull(CatalogMatcher.match(remix, listOf(other)))
        assertEquals(exact, CatalogMatcher.match(remix, listOf(exact))?.track)
    }

    @Test fun cm04PlaylistImportAndCatalogResolveRejectPartMismatchAndImportAliceInWonderland() = runTest {
        val html = """
            <script type="application/json" id="__NEXT_DATA__">
              {"props":{"pageProps":{"state":{"data":{"entity":{"name":"CM-04 Test","totalCount":2,"trackList":[
                {"uri":"spotify:track:0aBcDeFgHiJkLmNoPqRsTu","title":"Symphony Part 1","subtitle":"DJ A","duration":180000},
                {"uri":"spotify:track:1aBcDeFgHiJkLmNoPqRsTu","title":"Alice in Wonderland","subtitle":"Alice","duration":180000}
              ]}}}}}}
            </script>
        """.trimIndent()
        val preview = parseSpotifyEmbed(html)
        assertEquals(2, preview.tracks.size)

        val committed = mutableListOf<Track>()
        val journal = object : CatalogImportJournal {
            var saved: CatalogImportCheckpoint? = null
            override fun read() = saved
            override fun write(checkpoint: CatalogImportCheckpoint) { saved = checkpoint }
            override fun clear() { saved = null }
        }
        val controller = CatalogImportController(
            backgroundScope,
            journal,
            resolve = { item ->
                CatalogMatcher.resolve(item, listOf { query ->
                    when {
                        "Symphony" in query -> listOf(scTrack("20", "Symphony Part 2", "DJ B", 180_000))
                        "Alice" in query -> listOf(ytTrack("alice000001", "Alice in Wonderland", "Alice", 180_000))
                        else -> emptyList()
                    }
                })
            },
            commit = { _, track -> committed += track },
        )

        controller.start("spotify", preview.title, preview.tracks)
        runCurrent()

        assertEquals(1, committed.size)
        assertEquals("youtube:alice000001", committed.single().id)
        assertEquals("Alice in Wonderland", committed.single().title)
        assertEquals(1, controller.state.value.completed)
        assertEquals(1, controller.state.value.unavailable)
    }

    @Test fun cm04RiffDiscoveryDoesNotResolvePart1HintToPart2AndResolvesAliceInWonderland() = runTest {
        val seed = Track("youtube:seed0000001", "Seed Song", "Seed Artist", durationMs = 180_000,
            source = "youtube", sourceId = "seed0000001")
        val candidate = DiscoveryCandidate(seed, listenedMs = 180_000, playCount = 1)
        val gateway = object : RiffDiscoveryGateway {
            override suspend fun search(source: String, query: String): List<Track> = when {
                "Symphony" in query -> listOf(scTrack("901", "Symphony Part 2", "DJ B", 180_000))
                "Alice" in query && source == "soundcloud" -> listOf(scTrack("902", "Alice in Wonderland", "Alice", 180_000))
                else -> emptyList()
            }
            override suspend fun relatedSoundCloud(sourceId: String) = emptyList<Track>()
            override suspend fun relatedYouTube(videoId: String) = emptyList<Track>()
            override suspend fun lastFmSimilar(artist: String, title: String) = listOf(
                DiscoveryHint("Symphony Part 1", "DJ A", 180_000, "ytmix", 0.9),
                DiscoveryHint("Alice in Wonderland", "Alice", 180_000, "ytmix", 0.9),
            )
            override suspend fun deezerRelatedAndRadio(artist: String) = emptyList<DiscoveryHint>()
        }

        val engine = RiffDiscoveryEngine(gateway)
        val profile = engine.computeTasteProfile(listOf(candidate), now = 1_700_000_000_000L)
        val recommended = engine.recommendVibeTracks(listOf(candidate), profile, profile.seeds, limit = 10)

        assertTrue("Symphony Part 2 must not satisfy Symphony Part 1 hint",
            recommended.none { it.title == "Symphony Part 2" })
        assertTrue("Alice in Wonderland hint must resolve",
            recommended.any { it.id == "soundcloud:902" && it.title == "Alice in Wonderland" })
    }

    @Test fun aud015TighterLowerDurationToleranceMatchesDownloadStorageFloor() {
        val catalog = CatalogTrack("spotify", "d90", "Short Track", listOf("Artist"), durationMs = 90_000L)
        assertNull(CatalogMatcher.match(catalog, listOf(scTrack("1", "Short Track", "Artist", 82_500L))))
        assertNotNull(CatalogMatcher.match(catalog, listOf(scTrack("2", "Short Track", "Artist", 85_000L))))
    }

    @Test fun topicAndVevoCreditsAreNormalizedOnlyForMatchingArtist() {
        val catalog = CatalogTrack("spotify", "m1", "Blue Hour", listOf("Aurora"), durationMs = 180_000)
        val topic = ytTrack("topic000001", "Blue Hour (Official Video) [4K]", "Aurora - Topic")
        val vevo = ytTrack("vevo0000001", "Blue Hour (Official Video 4K)", "AuroraVEVO")
        val conflict = ytTrack("other000001", "Aurora - Blue Hour", "Another Artist - Topic")
        assertEquals(topic, CatalogMatcher.match(catalog, listOf(topic))?.track)
        assertEquals(vevo, CatalogMatcher.match(catalog, listOf(vevo))?.track)
        assertNull(CatalogMatcher.match(catalog, listOf(conflict)))
        assertNull(CatalogMatcher.match(catalog, listOf(topic.copy(durationMs = 225_000))))
        assertNull(CatalogMatcher.match(catalog, listOf(vevo.copy(title = "Blue Hour (Cover)"))))
    }

    @Test fun aud022UnknownCatalogDurationGuardsAbsurdLengthsUnlessMarked() {
        val catalog = CatalogTrack("spotify", "u1", "Midnight", listOf("Artist"), durationMs = 0L)
        assertNull(CatalogMatcher.match(catalog, listOf(scTrack("1", "Midnight", "Artist", 10_000L))))
        assertNull(CatalogMatcher.match(catalog, listOf(scTrack("2", "Midnight", "Artist", 4_200_000L))))
        assertNotNull(CatalogMatcher.match(catalog, listOf(scTrack("3", "Midnight", "Artist", 180_000L))))

        val introCatalog = catalog.copy(title = "Midnight (Intro)")
        assertNotNull(CatalogMatcher.match(introCatalog, listOf(scTrack("4", "Midnight (Intro)", "Artist", 10_000L))))

        val mixCatalog = catalog.copy(title = "Midnight DJ Set")
        assertNotNull(CatalogMatcher.match(mixCatalog, listOf(scTrack("5", "Midnight DJ Set", "Artist", 4_200_000L))))
    }

    @Test fun aud026SplitsCollaboratorsChecksLongPartSequencesAndNewVersions() {
        val collab = CatalogTrack("spotify", "c1", "Duet", listOf("Alice & Bruno; Charlie feat. Dana"), durationMs = 180_000L)
        assertNotNull(CatalogMatcher.match(collab, listOf(scTrack("1", "Duet", "Alice", 180_000L))))

        val longPart1 = CatalogTrack("spotify", "p1", "Very Long Atmospheric Symphony Movement Part 1", listOf("Orchestra"), durationMs = 180_000L)
        val longPart2 = scTrack("2", "Very Long Atmospheric Symphony Movement Part 2", "Orchestra", 180_000L)
        val romanI = CatalogTrack("spotify", "r1", "Very Long Atmospheric Symphony Movement Part I", listOf("Orchestra"), durationMs = 180_000L)
        val romanII = scTrack("3", "Very Long Atmospheric Symphony Movement Part II", "Orchestra", 180_000L)
        assertNull(CatalogMatcher.match(longPart1, listOf(longPart2)))
        assertNull(CatalogMatcher.match(romanI, listOf(romanII)))

        val plain = CatalogTrack("spotify", "v1", "Horizon", listOf("Artist"), durationMs = 180_000L)
        for (variant in listOf("Horizon (Demo)", "Horizon (Extended)", "Horizon (Lo-Fi)", "Horizon (Unplugged)", "Horizon (Rework)")) {
            assertNull("Variant $variant must not collapse to studio", CatalogMatcher.match(plain, listOf(scTrack("v", variant, "Artist", 180_000L))))
        }
    }

    @Test fun aud023ResolveContinuesPast429AndThrowsBlockedOnlyWhenAllFail() = runTest {
        val metadata = CatalogTrack("spotify", "m1", "Aurora", listOf("Mirea"), durationMs = 180_000L)
        val fallback = ytTrack("abc12345678", "Aurora", "Mirea", 180_000L)
        val resolved = CatalogMatcher.resolve(
            metadata,
            listOf(
                { throw SourceFailure("Rate limited", 429) },
                { listOf(fallback) },
            ),
        )
        assertEquals(fallback.id, resolved.id)

        var blocked: Exception? = null
        try {
            CatalogMatcher.resolve(
                metadata,
                listOf(
                    { throw SourceFailure("Forbidden", 403) },
                    { emptyList() },
                ),
            )
        } catch (error: Exception) {
            blocked = error
        }
        assertTrue(blocked is CatalogImportBlocked)
    }

    @Test fun high09SingleTrackPrepare403DoesNotBlockPlaylistImport() = runTest {
        val blockedTrack = CatalogTrack("spotify", "t1", "Blocked Track", listOf("Artist"), durationMs = 180_000L)
        val okTrack = CatalogTrack("spotify", "t2", "Playable Track", listOf("Artist"), durationMs = 180_000L)
        val candidate1 = ytTrack("blk00000001", "Blocked Track", "Artist", 180_000L)
        val candidate2 = ytTrack("ok000000002", "Playable Track", "Artist", 180_000L)

        val directFailure = runCatching {
            CatalogMatcher.resolve(
                blockedTrack,
                listOf { listOf(candidate1) },
                prepare = { throw SourceFailure("Geo blocked", 403) },
            )
        }.exceptionOrNull()
        assertTrue(directFailure is SourceFailure)
        assertFalse("Track-level 403 from prepare() must not raise CatalogImportBlocked", directFailure is CatalogImportBlocked)
        assertNull("Track-level 403 must not carry global httpCode into import controller", (directFailure as SourceFailure).httpCode)

        val committed = mutableListOf<Track>()
        val journal = object : CatalogImportJournal {
            var saved: CatalogImportCheckpoint? = null
            override fun read(): CatalogImportCheckpoint? = saved
            override fun write(checkpoint: CatalogImportCheckpoint) { saved = checkpoint }
            override fun clear() { saved = null }
        }
        val controller = CatalogImportController(
            scope = backgroundScope,
            journal = journal,
            resolve = { item ->
                CatalogMatcher.resolve(
                    item,
                    listOf { if (item.id == "t1") listOf(candidate1) else listOf(candidate2) },
                    prepare = { if (it.id == candidate1.id) throw SourceFailure("Geo blocked", 403) },
                )
            },
            commit = { _, track -> committed += track },
        )
        controller.start("spotify", "Test Playlist", listOf(blockedTrack, okTrack))
        runCurrent()
        assertEquals(listOf(candidate2.id), committed.map { it.id })
        assertEquals(1, controller.state.value.unavailable)
        assertEquals(2, controller.state.value.processed)
        assertFalse(controller.state.value.paused)
    }

    @Test fun med08RemasteredSuffixesMatchOriginalAndBuildCleanQuery() = runTest {
        val remastered = CatalogTrack("spotify", "r1", "Bohemian Rhapsody (Remastered 2011)", listOf("Queen"), durationMs = 354_000L)
        val dashRemaster = CatalogTrack("spotify", "r2", "Bohemian Rhapsody - 2011 Remaster", listOf("Queen"), durationMs = 354_000L)
        val original = ytTrack("fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen", 354_000L)

        assertEquals(original, CatalogMatcher.match(remastered, listOf(original))?.track)
        assertEquals(original, CatalogMatcher.match(dashRemaster, listOf(original))?.track)
        assertEquals("Bohemian Rhapsody", CatalogMatcher.cleanMatchingTitle("Bohemian Rhapsody (Remastered 2011)"))
        assertEquals("Bohemian Rhapsody", CatalogMatcher.cleanMatchingTitle("Bohemian Rhapsody - 2011 Remaster"))

        var sentQuery = ""
        val resolved = CatalogMatcher.resolve(remastered, listOf { q -> sentQuery = q; listOf(original) })
        assertEquals(original.id, resolved.id)
        assertEquals("Queen Bohemian Rhapsody", sentQuery)
    }

    @Test fun matchesArtistUploadedSoundCloudTrackWithPromoSuffixAndSharedAliasPrefix() {
        val deezer = CatalogTrack("deezer", "1831942287", "BREAK THE RULES HARDSTYLE", listOf("SICK LEGEND"), durationMs = 151_000L)
        val officialAliasUpload = scTrack(
            "1349507095",
            "SICK CVNT - BREAK THE RULES HARDSTYLE / AVAILABLE ON SPOTIFY & APPLE MUSIC",
            "SICK LEGEND",
            durationMs = 150_897L,
        )
        val promoOnly = scTrack(
            "1349507096",
            "BREAK THE RULES HARDSTYLE / AVAILABLE ON SPOTIFY & APPLE MUSIC",
            "SICK LEGEND",
            durationMs = 150_897L,
        )
        val unrelatedPrefix = scTrack(
            "1349507097",
            "OTHER ARTIST - BREAK THE RULES HARDSTYLE",
            "SICK LEGEND",
            durationMs = 150_897L,
        )
        val remixPrefix = scTrack(
            "1349507098",
            "SICK REMIX - BREAK THE RULES HARDSTYLE",
            "SICK LEGEND",
            durationMs = 150_897L,
        )
        val wrongDurationAlias = officialAliasUpload.copy(id = "soundcloud:1349507099", sourceId = "1349507099", durationMs = 160_000L)

        assertEquals(promoOnly, CatalogMatcher.match(deezer, listOf(promoOnly))?.track)
        assertEquals(officialAliasUpload, CatalogMatcher.match(deezer, listOf(officialAliasUpload))?.track)
        assertNull(CatalogMatcher.match(deezer, listOf(unrelatedPrefix)))
        assertNull(CatalogMatcher.match(deezer, listOf(remixPrefix)))
        assertNull(CatalogMatcher.match(deezer, listOf(wrongDurationAlias)))

        // Single-word artist must still reject multi-word prefix extension even when uploaded by the same artist name.
        val alice = CatalogTrack("spotify", "p1", "Poison", listOf("Alice"), durationMs = 180_000L)
        assertNull(CatalogMatcher.match(alice, listOf(scTrack("99", "Alice Cooper - Poison", "Alice", 180_000L))))
    }
}
