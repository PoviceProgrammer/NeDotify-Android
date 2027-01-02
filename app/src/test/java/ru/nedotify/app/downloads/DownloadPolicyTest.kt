package ru.nedotify.app.downloads

import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.data.MediaAccessFailure
import ru.nedotify.app.data.SourceConnectionFailure
import ru.nedotify.app.data.SourceFailure
import java.io.IOException

/**
 * The contract of a finished package: the bytes must be the whole recording,
 * the disk must have room, and a full disk must not be retried.
 */
class DownloadPolicyTest {
    @Test fun `a package that is shorter than the declared total is not complete`() {
        val verdict=downloadCompletion(5_000_000,4_000_000)
        assertTrue(verdict is DownloadCompletion.Incomplete)
        assertEquals("Файл загружен не полностью",(verdict as DownloadCompletion.Incomplete).reason)
    }
    @Test fun `a package that reached the declared total is complete`() {
        assertEquals(DownloadCompletion.Complete,downloadCompletion(5_000_000,5_000_000))
        assertTrue(downloadCompletion(5_000_000,6_000_000) is DownloadCompletion.Incomplete)
    }
    @Test fun `a complete short recording proceeds to audio validation`() {
        assertEquals(DownloadCompletion.Complete, downloadCompletion(1_024, 1_024))
        assertEquals(DownloadCompletion.Complete, downloadCompletion(null, 1_024))
        assertTrue(downloadCompletion(1_024, 1_023) is DownloadCompletion.Incomplete)
        assertTrue(downloadCompletion(null, 0) is DownloadCompletion.Incomplete)
    }
    @Test fun `a declared total of zero is no declaration at all`() {
        assertEquals(DownloadCompletion.Complete,downloadCompletion(0,1_024))
        assertEquals(DownloadCompletion.Complete,downloadCompletion(-1,1_024))
    }
    @Test fun `the declared total is the size of the whole file`() {
        // Media3 reports the total content length of the resource
        // (`CacheWriter.getLength()` is `endPosition - dataSpec.position`, and
        // the downloader builds its request with the position 0). The bytes
        // that were committed before the attempt are already counted in it.
        assertEquals(5_000_000L,expectedTotal(5_000_000))
        assertNull(expectedTotal(0))
        assertNull(expectedTotal(-1))
    }
    @Test fun `a server retry date is honored on 429 and 503 and capped at max backoff`() {
        val now = java.time.Instant.parse("2026-11-26T08:00:00Z").toEpochMilli()
        assertEquals(now + 600_000, downloadRetryNotBefore(SourceFailure("stop", 429, "600"), 429, now))
        assertEquals(now + MAX_RETRY_AFTER_MS, downloadRetryNotBefore(SourceFailure("stop", 429, "86400"), 429, now))
        assertEquals(now + 600_000,
            downloadRetryNotBefore(SourceFailure("unavailable", 503, "Thu, 26 Nov 2026 08:10:00 GMT"), 503, now))
        assertEquals(now + MAX_RETRY_AFTER_MS,
            retryAfterTime("Fri, 27 Nov 2026 08:00:00 GMT", now))
        assertNull(downloadRetryNotBefore(SourceFailure("unavailable", 500, "600"), 500, now))
        assertNull(retryAfterTime("-600", now))
        assertNull(retryAfterTime("999999999999999999", now))
    }

    @Test fun `a full disk is not a transient error`() {
        assertTrue(isDiskFull(IOException("write failed: ENOSPC (No space left on device)")))
        assertTrue(isDiskFull(IOException("outer",IOException("ENOSPC"))))
        assertTrue(isDiskFull(IOException("No space left on device")))
        assertFalse(isDiskFull(IOException("Connection reset")))
    }
    @Test fun `the app's own disk full verdict is recognised`() {
        // The verdict of the app is a type, not a text: a message that only
        // happens to say "no space" is not a verdict.
        assertTrue(isDiskFull(diskFullFailure()))
        assertTrue(isDiskFull(IOException("outer",diskFullFailure())))
        assertFalse(isDiskFull(IOException(DISK_FULL_MESSAGE)))
    }
    @Test fun `a full disk is never retried and says what to do`() {
        assertFalse(downloadCanRetry(0,null,diskFull=true))
        assertFalse(downloadCanRetry(0,503,diskFull=true))
        assertTrue(downloadCanRetry(0,null))
        assertEquals(DISK_FULL_MESSAGE,failureText(IOException("ENOSPC"),null))
        assertEquals(DISK_FULL_MESSAGE,failureText(diskFullFailure(),null))
    }
    @Test fun `the worker does not retry a full disk`() {
        assertFalse(downloadRetry(diskFullFailure(),0,null))
        assertFalse(downloadRetry(IOException("ENOSPC"),0,null))
        // An expired signature is retried: a new attempt resolves a new one.
        assertTrue(downloadRetry(IOException("Media3", MediaAccessFailure(401)),0,401))
        assertFalse(downloadRetry(MediaAccessFailure(403),1,403))
        assertFalse(downloadRetry(SourceFailure("Forbidden",403),0,403))
        assertTrue(downloadRetry(SourceFailure("Rate limited",429),0,429))
        // A plain I/O error is retried while the budget lasts.
        assertTrue(downloadRetry(IOException("reset"),0,null))
        assertFalse(downloadRetry(IOException("reset"),3,null))
        // A failure that is neither is not retried.
        assertFalse(downloadRetry(IllegalStateException("other"),0,null))
    }

