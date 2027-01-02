package ru.nedotify.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchIntentTest {
    @Test fun automaticLyricsRequiresSentenceEvidenceAndWeakMetadata() {
        assertTrue(SearchIntent.shouldSearchLyrics("I keep running back to your eyes tonight", false))
        assertTrue(SearchIntent.shouldSearchLyrics("ночной город зажигает тихие огни у старой пристани и снова", false))
        assertFalse(SearchIntent.shouldSearchLyrics("The Weeknd Blinding Lights After Hours", false))
        assertFalse(SearchIntent.shouldSearchLyrics("I keep running back to your eyes tonight", true))
        assertFalse(SearchIntent.shouldSearchLyrics("The Weeknd - Blinding Lights After Hours", false))
        assertFalse(SearchIntent.shouldSearchLyrics("Blinding Lights slowed reverb with you", false))
    }

    // ---- detect(): query-only signals ----

    @Test fun bareNamesStayAmbiguousWithoutResults() {
        val weeknd = SearchIntent.detect("The Weeknd")
        assertEquals(IntentKind.AMBIGUOUS, weeknd.kind)
        assertFalse(weeknd.isConfident)
        assertNull(weeknd.requestedVersion)

        val lights = SearchIntent.detect("Blinding Lights")
        assertEquals(IntentKind.AMBIGUOUS, lights.kind)
        assertFalse(lights.isConfident)
    }

    @Test fun dashSeparatorsInBothOrdersAreTrackByArtist() {
        for (query in listOf("The Weeknd - Blinding Lights", "Blinding Lights - The Weeknd")) {
            val intent = SearchIntent.detect(query)
            assertEquals(query, IntentKind.TRACK_BY_ARTIST, intent.kind)
            assertTrue(query, intent.isConfident)
            assertTrue(query, "dash-separator" in intent.signals)
        }
        // Without a dash, artist+title is only resolvable from results.
        assertEquals(IntentKind.AMBIGUOUS, SearchIntent.detect("The Weeknd Blinding Lights").kind)
    }

    @Test fun requestedVersionWordsAreSpecificVersion() {
        for ((query, version) in listOf(
            "Blinding Lights slowed" to "slowed",
            "Blinding Lights live" to "live",
            "Blinding Lights remix" to "remix",
            "Neon Sky radio edit" to "radio edit",
            "Neon Sky extended version" to "extended",
            "Тишина замедленная" to "замедленная",
        )) {
            val intent = SearchIntent.detect(query)
            assertEquals(query, IntentKind.SPECIFIC_VERSION, intent.kind)
            assertEquals(query, version, intent.requestedVersion)
            assertTrue(query, intent.isConfident)
        }
        val versionOnly = SearchIntent.detect("slowed")
        assertEquals(IntentKind.AMBIGUOUS, versionOnly.kind)
        assertEquals("slowed", versionOnly.requestedVersion)
    }

    @Test fun playlistAndAlbumCueWords() {
        val playlist = SearchIntent.detect("утренний плейлист")
        assertEquals(IntentKind.PLAYLIST, playlist.kind)
        assertTrue(playlist.isConfident)

        val album = SearchIntent.detect("альбом После заката")
        assertEquals(IntentKind.ALBUM, album.kind)
        assertTrue(album.isConfident)
    }

    @Test fun lyricFragmentNeedsAtLeastFourWords() {
        val fragment = SearchIntent.detect("I keep running back to your eyes tonight")
        assertEquals(IntentKind.LYRIC_FRAGMENT, fragment.kind)
        assertTrue(fragment.isConfident)
        assertTrue("lyric-fragment" in fragment.signals)
    }

    @Test fun wrongLayoutAndTypoQueriesStayAmbiguousAlone() {
        val layout = SearchIntent.detect("ьшнфпш")
        assertEquals(IntentKind.AMBIGUOUS, layout.kind)
        assertFalse(layout.isConfident)
        assertTrue(layout.signals.toString(), "keyboard-layout-variant" in layout.signals)

        val typo = SearchIntent.detect("Blinding Light")
        assertEquals(IntentKind.AMBIGUOUS, typo.kind)
        assertFalse(typo.isConfident)

        val empty = SearchIntent.detect("")
        assertEquals(IntentKind.AMBIGUOUS, empty.kind)
        assertEquals(0.0, empty.confidence, 0.0)
    }

    // ---- refine(): result-based evidence ----

    @Test fun artistPlusTrackEvidenceResolvesBothDashOrdersAndNoDash() {
        val hits = listOf(
            artistHit("UCweeknd1", "The Weeknd", source = "youtube"),
            recording("blinding", "Blinding Lights", "The Weeknd", source = "youtube"),
            recording("other", "Starboy", "The Weeknd", source = "youtube"),
        )
        for (query in listOf(
            "The Weeknd Blinding Lights",
            "The Weeknd - Blinding Lights",
            "Blinding Lights - The Weeknd",
        )) {
            val intent = refine(query, hits)
            assertEquals(query, IntentKind.TRACK_BY_ARTIST, intent.kind)
            assertTrue(query, intent.isConfident)
        }
    }

    @Test fun artistConfirmedByTwoDistinctRecordings() {
        val hits = listOf(
            artistHit("UCweeknd1", "The Weeknd", source = "youtube"),
            recording("blinding", "Blinding Lights", "The Weeknd", source = "youtube"),
            recording("starboy", "Starboy", "The Weeknd", source = "youtube"),
        )
        val intent = refine("The Weeknd", hits)
        assertEquals(IntentKind.ARTIST, intent.kind)
        assertTrue(intent.isConfident)

        val confirmed = SearchIntent.confirmedArtists(scored("The Weeknd", hits))
        assertEquals(1, confirmed.size)
        assertEquals(2, confirmed.single().distinctRecordings)
    }

    @Test fun artistNameAloneIsNotConfident() {
        val hits = listOf(
            artistHit("UCweeknd1", "The Weeknd", source = "youtube"),
            recording("x", "Unrelated Song", "Someone Else", source = "youtube"),
        )
        val intent = refine("The Weeknd", hits)
        assertEquals(IntentKind.ARTIST, intent.kind)
        assertFalse("name match alone must not be confident", intent.isConfident)
        assertTrue(intent.signals.toString(), "artist-name-match-unconfirmed" in intent.signals)
    }

    @Test fun singleRecordingSameSourceConfirmsButCrossSourceDoesNot() {
        val sameSource = refine(
            "Aurora Vale",
            listOf(
                artistHit("42", "Aurora Vale", source = "soundcloud"),
                recording("one", "First Song", "Aurora Vale", source = "soundcloud"),
            ),
        )
        assertEquals(IntentKind.ARTIST, sameSource.kind)
        assertTrue(sameSource.isConfident)

        val crossSource = refine(
            "Aurora Vale",
            listOf(
                artistHit("UCaurora1", "Aurora Vale", source = "youtube"),
                recording("one", "First Song", "Aurora Vale", source = "soundcloud"),
            ),
        )
        assertEquals(IntentKind.ARTIST, crossSource.kind)
        assertFalse("one cross-source name match must not confirm", crossSource.isConfident)
    }

    @Test fun singleRecordingDuplicatedAcrossSourcesCorroborates() {
        val hits = listOf(
            artistHit("123", "Aurora Vale", source = "deezer"),
            recording("yt", "First Song", "Aurora Vale", source = "youtube"),
            recording("sc", "First Song", "Aurora Vale", source = "soundcloud"),
        )
        val intent = refine("Aurora Vale", hits)
        assertEquals(IntentKind.ARTIST, intent.kind)
        assertTrue(intent.isConfident)

        val confirmed = SearchIntent.confirmedArtists(scored("Aurora Vale", hits))
        assertEquals(1, confirmed.single().multiSourceRecordings)
    }

    @Test fun exactTrackAndRequestedVersionRefinement() {
        val original = recording("orig", "Blinding Lights", "The Weeknd", source = "youtube")
        val slowed = recording("slow", "Blinding Lights (Slowed)", "The Weeknd", source = "youtube")
        val hits = listOf(original, slowed)

        val plain = refine("Blinding Lights", hits)
        assertEquals(IntentKind.TRACK, plain.kind)
        assertTrue(plain.isConfident)
        assertNull(plain.requestedVersion)

        val versioned = refine("Blinding Lights slowed", hits)
        assertEquals(IntentKind.SPECIFIC_VERSION, versioned.kind)
        assertEquals("slowed", versioned.requestedVersion)
        assertTrue(versioned.isConfident)
    }

    @Test fun verifiedArtistAgainstExactTrackIsAmbiguous() {
        val hits = listOf(
            artistHit("UCexact1", "Zivert", source = "youtube", verified = true),
            recording("sc1", "Zivert", "Someone Else", source = "soundcloud"),
            recording("loc1", "Zivert", "Cover Artist", source = "local"),
        )
        val intent = refine("Zivert", hits)
        assertEquals(IntentKind.AMBIGUOUS, intent.kind)
        assertFalse(intent.isConfident)
        assertTrue(intent.signals.toString(), "verified-artist-vs-exact-track-conflict" in intent.signals)
    }

    @Test fun exactAlbumAgainstExactTrackIsAmbiguous() {
        val hits = listOf(
            albumHit("MPREblue1", "Blue Hour", "Soneth Studio"),
            recording("blue", "Blue Hour", "Soneth Studio", source = "youtube"),
        )
        val intent = refine("Blue Hour", hits)
        assertEquals(IntentKind.AMBIGUOUS, intent.kind)
        assertFalse(intent.isConfident)
    }

    @Test fun lyricFragmentWithLyricsMatchResolves() {
        val query = "I keep running back to your eyes tonight"
        val lyricHit = recording("lh", "Other Song", "Some One", source = "youtube")
            .copy(lyricsMatch = true, lyricsConfidence = 95)
        val intent = refine(query, listOf(lyricHit, recording("m", "Metadata Song", "Someone", source = "youtube")))
        assertEquals(IntentKind.LYRIC_FRAGMENT, intent.kind)
        assertTrue(intent.isConfident)
    }

    @Test fun wrongLayoutQueryResolvesToCorroboratedArtist() {
        val hits = listOf(
            artistHit("76", "Miyagi", source = "soundcloud"),
            recording("love", "I Got Love", "Miyagi", source = "soundcloud"),
            recording("captain", "Captain", "Miyagi", source = "soundcloud"),
        )
        val intent = refine("ьшнфпш", hits)
        assertEquals(IntentKind.ARTIST, intent.kind)
        assertTrue(intent.isConfident)
    }

    @Test fun typoQueryResolvesToTrack() {
        val hits = listOf(
            recording("blinding", "Blinding Lights", "The Weeknd", source = "youtube"),
            recording("other", "Ordinary Day", "Someone Else", source = "youtube"),
        )
        val intent = refine("Blinding Light", hits)
        assertEquals(IntentKind.TRACK, intent.kind)
    }

    @Test fun homonymArtistsOnlySameSourceOneConfirms() {
        val soundcloudNova = artistHit("11", "Nova", source = "soundcloud")
        val youtubeNova = artistHit("UCnova1234", "Nova", source = "youtube")
        val hits = listOf(
            youtubeNova,
            soundcloudNova,
            recording("one", "First Song", "Nova", source = "soundcloud"),
        )
        val confirmed = SearchIntent.confirmedArtists(scored("Nova", hits))
        assertEquals(1, confirmed.size)
        assertEquals(soundcloudNova, confirmed.single().hit)
        assertEquals(IntentKind.ARTIST, refine("Nova", hits).kind)
        assertTrue(refine("Nova", hits).isConfident)
    }

    private fun refine(query: String, hits: List<MusicSearchHit>): SearchIntent {
        val ranker = SmartSearchRanker(query)
        return SearchIntent.refine(query, hits) { ranker.score(it) }
    }

    private fun scored(query: String, hits: List<MusicSearchHit>): List<ScoredSearchHit> {
        val ranker = SmartSearchRanker(query)
        return hits.map { ScoredSearchHit(it, ranker.score(it)) }
    }

    private fun recording(id: String, title: String, artist: String, source: String = "soundcloud") =
        MusicSearchHit.Recording(
            Track("$source:$id", title, artist, album = "First Release", durationMs = 221_000,
                source = source, sourceId = id),
        )

    private fun artistHit(id: String, title: String, source: String = "soundcloud", verified: Boolean = false) =
        MusicSearchHit.Catalog(CatalogArtist(CatalogKey(source, id), title, verified = verified))

    private fun albumHit(id: String, title: String, artist: String) =
        MusicSearchHit.Catalog(CatalogAlbum(CatalogKey("youtube", id), title, artists = listOf(AlbumArtist(artist))))
}
