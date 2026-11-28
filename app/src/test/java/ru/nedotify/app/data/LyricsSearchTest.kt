package ru.nedotify.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LyricsSearchTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun ranksContiguousLinesAboveFuzzyAndIgnoresTermsInDistantVerses() = runTest {
        val exact = document("exact", "Город у старой пристани.\nЗажигает тихие огни.")
        val fuzzy = document("fuzzy", "Пристани старой город рядом зажигает огни")
        val distant = document("distant", "Город зажигает огни. ${"Далеко бродит утренний ветер. ".repeat(7)}У старой пристани.")
        val documents = listOf(distant, fuzzy, exact)
        val provider = CachedLyricsSearchProvider { documents }

        val matches = provider.search("СТАРОЙ пристани,\nзажигает тихие огни")

        assertEquals(listOf("exact", "fuzzy"), matches.map { it.track.id })
        assertEquals(100, matches.first().confidence)
        assertTrue(matches.last().confidence < 95)
    }

    @Test fun findsApproximateLyricsWithWordFormsMissingWordReorderingAndTypo() = runTest {
        val provider = CachedLyricsSearchProvider { listOf(document("track", "Ночная дорога опять приближается город")) }

        val result = provider.search("ночными горолд дорогами приближается").single()

        assertEquals("track", result.track.id)
        assertTrue(result.confidence in 56..93)
    }

    @Test fun findsRomanizedLateLinesBeyondTheMetadataNormalizationLimit() = runTest {
        val distantLine = "Изумрудный парус встречает зарю"
        val text = "На берегу спокойно ходят волны.\n".repeat(22) + distantLine
        val provider = CachedLyricsSearchProvider { listOf(document("track", text)) }

        assertEquals(100, provider.search(distantLine).single().confidence)
        assertEquals(95, provider.search("izumrudnyy parus vstrechaet zaryu").single().confidence)
    }

    @Test fun shortOrGenericQuerySkipsTheCacheLoader() = runTest {
        var calls = 0
        val provider = CachedLyricsSearchProvider { calls++; emptyList() }

        assertFalse(lyricsQueryLooksLikeFragment("Miyagi"))
        assertTrue(provider.search("Miyagi").isEmpty())
        assertTrue(provider.search("la la la la la").isEmpty())
        assertEquals(0, calls)
    }

    @Test fun olderFilesUseKnownTrackKeysAndExpireAlongsideNewSearchEntries() = runTest {
        val cache = LyricsDiskCache(temporary.newFolder())
        val legacy = track("legacy")
        val modern = track("modern")
        cache.write(lyricsCacheKey(legacy), LyricsResult("Серебряная дорога до рассвета"), 20_000)
        cache.write(lyricsCacheKey(modern), LyricsResult(lines = listOf(LrcLine(10, "Видишь серебряную дорогу"))), 40_000, modern)
        var time = 10_000L
        val client = LyricsClient(MusicNetwork(), now = { time }, disk = cache)
        val provider = CachedLyricsSearchProvider { client.searchDocuments { listOf(legacy) } }

        assertEquals(legacy.id, provider.search("серебряная дорога до рассвета").first().track.id)
        assertEquals(modern.id, provider.search("видишь серебряную дорогу").first().track.id)
        time = 21_000
        assertTrue(provider.search("серебряная дорога до рассвета").none { it.track.id == legacy.id })
        assertEquals(modern.id, provider.search("видишь серебряную дорогу").first().track.id)
        time = 41_000
        assertTrue(provider.search("видишь серебряную дорогу").isEmpty())
    }

    @Test fun offlineSearchUsesOnlyTheCacheAndSeesLyricsOpenedAfterAnEmptySearch() = runTest {
        MockWebServer().use { server ->
            val disk = LyricsDiskCache(temporary.newFolder())
            val endpoint = server.url("/get").toString()
            val client = LyricsClient(MusicNetwork(), now = { 10_000 }, disk = disk, endpoint = endpoint)
            val provider = CachedLyricsSearchProvider { client.searchDocuments() }
            val query = "серебряная дорога до рассвета"
            assertTrue(provider.search(query).isEmpty())
            assertEquals(0, server.requestCount)

            server.enqueue(MockResponse().setBody(JSONObject().put("plainLyrics", query).toString()))
            val track = track("new")
            client.lyrics(track)
            assertEquals(track.id, provider.search(query).single().track.id)

            val restarted = LyricsClient(MusicNetwork(), now = { 10_000 }, disk = disk, endpoint = endpoint)
            val reverseSearch = CachedLyricsSearchProvider { restarted.searchDocuments() }
            assertEquals(track.id, reverseSearch.search(query).single().track.id)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun cancelledLoadReleasesTheProviderForTheNextQuery() = runTest {
        val started = CompletableDeferred<Unit>()
        val provider = CachedLyricsSearchProvider {
            if (started.complete(Unit)) awaitCancellation()
            listOf(document("track", "Посмотри на серебряную дорогу"))
        }
        val first = async { provider.search("вспомни другую длинную песню") }
        started.await()
        first.cancelAndJoin()

        assertEquals("track", provider.search("посмотри на серебряную дорогу").single().track.id)
    }

    private fun track(id: String) = Track(id, "Название $id", "Исполнитель", source = "local", addedAt = 0)
    private fun document(id: String, text: String) = LyricsSearchDocument(track(id), text, Long.MAX_VALUE)
}
