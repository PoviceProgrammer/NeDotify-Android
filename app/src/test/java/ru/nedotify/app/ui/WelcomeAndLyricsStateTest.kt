package ru.nedotify.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.nedotify.app.data.ParsedPlaylistPreview
import ru.nedotify.app.ui.state.LAST_WELCOME_STEP
import ru.nedotify.app.ui.state.WelcomeDraft
import ru.nedotify.app.ui.state.lyricsAfterRequestFailure

class WelcomeAndLyricsStateTest {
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
    }

    @Test fun failedRefreshRetainsVisibleLyricsForTheCurrentTrack() {
        val cached = LyricsState("track", loading = true, plain = "Cached song", source = "LRCLIB")
        val offlineMessage = "Для поиска текста нужно подключение к сети"

        assertEquals(cached.copy(loading = false), lyricsAfterRequestFailure(cached, "track", offlineMessage))
        assertEquals(LyricsState("other", error = offlineMessage), lyricsAfterRequestFailure(cached, "other", offlineMessage))
    }
}
