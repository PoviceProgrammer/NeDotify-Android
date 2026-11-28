package ru.nedotify.app.data

import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import ru.nedotify.app.testing.FixtureStorageContext

@RunWith(AndroidJUnit4::class)
class SmartSearchProviderIntegrationTest {
    @Test fun exactAndExpandedSearchHaveBoundedTrafficAndOfflineDoesNotUseAnyProvider() = runBlocking {
        val requests = AtomicInteger()
        withRepository(network(requests)) { repository, _ ->
            val exact = measure(repository, "Blue Hour", requests)
            val pagedOriginal = measure(repository, "Blue Hour", requests, originalOnly = true)
            val expanded = measure(repository, "мад кид", requests)
            val original = measure(repository, "мад кид", requests, originalOnly = true)
            val missing = measure(repository, "Nobody has released this album", requests)
            val offline = measure(repository, "мад кид", requests, offline = true)

            assertTrue(exact.hits.any { it is MusicSearchHit.Recording && it.track.title == "Blue Hour" })
            assertEquals(10, exact.calls)
            assertEquals(22, pagedOriginal.calls)
            assertEquals(exact.hits.filterIsInstance<MusicSearchHit.Recording>().map { it.track.id }.distinct(),
                pagedOriginal.hits.filterIsInstance<MusicSearchHit.Recording>().map { it.track.id }.distinct())
            assertEquals(16, expanded.calls)
            assertTrue(expanded.hits.any { it is MusicSearchHit.Recording && it.track.artist == "madk1d" })
            assertEquals("madk1d", expanded.suggestion?.lowercase())
            assertTrue(original.hits.isEmpty())
            assertEquals(10, original.calls)
            assertTrue(missing.hits.isEmpty())
            assertTrue(missing.calls <= 18)
            assertTrue(offline.hits.isEmpty())
            assertEquals(0, offline.calls)

            val originalRuns = mutableListOf<Measured>()
            val smartRuns = mutableListOf<Measured>()
            repeat(6) { index ->
                for (raw in if (index % 2 == 0) listOf(true, false) else listOf(false, true)) {
                    val measured = measure(repository, "Blue Hour", requests, originalOnly = raw)
                    if (raw) originalRuns += measured else smartRuns += measured
                }
            }
            android.util.Log.i("SmartSearchFixture", "paired original " + summarize(originalRuns) +
                " smart " + summarize(smartRuns))
        }
    }

    @Test fun exhaustedSourceDoesNotLoseWorkingProviderAndKeepsItsCooldownAcrossSearches() = runBlocking {
        val requests = AtomicInteger()
        val limited = AtomicInteger()
        withRepository(network(requests, limited)) { repository, _ ->
            val result = measure(repository, "Blue Hour", requests)
            assertTrue(result.hits.any { it is MusicSearchHit.Recording && it.track.source == "soundcloud" })
            assertTrue(result.partial)
            assertEquals(1, limited.get())
            measure(repository, "Blue Hour", requests)
            assertEquals(1, limited.get())
        }
    }

    @Test fun findsACachedLyricInOfflineStorageAndRetainsTheRealTrack() = runBlocking {
        val requests = AtomicInteger()
        withRepository(network(requests)) { repository, root ->
            val media = File(root, "fixture.mp3").apply { writeBytes(byteArrayOf(1)) }
            val track = Track("local:blue", "Blue Hour", "Soneth Studio", durationMs = 180_000, source = "local",
                localUri = Uri.fromFile(media).toString())
            repository.dao.putTrack(track)
            assertTrue(repository.lyrics.lyrics(track).lines.isNotEmpty())
            val result = measure(repository, "fireflies beneath the winter sky", requests, offline = true)
            assertEquals(0, result.calls)
            assertEquals(track.id, result.hits.filterIsInstance<MusicSearchHit.Recording>()
                .single { it.lyricsMatch }.track.id)
            val typo = measure(repository, "Bule Hor", requests, offline = true)
            assertEquals(0, typo.calls)
            assertTrue(typo.hits.filterIsInstance<MusicSearchHit.Recording>().any { it.track.id == track.id })
        }
    }

    private data class Measured(
        val hits: List<MusicSearchHit>,
        val suggestion: String?,
        val calls: Int,
        val partial: Boolean,
        val firstMs: Long,
        val totalMs: Long,
    )

