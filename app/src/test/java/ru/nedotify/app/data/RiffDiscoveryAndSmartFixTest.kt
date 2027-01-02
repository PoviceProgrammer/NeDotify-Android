package ru.nedotify.app.data

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class RiffDiscoveryAndSmartFixTest {
    @Test fun `Chosen artists populate Home and Flow before listening and reuse the wizard preload`() = runBlocking {
        val selected = listOf("9mice", "Radiohead", "KINO")
        val gateway = FakeRiffGateway(onSearch = { source, artist ->
            listOf(
                Track("$source:$artist", "Debut track", "$artist - Topic", source = source),
                Track("$source:$artist:unrelated", "Wrong track", "Another artist", source = source),
            )
        })
        var offline = false
        val engine = DiscoveryEngine(loadCandidates = { emptyList() }, isOffline = { offline },
            gateway = gateway, favoriteArtists = { selected })

        engine.warmStarterRecommendations(selected)
        val first = engine.recommendations().tracks
        assertEquals(selected, first.map { RiffTrackIdentity.stripYoutubeTopic(it.artist) })
        assertEquals(selected.size * 2, gateway.searchCalls.get())
        assertEquals(first.drop(1), engine.selectFlow(setOf(first.first().id), 30))
        offline = true
        assertEquals(first, engine.recommendations().tracks)
        assertTrue(engine.selectFlow(emptySet(), 30).isEmpty())
        assertEquals(selected.size * 2, gateway.searchCalls.get())
    }

    @Test fun `Home fallback only recommends unplayed recordings when providers return nothing`() = runBlocking {
        val now = 1_700_000_000_000L
        val heard = Track("youtube:heard", "River Song", "Example", source = "youtube", sourceId = "heard")
        val duplicate = heard.copy(id = "soundcloud:remaster", title = "River Song (Remastered)",
            source = "soundcloud", sourceId = "remaster")
        val fresh = heard.copy(id = "youtube:fresh", title = "Mountain", sourceId = "fresh")
        val gateway = FakeRiffGateway()
        val engine = DiscoveryEngine(loadCandidates = { listOf(
            DiscoveryCandidate(heard, listenedMs = 60_000, playCount = 1, lastPlayed = now - 100, downloaded = true,
                meaningfulPlays = 1, listeningDays = 1, lastMeaningfulPlay = now - 100),
            DiscoveryCandidate(duplicate, downloaded = true),
            DiscoveryCandidate(fresh, downloaded = true),
        ) }, isOffline = { false }, gateway = gateway, clockNow = { now })

        assertEquals(listOf(fresh), engine.recommendations().tracks)
        assertTrue(gateway.allCalls > 0)
    }

    private class FakeRiffGateway(
        private val onSearch: suspend (String, String) -> List<Track> = { _, _ -> emptyList() },
        private val onRelatedSc: suspend (String) -> List<Track> = { emptyList() },
        private val onRelatedYt: suspend (String) -> List<Track> = { emptyList() },
        private val onLastFm: suspend (String, String) -> List<DiscoveryHint> = { _, _ -> emptyList() },
        private val onDeezer: suspend (String) -> List<DiscoveryHint> = { emptyList() },
    ) : RiffDiscoveryGateway {
        val searchCalls = AtomicInteger()
        val relatedScCalls = AtomicInteger()
        val relatedYtCalls = AtomicInteger()
        val lastFmCalls = AtomicInteger()
        val deezerCalls = AtomicInteger()
        val allCalls: Int get() = searchCalls.get() + relatedScCalls.get() + relatedYtCalls.get() + lastFmCalls.get() + deezerCalls.get()

        override suspend fun search(source: String, query: String): List<Track> {
            searchCalls.incrementAndGet()
            return onSearch(source, query)
        }

        override suspend fun relatedSoundCloud(sourceId: String): List<Track> {
            relatedScCalls.incrementAndGet()
            return onRelatedSc(sourceId)
        }

        override suspend fun relatedYouTube(videoId: String): List<Track> {
            relatedYtCalls.incrementAndGet()
            return onRelatedYt(videoId)
        }

        override suspend fun lastFmSimilar(artist: String, title: String): List<DiscoveryHint> {
            lastFmCalls.incrementAndGet()
            return onLastFm(artist, title)
        }

        override suspend fun deezerRelatedAndRadio(artist: String): List<DiscoveryHint> {
            deezerCalls.incrementAndGet()
            return onDeezer(artist)
        }
    }

    private fun network(handler: (Request) -> String): MusicNetwork =
        MusicNetwork(
            OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(handler(chain.request()).toResponseBody("application/json".toMediaType()))
                    .build()
            }.build(),
        )

    @Test
    fun `SoundCloudClient related parses streamable related tracks`() = runBlocking {
        val network = network { req ->
            when (req.url.host) {
                "soundcloud.com" -> """<script src="https://a-v2.sndcdn.com/assets/player.js"></script>"""
                "a-v2.sndcdn.com" -> """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
                "api-v2.soundcloud.com" -> {
                    assertEquals("/tracks/999/related", req.url.encodedPath)
                    """
                    {"collection":[
                      {"id":101,"title":"Fresh Horizon","duration":215000,"streamable":true,"permalink_url":"https://soundcloud.com/a/b","artwork_url":"https://i1.sndcdn.com/art1.jpg","user":{"username":"Aria"},"media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/101","format":{"protocol":"progressive"}}]}},
                      {"id":102,"title":"Blocked Snip","duration":30000,"streamable":false,"user":{"username":"Locked"}}
                    ]}
                    """.trimIndent()
                }
                else -> error("Unexpected host ${req.url.host}")
            }
        }
        val tracks = SoundCloudClient(network).related("999")
        assertEquals(1, tracks.size)
        assertEquals("soundcloud:101", tracks[0].id)
        assertEquals("Fresh Horizon", tracks[0].title)
        assertEquals("Aria", tracks[0].artist)
        assertEquals(215_000L, tracks[0].durationMs)
    }

    @Test
    fun `InnerTubeClient related skips seed track and strips YouTube Topic suffix`() = runBlocking {
        val seedId = "seedVideo11"
        val relId = "nextTrack11"
        val network = network { req ->
            assertEquals("music.youtube.com", req.url.host)
            assertEquals("/youtubei/v1/next", req.url.encodedPath)
            """
            {"contents":{"singleColumnMusicWatchNextResultsRenderer":{"tabbedRenderer":{"watchNextTabbedResultsRenderer":{"tabs":[
              {"tabRenderer":{"content":{"musicQueueRenderer":{"content":{"playlistPanelRenderer":{"contents":[
                {"playlistPanelVideoRenderer":{"videoId":"$seedId","title":{"runs":[{"text":"Current Song"}]},"longBylineText":{"runs":[{"text":"Artist A"}]},"lengthText":{"runs":[{"text":"3:00"}]}}},
                {"playlistPanelVideoRenderer":{"videoId":"$relId","title":{"runs":[{"text":"Discovered Track"}]},"longBylineText":{"runs":[{"text":"Kino - Topic"}]},"lengthText":{"runs":[{"text":"4:12"}]},"thumbnail":{"thumbnails":[{"url":"https://lh3.googleusercontent.com/cover.jpg"}]}}}
              ]}}}}}}
            ]}}}}}
            """.trimIndent()
        }
        val tracks = InnerTubeClient(network).related(seedId)
        assertEquals(1, tracks.size)
        assertEquals("youtube:$relId", tracks[0].id)
        assertEquals("Discovered Track", tracks[0].title)
        assertEquals("Kino", tracks[0].artist)
        assertEquals(252_000L, tracks[0].durationMs)
        assertEquals("https://lh3.googleusercontent.com/cover.jpg", tracks[0].coverUrl)
    }

    @Test
    fun `RiffTrackIdentity normalizes keys detects variants and filters spam`() {
        assertEquals("Кино", RiffTrackIdentity.stripYoutubeTopic("Кино - Topic"))
        assertEquals(listOf("Кино", "Альянс", "Zemfira"), RiffTrackIdentity.splitDisplayArtists("Кино - Topic feat. Альянс & Zemfira"))
        assertEquals(
            RiffTrackIdentity.normalizedKey("Елка - Topic", "Прованс (Official Video) [Remastered]"),
            RiffTrackIdentity.normalizedKey("Ёлка", "Прованс"),
        )

        val base = Track("soundcloud:1", "Midnight City", "M83", source = "soundcloud")
        val slowed = Track("youtube:a", "Midnight City (Slowed + Reverb)", "M83", source = "youtube")
        val remix = Track("youtube:b", "Midnight City (Live Remix)", "M83", source = "youtube")
        val other = Track("youtube:c", "Wait", "M83", source = "youtube")
        assertTrue(RiffTrackIdentity.isDuplicateOrVariant(base, slowed))
        assertTrue(RiffTrackIdentity.isDuplicateOrVariant(base, remix))
        assertFalse(RiffTrackIdentity.isDuplicateOrVariant(base, other))

        assertTrue(RiffTrackIdentity.isSpamOrUnofficial("Song (Slowed + Reverb)", 180_000, "User"))
        assertTrue(RiffTrackIdentity.isSpamOrUnofficial("1 Hour Relaxing Mix", 180_000, "User"))
        assertTrue(RiffTrackIdentity.isSpamOrUnofficial("Extended Podcast", 900_000, "User"))
        assertFalse(RiffTrackIdentity.isSpamOrUnofficial("Clean Original Song", 210_000, "Real Artist"))
    }

    @Test
    fun `RiffDiscoveryEngine formats mix artist subtitle by track frequency and truncates above three`() {
        val engine = RiffDiscoveryEngine(FakeRiffGateway(), Random(7))
        val tracks = listOf(
            Track("1", "T1", "Artist B", source = "soundcloud"),
            Track("2", "T2", "Artist A - Topic", source = "youtube"),
            Track("3", "T3", "Artist A", source = "soundcloud"),
            Track("4", "T4", "Artist A feat. Artist C", source = "soundcloud"),
            Track("5", "T5", "Artist B & Artist D", source = "youtube"),
        )
        assertEquals(
            "Artist A, Artist B, Artist C…",
            engine.formatMixArtistSubtitle(tracks, emptyList()),
        )
    }

    @Test
    fun `Home For You still runs online discovery when local library has 12 or more tracks and builds DailyMixes`() = runBlocking {
        val now = 1_700_000_000_000L
        val local14 = (1..14).map { idx ->
            val artist = "Seed Artist ${(idx % 4) + 1}"
            DiscoveryCandidate(
                track = Track(
                    id = "youtube:seed$idx",
                    title = "Heard Track $idx",
                    artist = artist,
                    source = "youtube",
                    sourceId = "seed$idx",
                    coverUrl = "https://img/$idx.jpg",
                    favorite = idx <= 4,
                    addedAt = now - idx * 86_400_000L,
                ),
                listenedMs = 240_000L,
                playCount = 2,
                meaningfulPlays = 2, listeningDays = 1, recentMeaningfulPlays = 2,
                lastMeaningfulPlay = now - idx * 3_600_000L,
                lastPlayed = now - idx * 3_600_000L,
                downloaded = idx <= 2,
            )
        }

        val gateway = FakeRiffGateway(
            onRelatedYt = { seedId ->
                val num = seedId.removePrefix("seed").toIntOrNull() ?: 1
                val artist = "Discovered ${seedId}"
                listOf(
                    // Heard duplicate variant — must be filtered out
                    Track("soundcloud:dup$num", "Heard Track $num (Remastered)", "Seed Artist ${(num % 4) + 1}", source = "soundcloud", sourceId = "dup$num"),
                    // Spam — must be filtered out
                    Track("youtube:spam$num", "Track $num Karaoke", artist, source = "youtube", sourceId = "spam$num"),
                    // Fresh genuinely new discoveries
                    Track("soundcloud:fresh${num}a", "Brand New Song ${num}A", artist, durationMs = 200_000, source = "soundcloud", sourceId = "fresh${num}a", coverUrl = "https://cov/${num}a.jpg"),
                    Track("soundcloud:fresh${num}b", "Brand New Song ${num}B", "$artist feat. Guest $num", durationMs = 210_000, source = "soundcloud", sourceId = "fresh${num}b", coverUrl = "https://cov/${num}b.jpg"),
                    Track("soundcloud:fresh${num}c", "Brand New Song ${num}C", artist, durationMs = 195_000, source = "soundcloud", sourceId = "fresh${num}c", coverUrl = "https://cov/${num}c.jpg"),
                    Track("youtube:fresh${num}d", "Brand New Song ${num}D", "Another Artist $num", durationMs = 205_000, source = "youtube", sourceId = "fresh${num}d", coverUrl = "https://cov/${num}d.jpg"),
                )
            },
            onSearch = { src, query ->
                listOf(
                    Track("$src:ex1_${query.hashCode()}", "Search Discovery 1 ($query)", "Fresh Band 1", durationMs = 180_000, source = src, coverUrl = "https://cov/s1.jpg"),
                    Track("$src:ex2_${query.hashCode()}", "Search Discovery 2 ($query)", "Fresh Band 2", durationMs = 190_000, source = src, coverUrl = "https://cov/s2.jpg"),
                    Track("$src:ex3_${query.hashCode()}", "Search Discovery 3 ($query)", "Fresh Band 3", durationMs = 185_000, source = src, coverUrl = "https://cov/s3.jpg"),
                )
            },
        )
        val offline = AtomicBoolean(false)
        val engine = DiscoveryEngine(
            loadCandidates = { local14 },
            loadBoundedCandidates = { local14 },
            isOffline = { offline.get() },
            gateway = gateway,
            clockNow = { now },
            todayKey = { "2026-11-11" },
        )

        val state = engine.recommendations()
        assertTrue("Expected online gateway calls even with >=12 local tracks", gateway.relatedYtCalls.get() > 0)
        assertTrue(state.tracks.isNotEmpty())
        assertTrue(state.tracks.none { it.title.contains("Karaoke") })
        assertTrue(state.tracks.none { it.id.startsWith("soundcloud:dup") })
        assertTrue(state.tracks.none { track -> local14.any { it.track.id == track.id } })
        assertTrue(state.dailyMixes.isNotEmpty())

        val waveIds = state.tracks.map { it.id }.toSet()
        val mixIds = state.dailyMixes.flatMap { it.tracks }.map { it.id }
        assertEquals("DailyMix tracks should not duplicate across mixes", mixIds.size, mixIds.toSet().size)
        assertTrue("DailyMix tracks must not duplicate the For You wave", mixIds.none { it in waveIds })
        assertTrue(state.dailyMixes.all { it.subtitle.isNotBlank() && it.tracks.size >= 3 })

        // Cached within same day unless forceRefresh = true
        val callsBeforeCached = gateway.allCalls
        val cachedState = engine.recommendations(forceRefresh = false)
        assertEquals(callsBeforeCached, gateway.allCalls)
        assertEquals(state.dailyMixes.map { it.id }, cachedState.dailyMixes.map { it.id })

        val refreshed = engine.recommendations(forceRefresh = true)
        assertTrue(gateway.allCalls > callsBeforeCached)

        // Offline preserves the last successful shelf without issuing network requests.
        val callsBeforeOffline = gateway.allCalls
        offline.set(true)
        val offlineState = engine.recommendations()
        assertEquals(callsBeforeOffline, gateway.allCalls)
        assertEquals(refreshed.tracks, offlineState.tracks)
        assertEquals(refreshed.dailyMixes, offlineState.dailyMixes)
    }

    @Test
    fun `Smart playlist expands with NEW unplayed tracks even when library only has already-listened tracks`() = runBlocking {
        val now = 1_700_000_000_000L
        val alreadyListenedOnly = listOf(
            DiscoveryCandidate(
                track = Track(
                    id = "youtube:kino1111111",
                    title = "Группа крови",
                    artist = "Кино",
                    durationMs = 285_000,
                    source = "youtube",
                    sourceId = "kino1111111",
                    addedAt = now - 500_000,
                ),
                listenedMs = 285_000L,
                playCount = 3,
                lastPlayed = now - 10_000,
            ),
        )

        val gateway = FakeRiffGateway(
            onSearch = { src, query ->
                if (src == "soundcloud" && query.contains("Кино", ignoreCase = true)) {
                    listOf(
                        // Cross-provider duplicate of already-listened track -> MUST BE EXCLUDED!
                        Track("soundcloud:9001", "Группа крови", "Кино", durationMs = 285_000, source = "soundcloud", sourceId = "9001"),
                        // Spam slowed variant -> MUST BE EXCLUDED!
                        Track("soundcloud:9002", "Группа крови (Slowed + Reverb)", "Кино", durationMs = 310_000, source = "soundcloud", sourceId = "9002"),
                        // Genuinely NEW tracks for this artist -> MUST BE INCLUDED!
                        Track("soundcloud:9003", "Звезда по имени Солнце", "Кино", durationMs = 225_000, source = "soundcloud", sourceId = "9003"),
                        Track("soundcloud:9004", "Пачка сигарет", "Кино", durationMs = 268_000, source = "soundcloud", sourceId = "9004"),
                    )
                } else emptyList()
            },
        )

        val engine = DiscoveryEngine(
            loadCandidates = { alreadyListenedOnly },
            isOffline = { false },
            gateway = gateway,
            clockNow = { now },
        )

        val rules = SmartRules(artist = "Кино", unplayed = true)
        val combined = engine.smartCandidates(rules, alreadyListenedOnly, now, refreshNonce = 0)
        val selected = SmartPlaylistEngine.select(combined, rules, now)

        assertEquals(listOf("soundcloud:9003", "soundcloud:9004"), selected.map { it.id })
        assertTrue(gateway.searchCalls.get() > 0)

        // refreshNonce bypasses cache and re-queries online providers
        val beforeRefresh = gateway.searchCalls.get()
        engine.smartCandidates(rules, alreadyListenedOnly, now, refreshNonce = 1)
        assertTrue(gateway.searchCalls.get() > beforeRefresh)
    }

    @Test
    fun `Smart playlist skips online calls when rules are strictly local or offline`() = runBlocking {
        val now = 1_700_000_000_000L
        val localOnly = listOf(
            DiscoveryCandidate(
                track = Track("local:1", "Track 1", "Artist 1", source = "local", localUri = "file:///1.mp3", favorite = true),
                listenedMs = 120_000L,
                playCount = 1,
                lastPlayed = now - 20 * 86_400_000L,
                downloaded = true,
            ),
        )
        val gateway = FakeRiffGateway(
            onSearch = { _, _ -> listOf(Track("soundcloud:1", "Should Not Fetch", "Artist 1", source = "soundcloud")) },
        )
        val offline = AtomicBoolean(false)
        val engine = DiscoveryEngine(
            loadCandidates = { localOnly },
            isOffline = { offline.get() },
            gateway = gateway,
            clockNow = { now },
        )

        val localRules = listOf(
            SmartRules(favorite = true),
            SmartRules(downloaded = true),
            SmartRules(source = "local"),
            SmartRules(minListenedMs = 60_000L),
            SmartRules(unplayed = false, query = "Track"),
            SmartRules(notPlayedDays = 7),
        )
        for (rule in localRules) {
            val out = engine.smartCandidates(rule, localOnly, now)
            assertEquals("Rule $rule should stay local-only", 0, gateway.allCalls)
            assertEquals(localOnly.size, out.size)
        }

        offline.set(true)
        engine.smartCandidates(SmartRules(artist = "Artist 1", unplayed = true), localOnly, now)
        assertEquals("Offline mode must never query online providers", 0, gateway.allCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `observeSmartPlaylistState emits loading true until evaluation finishes and reacts to refresh`() = runTest(UnconfinedTestDispatcher()) {
        val pl = SmartPlaylist("s1", "Новое по вкусу", SmartRules(artist = "Кино", unplayed = true).encode())
        val gate = CompletableDeferred<Unit>()
        val offline = MutableStateFlow(false)
        val refreshNonce = MutableStateFlow(0)
        val observed = mutableListOf<SmartTrackState>()

        val job = launch {
            observeSmartPlaylistState(
                id = "s1",
                playlists = flowOf(pl),
                clock = flowOf(1_000L),
                offline = offline,
                refreshNonce = refreshNonce,
                changes = { flowOf(1) },
                evaluate = { _, _, nonce ->
                    gate.await()
                    listOf(Track("soundcloud:$nonce", "New $nonce", "Кино", source = "soundcloud"))
                },
                onError = {},
            ).collect { observed += it }
        }

        assertEquals("Initial state while blocked in evaluate must stay loading=true", listOf(SmartTrackState("s1", emptyList(), loading = true)), observed)
        gate.complete(Unit)
        assertEquals(2, observed.size)
        assertFalse(observed.last().loading)
        assertEquals(listOf("soundcloud:0"), observed.last().tracks.map { it.id })

        refreshNonce.value = 1
        assertEquals(listOf("soundcloud:1"), observed.last().tracks.map { it.id })
        job.cancel()
    }
}
