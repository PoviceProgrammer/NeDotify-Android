package ru.nedotify.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.nedotify.app.data.Appearance
import ru.nedotify.app.ui.style.brandedColorScheme
import ru.nedotify.app.ui.tokens.DesignTokens

/** Checks the theme consumes the shared generated tokens, not a copied palette. */
class DesignTokenConsumptionTest {
    @Test fun darkThemeConsumesPrototypeNeutralAccentAndErrorTokens() {
        val theme=neDotifyColorScheme(true,Color(DesignTokens.Dark.primary),Color(DesignTokens.Dark.onPrimary))
        assertEquals(Color(DesignTokens.Dark.background),theme.background)
        assertEquals(Color(DesignTokens.Dark.surface),theme.surface)
        assertEquals(Color(DesignTokens.Dark.surfaceRaised),theme.surfaceContainerHigh)
        assertEquals(Color(DesignTokens.Dark.onSurface),theme.onSurface)
        assertEquals(Color(DesignTokens.Dark.onSurfaceVariant),theme.onSurfaceVariant)
        assertEquals(Color(DesignTokens.Dark.primary),theme.primary)
        assertEquals(Color(DesignTokens.Dark.error),theme.error)
    }

    @Test fun lightThemeConsumesPrototypeNeutralAccentAndErrorTokens() {
        val theme=neDotifyColorScheme(false,Color(DesignTokens.Light.primary),Color(DesignTokens.Light.onPrimary))
        assertEquals(Color(DesignTokens.Light.background),theme.background)
        assertEquals(Color(DesignTokens.Light.surface),theme.surface)
        assertEquals(Color(DesignTokens.Light.surfaceRaised),theme.surfaceContainerHigh)
        assertEquals(Color(DesignTokens.Light.onSurface),theme.onSurface)
        assertEquals(Color(DesignTokens.Light.onSurfaceVariant),theme.onSurfaceVariant)
        assertEquals(Color(DesignTokens.Light.primary),theme.primary)
        assertEquals(Color(DesignTokens.Light.error),theme.error)
    }

    @Test fun textAndArtworkAccentsMeetContrastOnTheirSurfaces() {
        fun assertContrast(ink: Color, background: Color) {
            val a = ink.luminance() + .05f
            val b = background.luminance() + .05f
            assertTrue("$ink on $background", maxOf(a, b) / minOf(a, b) >= 4.5f)
        }
        for (dark in listOf(false, true)) {
            for (accent in listOf("neutral", "cyan", "blue", "violet", "mint")) {
                val color = accentColor(accent, dark)
                val scheme = neDotifyColorScheme(dark, color, contrastInk(color, Color.White))
                assertContrast(scheme.onPrimary, color)
                for (surface in listOf(scheme.background, scheme.surface, scheme.surfaceContainerHigh)) {
                    assertContrast(scheme.onSurface, surface)
                    assertContrast(scheme.onSurfaceVariant, surface)
                }
            }
        }
        // An intermediate cover tone can fail against the preferred dark ink.
        for (cover in listOf(Color(0xFF666666), Color(0xFF707070), Color(0xFF777777))) {
            assertContrast(contrastInk(cover, Color(0xFF1C2028)), cover)
        }
    }

    @Test fun explicitLegacyCyanKeepsItsSavedPalette() {
        assertEquals(Color(0xFF4CC9FF),accentColor("cyan",true))
        assertEquals(Color(0xFF006A94),accentColor("cyan",false))
    }

    @Test fun appearanceModesResolveAgainstBothSystemThemes() {
        for(systemDark in listOf(false,true)) {
            assertEquals(true,appearanceIsDark(Appearance(mode="dark"),systemDark))
            assertEquals(false,appearanceIsDark(Appearance(mode="light"),systemDark))
            assertEquals(systemDark,appearanceIsDark(Appearance(mode="system"),systemDark))
        }
    }

    @Test fun brandedPaletteUsesGraphiteSurfacesAndMeetsContrastInBothThemes() {
        fun assertContrast(ink: Color, background: Color) {
            val a = ink.luminance() + .05f
            val b = background.luminance() + .05f
            assertTrue("$ink on $background", maxOf(a, b) / minOf(a, b) >= 4.5f)
        }
        val darkClassic = neDotifyColorScheme(true, Color(DesignTokens.Dark.primary), Color(DesignTokens.Dark.onPrimary))
        val darkBranded = brandedColorScheme(true, accentColor("cyan", true), Color(DesignTokens.Dark.onPrimary))
        assertNotEquals(darkClassic.background, darkBranded.background)
        assertNotEquals(darkClassic.surface, darkBranded.surface)
        for (dark in listOf(false, true)) {
            for (accent in listOf("track", "neutral", "amoled", "cyan", "blue", "violet", "mint", "floral", "sand", "sunset", "graphite")) {
                val color = accentColor(accent, dark)
                val tinted = accent !in setOf("neutral", "amoled")
                val scheme = brandedColorScheme(
                    dark = dark,
                    primary = color,
                    onPrimary = contrastInk(color, Color.White),
                    amoled = accent == "amoled",
                    surfaceTint = if (tinted) color else null,
                )
                assertContrast(scheme.onPrimary, color)
                for (surface in listOf(scheme.background, scheme.surface, scheme.surfaceContainerHigh)) {
                    assertContrast(scheme.onSurface, surface)
                    assertContrast(scheme.onSurfaceVariant, surface)
                }
            }
        }
        assertEquals(Color(0xFF000000), brandedColorScheme(true, accentColor("amoled", true), Color.Black, amoled = true).background)
        assertNotEquals(
            brandedColorScheme(true, accentColor("floral", true), Color.Black, surfaceTint = accentColor("floral", true)).background,
            brandedColorScheme(true, accentColor("mint", true), Color.Black, surfaceTint = accentColor("mint", true)).background,
        )
    }
}
