package ru.nedotify.app.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.nedotify.app.data.Track

class HomeTracksCardTest {
    private val neutral = Color(0xFF2B2F3A)

    @Test
    fun grayscaleAndNearBlackReturnNeutralThemeColor() {
        assertEquals(neutral, mutedTrackGlowColor(Color.Black, neutral, dark = true))
        assertEquals(neutral, mutedTrackGlowColor(Color.White, neutral, dark = true))
        assertEquals(neutral, mutedTrackGlowColor(Color(0xFF606060), neutral, dark = true))
        assertEquals(neutral, mutedTrackGlowColor(Color(0xFF808080), neutral, dark = false))
    }

    @Test
    fun chromaticCoverPreservesHueAndMutesExtremeSaturationAndValue() {
        val red = mutedTrackGlowColor(Color(0xFFFF0000), neutral, dark = true)
        assertTrue("Expected red channel to stay dominant, got $red", red.red > red.green && red.red > red.blue)
        assertTrue("Expected bright pure red to be muted for dark mode, got $red", red.red < 0.85f)

        val darkBlue = mutedTrackGlowColor(Color(0xFF001438), neutral, dark = true)
        assertTrue("Expected blue channel to stay dominant, got $darkBlue", darkBlue.blue > darkBlue.red && darkBlue.blue > darkBlue.green)
        assertTrue("Expected very dark saturated cover to remain faintly visible, got $darkBlue", darkBlue.blue > neutral.blue)
    }

    @Test
    fun interpolatePageHeightSmoothlyBlendsBetweenAdjacentPages() {
        val heights = mapOf(0 to 360, 1 to 180)
        assertEquals(360, interpolatePageHeightPx(heights, pageCount = 2, currentPage = 0, currentPageOffsetFraction = 0f))
        assertEquals(270, interpolatePageHeightPx(heights, pageCount = 2, currentPage = 0, currentPageOffsetFraction = 0.5f))
        assertEquals(270, interpolatePageHeightPx(heights, pageCount = 2, currentPage = 1, currentPageOffsetFraction = -0.5f))
        assertEquals(180, interpolatePageHeightPx(heights, pageCount = 2, currentPage = 1, currentPageOffsetFraction = 0f))
        assertEquals(360, interpolatePageHeightPx(mapOf(0 to 360), pageCount = 2, currentPage = 0, currentPageOffsetFraction = 0.4f))
        assertNull(interpolatePageHeightPx(emptyMap(), pageCount = 2, currentPage = 0, currentPageOffsetFraction = 0f))
        assertNull(interpolatePageHeightPx(heights, pageCount = 0, currentPage = 0, currentPageOffsetFraction = 0f))
    }

    @Test
    fun interpolatePageGlowSlotFadesUnusedSlotsWithoutBlackDip() {
        val warm = Color(0.8f, 0.2f, 0.2f, 0.28f)
        val cool = Color(0.2f, 0.5f, 0.8f, 0.28f)
        val mid = interpolatePageGlowSlot(2, currentPage = 0, currentPageOffsetFraction = 0.5f, { if (it == 0) warm else cool }, Color.Transparent)
        // Compose lerp blends in Oklab, so verify intermediate channel values and preserved alpha.
        assertTrue("Expected red between cool and warm, got ${mid.red}", mid.red > cool.red && mid.red < warm.red)
        assertTrue("Expected blue between warm and cool, got ${mid.blue}", mid.blue > warm.blue && mid.blue < cool.blue)
        assertEquals(0.28f, mid.alpha, 0.01f)

        val fadingOut = interpolatePageGlowSlot(2, currentPage = 0, currentPageOffsetFraction = 0.5f, { if (it == 0) warm else null }, Color.Transparent)
        assertEquals(warm.red, fadingOut.red, 0.001f)
        assertEquals(warm.green, fadingOut.green, 0.001f)
        assertEquals(warm.blue, fadingOut.blue, 0.001f)
        assertEquals(0.14f, fadingOut.alpha, 0.005f)
    }

    @Test
    fun interpolatePageRowCountTransitionsBetweenFullAndShortPages() {
        val pages = listOf(
            List(5) { Track(id = "a$it", title = "A$it", source = "local") },
            List(2) { Track(id = "b$it", title = "B$it", source = "local") },
        )
        assertEquals(5f, interpolatePageRowCount(pages, 0, 0f), 0.001f)
        assertEquals(3.5f, interpolatePageRowCount(pages, 0, 0.5f), 0.001f)
        assertEquals(2f, interpolatePageRowCount(pages, 1, 0f), 0.001f)
    }
}
