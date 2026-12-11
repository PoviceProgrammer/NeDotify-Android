package ru.nedotify.app.data

import kotlin.math.pow
import kotlin.random.Random

internal data class WaveRankingConfig(
    val tasteWeight: Double = 0.40,
    val sessionWeight: Double = 0.30,
    val affinityWeight: Double = 0.30,
    val readinessWeight: Double = 0.20,
    val readyValue: Double = 1.0,
    val verifiedValue: Double = 0.45,
    val mmrRelevance: Double = 0.75,
    val exploration: Double = 0.10,
    val sessionHalfLifeMs: Long = 20 * 60_000L,
    val minimumEarlySkipMs: Long = 1_000,
    val maximumEarlySkipMs: Long = 12_000,
    val skipCooldownMs: Long = 24 * 60 * 60_000L,
    val artistGap: Int = 3,
    val recordingWindow: Int = 100,
    val likeSignal: Double = 0.85,
    val unlikeSignal: Double = -0.15,
    val finishSignal: Double = 0.3,
    val skipSignal: Double = -0.35,
    val favoriteTaste: Double = 0.30,
    val playlistTaste: Double = 0.20,
    val repeatedListenTaste: Double = 0.08,
    val manualReplayTaste: Double = 0.12,
    val seedAffinity: Double = 1.0,
    val listenBrainzAffinity: Double = 0.85,
    val deezerAffinity: Double = 0.8,
    val historyAffinity: Double = 0.55,
    val youtubeAffinity: Double = 0.50,
    val secondHopAffinity: Double = 0.45,
    val maximumRouteChecks: Int = 4,
) {
    init {
        require(sessionHalfLifeMs > 0 && skipCooldownMs >= 0)
        require(minimumEarlySkipMs >= 0 && maximumEarlySkipMs > minimumEarlySkipMs)
        require(artistGap >= 0 && recordingWindow >= artistGap)
        require(maximumRouteChecks >= 0)
        require(exploration in 0.0..1.0 && mmrRelevance in 0.0..1.0)
    }

    fun earlySkip(listenedMs: Long) = listenedMs in minimumEarlySkipMs until maximumEarlySkipMs

    fun recentSkip(event: WaveFeedback, nowMs: Long) = event.kind == WaveEventKind.EARLY_SKIP &&
        event.atMs in 0..nowMs && nowMs - event.atMs < skipCooldownMs &&
        (event.listenedMs?.let(::earlySkip) ?: true)

    fun taste(row: DiscoveryCandidate): Double = (
        (if (row.track.favorite) favoriteTaste else 0.0) +
            (if (row.playlistSaved) playlistTaste else 0.0) +
            row.listeningDays.coerceIn(0, 5) * repeatedListenTaste +
            row.manualReplays.coerceIn(0, 2) * manualReplayTaste
        ).coerceIn(0.0, 1.0)
}

/** Route evidence is supplied by the playback resolver or an existing verified offline asset. */
internal data class WavePlaybackRoute(
    val source: String,
    val validUntilMs: Long,
    val ready: Boolean,
    val stream: ResolvedStream? = null,
    val cacheKey: String? = null,
)

internal data class WaveCandidate(
    val recordingId: Long,
    val artistKey: String,
    val track: Track,
    val taste: Double,
    val affinity: Double,
    val route: WavePlaybackRoute? = null,
    val relatedArtists: Set<String> = emptySet(),
    val origin: String = track.source,
    val lastPlayed: Long = 0L,
    val explanation: WaveExplanation? = null,
) {
    fun exposure() = WaveExposure(recordingId, artistKey, relatedArtists)
}

internal data class WaveExplanation(
    val taste: Double,
    val session: Double,
    val similarity: Double,
    val readiness: Double,
    val diversityPenalty: Double,
    val explored: Boolean,
    val reserve: Boolean = false,
)

internal data class WaveExposure(val recordingId: Long, val artistKey: String, val relatedArtists: Set<String> = emptySet())
internal data class WaveFeedback(
    val recordingId: Long,
    val artistKey: String,
    val kind: WaveEventKind,
    val atMs: Long,
    val listenedMs: Long? = null,
)

data class WaveFeedbackRow(val recordingId: Long, val artistKey: String, val kind: String, val atMs: Long,
    val listenedMs: Long?)

internal data class WaveSelection(
    val history: List<WaveExposure> = emptyList(),
    val queued: List<WaveExposure> = emptyList(),
    val blocked: Set<Long> = emptySet(),
    val feedback: List<WaveFeedback> = emptyList(),
)

