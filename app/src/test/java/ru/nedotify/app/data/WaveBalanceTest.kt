package ru.nedotify.app.data

import java.io.IOException
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WaveBalanceTest {
    private val now = 1_800_000_000_000L
    private val config = WaveRankingConfig()
    private val local = WavePlaybackRoute("local", Long.MAX_VALUE, ready = true)

    @Test fun keepsAllFiveSharesAcrossTwentyFiveRefillsForEachSeed() = runTest {
        val targets = mapOf(
            WaveCategory.DIRECT to 40,
            WaveCategory.FAVORITE to 25,
            WaveCategory.FAMILIAR to 20,
            WaveCategory.INDIRECT to 10,
            WaveCategory.EXPERIMENT to 5,
        )
        val catalog = targets.keys.flatMapIndexed { categoryIndex, category ->
            List(60) { index ->
                val artistIndex = index % 15
                val artist = if (category in setOf(WaveCategory.FAVORITE, WaveCategory.FAMILIAR)) {
                    "favorite-$artistIndex"
                } else "$category-$artistIndex"
                candidate(1L + categoryIndex * 60 + index, category, artist)
            }
        }
        for (seed in listOf(7, 23, 41, 79, 101)) {
            val batch = WaveBatch(WaveRanking(config, Random(seed)), config, { now }) {
                error("The rich fixture already has verified audio")
            }
            val candidates = catalog.shuffled(Random(seed))
            val history = mutableListOf<WaveExposure>()
            val queue = mutableListOf<WaveExposure>()
            repeat(25) { refill ->
                val selection = WaveSelection(history = history.toList(), queued = queue.toList())
                val ranked = batch.refill(candidates, { emptyList() }, { emptyList() }, { emptyList() }, selection, limit = 4)
                val committed = eligibleWaveChoice(ranked, selection, now, 4, config)
                assertEquals("Seed $seed refill $refill", 4, committed.size)
                assertEquals(ranked, committed)
                queue += committed.map(WaveCandidate::exposure)
                if (queue.size > 8) repeat(4) { history += queue.removeAt(0) }
            }
            val positions = history + queue
            val counts = positions.groupingBy { it.category }.eachCount()
            val lastByArtist = mutableMapOf<String, Int>()
            val artistGaps = positions.mapIndexedNotNull { index, position ->
                lastByArtist.put(position.artistKey, index)?.let { index - it - 1 }
            }
            val adjacentFamiliar = positions.zipWithNext().count { (left, right) ->
                left.category == WaveCategory.FAMILIAR && right.category == WaveCategory.FAMILIAR
            }
            println("wave-balance seed=$seed positions=${positions.size} counts=$counts " +
                "artists=${lastByArtist.size} minimumArtistGap=${artistGaps.minOrNull()} adjacentFamiliar=$adjacentFamiliar")
            assertEquals(100, positions.map(WaveExposure::recordingId).distinct().size)
            assertFalse(positions.first().category == WaveCategory.FAMILIAR)
            assertEquals("Seed $seed familiar adjacency", 0, adjacentFamiliar)
            assertTrue("Seed $seed should exercise repeated artists", artistGaps.isNotEmpty())
            assertTrue("Seed $seed has an artist gap under six tracks", artistGaps.all { it >= 6 })
            for ((category, target) in targets) {
                val count = counts[category] ?: 0
                assertTrue("Seed $seed $category count=$count target=$target", count > 0 && abs(count - target) <= 5)
            }
        }
    }

    @Test fun distinguishesOverlappingCategoriesAndRejectsUnsuitableTracksAtAdmission() {
        val familiar = candidate(1, WaveCategory.FAMILIAR).copy(indirect = true)
        val favorite = candidate(2, WaveCategory.FAVORITE).copy(indirect = true)
        val direct = candidate(3, WaveCategory.DIRECT)
        val indirect = candidate(4, WaveCategory.INDIRECT)
        val experiment = candidate(5, WaveCategory.EXPERIMENT)
        val expected = listOf(WaveCategory.FAMILIAR, WaveCategory.FAVORITE, WaveCategory.DIRECT,
            WaveCategory.INDIRECT, WaveCategory.EXPERIMENT)
        val suitable = listOf(familiar, favorite, direct, indirect, experiment)
        assertEquals(expected, suitable.map(WaveCandidate::category))
        assertEquals(expected, suitable.map { it.exposure().category })

        val noReason = candidate(6, WaveCategory.FAMILIAR).copy(returnReason = null)
        val unnamed = candidate(7, WaveCategory.EXPERIMENT).let { it.copy(track = it.track.copy(title = "")) }
        val selection = WaveSelection()
        val withUnsuitable = suitable + listOf(noReason, unnamed)
        val ranked = WaveRanking(config, Random(5)).next(withUnsuitable, selection, now, limit = 7)
        assertEquals(suitable.map { it.recordingId }.toSet(), ranked.map { it.recordingId }.toSet())
        assertEquals(suitable, eligibleWaveChoice(withUnsuitable, selection, now, 7, config))
    }

    @Test fun quotasFollowCommittedPositionsAndReleaseTheDiscardedTail() {
        val candidates = WaveCategory.entries.mapIndexed { index, category -> candidate(100L + index, category) }
        val played = candidate(1, WaveCategory.DIRECT).exposure()
        val protected = candidate(2, WaveCategory.FAVORITE).exposure()
        val tail = listOf(WaveCategory.FAMILIAR, WaveCategory.INDIRECT, WaveCategory.FAMILIAR, WaveCategory.EXPERIMENT)
            .mapIndexed { index, category -> candidate(3L + index, category).exposure() }
        val ranking = WaveRanking(config, Random(7))
        fun next(history: List<WaveExposure>, queue: List<WaveExposure>) =
            ranking.next(candidates, WaveSelection(history = history, queued = queue), now, 1).single().category

        assertEquals(WaveCategory.DIRECT, next(emptyList(), emptyList()))
        assertEquals(WaveCategory.FAVORITE, next(listOf(played), emptyList()))
        assertEquals(WaveCategory.FAVORITE, next(emptyList(), listOf(played)))
        val before = next(listOf(played), listOf(protected) + tail)
        val after = next(listOf(played), listOf(protected))
        println("wave-balance replacedTail=${tail.size} categoryWithTail=$before categoryAfterReplacement=$after")
        assertEquals(WaveCategory.DIRECT, before)
        assertEquals(WaveCategory.FAMILIAR, after)
    }

    @Test fun smallOfflineCatalogueUsesAvailableCategoriesAndExplainsTheShortage() = runTest {
        val available = (1L..3L).map { candidate(it, WaveCategory.FAVORITE) }
        val blocked = candidate(4, WaveCategory.DIRECT)
        val batch = WaveBatch(WaveRanking(config, Random(7)), config, { now }) {
            error("The offline fixture has no unresolved audio")
        }
        val result = batch.refill(available + blocked, { emptyList() }, { emptyList() }, { emptyList() },
            WaveSelection(blocked = setOf(blocked.recordingId)), limit = 4)
        val fallback = result.map { it.explanation?.fallback }
        println("wave-balance smallCatalogue filled=${result.size}/4 " +
            "counts=${result.groupingBy(WaveCandidate::category).eachCount()} fallback=$fallback")
        assertEquals(available.map { it.recordingId }.toSet(), result.map { it.recordingId }.toSet())
        assertTrue(result.all { it.category == WaveCategory.FAVORITE })
        assertEquals(List(3) { WaveCategory.DIRECT }, fallback)
    }

    @Test fun startsWithAnOpeningAmongTwoReadyTracksWhileCataloguesHang() = runTest {
        val familiar = candidate(1, WaveCategory.FAMILIAR)
        val opening = candidate(2, WaveCategory.INDIRECT)
        var probes = 0
        val batch = WaveBatch(WaveRanking(config, Random(7)), config, { now }) {
            probes++
            awaitCancellation()
        }
        val result = withTimeout(500) {
            batch.refill(listOf(familiar, opening), { awaitCancellation() }, { awaitCancellation() },
                { awaitCancellation() }, WaveSelection(), limit = 2, startWhenReady = true)
        }
        println("wave-balance startup virtualMs=${testScheduler.currentTime} probes=$probes " +
            "categories=${result.map(WaveCandidate::category)}")
        assertEquals(listOf(opening.recordingId, familiar.recordingId), result.map { it.recordingId })
        assertEquals(0, probes)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test fun refillWithControlledFailuresKeepsPlayableTracksAndHonorsExclusions() = runTest {
        val cached = listOf(candidate(1, WaveCategory.FAVORITE), candidate(2, WaveCategory.FAMILIAR))
        val denied = candidate(3, WaveCategory.DIRECT).copy(route = null)
        val expired = candidate(4, WaveCategory.DIRECT).copy(route = local.copy(validUntilMs = now))
        val playable = candidate(5, WaveCategory.INDIRECT).copy(route = null)
        val blocked = candidate(6, WaveCategory.DIRECT)
        val skipped = candidate(7, WaveCategory.DIRECT)
        val blockedCopy = blocked.copy(track = blocked.track.copy(id = "upload:6", source = "soundcloud"))
        val probes = mutableSetOf<String>()
        val batch = WaveBatch(WaveRanking(config, Random(7)), config, { now + testScheduler.currentTime }) { track ->
            probes += track.id
            delay(100)
            when (track.id) {
                denied.track.id -> throw IOException("Audio request failed")
                expired.track.id -> expired.route
                playable.track.id -> local
                else -> error("Unexpected audio check for ${track.id}")
            }
        }
        val selection = WaveSelection(blocked = setOf(blocked.recordingId), feedback = listOf(
            WaveFeedback(skipped.recordingId, skipped.artistKey, WaveEventKind.EARLY_SKIP, now - 60_000, 3_000),
        ))
        val result = withTimeout(500) {
            batch.refill(cached + listOf(blocked, skipped), { throw IOException("Catalogue request failed") },
                { listOf(denied, expired, playable, blockedCopy) }, { emptyList() }, selection, limit = 4)
        }
        println("wave-balance routeFailures probes=$probes virtualMs=${testScheduler.currentTime} " +
            "categories=${result.map(WaveCandidate::category)}")
        assertTrue(probes.containsAll(listOf(denied.track.id, playable.track.id)))
        assertEquals((cached + playable).map { it.recordingId }.toSet(), result.map { it.recordingId }.toSet())
        assertEquals(result, eligibleWaveChoice(result, selection, now + testScheduler.currentTime, 4, config))
    }

    @Test fun repeatedSkipsOfNewTracksChangeTheNextDeficitInForYou() {
        val history = listOf(WaveCategory.DIRECT, WaveCategory.DIRECT, WaveCategory.FAMILIAR,
            WaveCategory.FAVORITE, WaveCategory.FAVORITE, WaveCategory.DIRECT).mapIndexed { i, category ->
            candidate(i + 1L, category).exposure()
        }
        val skips = history.filter { it.category == WaveCategory.DIRECT }.map {
            WaveFeedback(it.recordingId, it.artistKey, WaveEventKind.EARLY_SKIP, now, 5_000)
        }
        val pool = WaveCategory.entries.mapIndexed { i, category -> candidate(i + 21L, category) }
        fun next(events: List<WaveFeedback>) = WaveRanking(config, Random(42))
            .next(pool, WaveSelection(history = history, feedback = events), now, 1).single().category
        assertEquals(WaveCategory.INDIRECT, next(emptyList()))
        assertEquals(WaveCategory.FAMILIAR, next(skips))
    }

    @Test fun adaptationIsBoundedDecaysAndUsesOneVotePerNewRecording() {
        val history = (1L..12L).map { candidate(it, WaveCategory.DIRECT).exposure() }
        val state = WaveSelection(history = history)
        val skips = history.map { WaveFeedback(it.recordingId, it.artistKey, WaveEventKind.EARLY_SKIP, now, 5_000) }
        val likes = skips.map { it.copy(kind = WaveEventKind.LIKE) }
        val finishes = skips.map { it.copy(kind = WaveEventKind.FINISH) }
        fun shares(events: List<WaveFeedback>, at: Long = now) = state.adaptShares(config, events, at).shares
        assertSame(config, state.adaptShares(config, emptyList(), now))
        assertEquals(config.shares, shares(List(10) { skips.first() }))
        assertEquals(config.shares, shares(likes.take(2) + finishes.take(2)))
        assertEquals(config.shares, shares(skips, now - 1))
        assertEquals(config.shares, shares(skips.map { it.copy(listenedMs = 15_000) }))
        assertEquals(config.shares, shares(likes + likes.map { it.copy(kind = WaveEventKind.UNLIKE) }))
        val cautious = shares(skips)
        val curious = shares(likes.take(2) + finishes.drop(2))
        assertEquals(0.25, cautious.getValue(WaveCategory.FAMILIAR), 1e-12)
        assertEquals(0.30, cautious.getValue(WaveCategory.FAVORITE), 1e-12)
        assertEquals(0.45, curious.getValue(WaveCategory.DIRECT), 1e-12)
        assertEquals(0.15, curious.getValue(WaveCategory.INDIRECT), 1e-12)
        assertEquals(0.225, shares(skips, now + config.sessionHalfLifeMs).getValue(WaveCategory.FAMILIAR), 1e-12)
        for (result in listOf(cautious, curious, shares(skips.take(5) + likes.drop(5)))) {
            assertEquals(1.0, result.values.sum(), 1e-12)
            assertTrue(result.values.all { it in 0.0..1.0 })
            assertTrue(result.keys.sumOf { (result.getValue(it) - config.shares.getValue(it)).coerceAtLeast(0.0) } <= 0.1000001)
        }
        val narrow = config.copy(shareWindow = 3)
        assertSame(narrow, state.adaptShares(narrow, skips.take(9), now))
        for (category in listOf(null, WaveCategory.FAMILIAR)) {
            val known = state.copy(history = history.map { it.copy(category = category) })
            assertSame(config, known.adaptShares(config, skips, now))
        }
        for (mode in WaveMode.entries - WaveMode.FOR_YOU) {
            val base = config.adaptedFor(mode)
            assertSame(base, state.copy(settings = WaveSettings(mode)).adaptShares(base, skips, now))
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { config.copy(maximumShareShift = 0.11) }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { config.copy(shareWindow = 0) }
    }

    private fun candidate(id: Long, category: WaveCategory, artist: String = "artist-$id"): WaveCandidate {
        val familiar = category == WaveCategory.FAMILIAR
        val related = category != WaveCategory.EXPERIMENT
        val anchor = "anchor-${artist.substringAfterLast('-').toInt() % 5}"
        return WaveCandidate(
            recordingId = id,
            artistKey = artist,
            track = Track("local:$id", "Song $id", artist, durationMs = 180_000, source = "local",
                favorite = familiar, addedAt = now),
            taste = if (familiar) .95 else .5,
            affinity = if (related) .65 else .15,
            route = local,
            relatedArtists = if (related) setOf(anchor) else emptySet(),
            familiar = familiar,
            favoriteArtist = familiar || category == WaveCategory.FAVORITE,
            returnReason = if (familiar) "Избранное" else null,
            indirect = category == WaveCategory.INDIRECT,
            anchor = anchor.takeIf { related },
        )
    }
}
