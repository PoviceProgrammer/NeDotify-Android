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
