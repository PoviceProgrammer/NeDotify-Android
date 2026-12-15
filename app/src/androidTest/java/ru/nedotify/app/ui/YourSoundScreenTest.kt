package ru.nedotify.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.ArtistTasteFrequency
import ru.nedotify.app.data.DislikedTrackRow
import ru.nedotify.app.data.YourSoundArtist
import ru.nedotify.app.data.YourSoundProfile
import ru.nedotify.app.ui.state.YourSoundUiState
import ru.nedotify.app.ui.style.UiStyle

class YourSoundScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun rendersTopThreeShadesFrequencyControlsAndDislikedRemoval() {
        val artists = listOf(
            YourSoundArtist("madk1d", "madk1d", 34, 41, 34.0, "t1", emptyList(), ArtistTasteFrequency.MEDIUM),
            YourSoundArtist("pharaoh", "Pharaoh", 27, 32, 27.0, "t2", emptyList(), ArtistTasteFrequency.MEDIUM),
            YourSoundArtist("thug", "FRIENDLY THUG 52 NGG", 21, 26, 21.0, "t3", emptyList(), ArtistTasteFrequency.MEDIUM),
        )
        val disliked = listOf(
            DislikedTrackRow(99L, "type london", "onda andar", "onda andar", 1_000L, "t99", "", downloaded = true),
        )
        val uiState = mutableStateOf(
            YourSoundUiState(
                loading = false,
                profile = YourSoundProfile(topArtists = artists, shades = artists, totalArtists = 5, totalSessions = 12),
            ),
        )
        var changedFreq: Pair<String, ArtistTasteFrequency>? = null
        var removedId: Long? = null

        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                YourSoundContent(
                    state = uiState.value,
                    avatars = emptyMap(),
                    dislikedTracks = disliked,
                    onBack = {},
                    onRefresh = {},
                    onResetPreferences = {},
                    onFrequencyChange = { key, freq -> changedFreq = key to freq },
                    onOpenShade = {},
                    onRemoveDisliked = { removedId = it.recordingId },
                )
            }
        }

        compose.onNodeWithText("Твой звук").assertIsDisplayed()
        compose.onNodeWithText("Твой музыкальный профиль").assertIsDisplayed()
        compose.onNodeWithText("Как это считается?").performClick()
        compose.onNodeWithText("Как считается «Твой звук»").assertIsDisplayed()
        compose.onNodeWithText("Понятно").performClick()

        compose.onNodeWithTag("your-sound-shade-madk1d").performScrollTo()
        compose.onAllNodesWithText("Чаще")[0].performClick()
        compose.runOnIdle {
            assertEquals("madk1d" to ArtistTasteFrequency.MORE, changedFreq)
        }

        compose.onNodeWithTag("your-sound-disliked-99").performScrollTo()
        compose.onNodeWithText("type london").assertIsDisplayed()
        compose.onNodeWithContentDescription("Убрать «type london» из «Не нравится»").performClick()
        compose.runOnIdle {
            assertEquals(99L, removedId)
        }
    }
}
