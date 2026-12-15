package ru.nedotify.app.data

import org.junit.Assert.*
import org.junit.Test

class WaveSignalsTest {
    private val now = 1_800_000_000_000L
    private val config = WaveRankingConfig()
    private val like = WaveFeedback(1, "a", WaveEventKind.LIKE, now - 1, id = "like", groups = setOf("root"))
    private val row = WaveCandidate(2, "b", Track("track", "Title", "b", source = "local"),
        .1, .2, relatedArtists = setOf("root"))

    @Test fun unlikeCancelsInterestAndFinishingReplacesListening() {
        val unlike = like.copy(kind = WaveEventKind.UNLIKE, id = "unlike", atMs = now)
        assertTrue(waveSignals(List(100) { like }, now, config).score(row) > 0.8)
        assertEquals(0.0, waveSignals(listOf(unlike, like), now, config).score(row), .0)
        val finish = like.copy(kind = WaveEventKind.FINISH, id = "end", sessionId = "one", atMs = now)
        val listen = finish.copy(kind = WaveEventKind.LISTEN, id = "listen", atMs = now - 1)
        assertEquals(config.finishSignal, waveSignals(listOf(listen, finish), now, config).score(row), .0)
        assertEquals(config.finishSignal / 2, waveSignals(listOf(finish), now + config.sessionHalfLifeMs, config).score(row), .00001)
    }

    @Test fun identicalCatalogChangesLeaderForDifferentListeners() {
        val tracks = listOf("Alpha", "Beta").map { Track(it, "Saved", it, source = "local") }
        val route = WavePlaybackRoute("local", Long.MAX_VALUE, true)
        fun first(liked: String): String {
            val library = WaveLibrary(tracks.map { DiscoveryCandidate(it.copy(favorite = it.id == liked)) },
                mapOf("Alpha" to 1L, "Beta" to 2L), emptyList(), emptyList(), emptySet(), setOf(1, 2), WaveMemory())
            val taste = waveTaste(library, emptyList(), now, config)
            val pool = tracks.mapIndexed { i, track ->
                val key = HomeRecordingIdentity.artistKey(track)
                WaveCandidate(10L + i, key, track.copy(id = "new:$key", title = "Discovery"),
                    taste.artists[key] ?: 0.0, .3, route, favoriteArtist = key in taste.favorites)
            }
            return WaveRanking(config, kotlin.random.Random(42)).next(pool, WaveSelection(), now, 1).single().artistKey
        }
        assertEquals("alpha", first("Alpha"))
        assertEquals("beta", first("Beta"))
    }

    @Test fun aLikeCarriesToItsAnchorGroupAndARejectedDirectionRotatesAway() {
        val anchored = row.copy(relatedArtists = emptySet(), anchor = "Root")
        assertTrue(waveSignals(listOf(like), now, config).score(anchored) > 0.8)
        val rotation = WaveAnchors(config)
        val empty = WaveSignals(emptyMap())
        assertEquals(listOf("Two", "Three"),
            rotation.next(listOf("One", "Two", "Three"), null, emptyList(), empty, avoid = setOf("one")))
        // Nothing left to avoid: the search widens instead of returning an empty request.
        assertEquals(listOf("One", "Two"),
            WaveAnchors(config).next(listOf("One", "Two"), null, emptyList(), empty, avoid = setOf("one", "two")))
    }

    @Test fun fourBatchesRotateEightAnchorsAndKeepActualSecondSource() {
        val rotation = WaveAnchors(config)
        val names = (1..8).map { "Name $it" }
        val empty = WaveSignals(emptyMap())
        assertEquals(names, List(4) { rotation.next(names, null, emptyList(), empty) }.flatten())
        assertEquals(listOf("Current", "Home"), rotation.next(emptyList(), "Current", listOf("Home"), empty))
        val merged = mergeWaveEvidence(listOf(row.copy(origin = "Deezer", anchor = "First"),
            row.copy(affinity = .8, relatedArtists = setOf("second"), origin = "ListenBrainz", anchor = "Second")))
        assertTrue(merged.all { it.anchor == "Second" && it.relatedArtists == setOf("root", "second") })
        assertEquals(1, merged.distinctBy { it.recordingId }.size)
    }
}
