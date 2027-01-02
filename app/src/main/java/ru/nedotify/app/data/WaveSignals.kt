package ru.nedotify.app.data

import kotlin.math.pow

/** Decay applies only to actual actions. Re-emitting a Room snapshot gives the same state. */
internal data class WaveSignals(
    val weights: Map<String, Double>,
    val genreWeights: Map<String, Double> = emptyMap(),
) {
    fun score(candidate: WaveCandidate): Double {
        val direct = weights[candidate.artistKey] ?: 0.0
        val anchor = candidate.anchor?.let(HomeRecordingIdentity::artistKey)
        val group = (candidate.relatedArtists + listOfNotNull(anchor)).asSequence()
            .filterNot { it == candidate.artistKey }.mapNotNull(weights::get)
            .maxByOrNull { kotlin.math.abs(it) } ?: 0.0
        return (direct + group).coerceIn(-1.0, 1.0)
    }
}

internal fun waveSignals(input: List<WaveFeedback>, now: Long, config: WaveRankingConfig): WaveSignals {
    val past = input.filter { it.atMs in 0..now }.distinctBy { it.id.ifBlank { it.toString() } }
        .sortedBy { it.atMs }
    val likes = past.filter { it.kind == WaveEventKind.LIKE || it.kind == WaveEventKind.UNLIKE }
        .associateBy { it.recordingId }.values
    val listens = dominantListenSignals(past)
    val weights = mutableMapOf<String, Double>()
    val genres = mutableMapOf<String, Double>()
    for (event in likes + listens) {
        val value = when (event.kind) {
            WaveEventKind.LIKE -> config.likeSignal
            WaveEventKind.LISTEN -> config.listenSignal
            WaveEventKind.FINISH -> config.finishSignal
            WaveEventKind.EARLY_SKIP -> if (event.listenedMs?.let(config::earlySkip) == true) config.skipSignal else 0.0
            else -> 0.0
        } * 0.5.pow((now - event.atMs).toDouble() / config.sessionHalfLifeMs)
        for (key in event.groups + event.artistKey) if (key.isNotBlank()) {
            weights[key] = (weights[key] ?: 0.0) + value
        }
        if (value != 0.0) for (tag in event.catalogTags) genres.merge(tag, value, Double::plus)
    }
    return WaveSignals(weights.mapValues { it.value.coerceIn(-1.0, 1.0) },
        genres.mapValues { it.value.coerceIn(-1.0, 1.0) })
}

internal fun WaveFeedback.isListeningFeedback() = when (kind) {
    WaveEventKind.LISTEN, WaveEventKind.FINISH, WaveEventKind.EARLY_SKIP -> true
    else -> false
}

internal fun dominantListenSignals(events: List<WaveFeedback>) = events.filter { it.isListeningFeedback() }
    .groupBy { it.sessionId ?: it.id.ifBlank { it.toString() } }.values.map { group ->
        group.lastOrNull { it.kind == WaveEventKind.EARLY_SKIP } ?:
            group.lastOrNull { it.kind == WaveEventKind.FINISH } ?: group.last()
    }

internal class WaveAnchors(private val config: WaveRankingConfig) {
    private var offset = 0

    fun next(
        stable: List<String>,
        current: String?,
        fallback: List<String>,
        signals: WaveSignals,
        avoid: Set<String> = emptySet(),
        muted: Set<String> = emptySet(),
    ): List<String> {
        val all = (stable + listOfNotNull(current) + fallback)
            .filter { name ->
                val key = HomeRecordingIdentity.artistKey(name)
                key.isNotBlank() && key !in muted
            }
            .distinctBy(HomeRecordingIdentity::artistKey)
        // A rejected direction must move the search, not stop it: only when every non-muted name
        // is avoided does the session fall back to the non-muted set and widen exploration.
        val names = all.filterNot { HomeRecordingIdentity.artistKey(it) in avoid }.ifEmpty { all }.take(config.anchorLimit)
        if (names.isEmpty()) return emptyList()
        val preferred = names.maxByOrNull { signals.weights[HomeRecordingIdentity.artistKey(it)] ?: 0.0 }
            ?.takeIf { (signals.weights[HomeRecordingIdentity.artistKey(it)] ?: 0.0) > 0.0 }
        val rotated = List(names.size) { names[(offset + it) % names.size] }
            .sortedBy { (signals.weights[HomeRecordingIdentity.artistKey(it)] ?: 0.0) < 0.0 }
        val seeds = (listOfNotNull(preferred) + rotated).distinct().take(2)
        offset = (offset + if (preferred == null) 2 else 1) % names.size
        return seeds
    }
}

/** Merge evidence by recording, leaving alternative audio routes available to the resolver. */
internal fun mergeWaveEvidence(candidates: List<WaveCandidate>): List<WaveCandidate> {
    val byRecording = candidates.groupBy { it.recordingId }
    return candidates.map { candidate ->
        val versions = byRecording.getValue(candidate.recordingId)
        if (versions.size == 1) return@map candidate
        val strongest = versions.maxBy { it.affinity }
        candidate.copy(affinity = strongest.affinity, relatedArtists = versions.flatMapTo(linkedSetOf()) { it.relatedArtists },
            anchor = strongest.anchor, indirect = strongest.indirect,
            origin = versions.map { it.origin }.distinct().joinToString(" + "),
            familiar = versions.any { it.familiar }, favoriteArtist = versions.any { it.favoriteArtist },
            returnReason = versions.firstNotNullOfOrNull { it.returnReason })
    }
}
