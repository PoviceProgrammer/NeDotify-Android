package ru.nedotify.app.data

import kotlinx.coroutines.flow.first
import kotlin.math.pow

/** Mirrors MEANINGFUL_LISTEN_DURATION_SQL. Only the monotonic listening clock supplies elapsed time. */
internal fun meaningfulWaveMs(duration: Long) =
    if (duration > 0) (duration / 2).coerceIn(3_000, 30_000) else 30_000L

// Private history evidence only. Keep out of WaveEventKind and observeWaveFeedback.
internal const val WAVE_MANUAL_NEXT = "MANUAL_NEXT"

internal fun ListeningSession.manualNextEvent(recording: Long, duration: Long): WaveEvent? {
    val at = manualNextAt ?: return null
    if (completed || earlySkip || at < startedAt || listenedMs >= meaningfulWaveMs(duration)) return null
    return WaveEvent("$WAVE_MANUAL_NEXT:$id", recording, trackId, id, WAVE_MANUAL_NEXT, at)
}

internal data class WaveRecall(
    val shown: Long? = null,
    val heard: Long? = null,
    val waveUntil: Long = 0,
    val skipUntil: Long = 0,
    val repeatLoad: Double = 0.0,
    val repeatLoadAt: Long = 0,
)

internal data class WaveMemory(val records: Map<Long, WaveRecall> = emptyMap()) {
    fun allowed(id: Long, now: Long, recycle: Boolean = false): Boolean {
        val row = records[id] ?: return true
        return now >= row.skipUntil && (recycle || now >= row.waveUntil)
    }

    fun penalty(id: Long, now: Long, config: WaveRankingConfig): Double {
        val at = records[id]?.shown ?: return 0.0
        return if (now - at in 0 until config.showCooldownMs) config.showPenalty else 0.0
    }

    fun fatiguePenalty(id: Long, now: Long, config: WaveRankingConfig): Double {
        val row = records[id] ?: return 0.0
        if (row.repeatLoad == 0.0 || now < row.repeatLoadAt) return 0.0
        val load = row.repeatLoad * 0.5.pow((now - row.repeatLoadAt).toDouble() / config.fatigueHalfLifeMs)
        return config.fatigueWeight * (load / (1.0 + load))
    }
}

internal data class WaveLibrary(
    val rows: List<DiscoveryCandidate>,
    val links: Map<String, Long>,
    val sessions: List<ListeningSession>,
    val events: List<WaveEvent>,
    val blocked: Set<Long>,
    val known: Set<Long>,
    val memory: WaveMemory,
    val playlistLinks: List<PlaylistTrack> = emptyList(),
)

/** Snapshot pending writes before reading Room. A write completing between the reads is merged by ID. */
internal suspend fun LibraryDao.waveLibrary(now: Long, config: WaveRankingConfig,
    pending: List<ListeningSession> = emptyList(), shows: List<WaveEvent> = emptyList()): WaveLibrary {
    val since = (now - config.memoryMs).coerceAtLeast(0)
    val rows = waveRows(now)
    val knownTracks = rows.asSequence().filter {
        it.track.favorite || it.track.importedPlayCount > 0 || it.playlistLinked || it.lastPlayed > 0
    }.map { it.track }.toList()
    val accepted = pending.filter {
        it.startedAt in since..now && DeletedTracks.accepts(it)
    }
    val sessions = mergeWaveProgress(waveSessions(since, now) + accepted)
    val recent = sessions.mapTo(hashSetOf()) { it.trackId }
    val links = linkWaveLibrary(knownTracks + rows.filter { it.track.id in recent }.map { it.track }, now)
    val blocked = observeWaveBlocked().first().mapTo(hashSetOf()) { it.id }
    val known = (knownTracks.map { it.id } + recent).mapNotNullTo(hashSetOf()) { links[it] }
    val durations = rows.associate { it.track.id to it.track.durationMs }
    val endings = accepted.mapNotNull { play ->
        val recording = links[play.trackId] ?: return@mapNotNull null
        play.manualNextEvent(recording, durations[play.trackId] ?: 0L)
    }
    val events = (waveEventsSince(since) + shows + endings).filter { it.occurredAt in since..now }.distinctBy { it.id }
    val memory = waveMemory(sessions, events, links, durations, now, config)
    return WaveLibrary(rows, links, sessions, events, blocked, known, memory, allPlaylistLinks())
}

