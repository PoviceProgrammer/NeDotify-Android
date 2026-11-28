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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.Appearance
import ru.nedotify.app.data.Preferences
import ru.nedotify.app.ui.tokens.DesignTokens

class AppearanceControlsTest {
    @get:Rule val compose=createComposeRule()

    @Test fun changingSavedThemeAppliesTheMatchingPaletteEvenWithWallpaperAccent() {
        val preferences=Preferences(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            preferences.mode("artwork")
            preferences.accent("system")
        }
        val initial=runBlocking {preferences.appearance.first()}
        val mode=AtomicReference("")
        var palette=Color.Unspecified to Color.Unspecified
        var wallpaperBackground=Color.Unspecified
        val coverAccent=Color(0xFFFFBAC8)
        compose.setContent {
            val scope=rememberCoroutineScope()
            val appearance=preferences.appearance.collectAsState(initial).value
            val context=LocalContext.current
            val wallpaper=dynamicLightColorScheme(context)
            NeDotifyTheme(appearance,appearanceIsDark(appearance,systemDark=false),coverAccent) {
                val colors=MaterialTheme.colorScheme
                SideEffect {
                    mode.set(appearance.mode)
                    palette=colors.background to colors.primary
                    wallpaperBackground=wallpaper.background
                }
                AppearanceControls(appearance,{},{scope.launch {preferences.mode(it)}},{},{},{})
            }
        }

        compose.runOnIdle {assertEquals(Color(DesignTokens.Dark.background) to coverAccent,palette)}
        for ((label,id) in listOf("Светлая" to "light","Тёмная" to "dark","Material You" to "material","Обложка" to "artwork")) {
            compose.onNodeWithText(label).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {mode.get()==id}
            compose.onNodeWithText(label).assertIsSelected()
            compose.runOnIdle {
                val expected=when(id) {
                    "light"->Color(DesignTokens.Light.background)
                    "material"->wallpaperBackground
                    else->Color(DesignTokens.Dark.background)
                }
                assertEquals(expected,palette.first)
                if(id=="artwork")assertEquals(coverAccent,palette.second)
            }
        }
    }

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
                AppearanceControls(Appearance(mode="light",accent="violet"),{},{mode=it},{accent=it},{},{})
            }}
        }
        compose.onNodeWithText("Светлая").assertIsSelected()
        compose.onNodeWithText("Фиолетовый").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Тёмная").assertIsDisplayed().performClick()
        compose.runOnIdle {assertEquals("dark",mode);assertEquals("",accent)}
        compose.onNodeWithText("Мятный").performScrollTo().performClick()
        compose.runOnIdle {assertEquals("mint",accent);assertEquals("dark",mode)}
    }
    @Test fun glassAndBackgroundSwitchesAreSeparateAndAccessible() {
        var glass:Boolean?=null;var background:Boolean?=null
        compose.setContent {
            NeDotifyTheme(true) {CompositionLocalProvider(LocalGlass provides false) {
                AppearanceControls(Appearance(glass=true,background=false),{},{},{},{glass=it},{background=it})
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
                AppearanceControls(Appearance(mode="dark",accent="system"),{},{mode=it},{accent=it},{},{})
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
                AppearanceControls(appearance.value,{},{appearance.value=appearance.value.copy(mode=it)},
                    {accentChanges++},{},{})
            }}
        }
        compose.onNodeWithText("Обложка").assertIsSelected()
        compose.onNodeWithText("Material You").assertIsDisplayed().performClick().assertIsSelected()
        compose.runOnIdle {assertEquals("material",appearance.value.mode);assertEquals(0,accentChanges)}
        compose.onNodeWithText("Обложка").assertIsDisplayed().performClick().assertIsSelected()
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
