package ru.nedotify.app.data

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.pow
import kotlin.random.Random

internal data class WaveRankingConfig(
    val tasteWeight: Double = 0.40,
    val genreWeight: Double = 0.08,
    val sessionGenreWeight: Double = 0.05,
    val genreMinimumRecordings: Int = 2,
    val sessionWeight: Double = 0.30,
    val affinityWeight: Double = 0.30,
    val readinessWeight: Double = 0.20,
    val readyValue: Double = 1.0,
    val verifiedValue: Double = 0.45,
    val mmrRelevance: Double = 0.75,
    val transitionWeight: Double = 0.12,
    val transitionBpmRange: Double = 32.0,
    val unknownModePenalty: Double = 0.04,
    val moodCatalogLimit: Int = 10,
    val timeOfDayWeight: Double = 0.0,
    val timeOfDayZone: ZoneId = ZoneId.systemDefault(),
    val morningStartHour: Int = 6,
    val dayStartHour: Int = 12,
    val eveningStartHour: Int = 18,
    val nightStartHour: Int = 23,
    val preferredArtistGap: Int = 6,
    val maximumDeficit: Double = 1.5,
    val shareWindow: Int = 12,
    val minimumShareSignals: Int = 3,
    val maximumShareShift: Double = 0.10,
    val experimentMinimum: Double = 0.40,
    val shares: Map<WaveCategory, Double> = mapOf(
        WaveCategory.DIRECT to .40, WaveCategory.FAVORITE to .25, WaveCategory.FAMILIAR to .20,
        WaveCategory.INDIRECT to .10, WaveCategory.EXPERIMENT to .05),
    val tieJitter: Double = .004,
    val reactionDelayMs: Long = 220,
    val directionSkipCount: Int = 3,
    val sessionHalfLifeMs: Long = 20 * 60_000L,
    val minimumEarlySkipMs: Long = 1_000,
    val maximumEarlySkipMs: Long = 12_000,
    val memoryMs: Long = 90 * 86_400_000L,
    val showCooldownMs: Long = 30 * 60_000L,
    val showPenalty: Double = 0.28,
    val fatigueWeight: Double = 0.08,
    val fatigueFreePlays: Int = 2,
    val fatigueHalfLifeMs: Long = 7 * 86_400_000L,
    val listenCooldownMs: Long = 72 * 3_600_000L,
    val repeatSkipMs: Long = 30 * 86_400_000L,
    val repeatSkipCount: Int = 3,
    val skipCooldownMs: Long = 24 * 60 * 60_000L,
    val artistGap: Int = 3,
    val recordingWindow: Int = 100,
    val likeSignal: Double = 0.85,
    val listenSignal: Double = 0.18,
    val finishSignal: Double = 0.3,
    val skipSignal: Double = -0.35,
    val favoritePoints: Double = 10.0,
    val replayPoints: Double = 8.0,
    val playlistPoints: Double = 6.0,
    val finishPoints: Double = 4.0,
    val listenPoints: Double = 2.0,
    val skipPoints: Double = -4.0,
    val softSkipPoints: Double = -1.5,
    val tasteHalfLifeMs: Long = 30 * 86_400_000L,
    val anchorLimit: Int = 8,
    val finishRatio: Double = 0.9,
    val seedAffinity: Double = 1.0,
    val listenBrainzAffinity: Double = 0.85,
    val deezerAffinity: Double = 0.8,
    val historyAffinity: Double = 0.55,
    val youtubeAffinity: Double = 0.50,
    val secondHopAffinity: Double = 0.45,
    val maximumRouteChecks: Int = 12,
    val startTimeoutMs: Long = 4_500,
    val onlineStartTimeoutMs: Long = 8_500,
) {
    init {
        require(sessionHalfLifeMs > 0 && skipCooldownMs >= 0)
        require(genreWeight in 0.0..0.10 && genreMinimumRecordings > 0)
        require(sessionGenreWeight in 0.0..0.10)
        require(fatigueWeight in 0.0..0.15 && fatigueFreePlays >= 0 && fatigueHalfLifeMs > 0)
        require(minimumEarlySkipMs >= 0 && maximumEarlySkipMs > minimumEarlySkipMs)
        require(softSkipPoints.isFinite() && softSkipPoints > skipPoints && softSkipPoints <= 0.0)
        require(artistGap >= 0 && recordingWindow >= artistGap)
        require(maximumRouteChecks >= 0)
        require(mmrRelevance in 0.0..1.0 && tieJitter >= 0)
        require(transitionWeight in 0.0..0.15)
        require(transitionBpmRange.isFinite() && transitionBpmRange > 0.0)
        require(unknownModePenalty in 0.0..0.15)
        require(moodCatalogLimit in 1..10)
        require(timeOfDayWeight in 0.0..0.10)
        require(morningStartHour in 0 until dayStartHour && dayStartHour < eveningStartHour &&
            eveningStartHour < nightStartHour && nightStartHour <= 23)
        require(minimumShareSignals in 1..shareWindow)
        require(maximumShareShift in 0.0..0.10)
        require(shares.values.all { it in 0.0..1.0 })
        require(shares.keys.containsAll(WaveCategory.entries) && kotlin.math.abs(shares.values.sum() - 1) < 1e-6)
    }

    fun dayPart(atMs: Long): WaveDayPart = when (Instant.ofEpochMilli(atMs).atZone(timeOfDayZone).hour) {
        in morningStartHour until dayStartHour -> WaveDayPart.MORNING
        in dayStartHour until eveningStartHour -> WaveDayPart.DAY
        in eveningStartHour until nightStartHour -> WaveDayPart.EVENING
        else -> WaveDayPart.NIGHT
    }

    fun earlySkip(listenedMs: Long) = listenedMs in minimumEarlySkipMs until maximumEarlySkipMs

    fun recentSkip(event: WaveFeedback, nowMs: Long) = event.kind == WaveEventKind.EARLY_SKIP &&
        event.atMs in 0..nowMs && nowMs - event.atMs < skipCooldownMs &&
        (event.listenedMs?.let(::earlySkip) == true)

    fun adaptedFor(mode: WaveMode): WaveRankingConfig = when (mode) {
        WaveMode.FOR_YOU -> this
        WaveMode.NEW -> copy(
            shares = mapOf(
                WaveCategory.DIRECT to 0.45,
                WaveCategory.FAVORITE to 0.25,
                WaveCategory.FAMILIAR to 0.0,
                WaveCategory.INDIRECT to 0.18,
                WaveCategory.EXPERIMENT to 0.12,
            ),
            experimentMinimum = minOf(experimentMinimum, 0.25),
        )
        WaveMode.FAMILIAR -> copy(
            shares = mapOf(
                WaveCategory.FAMILIAR to 0.65,
                WaveCategory.FAVORITE to 0.20,
                WaveCategory.DIRECT to 0.10,
                WaveCategory.INDIRECT to 0.03,
                WaveCategory.EXPERIMENT to 0.02,
            ),
            tasteWeight = 0.55,
            affinityWeight = 0.15,
        )
        WaveMode.MOOD -> copy(
            shares = mapOf(
                WaveCategory.DIRECT to 0.35,
                WaveCategory.FAVORITE to 0.25,
                WaveCategory.FAMILIAR to 0.15,
                WaveCategory.INDIRECT to 0.15,
                WaveCategory.EXPERIMENT to 0.10,
            ),
            experimentMinimum = minOf(experimentMinimum, 0.30),
        )
        WaveMode.ENERGY -> copy(
            shares = mapOf(
                WaveCategory.DIRECT to 0.35,
                WaveCategory.FAVORITE to 0.25,
                WaveCategory.FAMILIAR to 0.20,
                WaveCategory.INDIRECT to 0.12,
                WaveCategory.EXPERIMENT to 0.08,
            ),
            experimentMinimum = minOf(experimentMinimum, 0.30),
        )
        WaveMode.CALM -> copy(
            shares = mapOf(
                WaveCategory.DIRECT to 0.35,
                WaveCategory.FAVORITE to 0.25,
                WaveCategory.FAMILIAR to 0.20,
                WaveCategory.INDIRECT to 0.12,
                WaveCategory.EXPERIMENT to 0.08,
            ),
            experimentMinimum = minOf(experimentMinimum, 0.30),
        )
    }

    companion object {
        fun forMode(mode: WaveMode): WaveRankingConfig = WaveRankingConfig().adaptedFor(mode)
    }

}

