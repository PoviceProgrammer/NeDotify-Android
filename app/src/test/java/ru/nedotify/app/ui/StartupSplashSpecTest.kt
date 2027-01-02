package ru.nedotify.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupSplashSpecTest {
    @Test
    fun splashTimingAndGeometryMatchSpec() {
        assertEquals(0.22f, SPLASH_LETTER_WIDTH_FRACTION, 0.001f)
        assertEquals(0.13f, SPLASH_SLIDE_FRACTION_OF_LETTER, 0.001f)
        assertEquals(260, SPLASH_PART_DURATION_MS)
        assertEquals(0L, SPLASH_DELAY_TOP_MS)
        assertEquals(80L, SPLASH_DELAY_MIDDLE_MS)
        assertEquals(160L, SPLASH_DELAY_BOTTOM_MS)
        assertEquals(600L, SPLASH_HOLD_MS)
        assertEquals(200, SPLASH_LOGO_EXIT_MS)
        assertEquals(460, SPLASH_EXIT_FADE_MS)
        assertEquals(200, SPLASH_CONTENT_REVEAL_MS)
        // Standard ease-out decelerates: progress at t=0.5 is strictly greater than linear 0.5.
        assertEquals(0f, SplashEaseOut.transform(0f), 0.0001f)
        assertEquals(1f, SplashEaseOut.transform(1f), 0.0001f)
        assertTrue("Ease-out should move faster early than linear", SplashEaseOut.transform(0.5f) > 0.7f)
        // Curtain dissolve uses smooth symmetric ease-in-out.
        assertEquals(0f, SplashExitEase.transform(0f), 0.0001f)
        assertEquals(1f, SplashExitEase.transform(1f), 0.0001f)
        assertTrue("Ease-in-out should start gently", SplashExitEase.transform(0.25f) < 0.25f)
        assertTrue("Ease-in-out should decelerate into the end", SplashExitEase.transform(0.75f) > 0.75f)
    }
}
