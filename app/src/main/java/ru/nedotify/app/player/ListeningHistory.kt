package ru.nedotify.app.player

import ru.nedotify.app.data.ListeningSession
import ru.nedotify.app.data.WaveRankingConfig
import ru.nedotify.app.data.meaningfulWaveMs
import java.util.UUID

class ListeningHistory(
    monotonic: () -> Long,
    private val wallTime: () -> Long = System::currentTimeMillis,
    private val publish: (ListeningSession) -> Unit,
) {
    private val clock = ListeningClock(monotonic)
    private val skipConfig = WaveRankingConfig()
    private var trackId: String? = null
    private var sessionId: String? = null
    private var startedAt = 0L
    private var completed = false
    private var selectedByUser = false
    private var earlySkip = false
    private var canBeManualSkip = true
    private var sent: ListeningSession? = null
    private var pendingResume: ListeningSession? = null

    /** Reuse the saved session when the restored queue selects its current track. */
    fun resumeSession(session: ListeningSession) {
        pendingResume = session
    }

    fun currentSessionId(track: String): String? = sessionId.takeIf { track == trackId }

    fun transition(
        id: String?,
        completedPrevious: Boolean,
        forceNewSession: Boolean = true,
        selectedByUser: Boolean = false,
        userSkippedPrevious: Boolean = false,
        wave: Boolean = false,
    ) {
        val resumed = pendingResume?.takeIf { it.trackId == id }
        pendingResume = null
        // A route refresh keeps the active session. Explicit queue sets and repeats opt in.
        if (resumed == null && !forceNewSession && id == trackId) {
            checkpoint(completedPrevious)
            return
        }
        clock.tick()
        val manualNext = canBeManualSkip && userSkippedPrevious && id != null && id != trackId &&
            !completed && !completedPrevious
        earlySkip = earlySkip || (manualNext && skipConfig.earlySkip(clock.elapsedMs))
        publishCheckpoint(completedPrevious, manualNext)

        trackId = id
        sessionId = resumed?.id ?: id?.let { (if (wave) "wave:" else "") + UUID.randomUUID() }
        startedAt = resumed?.startedAt ?: wallTime()
        completed = resumed?.completed ?: false
        this.selectedByUser = resumed?.selectedByUser ?: selectedByUser
        earlySkip = resumed?.earlySkip ?: false
        canBeManualSkip = true
        sent = resumed
        clock.reset(resumed?.listenedMs ?: 0L)
    }

    /** Selecting the already playing item from a list may not emit a Media3 item transition. */
    fun restartSelectedTrack(id: String): Boolean {
        if (id != trackId) return false
        transition(id, completedPrevious = false, selectedByUser = true)
        return true
    }

    fun invalidateEarlySkip() {
        canBeManualSkip = false
    }

    fun playing(value: Boolean) {
        clock.playing(value)
        checkpoint()
    }

    fun checkpoint(finished: Boolean = false) {
        clock.tick()
        publishCheckpoint(finished, manualNext = false)
    }

    private fun publishCheckpoint(finished: Boolean, manualNext: Boolean) {
        completed = completed || finished
        val id = trackId ?: return
        val session = sessionId ?: return
        if (clock.elapsedMs <= 0) return
        val record = ListeningSession(session, id, startedAt, clock.elapsedMs, completed, selectedByUser, earlySkip)
        // The DAO checks the actual duration. Unknown duration gives the longest possible window.
        if (manualNext && clock.elapsedMs > skipConfig.maximumEarlySkipMs && clock.elapsedMs < meaningfulWaveMs(0)) {
            record.manualNextAt = wallTime()
        }
        if (record != sent || record.manualNextAt != null) {
            publish(record)
            sent = record
        }
    }
}
