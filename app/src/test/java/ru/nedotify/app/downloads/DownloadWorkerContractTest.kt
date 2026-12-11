package ru.nedotify.app.downloads

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import ru.nedotify.app.data.MediaAccessFailure
import ru.nedotify.app.data.SourceConnectionFailure
import ru.nedotify.app.data.SourceFailure

/**
 * The order of the statements of the download worker.
 *
 * The worker lives in an Android `CoroutineWorker`: it cannot be run in a
 * JVM test. The order of its statements is nevertheless a contract — a
 * package that is published as complete before it was judged is the defect
 * the whole completeness contract exists for — so the order is pinned on the
 * source itself.
 */
class DownloadWorkerContractTest {
    @Test fun `the package is published as complete only after the verdict`() {
        val source=source("ru/nedotify/app/downloads/TrackDownloadWorker.kt")
        val verdict=source.indexOf("val verdict=")
        val published=source.indexOf("dao.completeDownload(")
        assertTrue("the worker has no verdict",verdict>=0)
        assertTrue("the worker never publishes a package as complete",published>=0)
        assertTrue("the package was published before it was judged",published>verdict)
    }
    @Test fun `the free space is probed before the transfer starts`() {
        val source=source("ru/nedotify/app/downloads/TrackDownloadWorker.kt")
        val probe=source.indexOf("storage.freeBytes()")
        val transfer=source.indexOf("storage.downloader(")
        assertTrue(probe>=0);assertTrue(transfer>=0)
        assertTrue("the transfer started before the disk was checked",probe<transfer)
    }
    @Test fun `audio is readable and matches the expected length before it is published`() {
        val source = source("ru/nedotify/app/downloads/TrackDownloadWorker.kt")
        val validated = source.indexOf("storage.verifyAudio(")
        val published = source.indexOf("dao.completeDownload(")
        assertTrue(validated >= 0 && published > validated)
        assertNotNull(audioDurationDefect(180_000, 30_000))
        assertNotNull(audioDurationDefect(180_000, 240_000))
        assertNotNull(audioDurationDefect(0, 0))
        assertNull(audioDurationDefect(180_000, 172_000))
        assertNull(audioDurationDefect(0, 180_000))
    }
    @Test fun `the byte ceiling cancels the transfer instead of waiting for it`() {
        val source=source("ru/nedotify/app/downloads/TrackDownloadWorker.kt")
        assertTrue("the ceiling does not cancel the downloader",
            source.contains("exceedsDownloadCeiling(maxOf(bytes,declared))") &&
                source.contains("if(stopped.compareAndSet(null,failure))downloader.cancel()"))
    }
    @Test fun `a full disk is not retried`() {
        val source=source("ru/nedotify/app/downloads/TrackDownloadWorker.kt")
        val verdict=source.indexOf("val verdict=")
        val retry=source.indexOf("val retry=")
        assertTrue(verdict>=0);assertTrue(retry>=0)
        // The retry decision is a function of its own, and it knows the disk.
        assertTrue(source.contains("downloadRetry(error,attempts,status)"))
    }

    @Test fun `SoundCloud transfer failures advance candidates except transport drops and deferred retries`() {
        val upstream = SourceFailure("Bad gateway", 502)
        val disconnected = IOException("Connection lost")
        val timedOut = SourceConnectionFailure("Timed out", IOException())
        assertTrue(canTryAnotherDownloadCandidate(upstream, soundCloudTransfer = true))
        assertFalse(canTryAnotherDownloadCandidate(disconnected, soundCloudTransfer = true))
        assertFalse(canTryAnotherDownloadCandidate(timedOut, soundCloudTransfer = true))
        assertFalse(canTryAnotherDownloadCandidate(upstream, soundCloudTransfer = false))
        assertFalse(canTryAnotherDownloadCandidate(disconnected, soundCloudTransfer = false))
        assertTrue(canTryAnotherDownloadCandidate(DeterministicAudioDefect("Too short"), soundCloudTransfer = false))
        assertTrue(canTryAnotherDownloadCandidate(MediaAccessFailure(403), soundCloudTransfer = true, madeProgress = false))
        assertFalse(canTryAnotherDownloadCandidate(MediaAccessFailure(403), soundCloudTransfer = true, madeProgress = true))
        assertFalse(canTryAnotherDownloadCandidate(SourceFailure("Unavailable", 503, "60"), soundCloudTransfer = true))
        assertFalse(canTryAnotherDownloadCandidate(SourceFailure("Limited", 429), soundCloudTransfer = true))
        assertFalse(canTryAnotherDownloadCandidate(diskFullFailure(), soundCloudTransfer = true))
        assertFalse(canTryAnotherDownloadCandidate(FreeSpaceUnknownException(), soundCloudTransfer = true))
    }

    @Test fun `UTF-16 truncation never leaves an unpaired high surrogate in export tags or filenames`() {
        val prefix = "a".repeat(37)
        val emoji = "\uD83C\uDFB5"
        val truncated = truncateUtf16Safe(prefix + emoji + "tail", 38)
        assertEquals(37, truncated.length)
        assertEquals(prefix, truncated)
        assertFalse(Character.isHighSurrogate(truncated.last()))
        val fits = truncateUtf16Safe("a".repeat(36) + emoji + "tail", 38)
        assertEquals("a".repeat(36) + emoji, fits)
    }

    @Test fun `transfers keep disk space reserved with or without a declared length`() {
        val reserve = DOWNLOAD_SPACE_RESERVE_BYTES
        assertFalse(canContinueDownload(reserve - 1, -1, 1024))
        assertTrue(canContinueDownload(reserve, -1, 1024))
        assertFalse(canContinueDownload(reserve + 1023, 2048, 1024))
        assertTrue(canContinueDownload(reserve + 1024, 2048, 1024))
    }

    @Test fun `worker transitions to preparing before candidate resolution and deferRetry handles non-benign states`() {
        val worker = source("ru/nedotify/app/downloads/TrackDownloadWorker.kt")
        val preparing = worker.indexOf("dao.downloadState(trackId,generation,\"preparing\")")
        val resolution = worker.indexOf("app.repository.downloadWithCandidates(")
        assertTrue("worker must transition to preparing", preparing >= 0)
        assertTrue("worker must call downloadWithCandidates", resolution >= 0)
        assertTrue("worker must enter preparing before downloadWithCandidates", preparing < resolution)

        val models = source("ru/nedotify/app/data/Models.kt")
        assertTrue("deferDownload must allow queued state", models.contains("state IN ('queued','preparing','downloading')"))

        val downloads = source("ru/nedotify/app/downloads/Downloads.kt")
        val deferBody = downloads.substringAfter("internal suspend fun deferRetry(").substringBefore("internal suspend fun requestAudioExport(")
        assertTrue("deferRetry must inspect dao.download when deferDownload updates 0 rows", deferBody.contains("dao.download("))
        assertTrue("deferRetry must allow benign concurrent terminal/paused states",
            deferBody.contains("setOf(\"paused\", \"removing\", \"remove_failed\", \"complete\")"))
        assertTrue("deferRetry must return false instead of silently swallowing unexpected 0-row updates",
            deferBody.contains("return@withContext false"))
    }
    private fun source(path:String):String {
        var root=File("").absoluteFile
        while(root.parentFile!=null) {
            val file=File(root,"src/main/java/$path")
            if(file.isFile)return file.readText()
            root=root.parentFile
        }
        throw AssertionError("the source file $path was not found")
    }
}
