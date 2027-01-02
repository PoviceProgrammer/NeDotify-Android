package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
        startWhenReady: Boolean = false,
        startupSources: List<suspend () -> List<WaveCandidate>> = emptyList(),
    ): List<WaveCandidate> {
        if (limit <= 0) return emptyList()
        if (startWhenReady) {
            val primarySources = startupSources.ifEmpty { listOf(listenBrainz, deezer) }
            return start(cachedAndLocal, primarySources, reserve, selection, limit)
        }
        val effectiveConfig = config.adaptedFor(selection.settings.mode)
        val relaxFamiliarCooldown = selection.settings.mode == WaveMode.FAMILIAR
        val online = coroutineScope {
            val brainz = async { available(listenBrainz).orEmpty() }
            val related = async { available(deezer).orEmpty() }
            brainz.await() + related.await()
        }
        val checked = mutableSetOf<String>()
        val chosen = mutableListOf<WaveCandidate>()
        var remainingChecks = effectiveConfig.maximumRouteChecks
        val excluded = selection.blocked + selection.queued.map { it.recordingId }
        suspend fun attachRoutes(
            pool: List<WaveCandidate>,
            checks: Int,
            relaxCooldown: Boolean = false,
            relaxGaps: Boolean = false,
        ): List<WaveCandidate> {
            val current = now()
            val viable = pool.filter {
                !DeletedTracks.isDeleted(it.track.id) &&
                    it.recordingId !in excluded &&
                    selection.artistFrequencies[it.artistKey] != ArtistTasteFrequency.NEVER &&
                    selection.memory.allowed(it.recordingId, current, recycle = relaxCooldown || (relaxFamiliarCooldown && it.familiar))
            }
            val existing = viable.filter { candidate -> candidate.route?.validUntilMs?.let { it > current } == true }
            val resolved = mutableListOf<WaveCandidate>()
            val upcoming = selection.queued + chosen.map(WaveCandidate::exposure)
            // These recordings cannot leave the window within the remaining slots in this refill.
            val stableWindowSize = if (relaxGaps) 0 else (effectiveConfig.recordingWindow - (limit - chosen.size - 1)).coerceAtLeast(0)
            val recent = if (stableWindowSize == 0) emptySet() else (selection.history.takeLast(stableWindowSize) + upcoming)
                .takeLast(stableWindowSize).mapTo(mutableSetOf()) { it.recordingId }
            val fixedGap = if (relaxGaps) 0 else (effectiveConfig.artistGap - (limit - chosen.size - 1)).coerceAtLeast(0)
            val tooRecentArtists = if (fixedGap == 0) emptySet() else (selection.history + upcoming).takeLast(fixedGap)
                .mapTo(mutableSetOf()) { it.artistKey }
            val skipped = selection.feedback.filter { effectiveConfig.recentSkip(it, current) }.mapTo(mutableSetOf()) { it.recordingId }
            val reachable = viable.asSequence().filter { candidate ->
                candidate.route?.validUntilMs?.let { it > current } != true && candidate.track.id !in checked &&
                    candidate.recordingId !in recent && candidate.recordingId !in skipped && candidate.artistKey !in tooRecentArtists &&
                    upcoming.none { it.recordingId == candidate.recordingId }
            }
            val ordered = orderProbes(reachable, selection.history + upcoming, selection, allowAllSuitable = relaxGaps)
                .take(minOf(checks, remainingChecks).coerceAtLeast(0)).toList()
            for (group in ordered.chunked(3)) {
                checked += group.map { it.track.id }
                remainingChecks -= group.size
                resolved += coroutineScope {
                    group.map { candidate -> async {
                        available { confirm(candidate.track) }?.let { candidate.copy(route = it) }
                    } }.awaitAll().filterNotNull()
                }
                // Only a diverse set usable for the current pass suffices; several renditions of one artist or wrong-mode tracks are not a runway.
                val mode = selection.settings.mode
                fun countsForMode(candidate: WaveCandidate): Boolean = when {
                    relaxGaps -> true
                    !candidate.suitable(effectiveConfig) && !(relaxFamiliarCooldown && candidate.familiar) -> false
                    mode == WaveMode.NEW -> !candidate.familiar
                    mode == WaveMode.FAMILIAR -> candidate.familiar
                    mode == WaveMode.ENERGY || mode == WaveMode.CALM || mode == WaveMode.MOOD -> {
                        val signal = selection.trackSignals[candidate.track.id] ?: candidate.moodSignal
                            ?: WaveTrackSignals.analyze(candidate.track, selection.playlistNamesByTrack[candidate.track.id].orEmpty())
                        WaveTrackSignals.scoreForSettings(candidate, selection.settings, signal, effectiveConfig) > 0.05
                    }
                    else -> true
                }
                val distinctArtists = (existing + resolved).filter {
                    it.artistKey !in tooRecentArtists && it.recordingId !in recent && it.recordingId !in skipped && countsForMode(it)
                }.distinctBy { it.recordingId }.distinctBy { it.artistKey }.size
                if (distinctArtists >= limit - chosen.size) break
            }
            return existing + resolved
        }
        fun fill(pool: List<WaveCandidate>, allowFallback: Boolean = false) {
            val state = selection.copy(queued = selection.queued + chosen.map(WaveCandidate::exposure))
            chosen += ranking.next(mergeWaveEvidence(pool), state, now(), limit - chosen.size, allowFallback = allowFallback)
        }
        val sourceCandidates = mergeWaveEvidence(cachedAndLocal + online)
        val primary = attachRoutes(sourceCandidates, (effectiveConfig.maximumRouteChecks + 1) / 2)
        fill(primary)
        var allResolved = primary
        if (chosen.size < limit) {
            val reserveCandidates = available(reserve).orEmpty()
            val reserveBudget = if (sourceCandidates.any { it.track.id !in checked && it.route?.validUntilMs?.let { exp -> exp > now() } != true }) {
                (remainingChecks + 1) / 2
            } else {
                remainingChecks
            }
            val extra = attachRoutes(reserveCandidates, reserveBudget)
            allResolved = primary + extra
            fill(allResolved)
            if (chosen.size < limit && remainingChecks > 0) {
                val morePrimary = attachRoutes(sourceCandidates, remainingChecks)
                allResolved = allResolved + morePrimary
                fill(allResolved)
            }
            if (chosen.size < limit) {
                // Controlled fallback: allow relaxing waveUntil/artistGap/returnReason (still honoring hard exclusions).
                val combinedPool = mergeWaveEvidence(sourceCandidates + reserveCandidates)
                val fallbackResolved = attachRoutes(combinedPool, remainingChecks, relaxCooldown = true, relaxGaps = true)
                allResolved = allResolved + fallbackResolved
                fill(allResolved, allowFallback = true)
            }
        }
        val current = now()
        return chosen.filter { requireNotNull(it.route).validUntilMs > current }
    }

    private suspend fun start(
        cachedAndLocal: List<WaveCandidate>,
        primarySources: List<suspend () -> List<WaveCandidate>>,
        reserveSource: (suspend () -> List<WaveCandidate>)?,
        selection: WaveSelection,
        limit: Int,
    ): List<WaveCandidate> {
        val at = now()
        val effectiveConfig = config.adaptedFor(selection.settings.mode)
        val relaxFamiliarCooldown = selection.settings.mode == WaveMode.FAMILIAR
        val readyLock = Any()
        val ready = cachedAndLocal.filter {
            !DeletedTracks.isDeleted(it.track.id) &&
                it.route?.validUntilMs?.let { expiry -> expiry > at } == true
        }.toMutableList()
        fun snapshotReady(): List<WaveCandidate> = synchronized(readyLock) { ready.toList() }
        fun rank(allowFallback: Boolean = false) =
            ranking.next(mergeWaveEvidence(snapshotReady()), selection, now(), limit, allowFallback = allowFallback)
        fun matchesRequestedMode(chosen: List<WaveCandidate>): Boolean = when (selection.settings.mode) {
            WaveMode.FOR_YOU -> true
            WaveMode.FAMILIAR -> chosen.all { it.familiar }
            WaveMode.NEW -> chosen.none { it.familiar }
            WaveMode.ENERGY, WaveMode.CALM, WaveMode.MOOD -> chosen.all { candidate ->
                val signal = selection.trackSignals[candidate.track.id] ?: candidate.moodSignal
                    ?: WaveTrackSignals.analyze(candidate.track, selection.playlistNamesByTrack[candidate.track.id].orEmpty())
                WaveTrackSignals.scoreForSettings(candidate, selection.settings, signal, effectiveConfig) > 0.05
            }
        }
        val hasOnlineCatalogs = primarySources.isNotEmpty() || reserveSource != null
        val initial = rank()
        if (initial.size == limit && (!hasOnlineCatalogs || matchesRequestedMode(initial))) return initial

        val startDeadlineMs = (config.onlineStartTimeoutMs - 1_200L).coerceAtLeast(1_500L)
        val reserveDelayMs = minOf(2_500L, startDeadlineMs / 2)
        val modeGraceMs = 2_200L
        val strictSatisfied = AtomicBoolean(false)
        val modeGraceArmed = AtomicBoolean(initial.size >= limit)
        val modeGraceExpired = AtomicBoolean(false)
        val modeGraceTrigger = CompletableDeferred<Unit>().apply {
            if (initial.size >= limit) complete(Unit)
        }

        val recent = selection.history + selection.queued
        val blocked = selection.blocked + selection.queued.map(WaveExposure::recordingId) +
            recent.takeLast((effectiveConfig.recordingWindow - limit + 1).coerceAtLeast(0)).map(WaveExposure::recordingId) +
            selection.feedback.filter { effectiveConfig.recentSkip(it, at) }.map(WaveFeedback::recordingId)
        val artists = recent.takeLast((effectiveConfig.artistGap - limit + 1).coerceAtLeast(0)).mapTo(hashSetOf(), WaveExposure::artistKey)
        val checked = ConcurrentHashMap.newKeySet<String>()
        val totalBudget = effectiveConfig.maximumRouteChecks
        val remaining = AtomicInteger(totalBudget)
        val localBudgetCap = if (hasOnlineCatalogs) minOf(4, (totalBudget / 3).coerceAtLeast(2)) else totalBudget
        val localRemaining = AtomicInteger(localBudgetCap)
        val primaryOnlinePending = AtomicInteger(primarySources.size)
        val primaryOnlineDone = CompletableDeferred<Unit>().apply {
            if (primarySources.isEmpty()) complete(Unit)
        }
        val onlinePending = AtomicInteger(primarySources.size + if (reserveSource != null) 1 else 0)
        val onlineDone = CompletableDeferred<Unit>().apply {
            if (!hasOnlineCatalogs) complete(Unit)
        }
        val sourcesPending = AtomicInteger(1 + primarySources.size + if (reserveSource != null) 1 else 0)

        val strictResult = withTimeoutOrNull(startDeadlineMs) {
            channelFlow {
                val graceJob = launch {
                    modeGraceTrigger.await()
                    delay(modeGraceMs)
                    modeGraceExpired.set(true)
                    send(emptyList())
                }
                fun markSourceFinished(isPrimaryOnline: Boolean, isOnline: Boolean) {
                    if (isPrimaryOnline && primaryOnlinePending.decrementAndGet() <= 0) {
                        primaryOnlineDone.complete(Unit)
                    }
                    if (isOnline && onlinePending.decrementAndGet() <= 0) {
                        onlineDone.complete(Unit)
                    }
                    if (sourcesPending.decrementAndGet() <= 0) {
                        graceJob.cancel()
                    }
                }
                suspend fun runSource(isLocalSource: Boolean, load: suspend () -> List<WaveCandidate>) {
                    val pool = available(load).orEmpty().filter {
                        !DeletedTracks.isDeleted(it.track.id) &&
                            it.recordingId !in blocked &&
                            selection.artistFrequencies[it.artistKey] != ArtistTasteFrequency.NEVER &&
                            selection.memory.allowed(it.recordingId, at, recycle = relaxFamiliarCooldown && it.familiar) &&
                            it.artistKey !in artists
                    }
                    val current = now()
                    val (playable, unresolved) = pool.partition { it.route?.validUntilMs?.let { expiry -> expiry > current } == true }
                    if (!isLocalSource && playable.isNotEmpty()) send(playable)
                    val ordered = orderProbes(unresolved.asSequence(), recent, selection).toList()
                    val deferredLocal = mutableListOf<WaveCandidate>()
                    for (group in ordered.chunked(3)) {
                        if (remaining.get() <= 0) break
                        if (isLocalSource && hasOnlineCatalogs && localRemaining.get() <= 0) {
                            deferredLocal += group
                            continue
                        }
                        coroutineScope {
                            for (candidate in group) launch {
                                if (isLocalSource && hasOnlineCatalogs) {
                                    if (localRemaining.getAndDecrement() <= 0) {
                                        synchronized(deferredLocal) { deferredLocal += candidate }
                                        return@launch
                                    }
                                }
                                if (checked.add(candidate.track.id) && remaining.getAndDecrement() > 0) {
                                    available { confirm(candidate.track) }?.let { send(listOf(candidate.copy(route = it))) }
                                }
                            }
                        }
                    }
                    // If all online catalogs finish (or stall briefly) without filling the startup slots, spend remaining probes on deferred local tracks.
                    if (isLocalSource && hasOnlineCatalogs && deferredLocal.isNotEmpty()) {
                        withTimeoutOrNull(1_500L) { onlineDone.await() }
                        for (group in deferredLocal.chunked(3)) {
                            if (remaining.get() <= 0) break
                            coroutineScope {
                                for (candidate in group) launch {
                                    if (checked.add(candidate.track.id) && remaining.getAndDecrement() > 0) {
                                        available { confirm(candidate.track) }?.let { send(listOf(candidate.copy(route = it))) }
                                    }
                                }
                            }
                        }
                    }
                }
                launch {
                    try {
                        runSource(isLocalSource = true) { cachedAndLocal }
                    } finally {
                        markSourceFinished(isPrimaryOnline = false, isOnline = false)
                    }
                }
                for (load in primarySources) launch {
                    try {
                        runSource(isLocalSource = false, load = load)
                    } finally {
                        markSourceFinished(isPrimaryOnline = true, isOnline = true)
                    }
                }
                if (reserveSource != null) launch {
                    try {
                        withTimeoutOrNull(reserveDelayMs) { primaryOnlineDone.await() }
                        if (!strictSatisfied.get()) {
                            runSource(isLocalSource = false, load = reserveSource)
                        }
                    } finally {
                        markSourceFinished(isPrimaryOnline = false, isOnline = true)
                    }
                }
            }.map { additions ->
                if (additions.isNotEmpty()) {
                    synchronized(readyLock) { ready += additions }
                }
                val chosen = rank()
                if (chosen.size >= limit && !modeGraceArmed.getAndSet(true)) {
                    modeGraceTrigger.complete(Unit)
                }
                if (chosen.size == limit && (!hasOnlineCatalogs || matchesRequestedMode(chosen))) {
                    strictSatisfied.set(true)
                }
                chosen
            }.firstOrNull { chosen ->
                chosen.size == limit && (!hasOnlineCatalogs || matchesRequestedMode(chosen) || modeGraceExpired.get())
            }
        }
        return strictResult?.takeIf { it.size == limit } ?: rank().takeIf { it.size == limit } ?: rank(allowFallback = true)
    }

    private fun orderProbes(
        pool: Sequence<WaveCandidate>,
        ordered: List<WaveExposure>,
        selection: WaveSelection = WaveSelection(),
        allowAllSuitable: Boolean = false,
    ): Sequence<WaveCandidate> {
        val at = now()
        val effectiveConfig = selection.adaptShares(config.adaptedFor(selection.settings.mode), selection.feedback, at)
        val priority = wavePriorities(ordered, effectiveConfig)
        val genreScore = selection.genreScorer(effectiveConfig, waveSignals(selection.feedback, at, effectiveConfig))
        val byArtist = pool.filter { allowAllSuitable || it.suitable(effectiveConfig) || (selection.settings.mode == WaveMode.FAMILIAR && it.familiar) }
            .sortedWith(compareBy<WaveCandidate> { priority.indexOf(it.category) }.thenByDescending {
                val modeBias = if (selection.settings.mode == WaveMode.FOR_YOU) 0.0 else {
                    val signal = selection.trackSignals[it.track.id]
                        ?: WaveTrackSignals.analyze(it.track, selection.playlistNamesByTrack[it.track.id].orEmpty())
                    WaveTrackSignals.scoreForSettings(it, selection.settings, signal, effectiveConfig)
                }
                effectiveConfig.tasteWeight * it.taste + effectiveConfig.affinityWeight * it.affinity + modeBias + genreScore(it) -
                    selection.memory.fatiguePenalty(it.recordingId, at, effectiveConfig)
        }.thenBy { it.recordingId }).distinctBy { it.track.id }.groupBy(WaveCandidate::artistKey).values.map { it.iterator() }
        // Interleave categories and artists so a large single catalog cannot spend every audio probe.
        return generateSequence<List<WaveCandidate>> {
            val round = byArtist.mapNotNull { if (it.hasNext()) it.next() else null }
            if (round.isEmpty()) null else {
                val buckets = round.groupBy { it.category }.mapValues { it.value.iterator() }
                buildList<WaveCandidate> {
                    while (size < round.size) for (category in priority) {
                        val iterator = buckets[category] ?: continue
                        if (iterator.hasNext()) add(iterator.next())
                    }
                }
            }
        }.flatten()
    }

    private suspend fun <T> available(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
