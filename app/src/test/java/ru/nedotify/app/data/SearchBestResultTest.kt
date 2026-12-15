package ru.nedotify.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchBestResultTest {

    @Test fun confirmedArtistBeatsEqualScoreExactTrack() {
        val artist = artistHit("42", "Aurora Vale", source = "soundcloud")
        val exactTrack = recording("exact", "Aurora Vale", "Someone Else", source = "soundcloud")
        val songOne = recording("one", "First Song", "Aurora Vale", source = "soundcloud")
        val songTwo = recording("two", "Second Song", "Aurora Vale", source = "soundcloud")
        val hits = listOf(exactTrack, songOne, artist, songTwo)

        val ranker = SmartSearchRanker("Aurora Vale")
        assertEquals(IntentKind.ARTIST, ranker.intent(hits).kind)
        assertEquals(artist, rankMusicSearch("Aurora Vale", hits).first())
        assertEquals(artist, ranker.bestResult(hits))
    }

    @Test fun singleSameSourceRecordingConfirmsArtistOverExactTrack() {
        val artist = artistHit("42", "Aurora Vale", source = "soundcloud")
        val exactTrack = recording("exact", "Aurora Vale", "Someone Else", source = "soundcloud")
        val songOne = recording("one", "First Song", "Aurora Vale", source = "soundcloud")
        assertEquals(artist, rankMusicSearch("Aurora Vale", listOf(exactTrack, songOne, artist)).first())
    }

    @Test fun singleMultiSourceRecordingConfirmsArtistOverExactTrack() {
        val artist = artistHit("123", "Aurora Vale", source = "deezer")
        val exactTrack = recording("exact", "Aurora Vale", "Someone Else", source = "soundcloud")
        val youtubeCopy = recording("songYt", "First Song", "Aurora Vale", source = "youtube")
        val soundcloudCopy = recording("songSc", "First Song", "Aurora Vale", source = "soundcloud")
        val hits = listOf(exactTrack, youtubeCopy, soundcloudCopy, artist)
        assertEquals(artist, rankMusicSearch("Aurora Vale", hits).first())
    }

    @Test fun unconfirmedSameNameArtistDoesNotBeatExactTrack() {
        val artist = artistHit("42", "Aurora Vale", source = "soundcloud")
        val exactTrack = recording("exact", "Aurora Vale", "Someone Else", source = "soundcloud")
        // One cross-source recording credited to the artist: not enough to confirm.
        val crossSource = recording("one", "First Song", "Aurora Vale", source = "youtube")
        val hits = listOf(artist, crossSource, exactTrack)

        assertEquals(IntentKind.TRACK, SmartSearchRanker("Aurora Vale").intent(hits).kind)
        assertEquals(exactTrack, rankMusicSearch("Aurora Vale", hits).first())
    }

    @Test fun exactTrackBeatsArtistWithNoCorroboratingRecordings() {
        val artist = artistHit("42", "Aurora Vale", source = "soundcloud")
        val exactTrack = recording("exact", "Aurora Vale", "Someone Else", source = "soundcloud")
        val hits = listOf(artist, exactTrack)
        assertEquals(exactTrack, rankMusicSearch("Aurora Vale", hits).first())
    }

    @Test fun verifiedArtistConflictKeepsExistingTieBreak() {
        // aud028 shape: verified exact artist vs homonym recordings titled the
        // same. Intent is honestly AMBIGUOUS, score order (verified tie-break)
        // still puts the verified artist first.
        val verifiedArtist = artistHit("UCexact1", "Zivert", source = "youtube", verified = true)
        val playable = recording("sc1", "Zivert", "Someone Else", source = "soundcloud")
            .copy(cataloguePlayable = true, popularity = 50_000)
        val local = recording("loc1", "Zivert", "Cover Artist", source = "local")
        val hits = listOf(local, playable, verifiedArtist)

        val intent = SmartSearchRanker("Zivert").intent(hits)
        assertEquals(IntentKind.AMBIGUOUS, intent.kind)
        assertFalse(intent.isConfident)
        assertEquals(verifiedArtist, rankMusicSearch("Zivert", hits).first())
    }

    @Test fun homonymArtistsAreNotBothPromoted() {
        val soundcloudNova = artistHit("11", "Nova", source = "soundcloud")
        val youtubeNova = artistHit("UCnova1234", "Nova", source = "youtube")
        val song = recording("one", "First Song", "Nova", source = "soundcloud")
        val ranked = rankMusicSearch("Nova", listOf(youtubeNova, song, soundcloudNova))
        assertEquals(soundcloudNova, ranked.first())
        // The other homonym is not promoted next to it as a co-best result:
        // it stays below the corroborating recording by score order.
        assertEquals(song, ranked.filterIsInstance<MusicSearchHit.Recording>().first())
        assertTrue(ranked.indexOf(youtubeNova) > ranked.indexOf(soundcloudNova))
    }

    @Test fun requestedVersionRanksFirstAndPlainQueryKeepsOriginal() {
        val original = recording("orig", "Blinding Lights", "The Weeknd", source = "youtube")
        val slowed = recording("slow", "Blinding Lights (Slowed)", "The Weeknd", source = "youtube")
        assertEquals(slowed, rankMusicSearch("Blinding Lights slowed", listOf(original, slowed)).first())
        assertEquals(original, rankMusicSearch("Blinding Lights", listOf(slowed, original)).first())

        val neon = recording("neon", "Neon Sky", "Mirea Dawn", source = "youtube")
        val radioEdit = recording("radio", "Neon Sky (Radio Edit)", "Mirea Dawn", source = "youtube")
        val extended = recording("ext", "Neon Sky (Extended Version)", "Mirea Dawn", source = "youtube")
        assertEquals(radioEdit, rankMusicSearch("Neon Sky radio edit", listOf(neon, radioEdit)).first())
        assertEquals(neon, rankMusicSearch("Neon Sky", listOf(radioEdit, extended, neon)).first())
        assertEquals(extended, rankMusicSearch("Neon Sky extended version", listOf(neon, extended)).first())
    }

    @Test fun multiSourceCorroborationBreaksSubStrongTies() {
        val single = recording("skyline", "Neon Skyline", "North Pier", source = "soundcloud")
        val youtubeCopy = recording("skylightYt", "Neon Skylight", "North Pier", source = "youtube")
        val soundcloudCopy = recording("skylightSc", "Neon Skylight", "North Pier", source = "soundcloud")
        val ranker = SmartSearchRanker("Neon Sky")
        assertEquals(ranker.score(single), ranker.score(youtubeCopy))

        val ranked = ranker.rank(listOf(single, youtubeCopy, soundcloudCopy))
        assertEquals(2, ranked.size)
        assertEquals("Neon Skylight", (ranked.first() as MusicSearchHit.Recording).track.title)
    }

    @Test fun popularityAndMultiSourceBonusCannotOvertakeExact() {
        val exact = recording("exact", "Neon Sky", "Mirea Dawn", source = "youtube")
        val popularYt = recording("popYt", "Neon Sky (Live at Club)", "Mirea Dawn", source = "youtube")
            .copy(popularity = 999_999)
        val popularSc = recording("popSc", "Neon Sky (Live at Club)", "Mirea Dawn", source = "soundcloud")
            .copy(popularity = 999_999)
        val ranked = rankMusicSearch("Neon Sky", listOf(popularYt, popularSc, exact))
        assertEquals(2, ranked.size)
        assertEquals(exact, ranked.first())
    }

    @Test fun bestResultAndIntentApiAgreeWithRank() {
        val original = recording("orig", "Blinding Lights", "The Weeknd", source = "youtube")
        val slowed = recording("slow", "Blinding Lights (Slowed)", "The Weeknd", source = "youtube")
        val ranker = SmartSearchRanker("Blinding Lights slowed")
        val hits = listOf(original, slowed)
        assertEquals(IntentKind.SPECIFIC_VERSION, ranker.intent(hits).kind)
        assertEquals(slowed, ranker.bestResult(hits))
        assertEquals(ranker.rank(hits).first(), ranker.bestResult(hits))
    }

    private fun recording(id: String, title: String, artist: String, source: String = "soundcloud") =
        MusicSearchHit.Recording(
            Track("$source:$id", title, artist, album = "First Release", durationMs = 221_000,
                source = source, sourceId = id),
        )

    private fun artistHit(id: String, title: String, source: String = "soundcloud", verified: Boolean = false) =
        MusicSearchHit.Catalog(CatalogArtist(CatalogKey(source, id), title, verified = verified))
}
