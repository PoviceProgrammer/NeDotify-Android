package ru.nedotify.app.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test
import ru.nedotify.app.data.Appearance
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

    @Test fun explicitLegacyCyanKeepsItsSavedPalette() {
        assertEquals(Color(0xFF4CC9FF),accentColor("cyan",true))
        assertEquals(Color(0xFF006A94),accentColor("cyan",false))
    }

    @Test fun appearanceModesResolveAgainstBothSystemThemes() {
        for(systemDark in listOf(false,true)) {
            for(mode in listOf("artwork","dark"))
                assertEquals("$mode with systemDark=$systemDark",true,appearanceIsDark(Appearance(mode=mode),systemDark))
            assertEquals(false,appearanceIsDark(Appearance(mode="light"),systemDark))
            for(mode in listOf("material","system"))
                assertEquals("$mode with systemDark=$systemDark",systemDark,appearanceIsDark(Appearance(mode=mode),systemDark))
        }
    }
}
