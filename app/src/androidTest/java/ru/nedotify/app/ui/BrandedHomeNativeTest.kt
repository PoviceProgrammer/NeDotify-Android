package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.style.UiStyle

class BrandedHomeNativeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun quickCardsOpenTheRightDestinationsAndShuffleDoesNotOpenFavorites() {
        val recent = List(6) { Track(id = "track$it", title = "Недавний $it", artist = "Исполнитель", source = "local") }
        val playlists = List(3) { LiquidPlaylistCard("playlist$it", "Плейлист $it", it) }
        val actions = mutableListOf<String>()
        compose.setContent {
            NeDotifyTheme(true, accent = "cyan", dynamicColors = false, uiStyle = UiStyle.Branded) {
                BrandedHomeContent(
                    LiquidHomeState(null, recent, playlists, recent.take(2)),
                    homeActions(openLibrary = { actions.add(it) }, openPlaylist = { actions.add(it) },
                        play = { track, queue -> actions.add("${track.id}:${queue.size}") }),
                    libraryLoaded = true, playlistOwner = "Владелец", onShuffleFavorites = { actions.add("shuffle") },
                    trackRow = { track -> Box(Modifier.height(58.dp).clickable { actions.add(track.id) }) { Text(track.title) } },
                )
            }
        }
        compose.onNodeWithContentDescription("Перемешать любимые треки").performClick()
        compose.onNodeWithTag("home-likes").performClick()
        compose.onNodeWithTag("home-quick-playlist:playlist0").performClick()
        compose.onNodeWithTag("home-quick-track:track1").performClick()
        compose.onNodeWithContentDescription("Все плейлисты").performScrollTo().performClick()
        compose.onNodeWithTag("home-playlist-playlist1").performClick()
        compose.runOnIdle {
            assertEquals(listOf("shuffle", "favorites", "playlist0", "track1:6", "playlists", "playlist1"), actions)
        }
    }

    @Test fun emptyLibraryStaysUsableInLightAndDarkThemes() {
        val dark = mutableStateOf(false)
        val actions = mutableListOf<String>()
        compose.setContent {
            NeDotifyTheme(dark.value, accent = "purple", dynamicColors = false, uiStyle = UiStyle.Branded) {
                Box(Modifier.fillMaxSize()) {
                    BrandedHomeContent(
                        LiquidHomeState(null, emptyList(), emptyList(), emptyList(), emptyLibrary = true),
                        homeActions(search = { actions.add("search") }, importFiles = { actions.add("import") }),
                        libraryLoaded = true, playlistOwner = "", onShuffleFavorites = { actions.add("shuffle") },
                        trackRow = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Перемешать любимые треки").assertIsNotEnabled()
        compose.onNodeWithText("Найти музыку").performClick()
        compose.runOnIdle { dark.value = true }
        compose.onNodeWithText("Лайки").assertIsDisplayed()
        compose.onNodeWithText("Импортировать файлы").performClick()
        compose.runOnIdle { assertEquals(listOf("search", "import"), actions) }
    }

    private fun homeActions(
        openLibrary: (String) -> Unit = {},
        openPlaylist: (String) -> Unit = {},
        play: (Track, List<Track>) -> Unit = { _, _ -> },
        search: () -> Unit = {},
        importFiles: () -> Unit = {},
    ) = LiquidHomeActions(play, openPlaylist, openLibrary, importFiles, search, {})
}
