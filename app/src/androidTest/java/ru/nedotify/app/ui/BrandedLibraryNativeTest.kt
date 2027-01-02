package ru.nedotify.app.ui

import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.Appearance
import ru.nedotify.app.ui.style.BrandedPageInteraction
import ru.nedotify.app.ui.style.UiStyle

/** Verifies the Branded Library UI, mini-player/nav glass chrome and Classic isolation. */
class BrandedLibraryNativeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun brandedLibraryShowsHeaderSearchBannerFiveSectionsAndPlaylistActions() {
        var section = ""
        var imported = 0
        var created = 0
        var opened = ""
        var played = ""
        var searchOpen by mutableStateOf(false)
        var query by mutableStateOf("")
        val playlists = mutableStateListOf(
            LiquidNativeFixtures.playlists[0],
            LiquidNativeFixtures.playlists[1].copy(trackCount = 0),
        )

        compose.setContent {
            CompositionLocalProvider(LocalGlass provides false, LocalReduceMotion provides true) {
                NeDotifyTheme(dark = true, accent = "cyan", uiStyle = UiStyle.Branded) {
                    LiquidAppChrome(
                        selectedTab = RootTab.LIBRARY,
                        title = "Библиотека",
                        profileName = "Пользователь",
                        onProfile = {},
                        onTab = {},
                        onSearch = { searchOpen = !searchOpen },
                        searchActive = searchOpen,
                        miniPlayer = {
                            MiniPlayerBar(
                                LiquidNativeFixtures.now(playing = true),
                                LiquidNativeFixtures.positionMs,
                                favorite = false,
                                onOpen = {},
                                onToggle = {},
                                onLike = {},
                                artworkPainter = LiquidNativeFixtures.painter(),
                            )
                        },
                    ) {
                        BrandedPageInteraction {
                            LibraryOverview(
                                onSection = { section = it },
                                playlists = playlists,
                                onOpenPlaylist = { opened = it },
                                onCreate = { created++ },
                                cover = LiquidNativeFixtures::Cover,
                                onImportPlaylists = { imported++ },
                                onPlayPlaylist = { played = it },
                                onRenamePlaylist = { id, newName ->
                                    val idx = playlists.indexOfFirst { it.id == id }
                                    if (idx >= 0) playlists[idx] = playlists[idx].copy(title = newName)
                                },
                                onDeletePlaylist = { id -> playlists.removeAll { it.id == id } },
                                searchOpen = searchOpen,
                                searchQuery = query,
                                onSearchQueryChange = { query = it },
                                onCloseSearch = { searchOpen = false; query = "" },
                                libraryTracks = LiquidNativeFixtures.tracks,
                            )
                        }
                    }
                }
            }
        }

        // 1. Header search icon + profile + banner
        compose.onNodeWithContentDescription("Поиск по библиотеке").assertIsDisplayed()
        compose.onNodeWithContentDescription("Профиль").assertIsDisplayed()
        compose.onNodeWithTag("library-import-banner").assertIsDisplayed().performClick()
        compose.onNodeWithText("Перенеси свои плейлисты из других сервисов").assertIsDisplayed()

        // 2. All 5 sections in 2-column grid
        for (title in listOf("Плейлисты", "Любимое", "Загрузки", "Умные", "Файлы")) {
            compose.onNodeWithText(title).assertIsDisplayed()
        }
        compose.onNodeWithText("Умные").performClick()

