package ru.nedotify.app.data

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.downloads.downloadRetry
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SoundCloudSingleFlightTest {
    @Test fun `cancelling one search does not cancel shared client id discovery`()=runBlocking {
        val started=CountDownLatch(1);val release=CountDownLatch(1);val scripts=AtomicInteger()
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val client=SoundCloudClient(network {request->when(request.url.host) {
            "soundcloud.com"->"<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
            "a-v2.sndcdn.com"->{scripts.incrementAndGet();started.countDown();check(release.await(5,TimeUnit.SECONDS));"client_id:\"abcdefghijklmnopqrstuvwxyz123456\""}
            else->"""{"collection":[]}"""
        }},scope)
        try {
            withTimeout(8000) {
                val a=async {client.search("first")}
                val b=async {client.search("second")}
                assertTrue(withContext(Dispatchers.IO){started.await(5,TimeUnit.SECONDS)})
                a.cancelAndJoin();release.countDown()
                assertTrue(b.await().isEmpty());assertEquals(1,scripts.get())
            }
        } finally {release.countDown();scope.cancel()}
    }
    @Test fun `unauthorized client id is refreshed once and shared id is reused afterwards`()=runBlocking {
        val scripts=AtomicInteger();val requests=AtomicInteger()
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val client=SoundCloudClient(network(code = { request ->
            if(request.url.host=="api-v2.soundcloud.com" && requests.incrementAndGet()==1)403 else 200
        }) {request->when(request.url.host) {
            "soundcloud.com"->"<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
            "a-v2.sndcdn.com"->{scripts.incrementAndGet();"client_id:\"abcdefghijklmnopqrstuvwxyz123456\""}
            else->"""{"collection":[]}"""
        }},scope)
        try {
            withTimeout(8000){client.search("first");client.search("second")}
            assertEquals(2,scripts.get());assertEquals(3,requests.get())
        } finally {scope.cancel()}
    }

    @Test fun `resolve rendition refreshes stale client id on 401 and 403 and rotates disk cache`() = runBlocking {
        for (status in listOf(401, 403)) {
            val cacheDir = Files.createTempDirectory("sc-rendition-refresh-").toFile()
            val cacheFile = cacheDir.resolve("soundcloud-client-id.txt")
            val staleId = "staleClientId0000000000000000001"
            val freshId = "freshClientId0000000000000000002"
            cacheFile.writeText("$staleId\n${System.currentTimeMillis()}")
            val scrapes = AtomicInteger()
            val mediaCalls = AtomicInteger()
            val seenClientIds = mutableListOf<String?>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val client = SoundCloudClient(
                network = network(code = { request ->
                    if (request.url.encodedPath == "/media/1" && request.url.queryParameter("client_id") == staleId) status else 200
                }) { request ->
                    when (request.url.host) {
                        "soundcloud.com" -> "<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
                        "a-v2.sndcdn.com" -> {
                            scrapes.incrementAndGet()
                            "client_id:\"$freshId\""
                        }
                        "api-v2.soundcloud.com" -> {
                            mediaCalls.incrementAndGet()
                            seenClientIds += request.url.queryParameter("client_id")
                            """{"url":"https://cf-media.sndcdn.com/ok.mp3"}"""
                        }
                        else -> "{}"
                    }
                },
                scope = scope,
                clientIdCacheFile = cacheFile,
            )
            try {
                val stream = client.resolve(SoundCloudRendition("https://api-v2.soundcloud.com/media/1", null))
                assertEquals("https://cf-media.sndcdn.com/ok.mp3", stream.url)
                assertEquals(1, scrapes.get())
                assertEquals(2, mediaCalls.get())
                assertEquals(listOf(staleId, freshId), seenClientIds)
                assertTrue(cacheFile.readText().startsWith(freshId))
            } finally {
                scope.cancel()
                cacheDir.deleteRecursively()
            }
        }
    }

    @Test fun `resolve rendition stops after one client id refresh when new id also fails`() = runBlocking {
        val scrapes = AtomicInteger()
        val mediaCalls = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val client = SoundCloudClient(
            network = network(code = { request ->
                if (request.url.host == "api-v2.soundcloud.com") 403 else 200
            }) { request ->
                when (request.url.host) {
                    "soundcloud.com" -> "<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
                    "a-v2.sndcdn.com" -> "client_id:\"freshId000000000000000000000000${scrapes.incrementAndGet()}\""
                    else -> {
                        mediaCalls.incrementAndGet()
                        "{}"
                    }
                }
            },
            scope = scope,
        )
        try {
            val error = runCatching {
                client.resolve(SoundCloudRendition("https://api-v2.soundcloud.com/media/1", null))
            }.exceptionOrNull() as? SourceFailure
            assertEquals(403, error?.httpCode)
            assertEquals(2, scrapes.get())
            assertEquals(2, mediaCalls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test fun `client id scrape timeout throws SourceConnectionFailure for retry policy`() = runBlocking {
        val release = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val client = SoundCloudClient(
            network = network { request ->
                when (request.url.host) {
                    "soundcloud.com" -> {
                        release.await(5, TimeUnit.SECONDS)
                        "<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
                    }
                    else -> "{}"
                }
            },
            scope = scope,
        ).apply { scrapeTimeoutMs = 40L }
        try {
            val error = runCatching { client.search("timeout") }.exceptionOrNull()
            assertTrue("Expected SourceConnectionFailure but got $error", error is SourceConnectionFailure)
            assertTrue(downloadRetry(error!!, attempt = 0, status = null))
        } finally {
            release.countDown()
            scope.cancel()
        }
    }

    private fun network(code: (Request) -> Int = { 200 }, body:(Request)->String)=MusicNetwork(OkHttpClient.Builder().addInterceptor {chain->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code(chain.request())).message("OK")
            .body(body(chain.request()).toResponseBody("application/json".toMediaType())).build()
    }.build())
}