/** Route evidence is supplied by the playback resolver or an existing verified offline asset. */
internal data class WavePlaybackRoute(
    val source: String,
    val validUntilMs: Long,
    val ready: Boolean,
    val stream: ResolvedStream? = null,
    val cacheKey: String? = null,
)

internal enum class WaveCategory(val label: String) {
    DIRECT("Похожие исполнители"), FAVORITE("Новое у любимого исполнителя"),
    FAMILIAR("Возвращение любимой записи"), INDIRECT("Открытие через соседей"), EXPERIMENT("Свободное открытие")
}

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
    val familiar: Boolean = false,
    val favoriteArtist: Boolean = false,
    val returnReason: String? = null,
    val indirect: Boolean = false,
    val anchor: String? = null,
    val moodSignal: TrackMoodSignal? = null,
) {
    val category: WaveCategory get() = when {
        familiar -> WaveCategory.FAMILIAR
        favoriteArtist -> WaveCategory.FAVORITE
        indirect -> WaveCategory.INDIRECT
        relatedArtists.isNotEmpty() -> WaveCategory.DIRECT
        else -> WaveCategory.EXPERIMENT
    }

    fun suitable(config: WaveRankingConfig): Boolean = when (category) {
        WaveCategory.FAMILIAR -> !returnReason.isNullOrBlank()
        WaveCategory.EXPERIMENT -> track.title.isNotBlank() && artistKey.isNotBlank() &&
            maxOf(taste, affinity, if (route?.ready == true) config.readyValue else config.verifiedValue) >= config.experimentMinimum
        else -> true
    }

    fun exposure() = WaveExposure(recordingId, artistKey, relatedArtists, category, moodSignal?.bpm, moodSignal?.energy)
}

