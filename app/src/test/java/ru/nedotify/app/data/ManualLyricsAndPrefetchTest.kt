package ru.nedotify.app.data

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ManualLyricsAndPrefetchTest {
    @get:Rule val temp = TemporaryFolder()

    private val track = Track("yt:abc", "Night Call", "Kavinsky", durationMs = 258_000L, source = "youtube", addedAt = 0L)

    private fun endpoints(server: MockWebServer) = LyricsEndpoints(
        lrclibSearch = server.url("/lrclib/search").toString(),
        neteaseSearch = server.url("/netease/search").toString(),
        neteaseLyrics = server.url("/netease/lyric").toString(),
        qqSearch = server.url("/qq/search").toString(),
        qqLyrics = server.url("/qq/lyric").toString(),
        geniusBase = server.url("/").toString().trimEnd('/'),
    )

    private fun json(body: Any) = MockResponse().setHeader("Content-Type", "application/json").setBody(body.toString())

    @Test fun manualSearchDistinguishesSyncStatusResolvesNestedGeniusAndPreservesDurationEditions() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    return when (path) {
                        "/lrclib/search" -> json(
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("id", 101)
                                        .put("trackName", "Nightcall")
                                        .put("artistName", "Kavinsky")
                                        .put("duration", 258)
                                        .put("syncedLyrics", "[00:10.00]I'm giving you a night call\n[00:14.00]To tell you how I feel")
                                        .put("plainLyrics", "I'm giving you a night call\nTo tell you how I feel"),
                                )
                                .put(
                                    JSONObject()
                                        .put("id", 102)
                                        .put("trackName", "Nightcall")
                                        .put("artistName", "Kavinsky")
                                        .put("duration", 320)
                                        .put("syncedLyrics", "[00:12.00]Extended version line")
                                        .put("plainLyrics", "Extended version line"),
                                ),
                        )
                        "/netease/search" -> json(
                            JSONObject().put("code", 200).put(
                                "result",
                                JSONObject().put(
                                    "songs",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("id", 555)
                                            .put("name", "Nightcall")
                                            .put("dt", 258_000)
                                            .put("ar", JSONArray().put(JSONObject().put("name", "Kavinsky"))),
                                    ),
                                ),
                            ),
                        )
                        "/netease/lyric" -> json(JSONObject().put("lrc", JSONObject().put("lyric", "[00:05.00]NetEase line")))
                        "/qq/search" -> json(JSONObject().put("data", JSONObject().put("song", JSONObject().put("list", JSONArray()))))
                        "/api/search/multi" -> json(
                            JSONObject().put(
                                "response",
                                JSONObject().put(
                                    "sections",
                                    JSONArray().put(
                                        JSONObject().put(
                                            "hits",
                                            JSONArray().put(
                                                JSONObject().put(
                                                    "result",
                                                    JSONObject()
                                                        .put("id", 900)
                                                        .put("title", "Nightcall")
                                                        .put("primary_artist", JSONObject().put("name", "Kavinsky"))
                                                        .put("url", server.url("/Kavinsky-nightcall-lyrics").toString()),
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        )
                        "/Kavinsky-nightcall-lyrics" -> MockResponse().setBody(
                            """<html><body><div data-lyrics-container="true">First line<div>Nested block</div><br/>Second line</div></body></html>""",
                        )
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            val client = ManualLyricsClient(MusicNetwork(), endpoints(server))
            val results = client.search("Kavinsky - Nightcall", hintTitle = "Nightcall", hintArtist = "Kavinsky", hintDurationMs = 258_000L)

            val lrclibItems = results.filter { it.source == "LRCLIB" }
            assertEquals("Distinct duration editions must both survive deduplication", 2, lrclibItems.size)
            assertEquals(LyricsSyncStatus.SYNCED, lrclibItems.first().syncStatus)
            assertTrue(lrclibItems.first().preview.contains("I'm giving you a night call"))

            // Unlike the Windows bug, NetEase is UNKNOWN until actually resolved.
            val netease = results.first { it.source == "NetEase" }
            assertEquals(LyricsSyncStatus.UNKNOWN, netease.syncStatus)
            val resolvedNetease = client.resolve(netease)
            assertEquals("NetEase", resolvedNetease.source)
            assertTrue(resolvedNetease.manual)
            assertEquals(5_000L, resolvedNetease.lines.single().timeMs)

            // Nested <div> inside Genius container must not truncate lyrics.
            val genius = results.first { it.source == "Genius" }
            assertEquals(LyricsSyncStatus.PLAIN, genius.syncStatus)
            val resolvedGenius = client.resolve(genius)
            assertTrue(resolvedGenius.plain.contains("First line"))
            assertTrue(resolvedGenius.plain.contains("Nested block"))
            assertTrue(resolvedGenius.plain.contains("Second line"))
        }
    }

    @Test fun manualOverridePersistsTakesPriorityOverAutoAndCanBeReset() = runBlocking {
        val autoFolder = temp.newFolder("auto")
        val manualFolder = temp.newFolder("manual")
        val calls = AtomicInteger(0)
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    calls.incrementAndGet()
                    return json(
                        JSONObject()
                            .put("trackName", track.title)
                            .put("artistName", track.artist)
                            .put("duration", 258)
                            .put("plainLyrics", "Automatic lyrics"),
                    )
                }
            }
            server.start()
            val endpoint = server.url("/get").toString()
            val client1 = LyricsClient(
                MusicNetwork(),
                endpoint = endpoint,
                disk = LyricsDiskCache(autoFolder),
                manual = ManualLyricsStore(manualFolder),
            )
            val auto = client1.lyrics(track)
            assertEquals("Automatic lyrics", auto.plain)
            assertFalse(auto.manual)
            assertEquals(1, calls.get())

            // Select manual lyrics
            val manualChoice = LyricsResult(
                plain = "Manual custom lyrics",
                lines = listOf(LrcLine(2_000L, "Manual custom lyrics")),
                source = "NetEase",
                manual = true,
            )
            client1.selectManual(track, manualChoice)

            // Recreate client to simulate app restart: manual lyrics win even on forceRefresh.
            val client2 = LyricsClient(
                MusicNetwork(),
                endpoint = endpoint,
                disk = LyricsDiskCache(autoFolder),
                manual = ManualLyricsStore(manualFolder),
            )
            val loaded = client2.lyrics(track, forceRefresh = true)
            assertEquals("Manual custom lyrics", loaded.plain)
            assertTrue(loaded.manual)
            assertEquals("Automatic search must not run while manual override is active", 1, calls.get())

            // Reset back to automatic search
            client2.clearManual(track)
            val restored = client2.lyrics(track, forceRefresh = true)
            assertEquals("Automatic lyrics", restored.plain)
            assertFalse(restored.manual)
            assertEquals(2, calls.get())
        }
    }

    @Test fun prefetchDeduplicatesInFlightCallsAndCachesTemporaryErrorsUntilManualRetry() = runBlocking {
        var nowMs = 1_000L
        val calls = AtomicInteger(0)
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val count = calls.incrementAndGet()
                    if (count == 1) return MockResponse().setResponseCode(503)
                    Thread.sleep(150)
                    return json(
                        JSONObject()
                            .put("trackName", track.title)
                            .put("artistName", track.artist)
                            .put("duration", 258)
                            .put("plainLyrics", "Recovered lyrics"),
                    )
                }
            }
            server.start()
            val client = LyricsClient(MusicNetwork(), now = { nowMs }, endpoint = server.url("/get").toString())

            // First attempt fails -> cached temporarily so immediate non-forced call does not hit network again.
            assertNotNull(runCatching { client.lyrics(track, forceRefresh = false) }.exceptionOrNull())
            assertEquals(1, calls.get())
            assertNotNull(runCatching { client.lyrics(track, forceRefresh = false) }.exceptionOrNull())
            assertEquals("Negative error cooldown must avoid immediate duplicate network call", 1, calls.get())

            // Manual retry (forceRefresh = true) bypasses cooldown and deduplicates concurrent callers.
            val (first, second) = awaitAll(
                async { client.lyrics(track, forceRefresh = true) },
                async { client.lyrics(track, forceRefresh = true) },
            )
            assertEquals("Recovered lyrics", first.plain)
            assertEquals("Recovered lyrics", second.plain)
            assertEquals("Concurrent requests must share a single in-flight lookup", 2, calls.get())
        }
    }
}
