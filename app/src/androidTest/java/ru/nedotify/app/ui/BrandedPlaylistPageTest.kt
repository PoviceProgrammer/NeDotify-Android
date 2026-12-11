package ru.nedotify.app.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.style.UiStyle

class BrandedPlaylistPageTest {
    @get:Rule val compose = createComposeRule()

    @Test fun downloadsSharePlaylistSearchAndEnableListeningOnlyWhenReady() {
        val pending = Track("pending", "Подготовка", artist = "Soneth", source = "local")
        val ready = mutableStateOf(false)
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                BrandedPlaylistPage(
                    LiquidPlaylistState("Загрузки", listOf(pending), artworkBackground = false),
                    actions(), Modifier, cover = { _, modifier -> Box(modifier) },
                    trackRow = { track, _ -> Text(track.title) },
                    collection = LibraryTrackCollection.DOWNLOADS, playEnabled = ready.value,
                )
            }
        }
        compose.onNodeWithText("Слушать").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Слушать вперемешку").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Действия с плейлистом").assertDoesNotExist()
        val search = compose.onNodeWithContentDescription("Найти в разделе")
        search.performTextInput("soneth")
        search.performImeAction()
        compose.onNodeWithTag("playlist-track-count").assertTextEquals("1 из 1")
        compose.onNodeWithText("Подготовка").assertExists()
        compose.onNodeWithContentDescription("Очистить поиск").performClick()
        compose.runOnIdle { ready.value = true }
        compose.onNodeWithText("Слушать").assertIsEnabled()
    }

    @Test fun scrollingKeepsSearchAndSortReachableAndFilteringPreservesTrackIdentity() {
        val tracks = (0 until 90).map { Track("fixture-$it", "Трек $it", artist = "Артист $it", source = "local") }
        var sorted = 0
        var opened: Track? = null
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                LiquidPlaylistContent(
                    LiquidPlaylistState("Ночной маршрут", tracks, artworkBackground = false),
                    actions(sort = { sorted++ }, playTrack = { opened = it }),
                    cover = { _, modifier -> Box(modifier) },
                )
            }
        }
        compose.onNodeWithTag("playlist-tracks").performScrollToIndex(28)
        compose.onNodeWithTag("playlist-compact-title").assertIsDisplayed()
        compose.onNodeWithContentDescription("Сортировка треков").assertIsDisplayed().performClick()
        val search = compose.onNodeWithContentDescription("Найти в плейлисте").assertIsDisplayed()
        search.performTextInput("  АРТИСТ 89  ")
        compose.onNodeWithText("1 из 90").assertIsDisplayed()
        compose.onNodeWithText("Трек 89").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, sorted)
            assertEquals(tracks.last(), opened)
        }
        compose.onNodeWithContentDescription("Очистить поиск").performClick()
        compose.onNodeWithTag("playlist-track-count").assertTextEquals("90")
    }

    @Test fun mosaicUsesDistinctCoversAndFallsBackToSingleArtwork() {
        val covers = listOf("a", "a", "b", "c", "d")
        val tracks = covers.mapIndexed { index, cover ->
            Track("cover-$index", "Песня $index", coverUrl = cover, source = "local")
        }
        val artwork = mutableStateOf(tracks)
        var edited = 0
        var added = 0
        compose.setContent {
            NeDotifyTheme(false, uiStyle = UiStyle.Branded) {
                LiquidPlaylistContent(LiquidPlaylistState("Обложки", artwork.value, artworkBackground = false),
                    actions(edit = { edited++ }, add = { added++ }),
                    cover = { key, modifier -> Box(modifier.testTag("art-$key")) },
                    trackRow = { track, _ -> Text(track.title) })
            }
        }
        for (cover in covers.distinct()) compose.onAllNodesWithTag("art-$cover").assertCountEquals(1)
        compose.onNodeWithText("Изменить").performClick()
        compose.onNodeWithContentDescription("Добавить треки").performClick()
        compose.runOnIdle {
            assertEquals(1, edited)
            assertEquals(1, added)
            artwork.value = tracks.take(3)
        }
        compose.onNodeWithTag("art-a").assertIsDisplayed()
        compose.onNodeWithTag("art-b").assertDoesNotExist()
    }

    @Test fun activeRowShowsPlayAndPauseAndKeepsFavoriteAndSwipeActions() {
        val track = Track("playing", "Сейчас играет", artist = "Soneth", source = "local")
        val playing = mutableStateOf(true)
        val favorite = mutableStateOf(false)
        var queued = 0
        compose.setContent {
            CompositionLocalProvider(LocalReduceMotion provides true) {
                NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                    Box(Modifier.fillMaxSize()) {
                        TrackRowContent(
                            TrackRowUiState(track.copy(favorite = favorite.value), active = true, number = 1,
                                playlistLayout = true, playing = playing.value),
                            TrackRowActions({}, { favorite.value = !favorite.value }, {}, playNext = { queued++ }),
                        )
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Воспроизводится").assertIsDisplayed()
        compose.onNodeWithContentDescription("В избранное").performClick()
        compose.onNodeWithContentDescription("Убрать из избранного").assertIsSelected()
        compose.onNodeWithContentDescription("Действия с треком").performClick()
        compose.onNodeWithText(PLAY_NEXT_LABEL).performClick()
        compose.runOnIdle {
            assertEquals(1, queued)
            playing.value = false
        }
        compose.onNodeWithContentDescription("На паузе").assertIsDisplayed()
    }

    @Test fun atmosphereUsesCurrentPlaylistArtworkAndFadesWithinTheHeader() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val artwork = File(context.filesDir, "artwork").also { it.mkdirs() }
        fun cover(key: String, color: Int): String {
            val file = File(artwork, key.repeat(64) + ".img")
            val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            return file.toURI().toString()
        }
        val red = Track("first", "Первый", coverUrl = cover("a", AndroidColor.RED), source = "local")
        val blue = Track("second", "Второй", coverUrl = cover("b", AndroidColor.BLUE), source = "local")
        val current = mutableStateOf(blue.id)
        val powerSave = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalPowerSave provides powerSave.value) {
                NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        LiquidPlaylistContent(LiquidPlaylistState("Плейлист", listOf(red, blue), currentTrackId = current.value),
                            actions(), cover = { _, modifier -> Box(modifier) },
                            trackRow = { track, _ -> Text(track.title) })
                    }
                }
            }
        }
        val hero = compose.onNodeWithTag("playlist-hero")
        fun edges(): Pair<Color, Color> {
            val pixels = hero.captureToImage().toPixelMap()
            val y = (pixels.height * .18f).toInt()
            return pixels[2, y] to pixels[pixels.width - 4, y]
        }
        compose.waitUntil(7_000) { val (left, right) = edges(); right.blue > left.blue + .12f }
        compose.runOnIdle { current.value = "unrelated" }
        compose.waitUntil(7_000) { val (left, right) = edges(); right.red > left.red + .12f }
        compose.runOnIdle { powerSave.value = true }
        val (left, right) = edges()
        assertEquals(left, right)
    }

    private fun actions(
        sort: () -> Unit = {}, playTrack: (Track) -> Unit = {},
        edit: (() -> Unit)? = null, add: (() -> Unit)? = null,
    ) = LiquidPlaylistActions({}, {}, {}, {}, sort = sort, playTrack = playTrack, edit = edit, addTracks = add)
}