internal fun mergeWaveProgress(input: List<ListeningSession>): List<ListeningSession> {
    val sessions = linkedMapOf<String, ListeningSession>()
    for (row in input) {
        val old = sessions[row.id]
        sessions[row.id] = if (old == null) row else old.copy(
            listenedMs = maxOf(old.listenedMs, row.listenedMs),
            earlySkip = old.earlySkip || row.earlySkip, completed = old.completed || row.completed,
            selectedByUser = old.selectedByUser || row.selectedByUser)
    }
    return sessions.values.sortedBy { it.startedAt }
}

internal fun waveMemory(sessions: List<ListeningSession>, events: List<WaveEvent>, links: Map<String, Long>,
    durations: Map<String, Long>, now: Long, config: WaveRankingConfig): WaveMemory {
    val records = mutableMapOf<Long, WaveRecall>()
    val skipped = mutableMapOf<Long, MutableList<Long>>()
    val automaticPlays = mutableMapOf<Long, MutableList<Long>>()
    val bySession = events.filter { it.sessionId != null && it.kind != WAVE_MANUAL_NEXT }.groupBy { it.sessionId }
    for (event in events) {
        if (event.kind != WaveEventKind.SHOW.name || event.occurredAt !in 0..now) continue
        val row = records[event.recordingId] ?: WaveRecall()
        records[event.recordingId] = row.copy(shown = maxOf(row.shown ?: 0L, event.occurredAt))
    }
    for (session in sessions.distinctBy { it.id }) {
        if (session.startedAt !in 0..now) continue
        val id = links[session.trackId] ?: continue
        val facts = bySession[session.id].orEmpty()
        if (session.earlySkip && config.earlySkip(session.listenedMs)) {
            val at = facts.firstOrNull { it.kind == WaveEventKind.EARLY_SKIP.name }?.occurredAt
                ?: (session.startedAt + session.listenedMs).coerceAtMost(now)
            skipped.getOrPut(id) { mutableListOf() } += at
        } else if (session.listenedMs >= meaningfulWaveMs(durations[session.trackId] ?: 0)) {
            if (config.fatigueWeight > 0.0 && !session.selectedByUser && now - session.startedAt <= config.memoryMs) {
                automaticPlays.getOrPut(id) { mutableListOf() } += session.startedAt
            }
            val row = records[id] ?: WaveRecall()
            val at = facts.maxOfOrNull { it.occurredAt } ?: session.startedAt
            // Legacy sessions had no wave prefix. A preceding SHOW identifies their origin conservatively.
            val inWave = session.id.startsWith("wave:") || row.shown?.let {
                kotlin.math.abs(it - session.startedAt) < 2_000
            } == true
            records[id] = row.copy(heard = maxOf(at, row.heard ?: 0),
                waveUntil = if (inWave) maxOf(row.waveUntil, at + config.listenCooldownMs) else row.waveUntil)
        }
    }
    // The most recent plays are free. Older repeats fade independently between refills.
    for ((id, times) in automaticPlays) {
        if (times.size <= config.fatigueFreePlays) continue
        times.sortDescending()
        val load = times.asSequence().drop(config.fatigueFreePlays).sumOf {
            0.5.pow((now - it).toDouble() / config.fatigueHalfLifeMs)
        }
        records[id] = records.getValue(id).copy(repeatLoad = load, repeatLoadAt = now)
    }
    for ((id, times) in skipped) {
        val last = times.max()
        // Evaluate the streak at the last skip. Its cooldown must not shrink as earlier events age out.
        val repeats = times.count { last - it < config.repeatSkipMs } >= config.repeatSkipCount
        val until = last + if (repeats) config.repeatSkipMs else config.skipCooldownMs
        records[id] = (records[id] ?: WaveRecall()).copy(skipUntil = until)
    }
    return WaveMemory(records)
}