internal data class WaveExplanation(
    val taste: Double,
    val session: Double,
    val similarity: Double,
    val readiness: Double,
    val diversityPenalty: Double,
    val explored: Boolean,
    val reserve: Boolean = false,
    val exposurePenalty: Double = 0.0,
    val fallback: WaveCategory? = null,
    val fallbackReason: String? = null,
    val transitionPenalty: Double = 0.0,
    val genreBonus: Double = 0.0,
    val fatiguePenalty: Double = 0.0,
)

internal data class WaveExposure(val recordingId: Long, val artistKey: String, val relatedArtists: Set<String> = emptySet(),
    val category: WaveCategory? = null, val bpm: Double? = null, val energy: Double? = null)

private fun transitionPenalty(previous: WaveExposure?, next: TrackMoodSignal, config: WaveRankingConfig): Double {
    if (previous == null || config.transitionWeight == 0.0) return 0.0
    val energyDelta = if (previous.energy != null && next.energy != null) abs(previous.energy - next.energy) else null
    val from = previous.bpm
    val to = next.bpm
    val distance = if (from != null && to != null) {
        val direct = abs(from - to)
        val folded = minOf(abs(from - 2 * to), abs(from - to / 2))
        val tempo = (minOf(direct, folded) / config.transitionBpmRange).coerceAtMost(1.0)
        // Energy itself includes raw BPM. Don't penalize a half/double-time interpretation twice.
        if (folded < direct || energyDelta == null) tempo else maxOf(tempo, energyDelta)
    } else energyDelta ?: return 0.0
    return config.transitionWeight * distance.coerceIn(0.0, 1.0)
}

internal data class WaveFeedback(
    val recordingId: Long,
    val artistKey: String,
    val kind: WaveEventKind,
    val atMs: Long,
    val listenedMs: Long? = null,
    val id: String = "",
    val sessionId: String? = null,
    val groups: Set<String> = emptySet(),
    val catalogTags: Set<String> = emptySet(),
)

data class WaveFeedbackRow(val recordingId: Long, val artistKey: String, val kind: String, val atMs: Long,
    val listenedMs: Long?, val id: String, val sessionId: String?, val trackId: String? = null)

