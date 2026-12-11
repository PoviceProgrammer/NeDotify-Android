package ru.nedotify.app.data

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
class SoundCloudClientFixTest {
    @Test fun `cached client id persists atomically across instances and warms needsClientId`() = runBlocking {
        val dir = Files.createTempDirectory("sc-cache-").toFile()
        val cacheFile = dir.resolve("nested/soundcloud-client-id.txt")
        val scrapedId = "cachedClientId000000000000000001"
        val scrapes = AtomicInteger()
        var clock = 1_000_000L
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val net1 = soundCloudNetwork(scrapes) { scrapedId }
            val client1 = SoundCloudClient(net1, scope1, cacheFile).apply { nowMillis = { clock } }
            assertTrue(client1.needsClientId())
            assertTrue(client1.search("warm").isEmpty())
            assertFalse(client1.needsClientId())
            assertEquals(1, scrapes.get())
            assertTrue(cacheFile.isFile)

            clock += 60 * 60 * 1000L
            val net2 = soundCloudNetwork(scrapes) { error("Scrape should not run when disk cache is fresh") }
            val client2 = SoundCloudClient(net2, scope2, cacheFile).apply { nowMillis = { clock } }
            assertFalse(client2.needsClientId())
            assertTrue(client2.search("reused").isEmpty())
            assertEquals(1, scrapes.get())
        } finally {
            scope1.cancel()
            scope2.cancel()
            dir.deleteRecursively()
        }
    }

    @Test fun `corrupted and expired disk cache entries are deleted and re-scraped`() = runBlocking {
        val dir = Files.createTempDirectory("sc-cache-invalid-").toFile()
        val cacheFile = dir.resolve("soundcloud-client-id.txt")
        val freshId = "validFreshId00000000000000000001"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            cacheFile.writeText("bad-client-id")
            val scrapes = AtomicInteger()
            val client1 = SoundCloudClient(soundCloudNetwork(scrapes) { freshId }, scope, cacheFile)
            assertTrue(client1.needsClientId())
            assertFalse(cacheFile.exists())
            assertTrue(client1.search("recover").isEmpty())
            assertEquals(1, scrapes.get())
            assertTrue(cacheFile.readText().startsWith(freshId))

            var clock = 500_000L
            cacheFile.writeText("$freshId\n$clock")
            clock += 24L * 60 * 60 * 1000L + 1L
            val rotatedId = "rotatedFreshId000000000000000002"
            val client2 = SoundCloudClient(soundCloudNetwork(scrapes) { rotatedId }, scope, cacheFile)
                .apply { nowMillis = { clock } }
            assertTrue(client2.needsClientId())
            assertFalse(cacheFile.exists())
            assertTrue(client2.search("expired").isEmpty())
            assertEquals(2, scrapes.get())
            assertTrue(cacheFile.readText().startsWith(rotatedId))

            val legacyId = "legacySingleLineId00000000000003"
            cacheFile.writeText(legacyId)
            cacheFile.setLastModified(System.currentTimeMillis() - 25L * 60 * 60 * 1000L)
            val client3 = SoundCloudClient(soundCloudNetwork(scrapes) { rotatedId }, scope, cacheFile)
            assertTrue(client3.needsClientId())
            assertFalse(cacheFile.exists())
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test fun `api 401 deletes cached client id even if refresh scrape fails`() = runBlocking {
        val dir = Files.createTempDirectory("sc-cache-401-").toFile()
        val cacheFile = dir.resolve("soundcloud-client-id.txt")
        val staleId = "staleId0000000000000000000000001"
        cacheFile.writeText("$staleId\n${System.currentTimeMillis()}")
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            when (request.url.host) {
                "api-v2.soundcloud.com" -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(401).message("Unauthorized").body("{}".toResponseBody("application/json".toMediaType())).build()
                else -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(500).message("Down").body("{}".toResponseBody("text/html".toMediaType())).build()
            }
        }.build())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(network, scope, cacheFile)
            val error = runCatching { client.search("fail") }.exceptionOrNull()
            assertTrue(error is SourceFailure)
            assertFalse("Stale client_id file must be removed after 401", cacheFile.exists())
            assertTrue(client.needsClientId())
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test fun `findInStream matches across 64KB boundary stops early and enforces maxBytes`() = runBlocking {
        val boundaryId = "0123456789abcdef0123456789abcdef"
        val marker = """client_id:"$boundaryId"""".toByteArray(Charsets.UTF_8)
        val markerOffset = 65_520
        val boundaryBytesRead = AtomicLong()
        val earlyBytesRead = AtomicLong()
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/boundary.js" -> chunkedBody(140_000, boundaryBytesRead) { index ->
                    val rel = index - markerOffset
                    if (rel in marker.indices) marker[rel] else ' '.code.toByte()
                }
                "/early.js" -> chunkedBody(512 * 1024, earlyBytesRead) { index ->
                    if (index in 128 until 128 + marker.size) marker[index - 128] else 'x'.code.toByte()
                }
                "/oversized.js" -> chunkedBody(100_000, AtomicLong()) { 'z'.code.toByte() }
                else -> error("Unexpected path ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }.build())

        val regex = Regex("""client_id[:=]\s*"([A-Za-z0-9]{32})"""")
        val boundaryMatch = network.findInStream("https://a-v2.sndcdn.com/boundary.js", maxBytes = 8 * 1024 * 1024, regex = regex)
        assertEquals(boundaryId, boundaryMatch?.groupValues?.get(1))

        val earlyMatch = network.findInStream("https://a-v2.sndcdn.com/early.js", maxBytes = 8 * 1024 * 1024, regex = regex)
        assertEquals(boundaryId, earlyMatch?.groupValues?.get(1))
        assertTrue("Expected early exit well below 512 KB, got ${earlyBytesRead.get()}", earlyBytesRead.get() <= 70_000L)

        val tooBig = runCatching {
            network.findInStream("https://a-v2.sndcdn.com/oversized.js", maxBytes = 32_768, regex = regex)
        }.exceptionOrNull() as? SourceFailure
        assertTrue(tooBig?.message.orEmpty().contains("слишком большой"))
    }

    @Test fun `scrapeId skips failing script bundle and uses working earlier script`() = runBlocking {
        val validId = "fallbackScriptId0000000000000001"
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            when {
                request.url.host == "soundcloud.com" -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(
                        """
                        <script src="https://a-v2.sndcdn.com/assets/good.js"></script>
                        <script src="https://a-v2.sndcdn.com/assets/broken.js"></script>
                        """.trimIndent().toResponseBody("text/html".toMediaType())
                    ).build()
                request.url.encodedPath == "/assets/broken.js" -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(404).message("Not Found").body("".toResponseBody("application/javascript".toMediaType())).build()
                request.url.encodedPath == "/assets/good.js" -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body("""client_id:"$validId"""".toResponseBody("application/javascript".toMediaType())).build()
                else -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body("""{"collection":[]}""".toResponseBody("application/json".toMediaType())).build()
            }
        }.build())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            assertTrue(SoundCloudClient(network, scope).search("ok").isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun `reResolve refreshes signed stream for same rendition and falls back to refreshed track metadata`() = runBlocking {
        val media1Calls = AtomicInteger()
        val trackCalls = AtomicInteger()
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (code, text) = when {
                request.url.host == "soundcloud.com" -> 200 to """<script src="https://a-v2.sndcdn.com/assets/main.js"></script>"""
                request.url.host == "a-v2.sndcdn.com" -> 200 to """client_id:"reResolveClientId000000000000001""""
                request.url.encodedPath == "/tracks/77" -> {
                    val call = trackCalls.incrementAndGet()
                    val endpoint = if (call == 1) "https://api.soundcloud.com/media/v1" else "https://api.soundcloud.com/media/v2"
                    200 to """{"streamable":true,"media":{"transcodings":[{"url":"$endpoint","quality":"hq","preset":"aac_256k","format":{"protocol":"hls"}}]}}"""
                }
                request.url.encodedPath == "/media/v1" -> {
                    when (media1Calls.incrementAndGet()) {
                        1 -> 200 to """{"url":"https://cf-media.sndcdn.com/v1-first.m3u8?Expires=2000000000"}"""
                        2 -> 200 to """{"url":"https://cf-media.sndcdn.com/v1-second.m3u8?Expires=2000001000"}"""
                        else -> 410 to "{}"
                    }
                }
                request.url.encodedPath == "/media/v2" ->
                    200 to """{"url":"https://cf-media.sndcdn.com/v2-refreshed.m3u8?Expires=2000002000"}"""
                else -> 404 to "{}"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Test")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(network, scope)
            val track = Track("soundcloud:77", "Track", source = "soundcloud", sourceId = "77")
            val initial = client.renditions(track, "high").single()
            assertEquals("https://cf-media.sndcdn.com/v1-first.m3u8?Expires=2000000000", client.resolve(initial).url)
            assertEquals("https://cf-media.sndcdn.com/v1-second.m3u8?Expires=2000001000", client.reResolve(track, initial, "high").url)
            assertEquals("https://cf-media.sndcdn.com/v2-refreshed.m3u8?Expires=2000002000", client.reResolve(track, initial, "high").url)
            assertEquals(2, trackCalls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test fun `reResolve does not swallow 429 rate limits`() = runBlocking {
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (code, text) = when {
                request.url.host == "soundcloud.com" -> 200 to """<script src="https://a-v2.sndcdn.com/assets/main.js"></script>"""
                request.url.host == "a-v2.sndcdn.com" -> 200 to """client_id:"reResolve429ClientId000000000001""""
                else -> 429 to "{}"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Test")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(network, scope)
            val track = Track("soundcloud:88", "Track", source = "soundcloud", sourceId = "88")
            val rendition = SoundCloudRendition("https://api.soundcloud.com/media/v1", "application/x-mpegURL")
            val failure = runCatching { client.reResolve(track, rendition) }.exceptionOrNull() as? SourceFailure
            assertEquals(429, failure?.httpCode)
        } finally {
            scope.cancel()
        }
    }

    @Test fun `SearchProviderBudget permits two concurrent soundcloud searches while serializing other providers`() = runTest {
        val budget = SearchProviderBudget()
        val sc1Entered = CompletableDeferred<Unit>()
        val sc2Entered = CompletableDeferred<Unit>()
        val scRelease = CompletableDeferred<Unit>()
        val sc1 = async {
            budget.request("soundcloud") {
                sc1Entered.complete(Unit)
                scRelease.await()
                "sc1"
            }
        }
        val sc2 = async {
            budget.request("soundcloud") {
                sc2Entered.complete(Unit)
                scRelease.await()
                "sc2"
            }
        }
        val sc3Entered = CompletableDeferred<Unit>()
        val sc3 = async {
            sc1Entered.await()
            sc2Entered.await()
            budget.request("soundcloud") {
                sc3Entered.complete(Unit)
                "sc3"
            }
        }
        runCurrent()
        assertTrue(sc1Entered.isCompleted)
        assertTrue(sc2Entered.isCompleted)
        assertFalse(sc3Entered.isCompleted)
        scRelease.complete(Unit)
        assertEquals(listOf("sc1", "sc2", "sc3"), listOf(sc1.await(), sc2.await(), sc3.await()))

        val ytRelease = CompletableDeferred<Unit>()
        val yt1 = async { budget.request("youtube") { ytRelease.await(); "yt1" } }
        runCurrent()
        var yt2Started = false
        val yt2 = async { budget.request("youtube") { yt2Started = true; "yt2" } }
        runCurrent()
        assertFalse(yt2Started)
        ytRelease.complete(Unit)
        assertEquals(listOf("yt1", "yt2"), listOf(yt1.await(), yt2.await()))
    }

    @Test fun `SearchProviderBudget preserves longest Retry-After cooldown across concurrent 429s`() = runTest {
        var now = 10_000L
        val budget = SearchProviderBudget { now }
        val bothInside = CountDownLatch(2)
        val firstFailed = CompletableDeferred<Unit>()
        val secondCanFail = CompletableDeferred<Unit>()

        val first = async(Dispatchers.Default) {
            runCatching {
                budget.request("soundcloud") {
                    bothInside.countDown()
                    assertTrue(bothInside.await(2, TimeUnit.SECONDS))
                    firstFailed.complete(Unit)
                    throw SourceFailure("Rate limit", 429, "120")
                }
            }
        }
        val second = async(Dispatchers.Default) {
            runCatching {
                budget.request("soundcloud") {
                    bothInside.countDown()
                    assertTrue(bothInside.await(2, TimeUnit.SECONDS))
                    secondCanFail.await()
                    throw SourceFailure("Rate limit", 429, null)
                }
            }
        }
        firstFailed.await()
        first.await()
        secondCanFail.complete(Unit)
        second.await()

        now += 40_000L
        var queriedDuringLongCooldown = false
        val blocked = runCatching {
            budget.request("soundcloud") { queriedDuringLongCooldown = true }
        }.exceptionOrNull() as? SourceFailure
        assertEquals(429, blocked?.httpCode)
        assertFalse(queriedDuringLongCooldown)

        now += 80_000L
        assertEquals("ok", budget.request("soundcloud") { "ok" })
    }

    @Test fun `SoundCloudCatalog artwork upgrades http and size tags and drops invalid urls`() {
        assertEquals(
            "https://i1.sndcdn.com/artworks-abc-t500x500.jpg",
            SoundCloudCatalog.artwork("http://i1.sndcdn.com/artworks-abc-large.jpg"),
        )
        assertEquals(
            "https://i1.sndcdn.com/artworks-abc-t500x500.png?v=1",
            SoundCloudCatalog.artwork("https://i1.sndcdn.com/artworks-abc-t200x200.png?v=1"),
        )
        assertEquals(
            "https://i1.sndcdn.com/large-cover.jpg",
            SoundCloudCatalog.artwork("https://i1.sndcdn.com/large-cover.jpg"),
        )
        assertEquals("", SoundCloudCatalog.artwork("null"))
        assertEquals("", SoundCloudCatalog.artwork("   "))
        assertEquals("", SoundCloudCatalog.artwork("file:///etc/passwd"))
        assertEquals("", SoundCloudCatalog.artwork("https://user:pass@i1.sndcdn.com/a-large.jpg"))
    }

    private fun soundCloudNetwork(scrapes: AtomicInteger, provideId: () -> String) =
        MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val text = when (request.url.host) {
                "soundcloud.com" -> """<script src="https://a-v2.sndcdn.com/assets/main.js"></script>"""
                "a-v2.sndcdn.com" -> {
                    scrapes.incrementAndGet()
                    """client_id:"${provideId()}""""
                }
                else -> """{"collection":[]}"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }.build())

    private fun chunkedBody(totalBytes: Int, bytesRead: AtomicLong, byteAt: (Int) -> Byte): ResponseBody =
        object : ResponseBody() {
            private var offset = 0
            private val source = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (offset >= totalBytes) return -1L
                    val count = minOf(byteCount, (totalBytes - offset).toLong(), 8_192L).toInt()
                    val chunk = ByteArray(count) { i -> byteAt(offset + i) }
                    sink.write(chunk)
                    offset += count
                    bytesRead.addAndGet(count.toLong())
                    return count.toLong()
                }
                override fun timeout(): Timeout = Timeout.NONE
                override fun close() = Unit
            }.buffer()

            override fun contentType() = "application/javascript".toMediaType()
            override fun contentLength() = -1L
            override fun source(): BufferedSource = source
        }
}
