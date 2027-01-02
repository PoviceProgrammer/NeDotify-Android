package ru.nedotify.app.data

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WaveBenchmarkTest {
    private val now = 1_800_000_000_000L
    private val config = WaveRankingConfig()
    private val local = WavePlaybackRoute("local", Long.MAX_VALUE, true)
    private val catalog = (1L..180L).map { id ->
        val artist = "artist-${id % 27}"
        val familiar = id % 4 == 0L
        WaveCandidate(id, artist, Track("local:$id", "Song $id", artist, source = "local", favorite = familiar),
            if (familiar) .9 else .3, .65, if (id % 19 == 0L) null else local,
            setOf("group-${id % 3}"), familiar = familiar, returnReason = if (familiar) "В избранном" else null)
    }.let { it + it[0].copy(track = it[0].track.copy(id = "upload", source = "youtube")) }

    @Test fun firstTwentyAndRepeatedLaunch() {
        val state = WaveSelection(blocked = setOf(1), feedback = listOf(
            WaveFeedback(2, "artist-2", WaveEventKind.EARLY_SKIP, now - 100, 2300)))
        fun run(selection: WaveSelection) = WaveRanking(config, Random(42))
            .next(catalog, selection, now, 20)
        val first = run(state)
        val memory = WaveMemory(first.associate { it.recordingId to WaveRecall(heard = now - 86_400_000L,
            waveUntil = now + 2 * 86_400_000L) })
        val restart = run(state.copy(blocked = state.blocked + first.first().recordingId, memory = memory))
        val repeats = first.map { it.recordingId }.intersect(restart.map { it.recordingId }.toSet()).size
        println("wave-fixture familiar=${first.count { it.familiar }} artists=${first.distinctBy { it.artistKey }.size} repeats=$repeats")
        assertEquals(20, first.distinctBy { it.recordingId }.size)
        assertTrue(first.none { it.recordingId in 1..2 || it.route == null })
        assertEquals(4, first.count { it.familiar })
        assertEquals(0, repeats)
        val queued = first.take(12)
        fun continued(event: WaveFeedback?): List<Long> {
            val selection = state.copy(queued = listOf(queued.first().exposure()),
                feedback = state.feedback + listOfNotNull(event))
            val tail = queued.drop(1).map { WaveTailSlot(it.exposure(), false) }
            val result = if (event == null) null else waveReplacement(WaveRanking(config, Random(42)), config,
                selection, tail, catalog, now)
            return listOf(queued.first().recordingId) + queued.drop(1).mapIndexed { i, row ->
                result?.get(i)?.recordingId ?: row.recordingId
            }
        }
        for (kind in listOf(WaveEventKind.LIKE, WaveEventKind.EARLY_SKIP)) {
            val changed = continued(null).zip(continued(WaveFeedback(99, "artist-17", kind, now, 2300)))
                .indexOfFirst { it.first != it.second } + 1
            println("wave-fixture $kind distance=$changed")
            if (kind == WaveEventKind.LIKE) assertEquals(2, changed)
            else assertTrue(changed == 0 || changed == 2)
        }
    }

    @Test fun controlledNetworkAndEmptyProfile() = runTest {
        var probes = 0
        val batch = WaveBatch(WaveRanking(config, Random(42)), config, { now }) {
            probes++
            if (it.id.endsWith(":3")) awaitCancellation()
            delay(100)
            local
        }
        val three = catalog.take(3)
        assertEquals(2, batch.refill(three, { awaitCancellation() }, { awaitCancellation() }, { awaitCancellation() },
            WaveSelection(), 2, true).size)
        assertEquals(0, probes)
        repeat(10) {
            val began = testScheduler.currentTime
            val checked = probes
            val pair = withTimeout(500) { batch.refill(emptyList(), { awaitCancellation() },
                { awaitCancellation() }, { awaitCancellation() }, WaveSelection(), 2, true,
                startupSources = listOf({ awaitCancellation() }, { three.map { it.copy(route = null) } })) }
            val elapsed = testScheduler.currentTime - began
            println("wave-fixture probes=${probes - checked} virtualMs=$elapsed")
            assertEquals(2, pair.size)
            assertEquals(100L, elapsed)
            assertEquals(3, probes - checked)
        }
    }
}
