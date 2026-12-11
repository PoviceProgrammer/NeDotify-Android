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

class AppearanceControlsTest {
    @get:Rule val compose=createComposeRule()

    @Test fun changingSavedThemeAppliesTheMatchingPaletteEvenWithWallpaperAccent() {
        val preferences=Preferences(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            preferences.mode("dark")
            preferences.accent("system")
        }
        val initial=runBlocking {preferences.appearance.first()}
        val mode=AtomicReference("")
        var palette=Color.Unspecified to Color.Unspecified
        var lightWallpaperPrimary=Color.Unspecified
        var darkWallpaperPrimary=Color.Unspecified
        compose.setContent {
            val scope=rememberCoroutineScope()
            val appearance=preferences.appearance.collectAsState(initial).value
            val context=LocalContext.current
            val lightWallpaper=dynamicLightColorScheme(context)
            val darkWallpaper=dynamicDarkColorScheme(context)
            NeDotifyTheme(appearance,appearanceIsDark(appearance,systemDark=false),null) {
                val colors=MaterialTheme.colorScheme
                SideEffect {
                    mode.set(appearance.mode)
                    palette=colors.background to colors.primary
                    lightWallpaperPrimary=lightWallpaper.primary
                    darkWallpaperPrimary=darkWallpaper.primary
                }
                AppearanceControls(appearance,{scope.launch {preferences.mode(it)}},{},{},{})
            }
        }

        compose.runOnIdle {assertEquals(Color(0xFF0F1014) to darkWallpaperPrimary,palette)}
        compose.onNodeWithText("Обложка").assertDoesNotExist()
        compose.onNodeWithText("Material You").assertDoesNotExist()
        for ((label,id) in listOf("Светлая" to "light","Тёмная" to "dark")) {
            compose.onNodeWithText(label).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {mode.get()==id}
            compose.onNodeWithText(label).assertIsSelected()
            compose.runOnIdle {
                val expected=if(id=="light") Color(0xFFF3F4F6) to lightWallpaperPrimary else Color(0xFF0F1014) to darkWallpaperPrimary
                assertEquals(expected,palette)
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
                AppearanceControls(Appearance(mode="light",accent="violet"),{mode=it},{accent=it},{},{})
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

    @Test fun onlyDarkAndLightThemesAreOfferedAndKeepTheAccentIndependent() {
        val appearance=mutableStateOf(Appearance(mode="dark",accent="violet"))
        var accentChanges=0
        compose.setContent {
            NeDotifyTheme(true) {CompositionLocalProvider(LocalGlass provides false) {
                AppearanceControls(appearance.value,{appearance.value=appearance.value.copy(mode=it)},
                    {accentChanges++},{},{})
            }}
        }
        compose.onNodeWithText("Обложка").assertDoesNotExist()
        compose.onNodeWithText("Material You").assertDoesNotExist()
        compose.onNodeWithText("Тёмная").assertIsSelected()
        compose.onNodeWithText("Светлая").assertIsDisplayed().performClick().assertIsSelected()
        compose.runOnIdle {assertEquals("light",appearance.value.mode);assertEquals(0,accentChanges)}
        compose.onNodeWithText("Тёмная").assertIsDisplayed().performClick().assertIsSelected()
        compose.runOnIdle {assertEquals("dark",appearance.value.mode);assertEquals("violet",appearance.value.accent)}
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

@androidx.compose.runtime.Composable
private fun AppearanceControls(
    appearance: Appearance, onMode: (String) -> Unit, onAccent: (String) -> Unit,
    onGlass: (Boolean) -> Unit, onBackground: (Boolean) -> Unit,
) {
    androidx.compose.foundation.layout.Column {
        ThemeControls(appearance, onMode, onAccent)
        GlassControls(appearance, onGlass, onBackground, compact = true)
    }
}
