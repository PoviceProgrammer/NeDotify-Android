package ru.nedotify.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.Appearance

class AppearanceControlsTest {
    @get:Rule val compose=createComposeRule()
    @Test fun batteryFallbackDoesNotAccessMissingBackdrop() {
        compose.setContent {
            NeDotifyTheme(true) {CompositionLocalProvider(LocalGlass provides true,LocalPowerSave provides true) {
                // No LocalBackdrop is provided: attempting the expensive glass branch would throw.
                Box(Modifier.glass(frosted=true).padding(20.dp)) {Text("Непрозрачная панель")}
            }}
        }
        compose.onNodeWithText("Непрозрачная панель").assertIsDisplayed()
    }
    @Test fun modeAndAccentAreIndependentActions() {
        var mode="";var accent=""
        compose.setContent {
            NeDotifyTheme(false) {CompositionLocalProvider(LocalGlass provides false) {
                AppearanceControls(Appearance(mode="light",accent="violet"),{mode=it},{accent=it},{},{})
            }}
        }
        compose.onNodeWithText("Светлая").assertIsSelected()
        compose.onNodeWithText("Фиолетовый").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Тёмная").performScrollTo().performClick()
        compose.runOnIdle {assertEquals("dark",mode);assertEquals("",accent)}
        compose.onNodeWithText("Мятный").performScrollTo().performClick()
        compose.runOnIdle {assertEquals("mint",accent);assertEquals("dark",mode)}
    }
    @Test fun glassAndBackgroundSwitchesAreSeparateAndAccessible() {
        var glass:Boolean?=null;var background:Boolean?=null
        compose.setContent {
            NeDotifyTheme(true) {CompositionLocalProvider(LocalGlass provides false) {
                AppearanceControls(Appearance(glass=true,background=false),{},{},{glass=it},{background=it})
            }}
        }
        compose.onNodeWithText("Стеклянные панели").performClick()
        compose.runOnIdle {assertEquals(false,glass);assertEquals(null,background)}
        compose.onNodeWithText("Атмосферный фон").performClick()
        compose.runOnIdle {assertEquals(true,background)}
    }

    @Test fun systemAccentIsASeparateAccessibleChoice() {
        var accent="";var mode=""
        compose.setContent {
            NeDotifyTheme(true,accent="system") {CompositionLocalProvider(LocalGlass provides false) {
                AppearanceControls(Appearance(mode="dark",accent="system"),{mode=it},{accent=it},{},{})
            }}
        }
        compose.onNodeWithText("Из системы").performScrollTo().assertIsSelected().performClick()
        compose.runOnIdle {assertEquals("system",accent);assertEquals("",mode)}
    }

    @Test fun artworkAndMaterialThemesAreReachableAndKeepTheAccentIndependent() {
        val appearance=mutableStateOf(Appearance(mode="artwork",accent="violet"))
        var accentChanges=0
        compose.setContent {
            NeDotifyTheme(true) {CompositionLocalProvider(LocalGlass provides false) {
                AppearanceControls(appearance.value,{appearance.value=appearance.value.copy(mode=it)},
                    {accentChanges++},{},{})
            }}
        }
        compose.onNodeWithText("Обложка").assertIsSelected()
        compose.onNodeWithText("Material You").performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle {assertEquals("material",appearance.value.mode);assertEquals(0,accentChanges)}
        compose.onNodeWithText("Обложка").performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle {assertEquals("artwork",appearance.value.mode);assertEquals("violet",appearance.value.accent)}
    }

    @Test fun systemThemeUsesTheFullMatchingDynamicColorScheme() {
        val dark=mutableStateOf(false)
        var actualPrimary=Color.Unspecified;var actualOnPrimary=Color.Unspecified;var background=Color.Unspecified
        var actualSurface=Color.Unspecified;var actualOnSurface=Color.Unspecified
        var expectedPrimary=Color.Unspecified;var expectedOnPrimary=Color.Unspecified;var expectedBackground=Color.Unspecified
        var expectedSurface=Color.Unspecified;var expectedOnSurface=Color.Unspecified
        compose.setContent {
            val context=LocalContext.current
            val expected=if(dark.value)dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            NeDotifyTheme(dark.value,accent="system") {
                val colors=MaterialTheme.colorScheme
                SideEffect {
                    expectedPrimary=expected.primary;expectedOnPrimary=expected.onPrimary;expectedBackground=expected.background
                    expectedSurface=expected.surface;expectedOnSurface=expected.onSurface
                    actualPrimary=colors.primary;actualOnPrimary=colors.onPrimary;background=colors.background
                    actualSurface=colors.surface;actualOnSurface=colors.onSurface
                }
            }
        }
        compose.runOnIdle {
            assertEquals(expectedPrimary,actualPrimary);assertEquals(expectedOnPrimary,actualOnPrimary)
            assertEquals(expectedBackground,background);assertEquals(expectedSurface,actualSurface);assertEquals(expectedOnSurface,actualOnSurface)
            dark.value=true
        }
        compose.runOnIdle {
            assertEquals(expectedPrimary,actualPrimary);assertEquals(expectedOnPrimary,actualOnPrimary)
            assertEquals(expectedBackground,background);assertEquals(expectedSurface,actualSurface);assertEquals(expectedOnSurface,actualOnSurface)
        }
    }
}
