package ru.nedotify.app.downloads

import android.app.Application
import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import ru.nedotify.app.data.*
import ru.nedotify.app.testing.FixtureStorageContext

@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadRetryDeferralTest {
    private lateinit var targetContext: Context

    @Before fun initWorkManager() {
        targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        WorkManagerTestInitHelper.initializeTestWorkManager(targetContext)
    }

    @After fun clearWorkManager() {
        WorkManager.getInstance(targetContext).cancelAllWork().result.get()
    }

    @Test fun daoDeferDownloadAllowsQueuedPreparingAndDownloadingAndRejectsOtherStates() = runBlocking {
        withFixtureDownloads(MusicNetwork()) { _, repository, _ ->
            val dao = repository.dao
            val track = Track("youtube:dao00000001", "Song", "Artist", source = "youtube", sourceId = "dao00000001")
            dao.put(track)

            for ((index, state) in listOf("queued", "preparing", "downloading").withIndex()) {
                val oldGen = UUID.randomUUID().toString()
                val nextGen = UUID.randomUUID().toString()
                val notBefore = 1_800_000_000_000L + index
                dao.putDownload(OfflineDownload(track.id, oldGen, state))
                assertEquals("deferDownload must update state=$state", 1,
                    dao.deferDownload(track.id, oldGen, nextGen, notBefore, index + 1, "Retry later"))
                val updated = dao.download(track.id)!!
                assertEquals("queued", updated.state)
                assertEquals(nextGen, updated.generation)
                assertEquals(notBefore, updated.retryNotBefore)
                assertEquals(index + 1, updated.retryAttempts)
                assertEquals("Retry later", updated.error)
            }

            for (state in listOf("paused", "complete", "removing", "remove_failed", "failed")) {
                val oldGen = UUID.randomUUID().toString()
                val nextGen = UUID.randomUUID().toString()
                dao.putDownload(OfflineDownload(track.id, oldGen, state))
                assertEquals("deferDownload must reject state=$state", 0,
                    dao.deferDownload(track.id, oldGen, nextGen, 1_800_000_000_000L, 1, "Nope"))
                assertEquals(oldGen, dao.download(track.id)!!.generation)
                assertEquals(state, dao.download(track.id)!!.state)
            }

            val actualGen = UUID.randomUUID().toString()
            dao.putDownload(OfflineDownload(track.id, actualGen, "queued"))
            assertEquals(0, dao.deferDownload(track.id, UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                1_800_000_000_000L, 1, "Wrong generation"))
        }
    }

    @Test fun rateLimit429RetryAfterInQueuedStateUpdatesRoomAndSchedulesDelayedWork() = runBlocking {
        val network = retryAfterNetwork(code = 429, retryAfter = "120")
        withFixtureDownloads(network) { context, repository, downloads ->
            val track = Track("youtube:dl01queued1", "Sky High", "Elektronomia",
                durationMs = 236_000, source = "youtube", sourceId = "dl01queued1")
            repository.prepareDownload(track)
            val oldGen = UUID.randomUUID().toString()
            val record = OfflineDownload(track.id, oldGen, state = "queued", retryAttempts = 0)
            repository.dao.putDownload(record)

            val failure = runCatching {
                repository.downloadWithCandidates(track, { false }) {}
            }.exceptionOrNull() as? SourceFailure ?: error("Expected 429 SourceFailure")
            val status = mediaResponseStatus(failure)
            assertEquals(429, status)
            assertTrue(downloadRetry(failure, record.retryAttempts, status))
            val now = System.currentTimeMillis()
            val notBefore = downloadRetryNotBefore(failure, status, now)!!
            assertTrue(notBefore >= now + 115_000L)

            val deferred = downloads.deferRetry(record, notBefore, record.retryAttempts + 1, failureText(failure, status))
            assertTrue(deferred)

            val updated = repository.dao.download(track.id)!!
            assertEquals("queued", updated.state)
            assertNotEquals(oldGen, updated.generation)
            assertEquals(notBefore, updated.retryNotBefore)
            assertEquals(1, updated.retryAttempts)
            assertTrue(updated.error.isNotBlank())

            val workInfo = WorkManager.getInstance(context).getWorkInfoById(UUID.fromString(updated.generation)).get()
            assertNotNull(workInfo)
            assertEquals(WorkInfo.State.ENQUEUED, workInfo!!.state)
            assertTrue("Expected positive WorkManager initialDelayMillis, got ${workInfo.initialDelayMillis}",
                workInfo.initialDelayMillis > 60_000L)
            assertTrue(workInfo.nextScheduleTimeMillis >= notBefore - 1_000L)
            assertTrue(Downloads.TAG in workInfo.tags)
            assertTrue(Downloads.name(track.id) in workInfo.tags)
        }
    }

    @Test fun serviceUnavailable503RetryAfterInPreparingStateUpdatesRoomAndSchedulesDelayedWork() = runBlocking {
        val futureMs = ((System.currentTimeMillis() + 300_000L) / 1_000L) * 1_000L
        val httpDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(futureMs).atOffset(ZoneOffset.UTC))
        val network = retryAfterNetwork(code = 503, retryAfter = httpDate)
        withFixtureDownloads(network) { context, repository, downloads ->
            val track = Track("youtube:dl01prep001", "Sky High", "Elektronomia",
                durationMs = 236_000, source = "youtube", sourceId = "dl01prep001")
            repository.prepareDownload(track)
            val oldGen = UUID.randomUUID().toString()
            val record = OfflineDownload(track.id, oldGen, state = "preparing", retryAttempts = 1)
            repository.dao.putDownload(record)

            val failure = runCatching {
                repository.downloadWithCandidates(track, { false }) {}
            }.exceptionOrNull() as? SourceFailure ?: error("Expected 503 SourceFailure")
            val status = mediaResponseStatus(failure)
            assertEquals(503, status)
            assertTrue(downloadRetry(failure, record.retryAttempts, status))
            val notBefore = downloadRetryNotBefore(failure, status, System.currentTimeMillis())!!
            assertEquals(futureMs, notBefore)

            val deferred = downloads.deferRetry(record, notBefore, record.retryAttempts + 1, failureText(failure, status))
            assertTrue(deferred)

            val updated = repository.dao.download(track.id)!!
            assertEquals("queued", updated.state)
            assertNotEquals(oldGen, updated.generation)
            assertEquals(futureMs, updated.retryNotBefore)
            assertEquals(2, updated.retryAttempts)

            val workInfo = WorkManager.getInstance(context).getWorkInfoById(UUID.fromString(updated.generation)).get()
            assertNotNull(workInfo)
            assertEquals(WorkInfo.State.ENQUEUED, workInfo!!.state)
            assertTrue("Expected positive WorkManager initialDelayMillis, got ${workInfo.initialDelayMillis}",
                workInfo.initialDelayMillis > 120_000L)
            assertTrue(workInfo.nextScheduleTimeMillis >= futureMs - 1_000L)
        }
    }

    @Test fun deferRetryHandlesBenignConcurrentChangesAndFailsUnexpectedNonDeferrableStates() = runBlocking {
        withFixtureDownloads(MusicNetwork()) { context, repository, downloads ->
            val dao = repository.dao
            val workManager = WorkManager.getInstance(context)
            val track = Track("soundcloud:42", "Song", "Artist", source = "soundcloud", sourceId = "42")
            dao.put(track)
            val notBefore = System.currentTimeMillis() + 60_000L

            // Missing row -> benign true, nothing enqueued
            val missingRecord = OfflineDownload(track.id, UUID.randomUUID().toString(), "queued")
            assertTrue(downloads.deferRetry(missingRecord, notBefore, 1, "429"))
            assertTrue(workManager.getWorkInfosForUniqueWork(Downloads.name(track.id)).get().isEmpty())

            // Replaced generation -> benign true, untouched
            val oldGen = UUID.randomUUID().toString()
            val newGen = UUID.randomUUID().toString()
            dao.putDownload(OfflineDownload(track.id, newGen, "queued"))
            assertTrue(downloads.deferRetry(OfflineDownload(track.id, oldGen, "queued"), notBefore, 1, "429"))
            assertEquals(newGen, dao.download(track.id)!!.generation)
            assertTrue(workManager.getWorkInfosForUniqueWork(Downloads.name(track.id)).get().isEmpty())

            // Benign terminal/paused states with matching generation -> benign true, untouched
            for (benignState in listOf("paused", "removing", "remove_failed", "complete")) {
                val gen = UUID.randomUUID().toString()
                val row = OfflineDownload(track.id, gen, benignState)
                dao.putDownload(row)
                assertTrue("Expected benign true for state=$benignState",
                    downloads.deferRetry(row, notBefore, 1, "429"))
                assertEquals(benignState, dao.download(track.id)!!.state)
                assertEquals(gen, dao.download(track.id)!!.generation)
            }
            assertTrue(workManager.getWorkInfosForUniqueWork(Downloads.name(track.id)).get().isEmpty())

            // Non-benign unexpected state with matching generation -> returns false, marks failed, no WorkManager job
            val brokenGen = UUID.randomUUID().toString()
            val unexpected = OfflineDownload(track.id, brokenGen, "unexpected")
            dao.putDownload(unexpected)
            assertFalse(downloads.deferRetry(unexpected, notBefore, 1, "Rate limited"))
            val afterUnexpected = dao.download(track.id)!!
            assertEquals("failed", afterUnexpected.state)
            assertEquals("Rate limited", afterUnexpected.error)
            assertEquals(brokenGen, afterUnexpected.generation)
            assertTrue(workManager.getWorkInfosForUniqueWork(Downloads.name(track.id)).get().isEmpty())

            // Already failed with matching generation -> returns false, no WorkManager job
            val failedRow = afterUnexpected
            assertFalse(downloads.deferRetry(failedRow, notBefore, 2, "Rate limited again"))
            assertTrue(workManager.getWorkInfosForUniqueWork(Downloads.name(track.id)).get().isEmpty())
        }
    }

    private fun retryAfterNetwork(code: Int, retryAfter: String): MusicNetwork =
        MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url.host == "music.youtube.com" && request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@addInterceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            when (request.url.host to request.url.encodedPath) {
                "music.youtube.com" to "/youtubei/v1/player" -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(code).message("Limited").header("Retry-After", retryAfter)
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
                "soundcloud.com" to "/" -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body("""<script src="https://a-v2.sndcdn.com/assets/player.js"></script>""".toResponseBody("text/html".toMediaType()))
                    .build()
                "a-v2.sndcdn.com" to "/assets/player.js" -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body("""client_id:"abcdefghijklmnopqrstuvwxyz123456"""".toResponseBody("application/javascript".toMediaType()))
                    .build()
                "api-v2.soundcloud.com" to "/search/tracks" -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body("""{"collection":[]}""".toResponseBody("application/json".toMediaType()))
                    .build()
                "lmusic.kz" to "/search" -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body("<html></html>".toResponseBody("text/html".toMediaType()))
                    .build()
                else -> error("Unexpected request: ${request.url}")
            }
        }.build())

    private suspend fun <T> withFixtureDownloads(
        network: MusicNetwork,
        block: suspend (Context, LibraryRepository, Downloads) -> T,
    ): T {
        val root = Files.createTempDirectory(targetContext.cacheDir.toPath(), "dl-retry-").toFile()
        val context = FixtureStorageContext(targetContext, root).apply {
            application = targetContext.applicationContext as Application
        }
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        val mediaDatabase = StandaloneDatabaseProvider(context)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = LibraryRepository(context, database.library(), Preferences(context), network)
        val downloads = Downloads(context, repository, scope, mediaDatabase)
        return try {
            // Wait deterministically for Downloads.init reconcile() on the empty DB before seeding rows.
            scope.coroutineContext.job.children.first().join()
            block(context, repository, downloads)
        } finally {
            scope.cancel()
            mediaDatabase.close()
            database.close()
            root.deleteRecursively()
        }
    }
}
