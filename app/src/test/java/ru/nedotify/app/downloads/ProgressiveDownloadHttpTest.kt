package ru.nedotify.app.downloads

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.data.SourceFailure
import java.io.IOException
import java.util.concurrent.TimeUnit

class ProgressiveDownloadHttpTest {
    private var validator: String? = null
    private var restart = false
    private val client = OkHttpClient.Builder()
        .addInterceptor(ProgressiveDownloadHttp({ validator }, { validator = it }, { restart = true }, OkHttpClient()))
        .build()

    @Test fun `weak etag never falls back to last modified`() = MockWebServer().use { server ->
        val date = "Tue, 24 Nov 2026 08:00:00 GMT"
        server.enqueue(MockResponse().setHeader("ETag", "W/\"weak\"")
            .setHeader("Date", date).setHeader("Last-Modified", date).setBody("abcd"))
        assertEquals("abcd", read(server))
        assertNull(validator)
    }

    @Test fun `last modified is usable without an etag when older than the server date`() = MockWebServer().use { server ->
        val modified = "Tue, 24 Nov 2026 08:00:00 GMT"
        server.enqueue(MockResponse().setHeader("Date", "Tue, 24 Nov 2026 08:01:00 GMT")
            .setHeader("Last-Modified", modified).setBody("abcd"))
        server.enqueue(partial("bytes 2-3/4", "cd").setHeader("Last-Modified", modified))
        assertEquals("abcd", read(server))
        assertEquals(modified, validator)
        assertEquals("cd", read(server, "bytes=2-"))
        assertNull(server.takeRequest().getHeader("If-Range"))
        assertEquals(modified, server.takeRequest().getHeader("If-Range"))
    }

    @Test fun `short responses are continued without restarting the cached prefix`() = MockWebServer().use { server ->
        validator = "\"original\""
        server.enqueue(partial("bytes 2-3/6", "cd").setHeader("ETag", "\"original\""))
        server.enqueue(partial("bytes 4-5/6", "ef").setHeader("ETag", "\"original\""))
        assertEquals("cdef", read(server, "bytes=2-"))
        assertEquals("bytes=2-", server.takeRequest().getHeader("Range"))
        val next = server.takeRequest()
        assertEquals("bytes=4-", next.getHeader("Range"))
        assertEquals("\"original\"", next.getHeader("If-Range"))
        assertFalse(restart)
    }

    @Test fun `unknown complete length can be established by a matching range end`() = MockWebServer().use { server ->
        validator = "\"original\""
        server.enqueue(partial("bytes 2-3/*", "cd").setHeader("ETag", "\"original\""))
        server.enqueue(partial("bytes 4-5/*", "ef").setHeader("ETag", "\"original\""))
        server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */6"))
        assertEquals("cdef", read(server, "bytes=2-"))
        assertEquals(listOf("bytes=2-", "bytes=4-", "bytes=6-"), List(3) { server.takeRequest().getHeader("Range") })
        assertFalse(restart)
    }

    @Test fun `a changed representation midway through a ranged response cannot be joined`() = MockWebServer().use { server ->
        validator = "\"original\""
        server.enqueue(partial("bytes 2-3/6", "cd").setHeader("ETag", "\"original\""))
        server.enqueue(partial("bytes 4-5/6", "uv").setHeader("ETag", "\"other\""))
        assertThrows(ProgressiveRestartRequiredException::class.java) { read(server, "bytes=2-") }
        assertTrue(restart)
    }

    @Test fun `full replacement never becomes the suffix of the old bytes`() = MockWebServer().use { server ->
        validator = "\"original\""
        server.enqueue(MockResponse().setHeader("ETag", "\"replacement\"").setBody("wxyz"))
        assertThrows(ProgressiveRestartRequiredException::class.java) { read(server, "bytes=2-") }
        assertEquals("\"original\"", server.takeRequest().getHeader("If-Range"))
        assertEquals("\"original\"", validator)
        assertTrue(restart)
    }