internal data class WaveSelection(
    val history: List<WaveExposure> = emptyList(),
    val queued: List<WaveExposure> = emptyList(),
    val blocked: Set<Long> = emptySet(),
    val feedback: List<WaveFeedback> = emptyList(),
    val memory: WaveMemory = WaveMemory(),
    /** Anchors the current session asked to leave after three consecutive early skips. */
    val avoidAnchors: Set<String> = emptySet(),
    /** Artist frequency preferences chosen by the user in «Твой звук». */
    val artistFrequencies: Map<String, ArtistTasteFrequency> = emptyMap(),
    val settings: WaveSettings = WaveSettings(),
    val trackSignals: Map<String, TrackMoodSignal> = emptyMap(),
    val playlistNamesByTrack: Map<String, List<String>> = emptyMap(),
    val timePreferences: Map<WaveDayPart, WaveTimePreference> = emptyMap(),
    val genrePreferences: Map<String, Double> = emptyMap(),
)

/** Match only catalog terms. Mood signals also contain title and playlist cues. */
internal fun WaveSelection.genreScorer(config: WaveRankingConfig, session: WaveSignals): (WaveCandidate) -> Double {
    if (settings.mode != WaveMode.FOR_YOU && settings.mode != WaveMode.NEW) return { 0.0 }
    if ((config.genreWeight == 0.0 || genrePreferences.isEmpty()) &&
        (config.sessionGenreWeight == 0.0 || session.genreWeights.isEmpty())) return { 0.0 }
    val scores = mutableMapOf<String, Double>()
    return { candidate ->
        scores.getOrPut(candidate.track.id) {
            // Use one match per direction so a long tag list cannot stack bonuses.
            var stable = 0.0
            var positive = 0.0
            var negative = 0.0
            for (tag in candidate.track.waveCatalogTags()) {
                stable = maxOf(stable, genrePreferences[tag] ?: 0.0)
                val recent = session.genreWeights[tag] ?: continue
                positive = maxOf(positive, recent)
                negative = minOf(negative, recent)
            }
            config.genreWeight * stable.coerceAtMost(1.0) + config.sessionGenreWeight * (positive + negative)
        }
    }
}

/** Commits an already ranked selection against the live timeline without drawing exploration again. */
internal fun eligibleWaveChoice(rows: List<WaveCandidate>, selection: WaveSelection, now: Long, count: Int,
    config: WaveRankingConfig): List<WaveCandidate> {
    if (count <= 0) return emptyList()
    val mode = selection.settings.mode
    val effectiveConfig = config.adaptedFor(mode)
    val recent = (selection.history + selection.queued).toMutableList()
    val skipped = selection.feedback.filter { effectiveConfig.recentSkip(it, now) }.mapTo(mutableSetOf()) { it.recordingId }
    val excluded = selection.blocked + selection.queued.map { it.recordingId } + skipped
    fun hardAdmits(row: WaveCandidate, relaxCooldown: Boolean): Boolean =
        !DeletedTracks.isDeleted(row.track.id) &&
            row.track.title.isNotBlank() &&
            selection.memory.allowed(row.recordingId, now, recycle = relaxCooldown) &&
            row.recordingId !in excluded &&
            row.route?.let { it.source.isNotBlank() && it.validUntilMs > now } == true &&
            selection.artistFrequencies[row.artistKey] != ArtistTasteFrequency.NEVER

    fun strictAdmits(row: WaveCandidate, relaxCooldown: Boolean): Boolean {
        val suitable = row.suitable(effectiveConfig) || (mode == WaveMode.FAMILIAR && row.familiar)
        return suitable &&
            hardAdmits(row, relaxCooldown) &&
            recent.takeLast(effectiveConfig.recordingWindow).none { it.recordingId == row.recordingId } &&
            recent.takeLast(effectiveConfig.artistGap).none { it.artistKey == row.artistKey }
    }

    val strictPool = rows.filter { strictAdmits(it, relaxCooldown = false) }
    val pool = if (mode == WaveMode.FAMILIAR && strictPool.count { it.familiar } < count) {
        rows.filter { strictAdmits(it, relaxCooldown = it.familiar) }
    } else strictPool
    val orderedPool = if (mode == WaveMode.NEW) {
        val unheard = pool.filterNot { it.familiar }
        if (unheard.size >= count) unheard else unheard + pool.filter { it.familiar }
    } else pool

    val result = mutableListOf<WaveCandidate>()
    val chosenIds = mutableSetOf<Long>()
    for (row in orderedPool) {
        if (result.size >= count) break
        if (row.recordingId in chosenIds) continue
        if (recent.takeLast(effectiveConfig.recordingWindow).any { it.recordingId == row.recordingId } ||
            recent.takeLast(effectiveConfig.artistGap).any { it.artistKey == row.artistKey }) continue
        result += row
        chosenIds += row.recordingId
        recent += row.exposure()
    }
    // Preserve tracks already admitted through controlled tiered fallback (never bypassing hard exclusions).
    if (result.size < count) {
        for (row in rows) {
            if (result.size >= count) break
            if (row.explanation?.reserve != true || row.recordingId in chosenIds) continue
            if (!hardAdmits(row, relaxCooldown = true)) continue
            if (recent.lastOrNull()?.recordingId == row.recordingId) continue
            result += row
            chosenIds += row.recordingId
            recent += row.exposure()
        }
    }
    return result
}

