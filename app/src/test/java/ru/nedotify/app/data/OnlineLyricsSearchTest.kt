package ru.nedotify.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OnlineLyricsSearchTest {
    @Test fun findsTwoDifferentSongsWithTheSameWordsAndDropsRemixesAndUnrelatedHits() = runBlocking {
        MockWebServer().use { server ->
            val phrase = "Я смотрю на город, согретый дождём"
            val hits = JSONArray()
                .put(hit("USABC2600001", "Quiet Roof", "Independent Musician", phrase))
                .put(hit("USABC2600002", "Другое утро", "Тихий голос", phrase))
                .put(hit("USABC2600003", "Quiet Roof (Club Remix)", "Independent Musician", phrase))
                .put(hit("USABC2600004", "Что-то ещё", "Новый артист", "По дорогам где нет фонарей"))
                .put(hit("invalid/path", "Bad identifier", "Test", phrase))
            server.enqueue(MockResponse().setBody(JSONObject().put("hits", hits).toString()))
            val provider = OnlineLyricsSearch(MusicNetwork(), SearchProviderBudget(), lrcRed = server.url("/"))
            val results = provider.lrcRed("СМОТРЮ на город согретый дождем")

            assertEquals(listOf("Quiet Roof", "Другое утро"), results.map { it.metadata.title })
            assertTrue(results.all { it.confidence == 100 })
            val evidence = results.first().evidence
            assertEquals("https://lrc.red/s/USABC2600001", evidence.sourceUrl)
            assertTrue("дождём" in evidence.highlights.map { evidence.fragment.substring(it) })
            val request = server.takeRequest()
            assertEquals("lyrics", request.requestUrl?.queryParameter("in"))
            assertTrue(request.getHeader("User-Agent").orEmpty().startsWith("Soneth Android"))
        }
    }

    @Test fun unisonVerifiesReorderedMisspelledWordsAgainstTtmlNotSearchMetadata() = runBlocking {
        MockWebServer().use { server ->
            val id = "abcdefghijk"
            val data = JSONObject().put("videoId", id).put("song", "Small Ensemble").put("artist", "Signe")
                .put("format", "ttml").put("duration", 160)
                .put("lyrics", "<tt><body><p>We watch silver lanterns</p><p>under quiet bridges</p></body></tt>")
                .put("submitter", JSONObject().put("displayName", "Curator").put("keyId", "known-key"))
            server.enqueue(MockResponse().setBody(JSONObject().put("success", true)
                .put("data", JSONArray().put(data)).toString()))
            repeat(2) {
                server.enqueue(MockResponse().setBody(JSONObject().put("success", true).put("data", data).toString()))
            }
            val provider = OnlineLyricsSearch(MusicNetwork(), SearchProviderBudget(), unison = server.url("/"))
            assertEquals(listOf(id), provider.unisonCandidates("lantrens silver quiet bridges"))
            val result = checkNotNull(provider.unisonMatch("lantrens silver quiet bridges", id))
            assertTrue(result.confidence in 56..93)
            assertEquals("https://unison.betterlyrics.org/curator/known-key", result.evidence.contributorUrl)
            assertNull(provider.unisonMatch("small ensemble", id))
        }
    }

    @Test fun explicitSearchAcceptsShortForeignFragmentsAndRanksExactMatchesFirst() = runBlocking {
        val short = "doux ciel"
        assertFalse(lyricsQueryLooksLikeFragment(short))
        assertEquals(100, lyricTextConfidence(short, "Ce doux ciel, toujours bleu"))
        assertNull(lyricTextConfidence(short, "Un ciel avec une belle lumière"))
        val exact = MusicSearchHit.Recording(Track("first", "Ce matin", source = "local"),
            lyricsMatch = true, lyricsConfidence = 100)
        val metadataMatch = MusicSearchHit.Recording(Track("second", short, source = "local"),
            lyricsMatch = true, lyricsConfidence = 80)
        assertEquals(listOf(exact, metadataMatch), SmartSearchRanker(short).rank(listOf(metadataMatch, exact), lyricsOnly = true))
    }

    @Test fun matchesCyrillicArtistMetadataAndRejectsWrongArtistVersionAndDuration() {
        val metadata = CatalogTrack("lrc.red", "key", "Северный сад (2022 Remaster)", listOf("Kipelov"), durationMs = 180_000)
        val correct = Track("youtube:original", "Северный сад", "Кипелов", durationMs = 182_000,
            source = "youtube", sourceId = "original")
        val wrongArtist = correct.copy(id = "youtube:wrong", sourceId = "wrong", artist = "Другой автор")
        val cover = correct.copy(id = "youtube:cover", sourceId = "cover", title = "Северный сад (Cover)")
        val long = correct.copy(id = "youtube:long", sourceId = "long", durationMs = 230_000)
        assertNull(matchLyricsRecording(metadata, listOf(wrongArtist, cover, long)))
        assertEquals(correct, matchLyricsRecording(metadata, listOf(wrongArtist, correct, cover, long)))
    }

    private fun hit(isrc: String, title: String, artist: String, line: String) =
        JSONObject().put("isrc", isrc).put("title", title).put("artist", artist)
            .put("duration", 180).put("line", line)
}