    @Test fun `wrong range bounds and lengths are rejected before caching`() = MockWebServer().use { server ->
        validator = "\"original\""
        for ((header, body) in listOf("bytes 1-3/4" to "bcd", "bytes 2-4/4" to "cde", "bytes 2-3/4" to "cde")) {
            restart = false
            server.enqueue(partial(header, body))
            assertThrows(IOException::class.java) { read(server, "bytes=2-") }
            assertTrue(restart)
        }
    }

    @Test fun `partial response with a different strong etag is rejected`() = MockWebServer().use { server ->
        validator = "\"original\""
        server.enqueue(partial("bytes 2-3/4", "yz").setHeader("ETag", "\"replacement\""))
        assertThrows(IOException::class.java) { read(server, "bytes=2-") }
        assertEquals("\"original\"", validator)
        assertTrue(restart)
    }

    @Test fun `initial chunked 206 with known total joins within session without persisting weak validator`() = MockWebServer().use { server ->
        server.enqueue(partial("bytes 0-1/4", "ab").setHeader("ETag", "W/\"weak\""))
        server.enqueue(partial("bytes 2-3/4", "cd").setHeader("ETag", "W/\"weak\""))
        assertEquals("abcd", read(server, "bytes=0-"))
        assertNull(validator)
        assertFalse(restart)
        assertEquals("bytes=0-", server.takeRequest().getHeader("Range"))
        val followUp = server.takeRequest()
        assertEquals("bytes=2-", followUp.getHeader("Range"))
        assertNull(followUp.getHeader("If-Range"))
    }

    @Test fun `initial chunked 206 rejects inconsistent total or changed weak etag`() = MockWebServer().use { server ->
        server.enqueue(partial("bytes 0-1/4", "ab").setHeader("ETag", "W/\"v1\""))
        server.enqueue(partial("bytes 2-3/6", "cd").setHeader("ETag", "W/\"v1\""))
        assertThrows(IOException::class.java) { read(server, "bytes=0-") }
        assertTrue(restart)

        restart = false
        server.enqueue(partial("bytes 0-1/4", "ab").setHeader("ETag", "W/\"v1\""))
        server.enqueue(partial("bytes 2-3/4", "cd").setHeader("ETag", "W/\"v2\""))
        assertThrows(IOException::class.java) { read(server, "bytes=0-") }
        assertTrue(restart)
    }