/** Only played Wave occurrences tell us whether the recording was new when it was offered. */
internal fun WaveSelection.adaptShares(
    config: WaveRankingConfig, feedback: List<WaveFeedback>, now: Long,
): WaveRankingConfig {
    if (settings.mode != WaveMode.FOR_YOU || feedback.isEmpty() || config.maximumShareShift == 0.0) return config
    val recent = history.takeLast(config.shareWindow).associateBy { it.recordingId }
    val events = feedback.filter { event ->
        val category = recent[event.recordingId]?.category
        category != null && category != WaveCategory.FAMILIAR && event.atMs in 0..now
    }.distinctBy { it.id.ifBlank { it.toString() } }.sortedBy { it.atMs }
    // A finish and a like on the same discovery count once. An unlike only cancels the like.
    val votes = events.groupBy { it.recordingId }.values.mapNotNull { group ->
        val like = group.lastOrNull { it.kind == WaveEventKind.LIKE || it.kind == WaveEventKind.UNLIKE }
            ?.takeIf { it.kind == WaveEventKind.LIKE }
        val listen = dominantListenSignals(group).lastOrNull {
            it.kind == WaveEventKind.FINISH ||
                (it.kind == WaveEventKind.EARLY_SKIP && it.listenedMs?.let(config::earlySkip) == true)
        }
        val action = listOfNotNull(like, listen).maxByOrNull { it.atMs } ?: return@mapNotNull null
        val decay = 0.5.pow((now - action.atMs).toDouble() / config.sessionHalfLifeMs)
        if (action.kind == WaveEventKind.EARLY_SKIP) -decay else decay
    }
    if (votes.size < config.minimumShareSignals) return config
    val balance = votes.average()
    if (balance == 0.0) return config
    val familiar = setOf(WaveCategory.FAMILIAR, WaveCategory.FAVORITE)
    val donors = if (balance < 0) setOf(WaveCategory.EXPERIMENT, WaveCategory.INDIRECT) else familiar
    val recipients = if (balance < 0) familiar else setOf(WaveCategory.DIRECT, WaveCategory.INDIRECT)
    val available = donors.sumOf { config.shares.getValue(it) }
    if (available == 0.0) return config
    val shift = minOf(available, config.maximumShareShift * abs(balance))
    return config.copy(shares = config.shares.mapValues { (category, share) ->
        when (category) {
            in donors -> share * (1.0 - shift / available)
            in recipients -> share + shift / recipients.size
            else -> share
        }
    })
}

/** Rebuild the deficit from committed occurrences, never from speculative batches. */
internal fun wavePriorities(ordered: List<WaveExposure>, config: WaveRankingConfig): List<WaveCategory> {
    val positions = ordered.mapNotNull { it.category }
    val counts = positions.groupingBy { it }.eachCount()
    return config.shares.keys.sortedByDescending { category ->
        ((positions.size + 1) * config.shares.getValue(category) - (counts[category] ?: 0))
            .coerceAtMost(config.maximumDeficit)
    }
}

