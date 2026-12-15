package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.style.UiStyle

class PlaylistResumeScrollTest {
    @get:Rule val compose = createComposeRule()

    @Test fun classicPlaylistRestoresTheTrackThatStartedInBackground() = restorePlaylist(UiStyle.Classic)

    @Test fun brandedPlaylistRestoresTheTrackThatStartedInBackground() = restorePlaylist(UiStyle.Branded)

    @Test fun queueOpensAtCurrentTrackAfterRestoreAndAfterReturningFromAnotherPage() {
        val queue = List(100) { QueueRow("queue-$it", "Очередь $it") }
        val shown = mutableStateOf(NowPlaying())
        val active = mutableStateOf(true)
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                PlaybackQueueList(shown.value, Modifier.fillMaxSize(), active.value, { shown.value }, {}) { _, item, _ ->
                    Text(item.title, Modifier.height(76.dp))
                }
            }
        }
        compose.runOnIdle { shown.value = NowPlaying(id = queue[40].id, activeIndex = 40, queue = queue) }
        compose.onNodeWithText("Очередь 40").assertIsDisplayed()
        compose.runOnIdle { active.value = false }
        compose.runOnIdle { shown.value = shown.value.copy(id = queue[72].id, activeIndex = 72) }
        compose.runOnIdle { active.value = true }
        compose.onNodeWithText("Очередь 72").assertIsDisplayed()
    }

    @Test fun queueWaitsForTheUpdatedTimelineAndUsesTheActiveOccurrence() {
        val queue = List(500) { QueueRow("queue-$it", "Очередь $it") }
        val initial = NowPlaying(id = queue.first().id, activeIndex = 0, queue = queue)
        val shown = mutableStateOf(initial)
        var latest = initial
        val owner = ListLifecycle()
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                    PlaybackQueueList(shown.value, Modifier.fillMaxSize(), true, { latest }, {}) { _, item, _ ->
                        Text(item.title, Modifier.height(76.dp))
                    }
                }
            }
        }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Очередь 0").assertIsDisplayed()
        compose.runOnIdle {
            owner.registry.currentState = Lifecycle.State.CREATED
            val duplicate = queue.first().copy(title = "Второе вхождение")
            val reordered = queue.toMutableList().apply { add(253, duplicate) }
            latest = initial.copy(activeIndex = 253, queue = reordered, shuffle = true)
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        compose.runOnIdle { shown.value = latest }
        compose.onNodeWithText("Второе вхождение").assertIsDisplayed()
        compose.runOnIdle {
            latest = latest.copy(activeIndex = 30)
            shown.value = latest
        }
        compose.onNodeWithText("Второе вхождение").assertIsDisplayed()
    }

    private fun restorePlaylist(style: UiStyle) {
        val tracks = List(500) { Track("id-$it", "Трек $it", artist = "Soneth", source = "local") }
        val state = mutableStateOf(LiquidPlaylistState("Плейлист", tracks, currentTrackId = tracks[0].id))
        val owner = ListLifecycle()
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalReduceMotion provides true) {
                NeDotifyTheme(true, uiStyle = style) {
                    LiquidPlaylistContent(state.value, LiquidPlaylistActions({}, {}, {}, {}, sort = {}, playTrack = {}),
                        cover = { _, modifier -> Box(modifier) },
                        trackRow = { track, _ -> Text(track.title, Modifier.height(76.dp)) })
                }
            }
        }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Трек 0").assertIsDisplayed()
        compose.runOnIdle {
            owner.registry.currentState = Lifecycle.State.CREATED
            state.value = state.value.copy(tracks = tracks.reversed(), currentTrackId = tracks[253].id)
        }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Трек 253").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(currentTrackId = tracks[400].id) }
        compose.onNodeWithText("Трек 253").assertIsDisplayed()
        compose.runOnIdle {
            owner.registry.currentState = Lifecycle.State.CREATED
            state.value = state.value.copy(currentTrackId = "outside")
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        compose.onNodeWithText("Трек 253").assertIsDisplayed()
    }

    private class ListLifecycle : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }
}
