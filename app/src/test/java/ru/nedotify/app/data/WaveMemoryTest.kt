package ru.nedotify.app.data

import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.player.waveEmergency

class WaveMemoryTest {
    private val config = WaveRankingConfig()
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val links = mapOf("a" to 1L, "copy" to 1L)
    private fun memory(vararg sessions: ListeningSession) = waveMemory(mergeWaveProgress(sessions.toList()),
        emptyList(), links, emptyMap(), now, config)

    private fun play(n: Int) = ListeningSession("play$n", if (n % 2 == 0) "copy" else "a",
        now - n * day, 45_000, false)

    @Test fun frequentPlaysAcrossCopiesLowerRankWithoutBanningTheRecording() {
        val pool = (1L..2L).map { id ->
            WaveCandidate(id, "artist$id", Track("track$id", "Song$id", source = "local"), .5, .5,
                WavePlaybackRoute("local", Long.MAX_VALUE, true), familiar = true, returnReason = "Saved")
        }
        fun rank(history: WaveMemory, cfg: WaveRankingConfig = config) =
            WaveRanking(cfg.copy(tieJitter = 0.0), kotlin.random.Random(42))
                .next(pool, WaveSelection(memory = history), now, 2).map { it.recordingId }
        val normal = listOf(1L, 2L)
        assertEquals(normal, rank(memory(play(1), play(2), play(2), play(3).copy(listenedMs = 15_000))))
        val repeated = memory(play(1), play(2), play(3))
        assertTrue(repeated.allowed(1L, now))
        assertEquals(listOf(2L, 1L), rank(repeated))
        assertEquals(normal, rank(repeated, config.copy(fatigueWeight = 0.0)))
        assertEquals(normal, rank(memory(play(1), play(2), play(3).copy(selectedByUser = true))))
    }

    @Test fun fatigueLoadDecaysAcrossRefillsAndIsSeparateFromShowsAndSkips() {
        val plays = listOf(play(1), play(2), play(3))
        val snapshot = memory(*plays.toTypedArray())
        val later = now + config.fatigueHalfLifeMs
        val rebuilt = waveMemory(plays.reversed(), emptyList(), links, emptyMap(), later, config)
        val score = snapshot.fatiguePenalty(1, now, config)
        assertTrue(score > 0.0 && score < config.fatigueWeight)
        assertEquals(0.0, snapshot.penalty(1, now, config), 0.0)
        assertEquals(score / (2 - score / config.fatigueWeight), snapshot.fatiguePenalty(1, later, config), 1e-9)
        assertEquals(rebuilt.fatiguePenalty(1, later, config), snapshot.fatiguePenalty(1, later, config), 1e-9)
        val skip = play(1).copy(id = "skip", startedAt = now - 5_000, listenedMs = 5_000, earlySkip = true)
        val skipped = memory(play(1), play(2), skip)
        assertEquals(0.0, skipped.fatiguePenalty(1, now, config), 0.0)
        assertFalse(skipped.allowed(1, now, recycle = true))
        val frequent = memory(*(1..50).map(::play).toTypedArray())
        assertTrue(frequent.fatiguePenalty(1, now, config) in score..config.fatigueWeight)
        assertThrows(IllegalArgumentException::class.java) { config.copy(fatigueFreePlays = -1) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(fatigueHalfLifeMs = 0) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(fatigueWeight = 0.5) }
    }

    @Test fun weakShowOnlyAffectsThirtyMinutesAndQueueHasNoImpact() {
        val show = WaveEvent("show:once", 1, "a", null, "SHOW", now)
        val memory = waveMemory(emptyList(), listOf(show, show), links, emptyMap(), now, config)
        assertNull(memory.records[1]?.heard)
        assertEquals(1, memory.records.size)
        assertTrue(memory.allowed(1, now))
        assertTrue(memory.penalty(1, now + 1_799_999, config) > 0)
        assertEquals(0.0, memory.penalty(1, now + 1_800_000, config), 0.0)
    }

    @Test fun cooldownUsesStableSessionsAndMeasuredListening() {
        val listen = ListeningSession("wave:one", "a", now, 30_000, false)
        val memory = memory(listen.copy(listenedMs = 20), listen)
        assertFalse(memory.allowed(1, now + 3 * day - 1))
        assertTrue(memory.allowed(1, now + 3 * day))
        assertTrue(memory(listen.copy(listenedMs = 29_999)).allowed(1, now))
        val skip = listen.copy(listenedMs = 1_000, earlySkip = true, startedAt = now - 1_000)
        assertFalse(memory(skip).allowed(1, now + day - 1, true))
        assertTrue(memory(skip, skip, skip).allowed(1, now + day))
        val repeated = memory(skip, skip.copy(id = "b", trackId = "copy", startedAt = now - day),
            skip.copy(id = "c", startedAt = now - 29 * day))
        assertFalse(repeated.allowed(1, now + 30 * day - 1, true))
        assertTrue(repeated.allowed(1, now + 30 * day))
        val candidate = WaveCandidate(1, "a", Track("a", "A", source = "local"), .0, .0,
            WavePlaybackRoute("local", Long.MAX_VALUE, true))
        assertNull(waveEmergency(listOf(candidate), WaveSelection(memory = repeated), emptySet(), config, now))
        assertNull(waveEmergency(listOf(candidate.copy(route = candidate.route!!.copy(validUntilMs = now))),
            WaveSelection(), emptySet(), config, now))
    }
}
