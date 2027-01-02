package ru.nedotify.app.data

import org.junit.Assert.*
import org.junit.Test

class SearchPlaybackHintsTest {
    private fun track(source: String, id: String, title: String = "Blue Hour", artist: String = "Aurora") =
        Track("$source:$id", title, artist, durationMs = 180_000L, source = source, sourceId = id)

    @Test fun onlyCompatibleVersionsCanBecomeSearchFallbacks() {
        val hints = SearchPlaybackHints()
        val catalogue = track("deezer", "1")
        val original = track("soundcloud", "2")
        val cover = track("youtube", "3", "Blue Hour (Cover)", "Other")
        val remix = track("lmusic", "4", "Blue Hour (Remix)")
        val yandex = track("yandex", "5")
        hints.remember(catalogue, listOf(original, cover, remix, yandex))
        assertEquals(listOf(original), hints.candidates(catalogue))
        assertNull(hints.verifiedFallback(catalogue))
        hints.confirm(catalogue, cover)
        assertNull(hints.verifiedFallback(catalogue))
        hints.confirm(catalogue, original)
        assertEquals(original, hints.verifiedFallback(catalogue))
    }

    @Test fun changedMetadataAndExpiredCandidatesAreRechecked() {
        var time = 0L
        val hints = SearchPlaybackHints(now = { time }, ttlMs = 100L)
        val catalogue = track("spotify", "1")
        val original = track("soundcloud", "2")
        hints.remember(catalogue, listOf(original))
        assertEquals(listOf(original), hints.candidates(catalogue))
        assertTrue(hints.candidates(catalogue.copy(title = "Blue Hour (Extended Mix)")).isEmpty())
        time = 100L
        assertTrue(hints.candidates(catalogue).isEmpty())
    }

    @Test fun aYandexSearchResultNeverSuppliesNetworkAlternatives() {
        val hints = SearchPlaybackHints()
        val yandex = track("yandex", "1")
        val original = track("soundcloud", "2")
        hints.remember(yandex, listOf(original))
        hints.confirm(yandex, original)
        assertTrue(hints.candidates(yandex).isEmpty())
        assertNull(hints.verifiedFallback(yandex))
    }
}