    @Test fun `html or json error page with 200 ok fails deterministically`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/html; charset=utf-8").setBody("<html>error</html>"))
            assertThrows(DeterministicAudioDefect::class.java) { read(server) }
        }
    }

    @Test fun `bounded transport exposes the entire logical file to the downloader`() = MockWebServer().use { server ->
        val ranged = boundedClient()
        server.enqueue(partial("bytes 0-2/8", "abc"))
        server.enqueue(partial("bytes 3-5/8", "def"))
        server.enqueue(partial("bytes 6-7/8", "gh"))
        ranged.newCall(Request.Builder().url(server.url("/audio")).build()).execute().use {
            assertEquals(8L, it.body!!.contentLength())
            assertEquals("bytes 0-7/8", it.header("Content-Range"))
            assertEquals("abcdefgh", it.body!!.string())
        }
        assertEquals(listOf("bytes=0-2", "bytes=3-5", "bytes=6-7"),
            List(3) { server.takeRequest().getHeader("Range") })
        assertFalse(restart)
    }

    @Test fun `bounded transport resumes a verified prefix and stops at access denial`() = MockWebServer().use { server ->
        validator = "\"original\""
        val ranged = boundedClient()
        server.enqueue(partial("bytes 2-4/7", "cde").setHeader("ETag", validator!!))
        server.enqueue(MockResponse().setResponseCode(403))
        val request = Request.Builder().url(server.url("/audio")).header("Range", "bytes=2-").build()
        assertThrows(SourceFailure::class.java) {
            ranged.newCall(request).execute().use { it.body!!.string() }
        }
        assertEquals("bytes=2-4", server.takeRequest().getHeader("Range"))
        val next = server.takeRequest()
        assertEquals("bytes=5-6", next.getHeader("Range"))
        assertEquals(validator, next.getHeader("If-Range"))
        assertEquals(2, server.requestCount)
        assertFalse(restart)
    }

    @Test fun `med12 youtube range chunk is 512KB continuations reuse redirected url and weak etag falls back to last-modified`() =
        MockWebServer().use { server ->
            assertEquals(512L * 1024L, ru.nedotify.app.data.MediaHttp.YOUTUBE_RANGE_BYTES)

            // Weak ETag must fall back to Last-Modified validator instead of returning null.
            val lastModified = "Thu, 01 Jan 2026 00:00:00 GMT"
            val dateHeader = "Thu, 01 Jan 2026 01:00:00 GMT"
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setHeader("ETag", "W/\"weak-tag\"")
                    .setHeader("Last-Modified", lastModified)
                    .setHeader("Date", dateHeader)
                    .setBody("abcd"),
            )
            assertEquals("abcd", read(server))
            assertEquals(lastModified, validator)

            // Continuation range requests reuse redirected final URL without repeating 302.
            val redirectClient = OkHttpClient.Builder()
                .followRedirects(true)
                .addInterceptor(
                    ProgressiveDownloadHttp(
                        validator = { validator },
                        saveValidator = { validator = it },
                        requireRestart = { restart = true },
                        continuations = OkHttpClient(),
                        rangeChunkBytes = 3L,
                        acceptRedirectUrl = { true },
                    ),
                ).build()
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/cdn/final-audio"))
            server.enqueue(partial("bytes 0-2/6", "abc").setHeader("ETag", "\"strong\""))
            server.enqueue(partial("bytes 3-5/6", "def").setHeader("ETag", "\"strong\""))
            redirectClient.newCall(Request.Builder().url(server.url("/start")).build()).execute().use {
                assertEquals("abcdef", it.body!!.string())
            }
            server.takeRequest() // weak ETag test
            assertEquals("/start", server.takeRequest().path)
            assertEquals("/cdn/final-audio", server.takeRequest().path)
            assertEquals("/cdn/final-audio", server.takeRequest().path)
        }

    @Test fun `d05 resume rejects changed range total when expected content length is known`() = MockWebServer().use { server ->
        validator = "\"original\""
        var savedLength: Long? = 10L
        val checkingClient = OkHttpClient.Builder()
            .addInterceptor(
                ProgressiveDownloadHttp(
                    validator = { validator },
                    saveValidator = { validator = it },
                    requireRestart = { restart = true },
                    continuations = OkHttpClient(),
                    expectedContentLength = { savedLength },
                ),
            ).build()
        server.enqueue(partial("bytes 2-9/12", "cdefghij").setHeader("ETag", "\"original\""))
        val request = Request.Builder().url(server.url("/audio")).header("Range", "bytes=2-").build()
        assertThrows(ProgressiveRestartRequiredException::class.java) {
            checkingClient.newCall(request).execute().use { it.body!!.string() }
        }
        assertTrue(restart)

        // Matching total succeeds cleanly.
        restart = false
        savedLength = 6L
        server.enqueue(partial("bytes 2-5/6", "cdef").setHeader("ETag", "\"original\""))
        checkingClient.newCall(request).execute().use {
            assertEquals("cdef", it.body!!.string())
        }
        assertFalse(restart)
    }

    @Test fun `d05 resume rejects 206 omitting required validator when saved validator exists`() = MockWebServer().use { server ->
        validator = "\"original\""
        server.enqueue(partial("bytes 2-5/6", "cdef")) // Missing ETag header
        assertThrows(ProgressiveRestartRequiredException::class.java) { read(server, "bytes=2-") }
        assertTrue(restart)

        // Continuation chunk in joinRanges also rejects omitted ETag when saved validator exists.
        restart = false
        server.enqueue(partial("bytes 2-3/6", "cd").setHeader("ETag", "\"original\""))
        server.enqueue(partial("bytes 4-5/6", "ef")) // Missing ETag on continuation
        assertThrows(ProgressiveRestartRequiredException::class.java) { read(server, "bytes=2-") }
        assertTrue(restart)
    }

    @Test fun `d05 416 on range resume throws ProgressiveRestartRequiredException`() = MockWebServer().use { server ->
        validator = "\"original\""
        server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */2"))
        assertThrows(ProgressiveRestartRequiredException::class.java) { read(server, "bytes=4-") }
        assertTrue(restart)
    }

    @Test fun `d05 joinRanges delegates timeout to active continuation response after advance`() {
        val firstTimeout = Timeout().timeout(11, TimeUnit.SECONDS)
        val secondTimeout = Timeout().timeout(22, TimeUnit.SECONDS)
        var firstClosed = false
        var secondClosed = false

        fun fakePartialResponse(
            request: Request,
            rangeHeader: String,
            payload: String,
            timeout: Timeout,
            onClose: () -> Unit,
        ): Response {
            val data = Buffer().writeUtf8(payload)
            val customSource = object : Source {
                private var isClosed = false
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (isClosed) throw IllegalStateException("Read from closed source")
                    return data.read(sink, byteCount)
                }

                override fun timeout(): Timeout {
                    if (isClosed) throw IllegalStateException("timeout() called on closed source")
                    return timeout
                }

                override fun close() {
                    isClosed = true
                    onClose()
                }
            }.buffer()
            val body = object : ResponseBody() {
                override fun contentType() = null
                override fun contentLength() = payload.length.toLong()
                override fun source() = customSource
            }
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(206)
                .message("Partial Content")
                .header("Content-Range", rangeHeader)
                .header("ETag", "\"v1\"")
                .body(body)
                .build()
        }

        val continuationFactory = Call.Factory { req ->
            object : Call {
                private var canceled = false
                override fun request(): Request = req
                override fun execute(): Response =
                    fakePartialResponse(req, "bytes 3-5/6", "def", secondTimeout) { secondClosed = true }

                override fun enqueue(responseCallback: okhttp3.Callback) {
                    responseCallback.onResponse(this, execute())
                }

                override fun cancel() {
                    canceled = true
                }

                override fun isExecuted(): Boolean = true
                override fun isCanceled(): Boolean = canceled
                override fun timeout(): Timeout = Timeout.NONE
                override fun clone(): Call = this
            }
        }

        val testClient = OkHttpClient.Builder()
            .addInterceptor(
                ProgressiveDownloadHttp(
                    validator = { "\"v1\"" },
                    saveValidator = {},
                    requireRestart = { restart = true },
                    continuations = continuationFactory,
                    rangeChunkBytes = 3L,
                ),
            )
            .addInterceptor { chain ->
                fakePartialResponse(chain.request(), "bytes 0-2/6", "abc", firstTimeout) { firstClosed = true }
            }
            .build()

        val req = Request.Builder().url("https://example.invalid/audio.mp3").build()
        testClient.newCall(req).execute().use { response ->
            val source = checkNotNull(response.body).source()
            assertSame("Before advance, timeout must delegate to first response", firstTimeout, source.timeout())

            val part1 = ByteArray(3)
            source.readFully(part1)
            assertEquals("abc", String(part1))

            // Reading the 4th byte triggers advance(), closing first.body and switching to continuation response.
            val fourthByte = source.readByte().toInt().toChar()
            assertEquals('d', fourthByte)
            assertTrue("First response must be closed after advance()", firstClosed)
            assertSame("After advance, timeout must delegate to second response", secondTimeout, source.timeout())

            val remaining = source.readUtf8()
            assertEquals("ef", remaining)
        }
        assertTrue(secondClosed)
    }

    private fun boundedClient() = OkHttpClient.Builder().addInterceptor(
        ProgressiveDownloadHttp({ validator }, { validator = it }, { restart = true }, OkHttpClient(), 3L)
    ).build()

    private fun partial(range: String, body: String) =
        MockResponse().setResponseCode(206).setHeader("Content-Range", range).setBody(body)

    private fun read(server: MockWebServer, range: String? = null): String {
        val request = Request.Builder().url(server.url("/audio")).apply {
            if (range != null) header("Range", range)
        }.build()
        return client.newCall(request).execute().use { checkNotNull(it.body).string() }
    }
}