    private suspend fun measure(
        repository: LibraryRepository,
        query: String,
        requests: AtomicInteger,
        offline: Boolean = false,
        originalOnly: Boolean = false,
    ): Measured {
        val before = requests.get()
        val start = System.nanoTime()
        var firstHit = -1L
        val batches = repository.searchEverywhere(query, offline, originalOnly) { 0L }.onEach {
            if (firstHit < 0 && it is SearchBatch.Results && it.hits.isNotEmpty()) {
                firstHit = (System.nanoTime() - start) / 1_000_000
            }
        }.toList()
        val rows = batches.filterIsInstance<SearchBatch.Results>()
        val calls = requests.get() - before
        val total = (System.nanoTime() - start) / 1_000_000
        android.util.Log.i("SmartSearchFixture", "query=$query originalOnly=$originalOnly offline=$offline calls=$calls firstMs=$firstHit totalMs=" +
            total)
        return Measured(rows.flatMap { it.hits }, rows.firstNotNullOfOrNull { it.suggestedQuery }, calls,
            SearchBatch.Unavailable in batches, firstHit, total)
    }

    private fun summarize(runs: List<Measured>): String {
        fun median(values: List<Long>): Long = values.sorted()[values.size / 2]
        return "calls=" + runs.map { it.calls }.distinct() + " medianFirstMs=" + median(runs.map { it.firstMs }) +
            " medianTotalMs=" + median(runs.map { it.totalMs })
    }

    private fun network(requests: AtomicInteger, limitYouTube: AtomicInteger? = null) =
        MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val host = request.url.host
            val path = request.url.encodedPath
            if (path.startsWith("/search") || path.endsWith("/search") || path == "/api/get") requests.incrementAndGet()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
            val body = when (host) {
                "music.youtube.com" -> if (limitYouTube != null) {
                    limitYouTube.incrementAndGet()
                    response.code(429).addHeader("Retry-After", "90")
                    "{}"
                } else {
                    val query = request.body?.let { buffer ->
                        JSONObject(Buffer().apply { buffer.writeTo(this) }.readUtf8()).optString("query")
                    }.orEmpty()
                    val cursor = request.url.queryParameter("continuation")
                    val continuation = if (query != "Blue Hour" || cursor == "page2") "" else {
                        val next = if (cursor == null) "page1" else "page2"
                        ""","continuations":[{"nextContinuationData":{"continuation":"$next"}}]"""
                    }
                    val shelf = """{"contents":[]$continuation}"""
                    if (cursor == null)
                        """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":$shelf}]}}}}]}}}"""
                    else """{"continuationContents":{"musicShelfContinuation":$shelf}}"""
                }
                "api.deezer.com" -> """{"data":[]}"""
                "itunes.apple.com" -> """{"results":[]}"""
                "rus.hitmos.fm", "lmusic.kz" -> "<html></html>"
                "soundcloud.com" -> """<script src="https://a-v2.sndcdn.com/assets/search.js"></script>"""
                "a-v2.sndcdn.com" -> """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
                "api-v2.soundcloud.com" -> {
                    val query = request.url.queryParameter("q")
                    val offset = request.url.queryParameter("offset")?.toIntOrNull() ?: 0
                    val page = when {
                        path == "/search/tracks" && query == "Blue Hour" && offset == 0 -> soundCloud("Blue Hour", "Soneth Studio")
                        path == "/search/tracks" && query.equals("madk1d", true) ->
                        soundCloud("Night Letters", "madk1d")
                        else -> """{"collection":[]}"""
                    }
                    if (query == "Blue Hour" && offset < 2)
                        page.dropLast(1) + ""","next_href":"https://api-v2.soundcloud.com$path?offset=${offset + 1}"}"""
                    else page
                }
                "lrclib.net" -> """{"trackName":"Blue Hour","artistName":"Soneth Studio","duration":180,"plainLyrics":"Fireflies beneath the winter sky","syncedLyrics":"[00:01.00]Fireflies beneath the winter sky"}"""
                else -> throw java.io.IOException("Unexpected request: " + request.url)
            }
            response.body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())

    private fun soundCloud(title: String, artist: String) =
        """{"collection":[{"id":42,"streamable":true,"policy":"ALLOW","title":"$title","duration":180000,"user":{"username":"$artist"},"media":{"transcodings":[{"url":"https://api.soundcloud.com/audio","format":{"protocol":"progressive"}}]}}]}"""

    private suspend fun withRepository(network: MusicNetwork, block: suspend (LibraryRepository, File) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "smart-search-").toFile()
        val context = FixtureStorageContext(base, root)
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            block(LibraryRepository(context, database.library(), Preferences(context), network), root)
        } finally {
            database.close()
            root.deleteRecursively()
        }
    }
}
