package ru.nedotify.app.downloads

import kotlinx.coroutines.test.runCurrent

import androidx.media3.exoplayer.offline.Downloader
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.sync.withLock

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DownloadCancellationTest {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun diskRemovalWaitsForLoaderCloseAndBlocksNewReadersOnlyForThatTrack()=kotlinx.coroutines.test.runTest {
        val reads=OfflineReadLeases()
        val old=reads.acquire("a")
        var deleted=false
        val removal=async {reads.withRemoval("a"){deleted=true}}
        runCurrent()
        assertFalse(deleted);assertFalse(removal.isCompleted)
        assertThrows(ru.nedotify.app.data.SourceFailure::class.java){reads.acquire("a")}
        reads.acquire("b").close()
        old.close();removal.await();assertTrue(deleted)
        reads.acquire("a").close()
        val existing=reads.acquire("a")
        val cancelled=async {reads.withRemoval("a"){fail("must wait")}}
        runCurrent();cancelled.cancelAndJoin()
        reads.acquire("a").close();existing.close()
    }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun `withRemoval times out on stuck reader and releases removal fence`() = kotlinx.coroutines.test.runTest {
        val reads = OfflineReadLeases()
        val stuck = reads.acquire("a")
        val error = runCatching { reads.withRemoval("a", timeoutMs = 1_000L) { fail("must not delete") } }.exceptionOrNull()
        assertTrue("Expected OfflineReadLeaseTimeoutException, got $error", error is OfflineReadLeaseTimeoutException)
        stuck.close()
        // Removal flag must be cleared so both new readers and retries succeed.
        reads.acquire("a").close()
        var deleted = false
        reads.withRemoval("a", timeoutMs = 1_000L) { deleted = true }
        assertTrue(deleted)
    }
    @Test fun waitingForOneTrackCannotBlockCommandsForAnotherTrack()=kotlinx.coroutines.test.runTest {
        val locks=DownloadCommandLocks()
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val removing=async {locks.withLock("a") {entered.complete(Unit);release.await()}}
        entered.await()
        val sameTrack=async {locks.withLock("a") {}}
        val otherTrack=async {locks.withLock("b") {"paused"}}
        assertEquals("paused",otherTrack.await());assertFalse(sameTrack.isCompleted)
        release.complete(Unit);removing.await();sameTrack.await()
    }
    @Test fun `cancel waits for the old downloader to stop before releasing the track`()=runBlocking {
        val started=CountDownLatch(1);val exited=AtomicBoolean();val cancelled=AtomicBoolean()
        val downloader=object:Downloader {
            override fun download(progressListener:Downloader.ProgressListener?) {
                started.countDown()
                try {CountDownLatch(1).await(8,TimeUnit.SECONDS)} finally {exited.set(true)}
            }
            override fun cancel(){cancelled.set(true)}
            override fun remove(){}
        }
        withTimeout(5000) {
            val job=launch {awaitDownload(downloader,Downloader.ProgressListener {_,_,_->})}
            assertTrue(withContext(Dispatchers.IO){started.await(3,TimeUnit.SECONDS)})
            job.cancelAndJoin()
            assertTrue(exited.get());assertTrue(cancelled.get());assertTrue(job.isCancelled)
        }
    }

    @Test fun `reference counted command locks serialize per track and allow tryWithLock`() = kotlinx.coroutines.test.runTest {
        val locks = DownloadCommandLocks()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = async {
            locks.withLock("a") {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        assertNull(locks.tryWithLock("a") { "blocked" })
        assertEquals("free", locks.tryWithLock("b") { "free" })
        release.complete(Unit)
        holder.await()
        assertEquals("reacquired", locks.tryWithLock("a") { "reacquired" })
    }
}
