package ru.nedotify.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartSearchRankerTest {
    @Test fun popularityCannotOvertakeAnExactTitle() {
        val exact = recording("exact", "Aurora Lines", "Mirea Dawn")
        val popular = recording("popular", "Aurora Line", "Nima Karo").let {
            it.copy(track = it.track.copy(importedPlayCount = 25_000))
        }
        assertEquals(exact, rankMusicSearch("Aurora Lines", listOf(popular, exact)).first())
    }

    @Test fun boundedEditsAndPhoneticNormalizationFindUnknownMetadata() {
        val literal = recording("track", "Без тебя", "Teplov")
        val misspelled = recording("waves", "Altairen Waves", "Wellspring")
        val collision = recording("distractor", "Breathe", "Wellspring")
        val candidates = listOf(collision, literal, misspelled)
        assertEquals(literal, rankMusicSearch("bez tebya Teplov", candidates).first())
        assertEquals(misspelled, rankMusicSearch("Altiaren Wvaes", candidates).first())
        assertFalse(SmartSearchRanker("zxqzxq").isRelevant(collision))
    }

    @Test fun correctedNameRequiresMetadataEvidenceThatBeatsAlternatives() {
        val miyagi = artist("76", "Miyagi")
        val ranker = SmartSearchRanker("ьшнфпш")
        assertFalse(ranker.hasExactMatch(listOf(miyagi)))
        assertTrue(ranker.hasStrongMatch(listOf(miyagi)))
        assertEquals("Miyagi", ranker.suggestedQuery(listOf(miyagi)))
        assertNull(ranker.suggestedQuery(emptyList()))
        val scriptonite = artist("78", "Scriptonite")
        assertEquals("Scriptonite", SmartSearchRanker("crhbgnjybn").suggestedQuery(listOf(scriptonite)))
        assertNull(SmartSearchRanker("Lunna").suggestedQuery(listOf(artist("1", "Luna"), artist("2", "Lunda"))))
        assertNull(SmartSearchRanker("Мияги").suggestedQuery(listOf(miyagi, artist("77", "Мияги"))))
    }

    @Test fun unavailableProviderEvidenceDoesNotStopExpansion() {
        val blocked = recording("blocked", "Alone", "Soneth Studio").copy(cataloguePlayable = false)
        val external = recording("external", "Alone", "Studio").copy(externalOnly = true)
        val ranker = SmartSearchRanker("alone")
        assertFalse(ranker.hasExactMatch(listOf(blocked, external)))
        assertFalse(ranker.hasStrongMatch(listOf(blocked, external)))
    }

    @Test fun matchingRecordingsCarryLyricEvidenceWithoutMergingDifferentEditions() {
        val original = recording("1", "Tin Witness", "Hollow Cabin", "youtube").copy(cataloguePlayable = true)
        val duplicate = recording("2", "Tin Witness", "Hollow Cabin", "soundcloud")
            .copy(lyricsMatch = true, lyricsConfidence = 91)
        val remix = recording("3", "Tin Witness (Volt Remix)", "Hollow Cabin", "soundcloud")
        val otherRelease = recording("4", "Tin Witness", "Hollow Cabin", "local").let {
            it.copy(track = it.track.copy(album = "Reissue"))
        }
        val otherArtist = recording("5", "Tin Witness", "Atlas Town", "soundcloud")
        val ranked = rankMusicSearch("a line from the song", listOf(original, duplicate, remix, otherRelease, otherArtist))
        assertEquals(original.copy(lyricsMatch = true, lyricsConfidence = 91), ranked.first())
        assertEquals(setOf(original.track.id, remix.track.id, otherRelease.track.id, otherArtist.track.id),
            ranked.filterIsInstance<MusicSearchHit.Recording>().map { it.track.id }.toSet())
    }

    @Test fun repeatedCatalogueListingsCollapseToTheVerifiedRecording() {
        fun toxic(id: String, source: String, album: String, duration: Long) =
            recording(id, "Toxic", "Britney Spears", source).let {
                it.copy(track = it.track.copy(album = album, durationMs = duration), temporaryUnverified = true)
            }
        val original = toxic("1", "deezer", "In the Zone", 199_000)
        val reissue = toxic("2", "deezer", "The Singles Collection", 199_000)
        val alternate = toxic("3", "spotify", "Toxic - Single", 201_000)
        val playable = toxic("4", "soundcloud", "", 200_000).copy(temporaryUnverified = false)
        val remix = playable.copy(track = playable.track.copy(id = "soundcloud:remix", sourceId = "remix", title = "Toxic (Remix)"))
        val ranked = rankMusicSearch("toxic britney spears", listOf(original, reissue, alternate, remix, playable))
        assertEquals(listOf(playable, remix), ranked)
    }

    @Test fun unverifiedDuplicatesPreferAnAudioSourceOverAMetadataListing() {
        val catalogue = recording("1", "Toxic", "Britney Spears", "deezer").copy(temporaryUnverified = true)
        val audio = recording("2", "Toxic", "Britney Spears", "youtube").copy(temporaryUnverified = true)
        assertEquals(listOf(audio), rankMusicSearch("toxic britney spears", listOf(catalogue, audio)))
    }

    @Test fun ambiguousCatalogueListingDoesNotJoinEitherAudioEdition() {
        val first = recording("one", "Song", "Artist")
        val second = first.copy(track = first.track.copy(id = "soundcloud:two", sourceId = "two", album = "Live EP"))
        val listing = recording("listing", "Song", "Artist", "deezer").let {
            it.copy(track = it.track.copy(album = ""), temporaryUnverified = true)
        }
        val expected = setOf(first, second, listing)
        for (hits in listOf(listOf(listing, first, second), listOf(second, listing, first))) {
            assertEquals(expected, rankMusicSearch("Song", hits).toSet())
        }
    }

    @Test fun distinctRecordingsAtTheSameSourceDoNotCollapseByDuration() {
        val studio = recording("studio", "Огонь", "Ёлка")
        val live = recording("live", "Огонь", "Ёлка").let { it.copy(track = it.track.copy(album = "Вживую")) }
        assertEquals(setOf(studio, live), rankMusicSearch("елка огонь", listOf(studio, live)).toSet())
        assertEquals(true, matchesLocalSearch("елка огонь", "Огонь", "Ёлка", "Вживую"))
    }

    @Test fun aud018MultiWordTypoMatchesSuffixedTitleAndCleanedBaseLabel() {
        val track = recording("kino", "Группа крови (Remastered 2012)", "Кино")
        val ranker = SmartSearchRanker("Кино Группа крвои")
        assertTrue(ranker.isRelevant(track))
        assertEquals(listOf(track), ranker.rank(listOf(track)))
        assertTrue(SmartSearchRanker("Kino Gruppa krovi").isRelevant(track))
    }

    @Test fun aud028VerifiedExactCatalogArtistOutranksHomonymRecordings() {
        val verifiedArtist = MusicSearchHit.Catalog(
            CatalogArtist(CatalogKey("youtube", "UCexact1"), "Zivert", verified = true),
        )
        val playableSc = recording("sc1", "Zivert", "Someone Else", source = "soundcloud")
            .copy(cataloguePlayable = true, popularity = 50_000)
        val localRecording = recording("loc1", "Zivert", "Cover Artist", source = "local")
        val ranked = rankMusicSearch("Zivert", listOf(localRecording, playableSc, verifiedArtist))
        assertEquals(verifiedArtist, ranked.first())
    }

    @Test fun aud034DeduplicatesTopicAndArtistPrefixedHitsWithMissingDurationWhilePreservingVariants() {
        val ytTopic = MusicSearchHit.Recording(Track(
            "youtube:yt123456789", "Кино - Группа крови", "Кино - Topic",
            album = "Группа крови", durationMs = 285_000L, source = "youtube", sourceId = "yt123456789",
        ), cataloguePlayable = true)
        val missingDurDup = MusicSearchHit.Recording(Track(
            "soundcloud:sc99", "Группа крови", "Кино",
            album = "Группа крови", durationMs = 0L, source = "soundcloud", sourceId = "sc99",
        ))
        val acoustic = MusicSearchHit.Recording(Track(
            "soundcloud:sc100", "Группа крови (Acoustic)", "Кино",
            album = "Группа крови (Acoustic)", durationMs = 250_000L, source = "soundcloud", sourceId = "sc100",
        ), cataloguePlayable = true)

        val deduped = rankMusicSearch("Группа крови", listOf(missingDurDup, ytTopic, acoustic))
        assertEquals(2, deduped.size)
        assertTrue(deduped.any { (it as? MusicSearchHit.Recording)?.track?.id == ytTopic.track.id })
        assertTrue(deduped.any { (it as? MusicSearchHit.Recording)?.track?.id == acoustic.track.id })
    }

    @Test fun alternateEditionsRankBelowTheOriginalWhenTheQueryDoesNotAskForThem() {
        val original = recording("original", "Neon Sky", "Mirea Dawn")
        val versions = listOf(
            recording("sped", "Neon Sky (Sped Up)", "Mirea Dawn"),
            recording("cover", "Neon Sky (Cover)", "Mirea Dawn"),
            recording("remix", "Neon Sky (Volt Remix)", "Mirea Dawn"),
            recording("karaoke", "Neon Sky (Karaoke)", "Mirea Dawn"),
            recording("acoustic", "Neon Sky (Acoustic)", "Mirea Dawn"),
            recording("live", "Neon Sky (Live)", "Mirea Dawn"),
            recording("nightcore", "Neon Sky (Nightcore)", "Mirea Dawn"),
            recording("reverb", "Neon Sky (Reverb)", "Mirea Dawn"),
        )
        val ranker = SmartSearchRanker("Neon Sky")
        val ranked = ranker.rank(versions + original)
        assertEquals(original, ranked.first())
        for (version in versions) {
            assertTrue(
                "${version.track.title} must stay well below the original",
                ranker.score(original) - ranker.score(version) >= 80,
            )
        }
    }

    @Test fun russianAlternateEditionTagsArePenalizedToo() {
        val original = recording("original", "Тишина", "Mirea Dawn")
        val sped = recording("sped", "Тишина (Ускоренная)", "Mirea Dawn")
        val slowed = recording("slowed", "Тишина (Замедленная)", "Mirea Dawn")
        val ranker = SmartSearchRanker("Тишина")
        assertEquals(original, ranker.rank(listOf(sped, slowed, original)).first())
        assertTrue(ranker.score(original) - ranker.score(sped) >= 80)
        assertTrue(ranker.score(original) - ranker.score(slowed) >= 80)
    }

    @Test fun explicitRemixQueryStillRanksTheRemixFirst() {
        val original = recording("original", "Tin Witness", "Hollow Cabin")
        val remix = recording("remix", "Tin Witness (Volt Remix)", "Hollow Cabin")
        assertEquals(remix, rankMusicSearch("tin witness volt remix", listOf(original, remix)).first())
        assertEquals(remix, rankMusicSearch("Hollow Cabin Tin Witness Remix", listOf(original, remix)).first())
    }

    @Test fun liveAsPartOfTheOfficialTitleDoesNotKillTheTrack() {
        val live = recording("live", "Atlas Nocturne (Live)", "Naoko Sun")
        val studio = recording("studio", "Atlas Nocturne", "Naoko Sun")
        // Asked for explicitly, the live edition is an exact title match.
        assertEquals(live, rankMusicSearch("atlas nocturne live", listOf(studio, live)).first())
        // Without the tag it stays relevant and visible, just below the studio original.
        val ranker = SmartSearchRanker("Atlas Nocturne")
        assertTrue(ranker.isRelevant(live))
        assertEquals(listOf(studio, live), ranker.rank(listOf(live, studio)))
    }

    @Test fun latinMedkidSpellingsRankMadk1dAbove900WithoutRegressingCyrillic() {
        val madk1d = artist("madk1d", "madk1d")
        val distractor = artist("medkit", "Medkit Boys")
        for (query in listOf("medkid", "madkid", "med kid", "mad kid", "медкид")) {
            val ranker = SmartSearchRanker(query)
            assertTrue("$query must score madk1d above 900", ranker.score(madk1d) > 900)
            assertEquals(query, madk1d, ranker.rank(listOf(distractor, madk1d)).first())
        }
    }

    @Test fun transliterationVariantMatchesAcrossScriptsAbove900() {
        val cyrillic = artist("miyagi-cy", "Мияги")
        assertTrue(SmartSearchRanker("miyagi").score(cyrillic) > 900)
        assertTrue(SmartSearchRanker("мияги").score(artist("miyagi-la", "Miyagi")) > 900)
    }

    @Test fun aud048PunctuationQueryStillRanksMatchingSymbolTracks() {
        val exact = recording("bang", "!!!", "Artist")
        val other = recording("plain", "Normal Title", "Artist")
        val ranker = SmartSearchRanker("!!!")
        assertTrue(ranker.isRelevant(exact))
        assertFalse(ranker.isRelevant(other))
        assertEquals(listOf(exact), ranker.rank(listOf(other, exact)).filter(ranker::isRelevant))
    }

    @Test fun shortNormalizedQueriesKeepOnlyExactPaths() {
        val ranker = SmartSearchRanker("ab")
        assertEquals(1000, ranker.score("AB", "Someone"))
        assertEquals(968, ranker.score("Song", "AB"))
        assertEquals(964, ranker.score("Song", "Someone", "AB"))
        // Prefix and phrase matches are not enough below three normalized characters.
        assertEquals(0, ranker.score("Abba Song Ab", "Someone"))
        assertEquals(0, ranker.score("Abacus", "Someone"))
        assertFalse(ranker.isRelevant(recording("prefix", "Abba Song Ab", "Someone")))

        val single = SmartSearchRanker("a")
        assertEquals(1000, single.score("A", "Someone"))
        assertEquals(0, single.score("A B", "Someone"))
        assertEquals(968, single.score("Song", "A"))
    }

    @Test fun punctuationQueriesStillRankThroughStyledAndCompatiblePaths() {
        // P!nk folds to the styled form "pink"; 10:13 keeps its digits as an exact title.
        val pink = recording("pink", "Pink", "Someone")
        val pinkRanker = SmartSearchRanker("P!nk")
        assertTrue(pinkRanker.isRelevant(pink))
        assertEquals(pink, pinkRanker.rank(listOf(recording("other", "Plain Title", "Someone"), pink)).first())

        val timed = recording("timed", "10:13", "Someone")
        val timedRanker = SmartSearchRanker("10:13")
        assertEquals(1000, timedRanker.score(timed))
        assertEquals(timed, timedRanker.rank(listOf(recording("other2", "10:12", "Someone"), timed)).first())

        // "!!!" has an empty normalized form and uses the compatible-text path.
        val bang = recording("bang", "!!!", "Artist")
        val bangRanker = SmartSearchRanker("!!!")
        assertEquals(1000, bangRanker.score(bang))
        assertTrue(bangRanker.isRelevant(bang))
    }

    private fun recording(id: String, title: String, artist: String, source: String = "soundcloud") =
        MusicSearchHit.Recording(Track("$source:$id", title, artist, album = "First Release", durationMs = 221_000,
            source = source, sourceId = id))

    private fun artist(id: String, title: String) =
        MusicSearchHit.Catalog(CatalogArtist(CatalogKey("soundcloud", id), title))
}
