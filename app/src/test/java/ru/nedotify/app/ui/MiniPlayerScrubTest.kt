package ru.nedotify.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MiniPlayerScrubTest {
    @Test fun holdDelayIsHalfASecond() {
        assertEquals(500L, MINI_SCRUB_HOLD_MS)
    }

    @Test fun detectQuickTrackSwipeHandlesDirectionsThresholdsAndCrossAxis() {
        assertEquals(TrackSwipeDirection.NEXT, detectQuickTrackSwipe(-80f, 10f, 50f))
        assertEquals(TrackSwipeDirection.PREVIOUS, detectQuickTrackSwipe(80f, -15f, 50f))
        assertNull(detectQuickTrackSwipe(-30f, 0f, 50f))
        assertNull(detectQuickTrackSwipe(49.9f, 0f, 50f))
        assertNull(detectQuickTrackSwipe(-80f, 90f, 50f))
        assertNull(detectQuickTrackSwipe(80f, -80f, 50f))
        assertNull(detectQuickTrackSwipe(-100f, 0f, 0f))
        assertNull(detectQuickTrackSwipe(-100f, 0f, -10f))
    }

    @Test fun scrubFractionFromOffsetClampsAndHandlesNonPositiveLength() {
        assertEquals(0f, scrubFractionFromOffset(50f, 0f), 0.0001f)
        assertEquals(0f, scrubFractionFromOffset(50f, -10f), 0.0001f)
        assertEquals(0f, scrubFractionFromOffset(-20f, 100f), 0.0001f)
        assertEquals(0.25f, scrubFractionFromOffset(25f, 100f), 0.0001f)
        assertEquals(0.5f, scrubFractionFromOffset(50f, 100f), 0.0001f)
        assertEquals(1f, scrubFractionFromOffset(100f, 100f), 0.0001f)
        assertEquals(1f, scrubFractionFromOffset(180f, 100f), 0.0001f)
    }

    @Test fun scrubPositionMsClampsAndRoundsProperly() {
        assertEquals(0L, scrubPositionMs(0.5f, 0L))
        assertEquals(0L, scrubPositionMs(0.5f, -1000L))
        assertEquals(0L, scrubPositionMs(-0.2f, 200_000L))
        assertEquals(50_000L, scrubPositionMs(0.25f, 200_000L))
        assertEquals(100_000L, scrubPositionMs(0.5f, 200_000L))
        assertEquals(200_000L, scrubPositionMs(1f, 200_000L))
        assertEquals(200_000L, scrubPositionMs(1.4f, 200_000L))
    }
}
