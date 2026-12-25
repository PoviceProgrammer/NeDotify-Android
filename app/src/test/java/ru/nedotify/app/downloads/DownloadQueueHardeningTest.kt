package ru.nedotify.app.downloads

import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.nedotify.app.data.OfflineDownload

class DownloadQueueHardeningTest {
    @Test fun `slotEnqueuePolicy skips when enqueued or blocked and appends when running`() {
        assertNull(slotEnqueuePolicy(listOf(WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED)))
        assertNull(slotEnqueuePolicy(listOf(WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)))
        assertNull(slotEnqueuePolicy(listOf(WorkInfo.State.ENQUEUED)))
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, slotEnqueuePolicy(listOf(WorkInfo.State.RUNNING)))
        assertEquals(ExistingWorkPolicy.REPLACE, slotEnqueuePolicy(listOf(WorkInfo.State.SUCCEEDED)))
        assertEquals(ExistingWorkPolicy.REPLACE, slotEnqueuePolicy(emptyList()))
    }

    @Test fun `shouldDeferForMeteredNetwork defers only when wifiOnly and network is metered`() {
        assertTrue(shouldDeferForMeteredNetwork(wifiOnly = true, isMetered = true))
        assertFalse(shouldDeferForMeteredNetwork(wifiOnly = true, isMetered = false))
        assertFalse(shouldDeferForMeteredNetwork(wifiOnly = false, isMetered = true))
        assertFalse(shouldDeferForMeteredNetwork(wifiOnly = false, isMetered = false))
    }

    @Test fun `buildQueuedRecord reconciles preserved progress with disk bytes and clamps percent`() {
        val old = OfflineDownload(
            trackId = "track:1",
            generation = "old",
            state = "failed",
            bytes = 1_000L,
            total = 2_000L,
            percent = 99f,
        )
        val wiped = buildQueuedRecord("track:1", old, diskBytes = 0L)
        assertEquals(0L, wiped.bytes)
        assertEquals(-1L, wiped.total)
        assertEquals(-1f, wiped.percent, 0f)

        val partial = buildQueuedRecord("track:1", old, diskBytes = 600L)
        assertEquals(600L, partial.bytes)
        assertEquals(2_000L, partial.total)
        assertEquals(98f, partial.percent, 0f)
    }
}