/** Commits an already ranked selection against the live timeline without drawing exploration again. */
internal fun eligibleWaveChoice(rows: List<WaveCandidate>, selection: WaveSelection, now: Long, count: Int,
    config: WaveRankingConfig): List<WaveCandidate> {
    val recent = (selection.history + selection.queued).toMutableList()
    val skipped = selection.feedback.filter { config.recentSkip(it, now) }.mapTo(mutableSetOf()) { it.recordingId }
    val excluded = selection.blocked + selection.queued.map { it.recordingId } + skipped
    val result = mutableListOf<WaveCandidate>()
    for (row in rows) {
        if (result.size >= count) break
        if (row.recordingId in excluded || row.route?.let { it.validUntilMs > now } != true ||
            recent.takeLast(config.recordingWindow).any { it.recordingId == row.recordingId } ||
            recent.takeLast(config.artistGap).any { it.artistKey == row.artistKey }) continue
        result += row
        recent += row.exposure()
    }
    return result
}

/** Deterministic with a session RNG. History and queued items are ordered oldest first. */
internal class WaveRanking(private val config: WaveRankingConfig, private val random: Random) {
    fun next(
        candidates: List<WaveCandidate>,
        selection: WaveSelection,
        nowMs: Long,
        limit: Int,
    ): List<WaveCandidate> {
        if (limit <= 0) return emptyList()
        val ordered = (selection.history.takeLast(config.recordingWindow) + selection.queued).toMutableList()
        val alreadyQueued = selection.queued.mapTo(mutableSetOf()) { it.recordingId }
        val pastFeedback = selection.feedback.filter { it.atMs in 0..nowMs }
        val skipped = pastFeedback.filter { config.recentSkip(it, nowMs) }.mapTo(mutableSetOf()) { it.recordingId }
        val eligible = candidates.filter { candidate ->
            candidate.route?.let { it.source.isNotBlank() && it.validUntilMs > nowMs } == true &&
                candidate.recordingId !in selection.blocked && candidate.recordingId !in skipped &&
                candidate.recordingId !in alreadyQueued
        }
        val session = pastFeedback.groupBy { it.artistKey }.mapValues { (_, events) ->
            events.sumOf { event ->
                val signal = when (event.kind) {
                    WaveEventKind.LIKE -> config.likeSignal
                    WaveEventKind.UNLIKE -> config.unlikeSignal
                    WaveEventKind.FINISH -> config.finishSignal
                    WaveEventKind.EARLY_SKIP ->
                        if (event.listenedMs?.let(config::earlySkip) != false) config.skipSignal else 0.0
                    else -> 0.0
                }
                signal * 0.5.pow((nowMs - event.atMs).toDouble() / config.sessionHalfLifeMs)
            }.coerceIn(-1.0, 1.0)
        }
        val result = mutableListOf<WaveCandidate>()
        repeat(limit.coerceAtMost(eligible.size)) {
            val recent = ordered.takeLast(config.recordingWindow)
            val gapArtists = ordered.takeLast(config.artistGap).mapTo(mutableSetOf()) { it.artistKey }
            val recentIds = recent.mapTo(mutableSetOf()) { it.recordingId }
            val pool = eligible.filter {
                it.recordingId !in alreadyQueued && it.recordingId !in recentIds && it.artistKey !in gapArtists
            }
            if (pool.isEmpty()) return result
            val exploring = pool.size > 1 && random.nextDouble() < config.exploration
            val explore = if (exploring) {
                val counts = recent.groupingBy { it.artistKey }.eachCount()
                val minimum = pool.minOf { counts[it.artistKey] ?: 0 }
                pool.filter { (counts[it.artistKey] ?: 0) == minimum }
            } else pool
            val ranked = explore.map { candidate ->
                val readiness = if (requireNotNull(candidate.route).ready) config.readyValue else config.verifiedValue
                val similarity = recent.maxOfOrNull { exposure -> similarity(candidate, exposure) } ?: 0.0
                val why = WaveExplanation(config.tasteWeight * candidate.taste,
                    config.sessionWeight * (session[candidate.artistKey] ?: 0.0), config.affinityWeight * candidate.affinity,
                    config.readinessWeight * readiness, (1 - config.mmrRelevance) * similarity, exploring)
                candidate.copy(explanation = why) to (config.mmrRelevance *
                    (why.taste + why.session + why.similarity + why.readiness) - why.diversityPenalty)
            }
            val next = ranked.maxWithOrNull(compareBy<Pair<WaveCandidate, Double>> { it.second }
                .thenByDescending { it.first.recordingId }.thenByDescending { it.first.track.id })?.first ?: return result
            result += next
            alreadyQueued += next.recordingId
            ordered += next.exposure()
        }
        return result
    }

    private fun similarity(candidate: WaveCandidate, exposure: WaveExposure): Double {
        if (candidate.artistKey == exposure.artistKey) return 1.0
        val union = candidate.relatedArtists union exposure.relatedArtists
        return if (union.isEmpty()) 0.0 else (candidate.relatedArtists intersect exposure.relatedArtists).size.toDouble() / union.size
    }
}
