package ru.nedotify.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.nedotify.app.data.MiniPlayerBackground
import ru.nedotify.app.data.MiniPlayerCornerRadius
import ru.nedotify.app.data.MiniPlayerCoverShape
import ru.nedotify.app.data.MiniPlayerProgressIndicator
import ru.nedotify.app.data.MiniPlayerStyle
import ru.nedotify.app.data.ParsedPlaylistPreview
import ru.nedotify.app.ui.state.ARTIST_WELCOME_STEP
import ru.nedotify.app.ui.state.LAST_WELCOME_STEP
import ru.nedotify.app.ui.state.WELCOME_STARTER_MINI_PLAYER
import ru.nedotify.app.ui.state.WelcomeDraft
import ru.nedotify.app.ui.state.lyricsAfterRequestFailure
import ru.nedotify.app.ui.state.welcomeJumpToStep
import ru.nedotify.app.ui.state.welcomeStepTransition

class WelcomeAndLyricsStateTest {
    @Test fun starterMiniPlayerMatchesAgreedDefaults() {
        assertEquals(MiniPlayerStyle.CAPSULE, WELCOME_STARTER_MINI_PLAYER.style)
        assertEquals(MiniPlayerBackground.DEFAULT, WELCOME_STARTER_MINI_PLAYER.background)
        assertEquals(MiniPlayerCoverShape.ROUNDED, WELCOME_STARTER_MINI_PLAYER.coverShape)
        assertEquals(MiniPlayerCornerRadius.PILL, WELCOME_STARTER_MINI_PLAYER.cornerRadius)
        assertEquals(MiniPlayerProgressIndicator.BACKGROUND_FILL, WELCOME_STARTER_MINI_PLAYER.progressIndicator)
        assertEquals(WELCOME_STARTER_MINI_PLAYER, WelcomeDraft().miniPlayer)
    }

    @Test fun stepTransitionsTrackVisitedStepsAndEnforceMinimumArtists() {
        var draft = WelcomeDraft()
        draft = welcomeStepTransition(draft, 1)
        assertEquals(1, draft.step)
        assertEquals(1, draft.maxVisitedStep)

        draft = welcomeStepTransition(draft, 1)
        assertEquals(2, draft.step)
        assertEquals(2, draft.maxVisitedStep)

        // Jumping back to an already visited step works, unvisited does not.
        assertTrue(draft.canJumpToStep(0))
        assertFalse(draft.canJumpToStep(4))
        draft = welcomeJumpToStep(draft, 0)
        assertEquals(0, draft.step)
        assertEquals(2, draft.maxVisitedStep)
        assertTrue(draft.canJumpToStep(2))
        draft = welcomeJumpToStep(draft, 2)
        assertEquals(2, draft.step)

        // Advancing past artist step requires at least 3 artists.
        val onArtistsTooFew = draft.copy(step = ARTIST_WELCOME_STEP, maxVisitedStep = LAST_WELCOME_STEP, artists = listOf("A", "B"))
        assertEquals(ARTIST_WELCOME_STEP, welcomeStepTransition(onArtistsTooFew, 1).step)
        assertFalse(onArtistsTooFew.canJumpToStep(LAST_WELCOME_STEP))

        val onArtistsReady = onArtistsTooFew.copy(artists = listOf("A", "B", "C"))
        assertEquals(LAST_WELCOME_STEP, welcomeStepTransition(onArtistsReady, 1).step)
        assertTrue(onArtistsReady.canJumpToStep(LAST_WELCOME_STEP))
        assertFalse(onArtistsReady.copy(submitting = true).canJumpToStep(0))
    }

    @Test fun completionWaitsForThePlaylistOrAnExplicitlyClearedLink() {
        val draft = WelcomeDraft(step = LAST_WELCOME_STEP, artists = listOf("A", "B", "C"))
        val withLink = draft.copy(link = "https://youtu.be/example")

        assertFalse(withLink.copy(checkingLink = true).canFinish)
        assertFalse(withLink.copy(linkError = "Проверьте подключение").canFinish)
        assertTrue(withLink.copy(preview = ParsedPlaylistPreview("youtube", "Playlist", emptyList())).canFinish)
        assertTrue(withLink.copy(link = "").canFinish)
        assertFalse(draft.copy(fileName = "playlist.m3u").canFinish)
        assertFalse(draft.copy(fileName = "playlist.m3u", checkingLink = true).canFinish)
        assertTrue(draft.copy(fileName = "playlist.m3u", preview = ParsedPlaylistPreview("vk", "VK Mix", emptyList())).canFinish)
        assertFalse(draft.copy(submitting = true).canFinish)
    }

    @Test fun failedRefreshRetainsVisibleLyricsForTheCurrentTrack() {
        val cached = LyricsState("track", loading = true, plain = "Cached song", source = "LRCLIB")
        val offlineMessage = "Для поиска текста нужно подключение к сети"

        assertEquals(cached.copy(loading = false), lyricsAfterRequestFailure(cached, "track", offlineMessage))
        assertEquals(LyricsState("other", error = offlineMessage), lyricsAfterRequestFailure(cached, "other", offlineMessage))
    }
}
