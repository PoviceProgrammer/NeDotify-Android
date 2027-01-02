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
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import ru.nedotify.app.testing.FixtureStorageContext

@RunWith(AndroidJUnit4::class)
class SmartSearchProviderIntegrationTest {
    @Test fun exactAndExpandedSearchHaveBoundedTrafficAndOfflineDoesNotUseAnyProvider() = runBlocking {
        val requests = AtomicInteger()
        val pageRequests = AtomicInteger()
        withRepository(network(requests, pageCalls = pageRequests)) { repository, _ ->
            val exact = measure(repository, "Blue Hour", requests)
            assertTrue(pageRequests.get() <= 20)
            val pagedOriginal = measure(repository, "Blue Hour", requests, originalOnly = true)
            val beforeExpanded = pageRequests.get()
            val expanded = measure(repository, "мад кид", requests)
            assertTrue("expanded pages=${pageRequests.get()-beforeExpanded}", pageRequests.get()-beforeExpanded <= 20)
            val original = measure(repository, "мад кид", requests, originalOnly = true)
            val missing = measure(repository, "Nobody has released this album", requests)
            val offline = measure(repository, "мад кид", requests, offline = true)

            assertTrue(exact.hits.any { it is MusicSearchHit.Recording && it.track.title == "Blue Hour" })
            assertTrue("exact calls=${exact.calls}", exact.calls in 1..20)
            assertTrue("original calls=${pagedOriginal.calls}", pagedOriginal.calls <= 20)
            assertEquals(exact.hits.filterIsInstance<MusicSearchHit.Recording>().map { it.track.id }.distinct(),
                pagedOriginal.hits.filterIsInstance<MusicSearchHit.Recording>().map { it.track.id }.distinct())
            assertTrue("expanded transport searches=${expanded.calls}", expanded.calls in 1..24)
            assertTrue(expanded.hits.any { it is MusicSearchHit.Recording && it.track.artist == "madk1d" })
            assertEquals("madk1d", expanded.suggestion?.lowercase())
            assertTrue(original.hits.isEmpty())
            assertTrue("original calls=${original.calls}", original.calls <= 20)
            assertTrue(missing.hits.isEmpty())
            assertTrue(missing.calls <= 24) // page budget plus lyric index and bounded metadata lookup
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

    @Test fun shownSectionCanLoadOnlyItsNextPageAndFindPublicAndLocalPlaylists() = runBlocking {
        val requests = AtomicInteger()
        val pageRequests = AtomicInteger()
        withRepository(network(requests, pageCalls = pageRequests)) { repository, _ ->
            repository.dao.putPlaylist(Playlist("local-mix", "Evening Mix"))
            val playlists = measure(repository, "Evening Mix", requests)
                .hits.filterIsInstance<MusicSearchHit.Playlist>()
            assertEquals(setOf("local", "soundcloud"), playlists.map { it.source }.toSet())
            val first = repository.searchEverywhere("Paper Sky", offline = false) { 0L }.toList()
            val cursor = first.filterIsInstance<SearchBatch.Continuation>().mapNotNull { it.next }
                .single { it.provider == "soundcloud" && it.kind == null }
            val before = requests.get()
            val more = repository.searchEverywhere("Paper Sky", false, false, listOf(cursor)) { 0L }.toList()
            assertEquals(1, requests.get() - before)
            assertTrue(more.filterIsInstance<SearchBatch.Results>().flatMap { it.hits }
                .filterIsInstance<MusicSearchHit.Recording>().any { it.track.title == "Paper Sky Live" })
            assertTrue(SearchBatch.Continuation(cursor, null) in more)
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

    @Test fun onlineLyricMatchUsesStandardPlaybackDownloadAndLibraryPaths() = runBlocking {
        val requests = AtomicInteger()
        withRepository(network(requests, lyricsStatus = 200)) { repository, _ ->
            val query = "fireflies beneath the winter sky"
            val hits = repository.searchEverywhere(query, false, false, lyricsOnly = true) { 0L }.toList()
                .filterIsInstance<SearchBatch.Results>().flatMap { it.hits }.filterIsInstance<MusicSearchHit.Recording>()
            val match = hits.last()
            assertEquals(1, hits.map { it.track.id }.distinct().size)
            val track = match.track
            assertEquals("soundcloud:42", track.id)
            assertEquals(true, match.cataloguePlayable)
            assertEquals(100, match.lyricsConfidence)
            assertEquals("lrc.red", match.lyricEvidence?.source)
            assertEquals(track.id, repository.prepareVerifiedPlayback(listOf(track), track.id).single().id)
            assertEquals(track.title, repository.dao.track(track.id)?.title)
            assertEquals("https://media.sndcdn.com/test.mp3", repository.resolveForDownload(track).url)

            val automatic = measure(repository, query, requests)
            assertTrue(automatic.hits.filterIsInstance<MusicSearchHit.Recording>().any { it.track.id == track.id && it.lyricsMatch })
        }
    }

    @Test fun primaryLyricsFailureFallsBackToUnisonAndOfflineDoesNotQueryIt() = runBlocking {
        val requests = AtomicInteger()
        withRepository(network(requests, lyricsStatus = 503)) { repository, _ ->
            val query = "fireflies beneath the winter sky"
            val before = requests.get()
            val offline = repository.searchEverywhere(query, true, false, lyricsOnly = true) { 0L }.toList()
            assertTrue(offline.isEmpty())
            assertEquals(before, requests.get())
            val batches = repository.searchEverywhere(query, false, false, lyricsOnly = true) { 0L }.toList()
            val match = batches.filterIsInstance<SearchBatch.Results>().flatMap { it.hits }
                .filterIsInstance<MusicSearchHit.Recording>().last()
            assertEquals("Unison", match.lyricEvidence?.source)
            assertEquals("soundcloud:42", match.track.id)
            assertTrue(SearchBatch.Unavailable in batches)
        }
    }

    @Test fun yandexCachedLyricsAndMissingCopiesNeverUseNetworkAndOfflineHasZeroTransportCalls() = runBlocking {
        val calls = AtomicInteger()
        val forbidden = AtomicInteger()
        val searchCalls = AtomicInteger()
        withRepository(network(searchCalls, lyricsStatus = 200, allCalls = calls, forbiddenCalls = forbidden)) { repository, root ->
            val remote = Track("yandex:123", "Blue Hour", "Soneth Studio", durationMs = 180_000,
                source = "yandex", sourceId = "123", coverUrl = "https://avatars.yandex.net/example")
            val missing = remote.copy(id = "yandex:124", sourceId = "124", localUri = Uri.fromFile(File(root, "missing.mp3")).toString())
            repository.dao.putTrack(remote)
            repository.dao.putTrack(missing)
            assertTrue(repository.lyrics.lyrics(remote).lines.isNotEmpty())
            // A real, decodable PCM container and a non-empty corrupt file.
            fun wav(): ByteArray {
                val samples = 8_000
                return java.nio.ByteBuffer.allocate(44 + samples * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                    put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVEfmt ".toByteArray())
                    putInt(16); putShort(1); putShort(1); putInt(8_000); putInt(16_000); putShort(2); putShort(16)
                    put("data".toByteArray()); putInt(samples * 2)
                    repeat(samples) { putShort(0) }
                }.array()
            }
            val valid = remote.copy(id = "yandex:125", sourceId = "125", title = "Local Yandex Fixture",
                durationMs = 1_000, localUri = Uri.fromFile(File(root, "verified.wav").apply { writeBytes(wav()) }).toString())
            val corrupt = remote.copy(id = "yandex:126", sourceId = "126", title = "Corrupt Yandex Fixture",
                localUri = Uri.fromFile(File(root, "corrupt.mp3").apply { writeBytes(byteArrayOf(1,2,3)) }).toString())
            repository.dao.putTrack(valid)
            repository.dao.putTrack(corrupt)
            val before = calls.get()
            val local = repository.searchEverywhere("Local Yandex Fixture", true) { 0L }.toList()
                .filterIsInstance<SearchBatch.Results>().flatMap { it.hits }.filterIsInstance<MusicSearchHit.Recording>()
            assertTrue(local.any { it.track.id == valid.id && it.track.coverUrl.isBlank() })
            val bad = repository.searchEverywhere("Corrupt Yandex Fixture", true) { 0L }.toList()
                .filterIsInstance<SearchBatch.Results>().flatMap { it.hits }.filterIsInstance<MusicSearchHit.Recording>()
            assertFalse(bad.any { it.track.id == corrupt.id })
            val offline = repository.searchEverywhere("Blue Hour", true) { 0L }.toList()
            assertEquals(before, calls.get())
            assertTrue(offline.filterIsInstance<SearchBatch.Results>().flatMap { it.hits }
                .filterIsInstance<MusicSearchHit.Recording>().none { it.track.source == "yandex" })
            val lyrics = repository.searchEverywhere("fireflies beneath the winter sky", false, false, lyricsOnly = true) { 0L }.toList()
            assertTrue(lyrics.filterIsInstance<SearchBatch.Results>().flatMap { it.hits }
                .filterIsInstance<MusicSearchHit.Recording>().none { it.track.source == "yandex" })
            assertEquals(0, forbidden.get())
        }
    }

    @Test fun localSearchWithTenThousandRowsMeasuresWarmEndToEndLatency() = runBlocking {
        val calls = AtomicInteger()
        withRepository(network(calls)) { repository, root ->
            val uri = Uri.fromFile(File(root, "fixture.mp3").apply { writeBytes(byteArrayOf(1)) }).toString()
            repository.dao.ensureTracks((0 until 10_000).map { index ->
                Track("local:perf-$index", "Synthetic Song $index", "Fixture Artist ${index % 100}",
                    "Fixture Album ${index / 100}", durationMs = 180_000, source = "local", localUri = uri)
            })
            assertTrue(repository.searchLocalResults("Synthetic Song 1234", false, true) { 0L }.isNotEmpty())
            val timings = (0 until 30).map { index ->
                val expected = index * 313
                val start = System.nanoTime()
                val query = when (index % 10) {
                    7 -> "Synthetc Song $expected"
                    8 -> "Fixture Artist ${expected % 100} Synthetic Song $expected"
                    9 -> "Fixture Artist ${expected % 100}"
                    else -> "Synthetic Song $expected"
                }
                val results = repository.searchLocalResults(query, false, true) { 0L }
                val time = (System.nanoTime() - start) / 1_000_000
                assertTrue(results.filterIsInstance<MusicSearchHit.Recording>().any {
                    if (index % 10 == 9) it.track.artist == "Fixture Artist ${expected % 100}" else it.track.id == "local:perf-$expected"
                })
                time
            }.sorted()
            val p95 = timings[(timings.size * 95 + 99) / 100 - 1]
            android.util.Log.i("SmartSearchFixture", "LOCAL_E2E rows=10000 p50=${timings[timings.size / 2]} p95=$p95")
            assertEquals(0, calls.get())
            assertTrue("p95=$p95 ms", p95 <= 150)
        }
    }

    @Test fun liveLyricsSearchFindsTheExampleSongs() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("lyricsLiveSources") == "true")
        val examples = listOf(
            "I got my head out the sunroof" to "Sunroof",
            "Я свободен словно птица в небесах" to "Я свободен",
            "Never gonna give you up" to "Never Gonna Give You Up",
        )
        val missing = mutableListOf<String>()
        withRepository(MusicNetwork()) { repository, _ ->
            for ((query, expected) in examples) {
                val batches = repository.searchEverywhere(query, false, false, lyricsOnly = true) { 0L }.toList()
                val hits = batches.filterIsInstance<SearchBatch.Results>().flatMap { it.hits }
                    .filterIsInstance<MusicSearchHit.Recording>()
                val match = hits.firstOrNull { searchText(expected) in searchText(it.track.title) && it.lyricsMatch }
                if (match == null) missing += expected
                android.util.Log.i("LyricsSearchLive", "$expected: ${match?.track?.source ?: "missing"} " +
                    "audio=${match?.cataloguePlayable} partial=${SearchBatch.Unavailable in batches}")
            }
        }
        assertTrue("Missing live matches: $missing", missing.isEmpty())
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

    private fun network(
        requests: AtomicInteger, limitYouTube: AtomicInteger? = null, lyricsStatus: Int? = null,
        allCalls: AtomicInteger = AtomicInteger(), forbiddenCalls: AtomicInteger = AtomicInteger(),
        pageCalls: AtomicInteger = AtomicInteger(),
    ) =
        MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            allCalls.incrementAndGet()
            val host = request.url.host
            if (SearchSourcePolicy.forbiddenHost(host)) {
                forbiddenCalls.incrementAndGet()
                throw AssertionError("Forbidden Yandex search transport: $host")
            }
            val path = request.url.encodedPath
            if (path.startsWith("/search") || path.endsWith("/search") || path == "/api/get") requests.incrementAndGet()
            val isPage = when (host) {
                "music.youtube.com" -> path.endsWith("/search") &&
                    request.body?.let { body -> Buffer().apply { body.writeTo(this) }.readUtf8().contains("\"params\"") } == true
                "api-v2.soundcloud.com" -> path.startsWith("/search/") &&
                    request.url.queryParameter("linked_partitioning") == "true"
                "api.deezer.com", "itunes.apple.com", "rus.hitmos.fm", "lmusic.kz" -> path.startsWith("/search")
                else -> false
            }
            if (isPage) pageCalls.incrementAndGet()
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
                        path == "/search/tracks" && query == "Soneth Studio Blue Hour" && lyricsStatus != null ->
                            soundCloud("Blue Hour", "Soneth Studio")
                        path == "/tracks/42" && lyricsStatus != null ->
                            JSONObject(soundCloud("Blue Hour", "Soneth Studio")).getJSONArray("collection").getJSONObject(0).toString()
                        path == "/search/tracks" && query == "Paper Sky" && offset == 0 ->
                            soundCloud("Paper Sky", "Soneth Studio").dropLast(1) +
                                ""","next_href":"https://api-v2.soundcloud.com/search/tracks?offset=1"}"""
                        path == "/search/tracks" && query == "Paper Sky" && offset == 1 ->
                            soundCloud("Paper Sky Live", "Soneth Studio", id = 43)
                        path == "/search/sets" && query == "Evening Mix" ->
                            """{"collection":[{"kind":"playlist","id":43,"title":"Evening Mix","permalink_url":"https://soundcloud.com/soneth/sets/evening","track_count":12}]}"""
                        path == "/search/tracks" && query.equals("madk1d", true) ->
                        soundCloud("Night Letters", "madk1d")
                        else -> """{"collection":[]}"""
                    }
                    if (query == "Blue Hour" && offset < 2)
                        page.dropLast(1) + ""","next_href":"https://api-v2.soundcloud.com$path?offset=${offset + 1}"}"""
                    else page
                }
                "musicbrainz.org" -> """{"artists":[]}"""
                "media.sndcdn.com" -> return@addInterceptor response.body(byteArrayOf(73, 68, 51, 0, 0, 0, 0, 0, 0, 0).toResponseBody("audio/mpeg".toMediaType())).build()
                "api.soundcloud.com" -> """{"url":"https://media.sndcdn.com/test.mp3"}"""
                "lrc.red" -> when (lyricsStatus) {
                    200 -> """{"hits":[{"isrc":"USABC2600001","title":"Blue Hour","artist":"Soneth Studio","duration":180,"line":"Fireflies beneath the winter sky"}]}"""
                    503 -> { response.code(503); "{}" }
                    else -> """{"hits":[]}"""
                }
                "unison.betterlyrics.org" -> when {
                    lyricsStatus != 503 -> """{"success":true,"data":[]}"""
                    path.endsWith("/search") -> """{"success":true,"data":[{"videoId":"abcdefghijk"}]}"""
                    else -> """{"success":true,"data":{"videoId":"abcdefghijk","song":"Blue Hour","artist":"Soneth Studio","duration":180,"format":"plain","lyrics":"Fireflies beneath the winter sky"}}"""
                }
                "lrclib.net" -> """{"trackName":"Blue Hour","artistName":"Soneth Studio","duration":180,"plainLyrics":"Fireflies beneath the winter sky","syncedLyrics":"[00:01.00]Fireflies beneath the winter sky"}"""
                else -> throw java.io.IOException("Unexpected request: " + request.url)
            }
            response.body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())

    private fun soundCloud(title: String, artist: String, id: Int = 42) =
        """{"collection":[{"id":$id,"streamable":true,"policy":"ALLOW","title":"$title","duration":180000,"user":{"username":"$artist"},"media":{"transcodings":[{"url":"https://api.soundcloud.com/audio","format":{"protocol":"progressive"}}]}}]}"""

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
