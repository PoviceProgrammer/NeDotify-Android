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

    @Test fun appearanceNavigationLabelsToggleUpdatesStateIndependently() {
        val appearance = mutableStateOf(Appearance())
        compose.setContent {
            NeDotifyTheme(appearance.value, appearanceIsDark(appearance.value, systemDark = true), null) {
                AppearanceScreen(
                    appearance = appearance.value,
                    onMode = {},
                    onAccent = {},
                    onTabStyle = {},
                    onShowPlatforms = {},
                    onShowNavLabels = { appearance.value = appearance.value.copy(navLabels = it) },
                    onFontFamily = {},
                    onFontSizeSp = {},
                    onGlass = {},
                    onGlassTier = {},
                    onGlassOpacity = {},
                    onGlassBlurPx = {},
                    onBackgroundBlurPx = {},
                    onBackground = {},
                    onReduceMotion = {},
                )
            }
        }
        compose.onNodeWithText("Подписи вкладок").performScrollTo().assertIsOn()
        compose.onNodeWithText("Подписи вкладок").performClick()
        compose.runOnIdle { assertEquals(false, appearance.value.navLabels) }
        compose.onNodeWithText("Подписи вкладок").assertIsOff().performClick()
        compose.runOnIdle { assertEquals(true, appearance.value.navLabels) }
        compose.runOnIdle {
            assertEquals(true, appearance.value.showPlatforms)
            assertEquals("floating", appearance.value.tabStyle)
        }
    }

    @Test fun appearanceScreenShowsAllRealControlsAndUpdatesStateIndependently() {
        val appearance = mutableStateOf(
            Appearance(
                mode = "dark",
                accent = "cyan",
                glass = true,
                background = true,
                reduceMotion = false,
                tabStyle = "floating",
                showPlatforms = true,
                fontFamily = "default",
                fontSizeSp = 16,
                glassTier = "balanced",
                glassOpacity = 49,
                glassBlurPx = 20,
                backgroundBlurPx = 0,
            ),
        )
        val resetCount = mutableStateOf(0)
        val backCount = mutableStateOf(0)
        compose.setContent {
            NeDotifyTheme(appearance.value, appearanceIsDark(appearance.value, systemDark = true), null) {
                AppearanceScreen(
                    appearance = appearance.value,
                    onMode = { appearance.value = appearance.value.copy(mode = it) },
                    onAccent = { appearance.value = appearance.value.copy(accent = it) },
                    onTabStyle = { appearance.value = appearance.value.copy(tabStyle = it) },
                    onShowPlatforms = { appearance.value = appearance.value.copy(showPlatforms = it) },
                    onShowNavLabels = { appearance.value = appearance.value.copy(navLabels = it) },
                    onFontFamily = { appearance.value = appearance.value.copy(fontFamily = it) },
                    onFontSizeSp = { appearance.value = appearance.value.copy(fontSizeSp = it) },
                    onGlass = { appearance.value = appearance.value.copy(glass = it) },
                    onGlassTier = { appearance.value = appearance.value.copy(glassTier = it) },
                    onGlassOpacity = { appearance.value = appearance.value.copy(glassOpacity = it) },
                    onGlassBlurPx = { appearance.value = appearance.value.copy(glassBlurPx = it) },
                    onBackgroundBlurPx = { appearance.value = appearance.value.copy(backgroundBlurPx = it) },
                    onBackground = { appearance.value = appearance.value.copy(background = it) },
                    onReduceMotion = { appearance.value = appearance.value.copy(reduceMotion = it) },
                    onBack = { backCount.value++ },
                    onReset = {
                        resetCount.value++
                        appearance.value = Appearance()
                    },
                )
            }
        }
        compose.onNodeWithTag("appearance-topbar").assertIsDisplayed()
        compose.onNodeWithText("Внешний вид").assertIsDisplayed()
        compose.onNodeWithTag("appearance-preview-card").assertDoesNotExist()
        compose.onNodeWithTag("appearance-blur-preview").assertDoesNotExist()

        // 3 theme modes: Системная / Тёмная / Светлая
        compose.onNodeWithText("Тёмная").assertIsSelected()
        compose.onNodeWithText("Системная").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("system", appearance.value.mode) }
        compose.onNodeWithText("Светлая").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("light", appearance.value.mode) }

        // Dynamic theme swatch selection (AMOLED, Цветочная, Трек, etc.)
        compose.onNodeWithText("Цветовая тема").assertIsDisplayed()
        compose.onNodeWithText("Цветочная").assertExists()
        compose.onNodeWithTag("appearance-accent-amoled").performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("amoled", appearance.value.accent) }
        compose.onNodeWithTag("appearance-accent-floral").performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("floral", appearance.value.accent) }

        // Interface controls: Inline tab style segmented control, Show platforms, Font family sheet, Font size stepper
        compose.onNodeWithTag("appearance-tab-style-compact").performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("compact", appearance.value.tabStyle) }
        compose.onNodeWithTag("appearance-tab-style-dots").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("dots", appearance.value.tabStyle) }
        compose.onNodeWithTag("appearance-tab-style-standard").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("standard", appearance.value.tabStyle) }

        compose.onNodeWithText("Подписи вкладок").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(false, appearance.value.navLabels) }
        compose.onNodeWithText("Показывать площадки").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(false, appearance.value.showPlatforms) }

        compose.onNodeWithText("Шрифт").performScrollTo().performClick()
        awaitText("С засечками")
        compose.onNodeWithText("С засечками").performClick()
        compose.runOnIdle { assertEquals("serif", appearance.value.fontFamily) }

        compose.onNodeWithContentDescription("Увеличить размер шрифта").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(17, appearance.value.fontSizeSp) }
        compose.onNodeWithContentDescription("Уменьшить размер шрифта").performClick()
        compose.runOnIdle { assertEquals(16, appearance.value.fontSizeSp) }

        // Glass controls: Transparency toggle, Glass tier sheet with Apply, Atmosphere & Performance
        compose.onNodeWithText("Тип стекла").performScrollTo().performClick()
        awaitText("Ультра")
        compose.onNodeWithText("Ультра").performClick()
        compose.onNodeWithText("Применить").performClick()
        compose.runOnIdle { assertEquals("ultra", appearance.value.glassTier) }

        compose.onNodeWithText("Прозрачность").performScrollTo().performClick()
        compose.onNodeWithText("Атмосферный фон").performScrollTo().performClick()
        compose.onNodeWithText("Режим производительности").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(false, appearance.value.glass)
            assertEquals(false, appearance.value.background)
            assertEquals(true, appearance.value.reduceMotion)
        }

        // Top bar reset confirmation & back button
        compose.onNodeWithTag("appearance-reset").performClick()
        awaitText("Сбросить внешний вид?")
        compose.onNodeWithText("Сбросить внешний вид?").assertIsDisplayed()
        compose.onNodeWithText("Сбросить").performClick()
        compose.runOnIdle {
            assertEquals(1, resetCount.value)
            assertEquals(Appearance(), appearance.value)
        }
        compose.onNodeWithTag("appearance-back").performClick()
        compose.runOnIdle { assertEquals(1, backCount.value) }
    }

    /**
     * Bottom sheets and dialogs live in their own window; on the low-RAM emulator the first
     * frame after opening one can take well over 15 seconds while it composes and draws.
     */
    private fun awaitText(text: String) {
        compose.waitUntil(60_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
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
