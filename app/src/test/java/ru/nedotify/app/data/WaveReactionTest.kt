package ru.nedotify.app.data

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class WaveReactionTest {
    private val now = 1_800_000_000_000L
    private val config = WaveRankingConfig(tieJitter = 0.0)
    private fun row(id: Long, group: String = "red") = WaveCandidate(id, "artist$id",
        Track("id$id", "Song $id", "artist$id", source = "local"), .7, .8,
        WavePlaybackRoute("local", Long.MAX_VALUE, true), setOf(group))
    private fun action(id: Long, kind: WaveEventKind, group: String = "red") =
        WaveFeedback(id, "artist$id", kind, now - 1000 + id, 2300, "e$id", "session$id", setOf(group))
    private val queue = (1L..12L).map { row(it) }
    private val pool = queue + (13L..25L).map { row(it, "blue") }
    private fun replaced(events: List<WaveFeedback>, candidates: List<WaveCandidate> = pool): List<Long> {
        val fixed = setOf(4L, 7L)
        val state = WaveSelection(history = listOf(row(98).exposure()), queued = listOf(queue.first().exposure()),
            blocked = setOf(13), feedback = events, avoidAnchors = avoidedWaveGroups(events, now, config))
        val slots = queue.drop(1).map { WaveTailSlot(it.exposure(), it.recordingId in fixed) }
        val tail = waveReplacement(WaveRanking(config, Random(42)), config, state, slots, candidates, now)
        return listOf(1L) + queue.drop(1).mapIndexed { i, old -> tail?.get(i)?.recordingId ?: old.recordingId }
    }

    @Test fun likeOrThirdSkipChangesSecondSuccessorOnFullQueueAndKeepsPinnedOccurrences() {
        val original = replaced(emptyList())
        val skips = (90L..92L).map { action(it, WaveEventKind.EARLY_SKIP) }
        val liked = replaced(listOf(action(98, WaveEventKind.LIKE, "blue")))
        val listenedEarly = skips[1].copy(kind = WaveEventKind.LISTEN, id = "progress", atMs = skips[1].atMs - 1)
        val switched = replaced(skips + listenedEarly)
        for (next in listOf(liked, switched)) {
            assertEquals(1, next.zip(original).indexOfFirst { it.first != it.second })
            assertEquals(14L, next[1])
            assertEquals(4L, next[3])
            assertEquals(7L, next[6])
            assertEquals(12, next.distinct().size)
            assertFalse(13L in next)
        }
        assertEquals(original, replaced(skips, pool.take(5)))
        assertTrue(avoidedWaveGroups(skips.take(2), now, config).isEmpty())
        assertTrue(avoidedWaveGroups(skips + skips[0], now, config).contains("red"))
        for (kind in listOf(WaveEventKind.LISTEN, WaveEventKind.LIKE, WaveEventKind.FINISH)) {
            assertTrue(avoidedWaveGroups(skips + action(99, kind), now, config).isEmpty())
        }
        assertTrue(avoidedWaveGroups(skips, now + config.sessionHalfLifeMs, config).isEmpty())
        assertTrue(avoidedWaveGroups(List(3) { skips.first() }, now, config).isEmpty())
        assertEquals(listOf("Blue"), WaveAnchors(config).next(listOf("Red", "Blue"), null, emptyList(),
            WaveSignals(emptyMap()), avoidedWaveGroups(skips, now, config)))
    }

    @Test fun roomReplayDoesNotTriggerMoreWorkAndRestoresTheExistingStreak() {
        val inbox = WaveInbox(restored = true)
        val rows = (1L..3L).map { WaveFeedbackRow(it, "artist$it", "EARLY_SKIP", now - it, 3100, "id$it", "s$it") }
        val groups = rows.associate { it.recordingId to setOf("root") }
        assertTrue(inbox.update(rows, groups).isEmpty())
        assertTrue(inbox.update(rows + rows, emptyMap()).isEmpty())
        assertTrue("root" in avoidedWaveGroups(inbox.events, now, config))
        val like = WaveFeedbackRow(7, "blue", "LIKE", now, null, "like", null)
        assertEquals(1, inbox.update(listOf(like) + rows, groups).size)
        assertTrue(inbox.update(listOf(like) + rows, groups).isEmpty())
        assertTrue(avoidedWaveGroups(inbox.events, now, config).isEmpty())
    }
}
