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

    private fun recording(id: String, title: String, artist: String, source: String = "soundcloud") =
        MusicSearchHit.Recording(Track("$source:$id", title, artist, album = "First Release", durationMs = 221_000,
            source = source, sourceId = id))

    private fun artist(id: String, title: String) =
        MusicSearchHit.Catalog(CatalogArtist(CatalogKey("soundcloud", id), title))
}
