package ru.nedotify.app.data

internal fun WaveCandidate.matchesAny(keys: Set<String>) = artistKey in keys || relatedArtists.any { it in keys }

/** Reconstruct the streak in event time, even if several writes arrived in one Room emission. */
internal fun avoidedWaveGroups(events: List<WaveFeedback>, now: Long, config: WaveRankingConfig): Set<String> {
    val streak = linkedMapOf<Long, WaveFeedback>()
    val choices = events.filterNot { it.isListeningFeedback() }
    for (event in (choices + dominantListenSignals(events)).sortedBy { it.atMs }) {
        if (now - event.atMs !in 0 until config.sessionHalfLifeMs) continue
        when (event.kind) {
            WaveEventKind.LIKE, WaveEventKind.LISTEN, WaveEventKind.FINISH -> streak.clear()
            WaveEventKind.EARLY_SKIP -> if (event.listenedMs?.let(config::earlySkip) == true)
                streak[event.recordingId] = event
            else -> Unit
        }
    }
    if (streak.size < config.directionSkipCount) return emptySet()
    return streak.values.toList().takeLast(config.directionSkipCount)
        .flatMap { it.groups + it.artistKey }.filterTo(linkedSetOf()) { it.isNotBlank() }
}

/** Room returns the latest window, newest first. Keep each event tied to its original group. */
internal class WaveInbox(private val restored: Boolean) {
    var events = emptyList<WaveFeedback>()
        private set
    private var initialized = false

    fun update(rows: List<WaveFeedbackRow>, groups: Map<Long, Set<String>>): List<WaveFeedback> {
        val old = events.associateBy { it.id }
        events = rows.asReversed().distinctBy { it.id }.mapNotNull { row ->
            val kind = WaveEventKind.entries.firstOrNull { it.name == row.kind } ?: return@mapNotNull null
            WaveFeedback(row.recordingId, row.artistKey, kind, row.atMs, row.listenedMs, row.id, row.sessionId,
                old[row.id]?.groups ?: groups[row.recordingId].orEmpty(),
                old[row.id]?.catalogTags ?: row.trackId?.let { waveCatalogTags(it, row.artistKey) }.orEmpty())
        }
        val replay = restored && !initialized
        initialized = true
        return if (replay) emptyList() else events.filter { it.id !in old }
    }
}

internal fun WaveFeedback.isWaveQueueAction() = when (kind) {
    WaveEventKind.LIKE, WaveEventKind.UNLIKE, WaveEventKind.EARLY_SKIP -> true
    else -> false
}

internal data class WaveTailSlot(val exposure: WaveExposure?, val fixed: Boolean)

/** A null result keeps the old playable tail intact. A null element is a protected occurrence. */
internal fun waveReplacement(
    ranking: WaveRanking, config: WaveRankingConfig, state: WaveSelection, slots: List<WaveTailSlot>,
    candidates: List<WaveCandidate>, now: Long, modeChanged: Boolean = false,
): List<WaveCandidate?>? {
    val first = slots.indexOfFirst { !it.fixed }
    if (first < 0) return null
    val fixed = slots.filter { it.fixed }.mapNotNull { it.exposure }
    val occupied = state.blocked + fixed.map { it.recordingId }
    val prefix = state.queued.toMutableList()
    val result = mutableListOf<WaveCandidate?>()
    val action = if (modeChanged) null else (state.feedback.lastOrNull { it.isWaveQueueAction() } ?: return null)
    val direction = action?.let { it.groups + it.artistKey }.orEmpty()
    val switch = !modeChanged && state.avoidAnchors.isNotEmpty()
    val like = !modeChanged && action?.kind == WaveEventKind.LIKE
    val skip = !modeChanged && action?.kind == WaveEventKind.EARLY_SKIP
    for ((index, slot) in slots.withIndex()) {
        if (slot.fixed) {
            slot.exposure?.let(prefix::add)
            result += null
            continue
        }
        val upcoming = slots.drop(index + 1).take(config.artistGap).filter { it.fixed }
            .mapNotNull { it.exposure?.artistKey }.toSet()
        val pool = candidates.filter { it.artistKey !in upcoming }
        val selection = state.copy(queued = prefix.toList(), blocked = occupied)
        fun best(rows: List<WaveCandidate>) =
            ranking.next(rows, selection, now, 1, allowFallback = false).firstOrNull()
                ?: if (modeChanged) ranking.next(rows, selection, now, 1, allowFallback = true).firstOrNull() else null
        val picked = if (index == first) {
            val old = slot.exposure
            val alternatives = pool.filter { it.recordingId != old?.recordingId }
            when {
                switch -> {
                    val other = alternatives.filterNot { it.matchesAny(state.avoidAnchors) }
                    best(other.filter { it.taste > 0.0 || it.favoriteArtist }) ?: best(other)
                }
                like -> best(alternatives.filter { it.matchesAny(direction) })
                skip -> {
                    if (old != null && old.artistKey !in direction && old.relatedArtists.none { it in direction }) return null
                    best(alternatives.filterNot { it.matchesAny(direction) })
                }
                else -> best(pool)
            }
        } else best(pool)
        if (picked == null) {
            if (modeChanged || index > first) {
                val existing = slot.exposure
                if (existing != null && prefix.any { it.recordingId == existing.recordingId }) {
                    val fallback = ranking.next(pool, selection, now, 1, allowFallback = true).firstOrNull()
                        ?: return null
                    prefix += fallback.exposure()
                    result += fallback
                    continue
                }
                existing?.let(prefix::add)
                result += null
                continue
            }
            return null
        }
        prefix += picked.exposure()
        result += picked
    }
    return result.takeIf { it.indices.any { i ->
        val row = it[i]
        row != null && row.recordingId != slots[i].exposure?.recordingId
    } }
}