/** Deterministic with a session RNG. History and queued items are ordered oldest first. */
internal class WaveRanking(private val config: WaveRankingConfig, private val random: Random) {
    fun next(
        candidates: List<WaveCandidate>,
        selection: WaveSelection,
        nowMs: Long,
        limit: Int,
        allowFallback: Boolean = false,
    ): List<WaveCandidate> {
        if (limit <= 0) return emptyList()
        val mode = selection.settings.mode
        val effectiveConfig = selection.adaptShares(config.adaptedFor(mode), selection.feedback, nowMs)
        val ordered = (selection.history.takeLast(effectiveConfig.recordingWindow) + selection.queued).toMutableList()
        val alreadyQueued = selection.queued.mapTo(mutableSetOf()) { it.recordingId }
        val pastFeedback = selection.feedback.filter { it.atMs in 0..nowMs }
        val skipped = pastFeedback.filter { effectiveConfig.recentSkip(it, nowMs) }.mapTo(mutableSetOf()) { it.recordingId }
        fun hardEligible(candidate: WaveCandidate, relaxCooldown: Boolean): Boolean =
            !DeletedTracks.isDeleted(candidate.track.id) &&
                candidate.track.title.isNotBlank() &&
                candidate.route?.let { it.source.isNotBlank() && it.validUntilMs > nowMs } == true &&
                selection.memory.allowed(candidate.recordingId, nowMs, recycle = relaxCooldown) &&
                candidate.recordingId !in selection.blocked &&
                candidate.recordingId !in skipped &&
                candidate.recordingId !in alreadyQueued &&
                selection.artistFrequencies[candidate.artistKey] != ArtistTasteFrequency.NEVER

        fun baseEligible(relaxFamiliarCooldown: Boolean) = candidates.filter { candidate ->
            val suitable = candidate.suitable(effectiveConfig) || (mode == WaveMode.FAMILIAR && candidate.familiar)
            suitable && hardEligible(candidate, relaxCooldown = relaxFamiliarCooldown && candidate.familiar)
        }
        val strictEligible = baseEligible(relaxFamiliarCooldown = false)
        val eligible = if (mode == WaveMode.FAMILIAR && strictEligible.count { it.familiar } < limit) {
            baseEligible(relaxFamiliarCooldown = true)
        } else strictEligible
        val session = waveSignals(pastFeedback, nowMs, effectiveConfig)
        val genreScore = selection.genreScorer(effectiveConfig, session)
        val context = if (effectiveConfig.timeOfDayWeight > 0.0)
            selection.timePreferences[effectiveConfig.dayPart(nowMs)] else null
        val timeMatches = mutableMapOf<String, Boolean>()
        val result = mutableListOf<WaveCandidate>()
        val analyzed = mutableMapOf<String, TrackMoodSignal>()
        fun signalFor(candidate: WaveCandidate) = selection.trackSignals[candidate.track.id] ?: candidate.moodSignal
            ?: analyzed.getOrPut(candidate.track.id) {
                WaveTrackSignals.analyze(candidate.track, selection.playlistNamesByTrack[candidate.track.id].orEmpty())
            }

        fun scoreCandidate(
            candidate: WaveCandidate,
            recent: List<WaveExposure>,
            category: WaveCategory,
            priorityFirst: WaveCategory,
            reserve: Boolean = false,
            fallbackReason: String? = null,
        ): Pair<WaveCandidate, Double> {
            val readiness = if (requireNotNull(candidate.route).ready) effectiveConfig.readyValue else effectiveConfig.verifiedValue
            val similarity = recent.maxOfOrNull { exposure -> similarity(candidate, exposure) } ?: 0.0
            val signal = signalFor(candidate)
            val why = WaveExplanation(
                effectiveConfig.tasteWeight * candidate.taste,
                effectiveConfig.sessionWeight * session.score(candidate),
                effectiveConfig.affinityWeight * candidate.affinity,
                if (ordered.size < 2) effectiveConfig.readinessWeight * readiness else 0.0,
                (1 - effectiveConfig.mmrRelevance) * similarity,
                category == WaveCategory.EXPERIMENT,
                reserve = reserve,
                exposurePenalty = selection.memory.penalty(candidate.recordingId, nowMs, effectiveConfig),
                fallback = priorityFirst.takeIf { it != category },
                fallbackReason = fallbackReason,
                transitionPenalty = transitionPenalty(ordered.lastOrNull(), signal, effectiveConfig),
                genreBonus = genreScore(candidate),
                fatiguePenalty = selection.memory.fatiguePenalty(candidate.recordingId, nowMs, effectiveConfig),
            )
            val preferenceBias = when (selection.artistFrequencies[candidate.artistKey]) {
                ArtistTasteFrequency.MORE -> 0.22
                ArtistTasteFrequency.LESS -> -0.35
                else -> 0.0
            }
            val modeBias = WaveTrackSignals.scoreForSettings(candidate, selection.settings, signal, effectiveConfig)
            val timeBonus = if (context != null && timeMatches.getOrPut(candidate.track.id) {
                    candidate.artistKey in context.artists || candidate.track.waveCatalogTags().any { it in context.tags }
                }) effectiveConfig.timeOfDayWeight else 0.0
            val score = effectiveConfig.mmrRelevance *
                (why.taste + why.session + why.similarity + why.readiness) + preferenceBias + modeBias + timeBonus -
                why.diversityPenalty - why.exposurePenalty - why.transitionPenalty + why.genreBonus - why.fatiguePenalty +
                random.nextDouble() * effectiveConfig.tieJitter
            return candidate.copy(explanation = why, moodSignal = signal) to score
        }

        // Strict primary selection pass (preserves exact category quotas, recording window, and artist gap).
        while (result.size < limit && eligible.isNotEmpty()) {
            val recent = ordered.takeLast(effectiveConfig.recordingWindow)
            val gapArtists = ordered.takeLast(effectiveConfig.artistGap).mapTo(mutableSetOf()) { it.artistKey }
            val recentIds = recent.mapTo(mutableSetOf()) { it.recordingId }
            val available = eligible.filter {
                it.recordingId !in alreadyQueued && it.recordingId !in recentIds && it.artistKey !in gapArtists
            }
            if (available.isEmpty()) break
            val remaining = if (selection.avoidAnchors.isEmpty()) available else
                available.filterNot { it.matchesAny(selection.avoidAnchors) }.ifEmpty { available }
            val preferredGap = ordered.takeLast(effectiveConfig.preferredArtistGap).mapTo(hashSetOf()) { it.artistKey }
            val balanced = when (mode) {
                WaveMode.NEW -> remaining.filterNot { it.familiar }.ifEmpty { remaining }
                WaveMode.FAMILIAR -> {
                    val familiarOnly = remaining.filter { it.familiar }
                    if (familiarOnly.isNotEmpty() &&
                        ordered.count { it.category == WaveCategory.FAMILIAR } + 0.5 <=
                        effectiveConfig.shares.getValue(WaveCategory.FAMILIAR) * (ordered.size + 1)
                    ) familiarOnly else remaining
                }
                else -> {
                    val familiarTarget = effectiveConfig.shares.getValue(WaveCategory.FAMILIAR) * (ordered.size + 1)
                    val familiarDue = ordered.count { it.category == WaveCategory.FAMILIAR } + .5 <= familiarTarget
                    if (!familiarDue || ordered.lastOrNull()?.category == WaveCategory.FAMILIAR || ordered.isEmpty())
                        remaining.filterNot { it.familiar }.ifEmpty { remaining } else remaining
                }
            }
            val options = balanced.filter { it.artistKey !in preferredGap }.ifEmpty { balanced }
            val priority = wavePriorities(ordered, effectiveConfig)
            val category = priority.first { desired -> options.any { it.category == desired } }
            val ranked = options.filter { it.category == category }.map { candidate ->
                scoreCandidate(candidate, recent, category, priority.first())
            }
            val next = ranked.maxWithOrNull(compareBy<Pair<WaveCandidate, Double>> { it.second }
                .thenByDescending { it.first.recordingId }.thenByDescending { it.first.track.id })?.first ?: break
            result += next
            alreadyQueued += next.recordingId
            ordered += next.exposure()
        }

        if (!allowFallback || result.size >= limit) return result

        // Controlled tiered fallback: never bypasses blocked, NEVER artists, recent early skips, or queue uniqueness.
        while (result.size < limit) {
            val recent = ordered.takeLast(effectiveConfig.recordingWindow)
            val recentIds = recent.mapTo(mutableSetOf()) { it.recordingId }
            val lastArtist = ordered.lastOrNull()?.artistKey
            val lastRecording = ordered.lastOrNull()?.recordingId
            val priorityFirst = wavePriorities(ordered, effectiveConfig).first()

            fun pickFrom(pool: List<WaveCandidate>, reason: String): WaveCandidate? {
                if (pool.isEmpty()) return null
                val modePreferred = when (mode) {
                    WaveMode.NEW -> pool.filterNot { it.familiar }.ifEmpty { pool }
                    WaveMode.FAMILIAR -> pool.filter { it.familiar }.ifEmpty { pool }
                    else -> pool
                }
                val nonAdjacentArtist = if (lastArtist.isNullOrBlank()) modePreferred
                else modePreferred.filter { it.artistKey != lastArtist }.ifEmpty { modePreferred }
                val ranked = nonAdjacentArtist.map { candidate ->
                    scoreCandidate(candidate, recent, candidate.category, priorityFirst, reserve = true, fallbackReason = reason)
                }
                return ranked.maxWithOrNull(
                    compareBy<Pair<WaveCandidate, Double>> { it.second }
                        .thenBy { selection.memory.records[it.first.recordingId]?.heard ?: it.first.lastPlayed }
                        .thenByDescending { it.first.recordingId }
                        .thenByDescending { it.first.track.id },
                )?.first
            }

            // Tier 1: relax artistGap (keep suitable, recordingWindow, and strict listen cooldown).
            val tier1 = eligible.filter { it.recordingId !in alreadyQueued && it.recordingId !in recentIds }
            val picked1 = pickFrom(tier1, "Ослаблен интервал артистов — мало подходящих треков")

            // Tier 2: allow known library tracks without returnReason and relax 72h waveUntil cooldown (keep recordingWindow).
            val picked2 = picked1 ?: run {
                val tier2 = candidates.filter {
                    it.recordingId !in alreadyQueued &&
                        it.recordingId !in recentIds &&
                        hardEligible(it, relaxCooldown = true)
                }
                pickFrom(tier2, "Расширен подбор по доступным трекам")
            }

            // Tier 3: relax recordingWindow for least-recently-played eligible tracks (never repeat immediately or duplicate in queue).
            val picked3 = picked2 ?: run {
                val tier3 = candidates.filter {
                    it.recordingId !in alreadyQueued &&
                        it.recordingId != lastRecording &&
                        hardEligible(it, relaxCooldown = true)
                }
                if (tier3.isEmpty()) null else {
                    val modePreferred = when (mode) {
                        WaveMode.NEW -> tier3.filterNot { it.familiar }.ifEmpty { tier3 }
                        WaveMode.FAMILIAR -> tier3.filter { it.familiar }.ifEmpty { tier3 }
                        else -> tier3
                    }
                    val nonAdjacent = if (lastArtist.isNullOrBlank()) modePreferred
                    else modePreferred.filter { it.artistKey != lastArtist }.ifEmpty { modePreferred }
                    val oldest = nonAdjacent.minWithOrNull(
                        compareBy<WaveCandidate> { ordered.indexOfLast { past -> past.recordingId == it.recordingId } }
                            .thenBy { selection.memory.records[it.recordingId]?.heard ?: it.lastPlayed }
                            .thenByDescending {
                                WaveTrackSignals.scoreForSettings(it, selection.settings, signalFor(it), effectiveConfig) + genreScore(it) -
                                    selection.memory.fatiguePenalty(it.recordingId, nowMs, effectiveConfig) -
                                    transitionPenalty(ordered.lastOrNull(), signalFor(it), effectiveConfig)
                            }
                            .thenBy { it.recordingId },
                    )
                    oldest?.let {
                        scoreCandidate(
                            it,
                            recent,
                            it.category,
                            priorityFirst,
                            reserve = true,
                            fallbackReason = "Повтор давно звучавших треков — недостаточно новых вариантов",
                        ).first
                    }
                }
            }

            val next = picked3 ?: break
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
