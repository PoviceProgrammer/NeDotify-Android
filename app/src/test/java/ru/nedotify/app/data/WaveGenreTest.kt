package ru.nedotify.app.data

import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class WaveGenreTest {
    private val now = 1_800_000_000_000L
    private val config = WaveRankingConfig(tieJitter = 0.0)
    private val route = WavePlaybackRoute("local", Long.MAX_VALUE, true)
    private fun track(id: String, artist: String = "Artist $id") =
        Track(id, "Song", artist, durationMs = 180_000, source = "local")
    private val pool = (1L..2L).map { WaveCandidate(it, "new$it", track("new$it"), 0.5, 0.6, route) }

    @After fun reset() = WaveMetadataCache.clearForTests()

    private fun library() = WaveLibrary(
        rows = listOf(DiscoveryCandidate(track("a").copy(favorite = true)), DiscoveryCandidate(track("b"))),
        links = mapOf("a" to 10L, "b" to 11L),
        sessions = listOf(ListeningSession("play", "b", now, 170_000L, true)),
        events = emptyList(), blocked = emptySet(), known = setOf(10L, 11L), memory = WaveMemory(),
    )

    private fun catalog() {
        WaveMetadataCache.putTrack("a", WaveTrackMetadata(genre = "  INDIE Rock "))
        WaveMetadataCache.putArtistTags("Artist b", setOf("indie rock"))
        WaveMetadataCache.putTrack("new1", WaveTrackMetadata(genre = "rock"))
        WaveMetadataCache.putTrack("new2", WaveTrackMetadata(tags = setOf("indie rock")))
    }

    @Test fun matchingCatalogTagPromotesAnUnheardArtistWithoutChangingCategory() {
        catalog()
        val taste = waveTaste(library(), emptyList(), now, config)
        val state = WaveSelection(genrePreferences = taste.genrePreferences)
        val result = WaveRanking(config, Random(42)).next(pool, state, now, 2)
        assertEquals(listOf(2L, 1L), result.map { it.recordingId })
        assertTrue(result.all { it.category == WaveCategory.EXPERIMENT })
        assertEquals(0.0, result.last().explanation!!.genreBonus, 0.0)
        assertTrue(result.first().explanation!!.genreBonus in 0.001..config.genreWeight)
        assertEquals(1L, WaveRanking(config.copy(genreWeight = 0.0), Random(42)).next(pool, state, now, 1).single().recordingId)
        assertEquals(1L, WaveRanking(config, Random(42)).next(pool, state.copy(blocked = setOf(2L)), now, 1).single().recordingId)
    }

    @Test fun likesAndCopiesOfASingleRecordingCannotEstablishAPreference() {
        catalog()
        val base = library()
        fun genres(input: WaveLibrary) = waveTaste(input, emptyList(), now, config).genrePreferences
        assertTrue(genres(base.copy(links = mapOf("a" to 10L, "b" to 10L))).isEmpty())
        assertTrue(genres(base.copy(blocked = setOf(10L))).isEmpty())
        assertTrue(genres(base.copy(sessions = emptyList())).isEmpty())
        assertTrue(waveTaste(base, emptyList(), now, config,
            mapOf("artist b" to ArtistTasteFrequency.NEVER)).genrePreferences.isEmpty())
        val old = base.sessions.single().copy(startedAt = now - config.tasteHalfLifeMs)
        assertTrue(genres(base.copy(sessions = listOf(old))).getValue("indie rock") < genres(base).getValue("indie rock"))
        WaveMetadataCache.clearForTests()
        assertTrue(genres(base).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { config.copy(genreMinimumRecordings = 0) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(genreWeight = 0.5) }
    }

    @Test fun catalogMatchGetsTheOnlyAvailableRouteCheck() = runTest {
        catalog()
        val cfg = config.copy(maximumRouteChecks = 1)
        val taste = waveTaste(library(), emptyList(), now, cfg)
        val batch = WaveBatch(WaveRanking(cfg, Random(42)), cfg, { now }) { route }
        val state = WaveSelection(genrePreferences = taste.genrePreferences, settings = WaveSettings(WaveMode.NEW))
        val chosen = batch.refill(pool.map { it.copy(route = null) }, { emptyList() }, { emptyList() },
            { emptyList() }, state, 1)
        assertEquals(2L, chosen.single().recordingId)
    }

    @Test fun sessionLikePromotesAnotherArtistThenDecaysAndCancelsOnUnlike() {
        catalog()
        val inbox = WaveInbox(false)
        val like = WaveFeedbackRow(10L, "artist a", "LIKE", now, null, "like", null, "a")
        inbox.update(listOf(like), emptyMap())
        fun rank(at: Long) = WaveRanking(config, Random(42)).next(pool, WaveSelection(feedback = inbox.events), at, 2)
        val first = rank(now).first()
        assertEquals(2L, first.recordingId)
        val bonus = first.explanation!!.genreBonus
        assertTrue(bonus > 0.0)
        WaveMetadataCache.putTrack("a", WaveTrackMetadata(genre = "rock"))
        inbox.update(listOf(like), emptyMap())
        assertEquals(bonus / 2, rank(now + config.sessionHalfLifeMs).first().explanation!!.genreBonus, 1e-9)
        inbox.update(listOf(like.copy(kind = "UNLIKE", id = "unlike"), like), emptyMap())
        assertEquals(1L, rank(now).first().recordingId)
        assertTrue(rank(now).all { it.explanation!!.genreBonus == 0.0 })
    }

    @Test fun oneListenContributesOnceAndOnlyAnEarlySkipPenalizesTheGenre() {
        catalog()
        val listen = WaveFeedbackRow(10L, "artist a", "LISTEN", now, 30_000L, "listen", "s", "a")
        val finish = listen.copy(kind = "FINISH", id = "finish")
        val skip = listen.copy(kind = "EARLY_SKIP", listenedMs = 5_000L, id = "skip")
        fun score(vararg rows: WaveFeedbackRow, cfg: WaveRankingConfig = config): Double {
            val events = WaveInbox(false).update(rows.toList(), emptyMap())
            return WaveRanking(cfg, Random(42)).next(pool, WaveSelection(feedback = events), now, 2)
                .single { it.recordingId == 2L }.explanation!!.genreBonus
        }
        assertEquals(config.finishSignal * config.sessionGenreWeight, score(finish, listen), 1e-9)
        assertEquals(config.skipSignal * config.sessionGenreWeight, score(skip, listen), 1e-9)
        assertEquals(0.0, score(skip.copy(listenedMs = 15_000L)), 0.0)
        assertEquals(0.0, score(listen.copy(trackId = null)), 0.0)
        assertEquals(0.0, score(finish, cfg = config.copy(sessionGenreWeight = 0.0)), 0.0)
        assertThrows(IllegalArgumentException::class.java) { config.copy(sessionGenreWeight = -0.01) }
    }

    @Test fun titlesAndPlaylistsNeverBecomeGenreMetadata() {
        val plain = pool.first().copy(track = track("other").copy(title = "Rock"))
        val state = WaveSelection(genrePreferences = mapOf("rock" to 1.0), playlistNamesByTrack = mapOf("other" to listOf("Rock")))
        val result = WaveRanking(config, Random(42)).next(listOf(plain), state, now, 1).single()
        assertEquals(0.0, result.explanation!!.genreBonus, 0.0)
    }
}