    @Test fun `network and invalid audio can retry while permanent source failures and deterministic defects cannot`() {
        assertTrue(downloadRetry(SourceConnectionFailure("Read failed", IOException()), 0, null))
        assertTrue(downloadRetry(IOException("Wrapped", SourceConnectionFailure("Timeout", IOException())), 2, null))
        assertFalse(downloadRetry(SourceConnectionFailure("Read failed", IOException()), 3, null))
        val invalid = InvalidDownloadedAudio("Audio is truncated").apply { initCause(SourceFailure("Too short")) }
        assertTrue(downloadRetry(invalid, 0, null))
        assertFalse(downloadRetry(invalid, 3, null))
        val defect = DeterministicAudioDefect("Скачанная запись короче трека из каталога")
        assertFalse(downloadRetry(defect, 0, null))
        assertFalse(downloadRetry(IOException("Wrapped", defect), 0, null))
        assertFalse(downloadRetry(IOException("Media3", SourceFailure("Unsupported URL")), 0, null))
        assertFalse(downloadRetry(FreeSpaceUnknownException(), 0, null))
    }

    @Test fun `hls median tolerance ignores a short tail segment and clamps safely`() {
        assertEquals(10_000_000L, hlsMedianSegmentUs(listOf(10_000_000L, 10_000_000L, 200_000L)))
        assertEquals(1_000_000L, hlsToleranceUs(hlsMedianSegmentUs(listOf(10_000_000L, 10_000_000L, 200_000L))))
        assertEquals(2_000_000L, hlsMedianSegmentUs(listOf(2_000_000L, 2_000_000L)))
        assertEquals(666_666L, hlsToleranceUs(hlsMedianSegmentUs(listOf(2_000_000L, 2_000_000L))))
        assertEquals(400_000L, hlsToleranceUs(hlsMedianSegmentUs(listOf(300_000L, 300_000L, 300_000L))))
    }

    @Test fun `only new bytes extend the watchdog deadline`() {
        val clock = DownloadProgressClock(1_000)
        clock.onProgress(100, 10_000)
        clock.onProgress(100, 60_000)
        clock.onProgress(50, 65_000)
        assertEquals(60_000L, clock.idleFor(70_000))
        clock.onProgress(101, 71_000)
        assertEquals(1_000L, clock.idleFor(72_000))
    }
    @Test fun `the free space probe refuses a download that cannot fit`() {
        assertTrue(freeSpaceSufficient(MIN_FREE_BYTES,MIN_FREE_BYTES))
        assertFalse(freeSpaceSufficient(MIN_FREE_BYTES-1,MIN_FREE_BYTES))
        // A volume whose free space cannot be read fails closed: a download
        // that fills the disk takes the whole app down with it.
        assertFalse(freeSpaceSufficient(null,MIN_FREE_BYTES))
    }
    @Test fun `the ceiling stops a package that is too large`() {
        assertFalse(exceedsDownloadCeiling(MAX_DOWNLOAD_BYTES))
        assertTrue(exceedsDownloadCeiling(MAX_DOWNLOAD_BYTES+1))
    }
    @Test fun `the verdict of a stream that cannot be stored matches its text`() {
        assertTrue(streamVerdictMessage(StreamVerdict.DrmProtected).contains("DRM"))
        assertFalse(streamVerdictMessage(StreamVerdict.DrmProtected).contains("лиценз"))
        assertTrue(streamVerdictMessage(StreamVerdict.Live).contains("Прямые эфиры"))
        assertTrue(streamVerdictMessage(StreamVerdict.Empty).contains("аудиофрагмент"))
    }
    @Test fun `the legacy key of a package is still found under the old format`() {
        val yandex="https://storage.mds.yandex.net/get-mp3/signature/1700000000/x/xx/track.mp3"
        assertNotEquals(downloadCacheKey("track",yandex),legacyDownloadCacheKey("track",yandex))
        assertTrue(legacyDownloadCacheKey("track",yandex).startsWith(downloadPrefix("track")))
    }
}