        // 3. Playlist cards: play independently, rename & delete via 3-dots menu
        val first = playlists[0]
        val empty = playlists[1]
        compose.onNodeWithContentDescription("Создать плейлист").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Воспроизвести плейлист ${first.title}").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Воспроизвести плейлист ${empty.title}").assertIsNotEnabled()
        compose.onNodeWithText(first.title).performClick()

        compose.runOnIdle {
            assertEquals(1, imported)
            assertEquals(1, created)
            assertEquals("smart", section)
            assertEquals(first.id, played)
            assertEquals(first.id, opened)
        }

        compose.onNodeWithContentDescription("Действия с плейлистом ${first.title}").performClick()
        compose.onNodeWithText("Переименовать").performClick()
        compose.onNodeWithText(first.title).performTextReplacement("Вечерний сет")
        compose.onNodeWithText("Сохранить").performClick()
        compose.onNodeWithText("Вечерний сет").assertIsDisplayed()

        compose.onNodeWithContentDescription("Действия с плейлистом Вечерний сет").performClick()
        compose.onNodeWithText("Удалить плейлист").performClick()
        compose.onNodeWithText("Удалить").performClick()
        compose.onAllNodesWithText("Вечерний сет").assertCountEquals(0)

        // 4. Library search filters playlists and tracks
        compose.onNodeWithContentDescription("Поиск по библиотеке").performClick()
        compose.onNodeWithTag("library-search-field").assertIsDisplayed()
        compose.onNodeWithText("Поиск по библиотеке").performClick()
        compose.onNodeWithText("Поиск по библиотеке").performTextInput("Golden")
        compose.onNodeWithText("Golden Hour").assertIsDisplayed()
    }

    @Test fun wallpaperAccentKeepsBrandedLibrary() {
        var brandedBackground = Color.Unspecified
        var brandedPrimary = Color.Unspecified
        var dynamicPrimary = Color.Unspecified
        val appearance = Appearance(mode = "dark", accent = "system")

        compose.setContent {
            val context = LocalContext.current
            val wallpaper = dynamicDarkColorScheme(context)
            NeDotifyTheme(
                appearance,
                dark = true,
                artworkColor = null,
            ) {
                val colors = MaterialTheme.colorScheme
                SideEffect {
                    dynamicPrimary = wallpaper.primary
                    brandedBackground = colors.background
                    brandedPrimary = colors.primary
                }
                LibraryOverview(
                    onSection = {},
                    playlists = LiquidNativeFixtures.playlists.take(2),
                    cover = LiquidNativeFixtures::Cover,
                    onImportPlaylists = {},
                )
            }
        }

        compose.runOnIdle {
            assertEquals(Color(0xFF0F1014), brandedBackground)
            assertEquals(dynamicPrimary, brandedPrimary)
        }
        compose.onNodeWithTag("library-import-banner").assertIsDisplayed()

    }

    @Test fun brandedGlassPanelsBlurScrollingBackdrop() {
        compose.setContent {
            NeDotifyTheme(dark = true, accent = "violet", uiStyle = UiStyle.Branded) {
                LiquidAppChrome(
                    RootTab.LIBRARY,
                    showHeader = false,
                    onTab = {},
                    miniPlayer = {
                        MiniPlayerBar(
                            LiquidNativeFixtures.now(false),
                            0,
                            false,
                            {},
                            {},
                            {},
                            artworkPainter = LiquidNativeFixtures.painter(),
                        )
                    },
                ) {
                    LazyColumn(
                        Modifier.fillMaxSize().testTag("branded-backdrop-list"),
                        contentPadding = PaddingValues(bottom = chromeBottomPadding()),
                    ) {
                        items(32) { index ->
                            Canvas(Modifier.fillMaxWidth().height(112.dp)) {
                                drawRect(if (index < 16) Color(0xffe83d29) else Color(0xff3268e8))
                                for (x in 0 until size.width.toInt() step 4) {
                                    drawRect(Color.Black.copy(alpha = .7f), Offset(x.toFloat(), 0f), Size(2f, size.height))
                                }
                            }
                        }
                    }
                }
            }
        }

        val navigation = compose.onNodeWithTag("liquid-navigation")
        val player = compose.onNodeWithTag("liquid-mini-player")
        val list = compose.onNodeWithTag("branded-backdrop-list")
        val red = listOf(
            sampleBlurred(navigation.captureToImage().toPixelMap(), .30f, .5f),
            sampleBlurred(player.captureToImage().toPixelMap(), .27f, .73f),
        )
        list.performScrollToIndex(16)
        val blue = listOf(
            sampleBlurred(navigation.captureToImage().toPixelMap(), .30f, .5f),
            sampleBlurred(player.captureToImage().toPixelMap(), .27f, .73f),
        )
        red.zip(blue).forEach { (before, after) ->
            assertTrue(
                "Expected blurred backdrop change from red to blue: $before -> $after",
                before.red > before.blue + .08f && after.blue > after.red + .08f,
            )
        }
    }

    @Test fun captureBrandedLibraryVariantsForVisualInspection() {
        compose.activityRule.scenario.onActivity {
            WindowCompat.setDecorFitsSystemWindows(it.window, false)
            WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        }
        val cases = listOf(
            Triple("dark_violet", true to "violet", 1f),
            Triple("dark_cyan", true to "cyan", 1f),
            Triple("light_blue", false to "blue", 1f),
            Triple("dark_font200", true to "violet", 2f),
        )
        var scene by mutableStateOf(cases.first())
        compose.setContent {
            val (_, themePair, fontScale) = scene
            val (dark, accent) = themePair
            CompositionLocalProvider(
                LocalDensity provides Density(1f, fontScale),
                LocalGlass provides true,
                LocalPowerSave provides false,
                LocalReduceMotion provides true,
            ) {
                NeDotifyTheme(dark = dark, accent = accent, uiStyle = UiStyle.Branded) {
                    Box(Modifier.requiredSize(360.dp, 800.dp).testTag("branded-screenshot-canvas").background(MaterialTheme.colorScheme.background)) {
                        LiquidAppChrome(
                            selectedTab = RootTab.LIBRARY,
                            title = "Библиотека",
                            profileName = "Пользователь",
                            onTab = {},
                            onSearch = {},
                            insets = WindowInsets(top = 24.dp, bottom = 24.dp),
                            miniPlayer = {
                                MiniPlayerBar(
                                    LiquidNativeFixtures.now(playing = true),
                                    LiquidNativeFixtures.positionMs,
                                    favorite = false,
                                    onOpen = {},
                                    onToggle = {},
                                    onLike = {},
                                    artworkPainter = LiquidNativeFixtures.painter(),
                                )
                            },
                        ) {
                            BrandedPageInteraction {
                                LibraryOverview(
                                    onSection = {},
                                    playlists = LiquidNativeFixtures.playlists.take(2),
                                    onOpenPlaylist = {},
                                    onCreate = {},
                                    cover = LiquidNativeFixtures::Cover,
                                    onImportPlaylists = {},
                                    onPlayPlaylist = {},
                                )
                            }
                        }
                    }
                }
            }
        }
        val dir = File(
            InstrumentationRegistry.getInstrumentation().targetContext.let { it.externalCacheDir ?: it.cacheDir },
            "branded-library-shots-${UUID.randomUUID()}",
        ).apply { check(mkdirs()) }
        for (case in cases) {
            compose.runOnIdle { scene = case }
            compose.mainClock.advanceTimeBy(400)
            compose.waitForIdle()
            val image = compose.onNodeWithTag("branded-screenshot-canvas", useUnmergedTree = true).captureToImage()
            val out = File(dir, "library_${case.first}.png")
            out.outputStream().use { check(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)) }
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("brandedScreenshotDir", dir.absolutePath)
                putString("brandedScreenshotFile", out.name)
            })
        }
    }

    private fun sampleBlurred(image: PixelMap, fx: Float, fy: Float): Color {
        val x = (image.width * fx).toInt()
        val y = (image.height * fy).toInt()
        val colors = (x until x + 8).map { image[it, y] }
        assertTrue(
            "Backdrop stripes must be blurred at $x,$y: $colors",
            colors.zipWithNext().all { (first, next) ->
                abs(first.red - next.red) < .07f && abs(first.blue - next.blue) < .07f
            },
        )
        return colors.first()
    }
}
