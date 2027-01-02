package ru.nedotify.app.player

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Lock-free bridge publishing real-time PCM RMS and 3-band envelope levels (~30 Hz)
 * from Media3's audio thread to UI visualizers without blocking or allocating in PCM loops.
 */
object AudioLevelBridge {
    data class Levels(
        val bass: Float = 0f,
        val mid: Float = 0f,
        val high: Float = 0f,
        val rms: Float = 0f,
        val timestampMs: Long = 0L,
    )

    private val latest = AtomicReference<Levels?>(null)
    private val activeConsumers = AtomicInteger(0)

    fun acquireConsumer() {
        activeConsumers.incrementAndGet()
    }

    fun releaseConsumer() {
        while (true) {
            val current = activeConsumers.get()
            if (current <= 0) return
            if (activeConsumers.compareAndSet(current, current - 1)) {
                if (current == 1) latest.set(null)
                return
            }
        }
    }

    fun hasActiveConsumers(): Boolean = activeConsumers.get() > 0

    fun update(
        bass: Float,
        mid: Float,
        high: Float,
        rms: Float,
        nowMs: Long = elapsedClockMs(),
    ) {
        val safeBass = bass.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f
        val safeMid = mid.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f
        val safeHigh = high.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f
        val safeRms = rms.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f
        latest.set(Levels(safeBass, safeMid, safeHigh, safeRms, nowMs))
    }

    fun reset() {
        latest.set(null)
    }

    fun current(
        nowMs: Long = elapsedClockMs(),
        maxAgeMs: Long = 350L,
    ): Levels? {
        val snapshot = latest.get() ?: return null
        if (maxAgeMs < 0L) return null
        val age = nowMs - snapshot.timestampMs
        return if (age in 0L..maxAgeMs) snapshot else null
    }

    internal fun elapsedClockMs(): Long = try {
        SystemClock.elapsedRealtime()
    } catch (_: Throwable) {
        System.nanoTime() / 1_000_000L
    }
}
