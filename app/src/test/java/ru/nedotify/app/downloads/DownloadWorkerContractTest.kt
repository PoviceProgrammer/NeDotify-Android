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

    @Test fun `upstream failures advance candidates before progress but preserve partial transfers`() {
        val upstream = SourceFailure("Bad gateway", 502)
        val disconnected = IOException("Connection lost")
        val timedOut = SourceConnectionFailure("Timed out", IOException())
        assertTrue(canTryAnotherDownloadCandidate(upstream))
        assertFalse(canTryAnotherDownloadCandidate(upstream, madeProgress = true))
        assertFalse(canTryAnotherDownloadCandidate(disconnected))
        assertFalse(canTryAnotherDownloadCandidate(timedOut))
        assertTrue(canTryAnotherDownloadCandidate(DeterministicAudioDefect("Too short")))
        assertTrue(canTryAnotherDownloadCandidate(MediaAccessFailure(403), madeProgress = false))
        assertFalse(canTryAnotherDownloadCandidate(MediaAccessFailure(403), madeProgress = true))
        assertFalse(canTryAnotherDownloadCandidate(SourceFailure("Unavailable", 503, "60")))
        assertFalse(canTryAnotherDownloadCandidate(SourceFailure("Limited", 429)))
        assertFalse(canTryAnotherDownloadCandidate(diskFullFailure()))
        assertFalse(canTryAnotherDownloadCandidate(FreeSpaceUnknownException()))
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

    @Test fun `worker rethrows DeterministicAudioDefect from verifyVod and triggers pending export`() {
        val worker = source("ru/nedotify/app/downloads/TrackDownloadWorker.kt")
        val verifyCatch = worker.substringAfter("storage.verifyVod(").substringBefore("transferAsset(pack.url")
        assertTrue(
            "verifyVod catch block must rethrow DeterministicAudioDefect before InvalidDownloadedAudio",
            verifyCatch.contains("error is DeterministicAudioDefect") &&
                verifyCatch.indexOf("error is DeterministicAudioDefect") < verifyCatch.indexOf("InvalidDownloadedAudio("),
        )
        assertTrue(
            "worker must trigger pending audio export after completion",
            worker.contains("downloads.triggerPendingAudioExport(trackId)"),
        )
    }

    @Test fun `Run 2 queue, worker, lock, and error channel invariants hold`() {
        val worker = source("ru/nedotify/app/downloads/TrackDownloadWorker.kt")
        val slotBody = worker.substringAfter("private suspend fun runSlotWorker()").substringBefore("private suspend fun executeTrack(")
        assertFalse("runSlotWorker must not call setForeground before claiming a track", slotBody.contains("setForeground("))
        assertTrue("runSlotWorker must check metered network", slotBody.contains("shouldDeferForMeteredNetwork("))
        assertTrue("worker must reset progress when removing cache", worker.contains("dao.resetDownloadProgress("))
        val retryBranch = worker.substringAfter("} else if (retry) {").substringBefore("} else {")
        assertTrue("transient retries must always call deferTransientRetry", retryBranch.contains("downloads.deferTransientRetry("))
        assertFalse("transient retries must not bypass deferral when slotMode is false", retryBranch.contains("if (slotMode)"))

        val downloads = source("ru/nedotify/app/downloads/Downloads.kt")
        assertTrue("Downloads must use workScheduleLocks", downloads.contains("workScheduleLocks"))
        assertTrue("Downloads must re-check generation before enqueueUniqueWork", downloads.contains("dao.download(next.trackId)?.generation != next.generation"))
        assertTrue("slot-originated defers must use REPLACE", downloads.contains("if (fromSlotWorker) ExistingWorkPolicy.REPLACE"))
        assertTrue("Downloads.errors must be backed by Channel(BUFFERED)", downloads.contains("Channel<String>(Channel.BUFFERED)"))
        assertFalse("legacy forTrack must be removed", downloads.contains("fun forTrack("))
        assertFalse("legacy trackLock must be removed", downloads.contains("fun trackLock("))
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
