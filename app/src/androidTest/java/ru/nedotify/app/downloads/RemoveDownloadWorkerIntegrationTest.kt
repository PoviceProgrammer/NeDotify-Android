package ru.nedotify.app.downloads

import android.app.Application
import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import ru.nedotify.app.data.*
import ru.nedotify.app.testing.FixtureStorageContext

@UnstableApi
@RunWith(AndroidJUnit4::class)
class RemoveDownloadWorkerIntegrationTest {
    private lateinit var targetContext: Context

    @Before fun initWorkManager() {
        targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        WorkManagerTestInitHelper.initializeTestWorkManager(targetContext)
    }

    @After fun clearWorkManager() {
        WorkManager.getInstance(targetContext).cancelAllWork().result.get()
    }

    @Test fun removesCachedBytesAndDownloadRowWhilePreservingSavedLibraryTrack() = runBlocking {
        val track = Track("soundcloud:1", "Saved Track", "Artist", source = "soundcloud", sourceId = "1", favorite = true)
        withFixtureDownloads { context, repository, downloads ->
            repository.dao.put(track)
            seedCacheSpan(downloads.storage, track.id, "https://cf-media.sndcdn.com/saved.mp3", byteArrayOf(1, 2, 3, 4))
            val gen = UUID.randomUUID().toString()
            repository.dao.putDownload(OfflineDownload(track.id, gen, state = "removing", bytes = 4))
            assertTrue(downloads.storage.bytes(track.id) > 0)

            val worker = buildRemoveWorker(context, downloads, repository, track.id, UUID.fromString(gen))
            assertEquals(ListenableWorker.Result.success(), worker.doWork())

            assertEquals(0L, downloads.storage.bytes(track.id))
            assertNull(repository.dao.download(track.id))
            assertNotNull(repository.dao.track(track.id))
        }
    }

    @Test fun deletesUnusedTransientTrackAfterRemovingFailedOrCancelledDownload() = runBlocking {
        val track = Track("soundcloud:2", "Transient Track", "Artist", source = "soundcloud", sourceId = "2")
        withFixtureDownloads { context, repository, downloads ->
            repository.dao.put(track)
            downloads.transientDownloads.mark(track.id)
            downloads.retryLedger.incrementAuth(track.id)
            seedCacheSpan(downloads.storage, track.id, "https://cf-media.sndcdn.com/partial.mp3", byteArrayOf(1, 2, 3))
            val gen = UUID.randomUUID().toString()
            repository.dao.putDownload(OfflineDownload(track.id, gen, state = "removing", bytes = 3))

            val worker = buildRemoveWorker(context, downloads, repository, track.id, UUID.fromString(gen))
            assertEquals(ListenableWorker.Result.success(), worker.doWork())

            assertEquals(0L, downloads.storage.bytes(track.id))
            assertNull(repository.dao.download(track.id))
            assertNull(repository.dao.track(track.id))
            assertFalse(downloads.transientDownloads.isTransient(track.id))
            assertEquals(0, downloads.retryLedger.authAttempts(track.id))
        }
    }

    @Test fun keepsTransientTrackWhenUserAddedItToPlaylistOrFavorites() = runBlocking {
        val track = Track("soundcloud:3", "Pinned Track", "Artist", source = "soundcloud", sourceId = "3")
        withFixtureDownloads { context, repository, downloads ->
            repository.dao.put(track)
            downloads.transientDownloads.mark(track.id)
            repository.dao.putPlaylist(Playlist("p1", "Playlist"))
            repository.dao.addToPlaylist("p1", track)
            val gen = UUID.randomUUID().toString()
            repository.dao.putDownload(OfflineDownload(track.id, gen, state = "removing"))

            val worker = buildRemoveWorker(context, downloads, repository, track.id, UUID.fromString(gen))
            assertEquals(ListenableWorker.Result.success(), worker.doWork())

            assertNull(repository.dao.download(track.id))
            assertNotNull(repository.dao.track(track.id))
            assertFalse(downloads.transientDownloads.isTransient(track.id))
        }
    }

    @Test fun ignoresMismatchedGenerationWithoutDeletingCacheOrRow() = runBlocking {
        val track = Track("soundcloud:4", "Guarded Track", "Artist", source = "soundcloud", sourceId = "4")
        withFixtureDownloads { context, repository, downloads ->
            repository.dao.put(track)
            seedCacheSpan(downloads.storage, track.id, "https://cf-media.sndcdn.com/kept.mp3", byteArrayOf(7, 8, 9))
            val currentGen = UUID.randomUUID().toString()
            val staleGen = UUID.randomUUID()
            repository.dao.putDownload(OfflineDownload(track.id, currentGen, state = "complete", bytes = 3))

            val worker = buildRemoveWorker(context, downloads, repository, track.id, staleGen)
            assertEquals(ListenableWorker.Result.success(), worker.doWork())

            assertEquals(3L, downloads.storage.bytes(track.id))
            assertEquals(currentGen, repository.dao.download(track.id)?.generation)
            assertEquals("complete", repository.dao.download(track.id)?.state)
        }
    }

    private fun seedCacheSpan(storage: DownloadStorage, trackId: String, url: String, payload: ByteArray) {
        val key = downloadCacheKey(trackId, url)
        val hole = storage.cache.startReadWrite(key, 0, payload.size.toLong())
        try {
            val file = storage.cache.startFile(key, 0, payload.size.toLong())
            file.writeBytes(payload)
            storage.cache.commitFile(file, payload.size.toLong())
            val meta = ContentMetadataMutations()
            ContentMetadataMutations.setContentLength(meta, payload.size.toLong())
            storage.cache.applyContentMetadataMutations(key, meta)
        } finally {
            storage.cache.releaseHoleSpan(hole)
        }
    }

    private fun buildRemoveWorker(
        context: Context,
        downloads: Downloads,
        repository: LibraryRepository,
        trackId: String,
        workerId: UUID,
    ): RemoveDownloadWorker {
        val host = object : DownloadWorkerHost {
            override val downloads = downloads
            override val repository = repository
        }
        return TestListenableWorkerBuilder.from(context, RemoveDownloadWorker::class.java)
            .setId(workerId)
            .setInputData(workDataOf("trackId" to trackId))
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                    RemoveDownloadWorker(appContext, workerParameters).apply { testHost = host }
            })
            .build()
    }

    private suspend fun <T> withFixtureDownloads(
        block: suspend (Context, LibraryRepository, Downloads) -> T,
    ): T {
        val root = Files.createTempDirectory(targetContext.cacheDir.toPath(), "rm-worker-int-").toFile()
        val context = FixtureStorageContext(targetContext, root).apply {
            application = targetContext.applicationContext as Application
        }
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        val mediaDatabase = StandaloneDatabaseProvider(context)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = LibraryRepository(context, database.library(), Preferences(context), MusicNetwork())
        val downloads = Downloads(context, repository, scope, mediaDatabase)
        return try {
            scope.coroutineContext.job.children.first().join()
            block(context, repository, downloads)
        } finally {
            scope.cancel()
            runCatching { downloads.storage.cache.release() }
            mediaDatabase.close()
            database.close()
            root.deleteRecursively()
        }
    }
}
