package ru.nedotify.app.player

import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest

internal sealed interface SleepSelection {
    data class Deadline(val minutes: Int, val elapsedMs: Long) : SleepSelection
    data object TrackEnd : SleepSelection
}

/** State shared with the UI in the playback service's process. Only the service touches the player. */
internal object PlaybackSleepTimer {
    private val selection = MutableStateFlow<SleepSelection?>(null)
    val state = selection.asStateFlow()

    fun setMinutes(minutes: Int) {
        require(minutes in 1..60)
        selection.value = SleepSelection.Deadline(minutes, SystemClock.elapsedRealtime() + minutes * 60_000L)
    }

    fun setTrackEnd() { selection.value = SleepSelection.TrackEnd }
    fun cancel() { selection.value = null }
    fun trackEnded() { selection.compareAndSet(SleepSelection.TrackEnd, null) }

    suspend fun run(armTrackEnd: (Boolean) -> Unit, isPlaying: () -> Boolean, gain: (Float) -> Unit, pause: () -> Unit) {
        try {
            state.collectLatest { current ->
                armTrackEnd(current == SleepSelection.TrackEnd)
                if (current !is SleepSelection.Deadline) return@collectLatest
                delay((current.elapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                if (isPlaying()) {
                    // Finish using the deadline in this collection. The UI derives the fading label from it.
                    val start = SystemClock.elapsedRealtime()
                    try {
                        while (isPlaying()) {
                            val elapsed = SystemClock.elapsedRealtime() - start
                            gain(1f - (elapsed / 4000f).coerceIn(0f, 1f))
                            if (elapsed >= 4_000L) break
                            delay(40L)
                        }
                        if (selection.value == current) pause()
                    } finally { gain(1f) }
                } else if (selection.value == current) pause()
                selection.compareAndSet(current, null)
            }
        } finally {
            armTrackEnd(false)
            gain(1f)
        }
    }
}
