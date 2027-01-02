package ru.nedotify.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import kotlin.math.exp

internal const val VINYL_TARGET_DEG_PER_SEC = 32f
internal const val VINYL_SPINUP_TAU_SEC = 0.55f
internal const val VINYL_COAST_TAU_SEC = 0.72f
internal const val VINYL_STOP_THRESHOLD_DEG_PER_SEC = 0.25f

/**
 * Pure inertial physics state for the spinning Vinyl turntable cover.
 */
internal data class VinylPhysicsState(
    val angleDeg: Float = 0f,
    val velocityDegPerSec: Float = 0f,
)

/**
 * Advances turntable rotation by [dtSeconds] with exponential motor spin-up and inertial coast-down.
 * When [reducedMotion] is active, angular velocity is clamped to zero and [angleDeg] stays frozen.
 */
internal fun stepVinylPhysics(
    state: VinylPhysicsState,
    spinning: Boolean,
    dtSeconds: Float,
    targetVelocityDegPerSec: Float = VINYL_TARGET_DEG_PER_SEC,
    reducedMotion: Boolean = false,
): VinylPhysicsState {
    if (reducedMotion) {
        return if (state.velocityDegPerSec == 0f) state else state.copy(velocityDegPerSec = 0f)
    }
    val dt = dtSeconds.coerceIn(0f, 0.1f)
    if (dt <= 0f) return state
    val nextVelocity = if (spinning) {
        val factor = 1f - exp(-dt / VINYL_SPINUP_TAU_SEC)
        state.velocityDegPerSec + (targetVelocityDegPerSec - state.velocityDegPerSec) * factor
    } else {
        val decayed = state.velocityDegPerSec * exp(-dt / VINYL_COAST_TAU_SEC)
        if (decayed < VINYL_STOP_THRESHOLD_DEG_PER_SEC) 0f else decayed
    }
    val avgVelocity = (state.velocityDegPerSec + nextVelocity) * 0.5f
    val nextAngle = (state.angleDeg + avgVelocity * dt) % 360f
    return VinylPhysicsState(
        angleDeg = if (nextAngle < 0f) nextAngle + 360f else nextAngle,
        velocityDegPerSec = nextVelocity,
    )
}

private class VinylPhysicsHolder(initialAngleDeg: Float) {
    var state = VinylPhysicsState(angleDeg = initialAngleDeg)
}

/**
 * Frame-accurate turntable rotation angle read strictly inside `graphicsLayer` or `Canvas`
 * (zero recompositions). Persists [angleDeg] via [rememberSaveable] so rotation never resets
 * on recomposition, scroll off-screen, or tab switches/returning to Home.
 * Smoothly accelerates on play, coasts down by inertia on pause, and stops frame updates when
 * off-screen, below `STARTED` lifecycle, `LocalReduceMotion`, or `LocalPowerSave`.
 */
@Composable
internal fun rememberVinylRotationAngle(
    enabled: Boolean,
    playing: Boolean,
    saveKey: String = "vinyl-turntable-angle",
    visible: Boolean = true,
): State<Float> {
    val reduced = LocalReduceMotion.current
    val powerSave = LocalPowerSave.current
    val lifecycleStarted = rememberLifecycleStarted()
    val effectiveVisible = visible && LocalChromeContentVisible.current
    val angle = rememberSaveable(saveKey) { mutableFloatStateOf(0f) }
    val holder = remember(saveKey) { VinylPhysicsHolder(angle.floatValue) }

    val canAnimate = enabled && effectiveVisible && lifecycleStarted && !reduced && !powerSave
    val activeSpin = canAnimate && playing
    LaunchedEffect(canAnimate, activeSpin, saveKey) {
        if (!canAnimate) {
            holder.state = VinylPhysicsState(angleDeg = angle.floatValue, velocityDegPerSec = 0f)
            return@LaunchedEffect
        }
        // Keep physics angle synchronized with the saved angle on resume/visibility restoration.
        if (holder.state.angleDeg != angle.floatValue && holder.state.velocityDegPerSec == 0f) {
            holder.state = VinylPhysicsState(angleDeg = angle.floatValue, velocityDegPerSec = 0f)
        }
        var lastFrameNanos = 0L
        while (activeSpin || holder.state.velocityDegPerSec > 0f) {
            withFrameNanos { frameNanos ->
                if (lastFrameNanos != 0L) {
                    val dt = (frameNanos - lastFrameNanos) / 1_000_000_000f
                    val next = stepVinylPhysics(holder.state, spinning = activeSpin, dtSeconds = dt)
                    holder.state = next
                    angle.floatValue = next.angleDeg
                }
                lastFrameNanos = frameNanos
            }
        }
    }
    return angle
}
