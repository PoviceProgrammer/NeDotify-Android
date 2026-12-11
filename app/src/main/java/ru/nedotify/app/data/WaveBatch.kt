package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

internal class WaveBatch(
    private val ranking: WaveRanking,
    private val config: WaveRankingConfig,
    private val now: () -> Long,
    private val confirm: suspend (Track) -> WavePlaybackRoute?,
) {
    /** Lookup of candidates is independent of permission to use their particular audio routes. */
    suspend fun refill(
        cachedAndLocal: List<WaveCandidate>,
        listenBrainz: suspend () -> List<WaveCandidate>,
        deezer: suspend () -> List<WaveCandidate>,
        reserve: suspend () -> List<WaveCandidate>,
        selection: WaveSelection,
        limit: Int,
    ): List<WaveCandidate> {
        if (limit <= 0) return emptyList()
        val online = coroutineScope {
            val brainz = async { available(listenBrainz).orEmpty() }
            val related = async { available(deezer).orEmpty() }
            brainz.await() + related.await()
        }
        val checked = mutableSetOf<String>()
        val chosen = mutableListOf<WaveCandidate>()
        var remainingChecks = config.maximumRouteChecks
        val excluded = selection.blocked + selection.queued.map { it.recordingId }
        suspend fun attachRoutes(pool: List<WaveCandidate>, checks: Int): List<WaveCandidate> {
            val viable = pool.filter { it.recordingId !in excluded }
            val current = now()
            val existing = viable.filter { candidate -> candidate.route?.validUntilMs?.let { it > current } == true }
            val resolved = mutableListOf<WaveCandidate>()
            val upcoming = selection.queued + chosen.map(WaveCandidate::exposure)
            // These recordings cannot leave the window within the remaining slots in this refill.
            val stableWindowSize = (config.recordingWindow - (limit - chosen.size - 1)).coerceAtLeast(0)
            val recent = (selection.history.takeLast(stableWindowSize) + upcoming)
                .takeLast(stableWindowSize).mapTo(mutableSetOf()) { it.recordingId }
            val skipped = selection.feedback.filter { config.recentSkip(it, current) }.mapTo(mutableSetOf()) { it.recordingId }
            val reachable = viable.asSequence().filter { candidate ->
                candidate.route?.validUntilMs?.let { it > current } != true && candidate.track.id !in checked &&
                    candidate.recordingId !in recent && candidate.recordingId !in skipped &&
                    upcoming.none { it.recordingId == candidate.recordingId }
            }.sortedWith(compareByDescending<WaveCandidate> {
                config.tasteWeight * it.taste + config.affinityWeight * it.affinity
            }.thenBy { it.recordingId }).iterator()
            var availableChecks = minOf(checks, remainingChecks)
            while (availableChecks > 0 && reachable.hasNext()) {
                val candidate = reachable.next()
                if (!checked.add(candidate.track.id)) continue
                remainingChecks--
                availableChecks--
                available { confirm(candidate.track) }?.let { resolved += candidate.copy(route = it) }
            }
            return existing + resolved
        }
        fun fill(pool: List<WaveCandidate>) {
            val state = selection.copy(queued = selection.queued + chosen.map(WaveCandidate::exposure))
            chosen += ranking.next(pool, state, now(), limit - chosen.size)
        }
        val sourceCandidates = cachedAndLocal + online
        val primary = attachRoutes(sourceCandidates, (config.maximumRouteChecks + 1) / 2)
        fill(primary)
        if (chosen.size < limit) {
            val extra = attachRoutes(available(reserve).orEmpty(), remainingChecks)
            fill(primary + extra)
            if (chosen.size < limit) fill(primary + extra + attachRoutes(sourceCandidates, remainingChecks))
        }
        val current = now()
        return chosen.filter { requireNotNull(it.route).validUntilMs > current }
    }

    private suspend fun <T> available(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
