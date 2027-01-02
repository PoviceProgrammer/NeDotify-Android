package ru.nedotify.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VinylPhysicsTest {
    @Test
    fun spinsUpSmoothlyAndWrapsAngleInNormalizedRange() {
        var state = VinylPhysicsState()
        val dt = 1f / 60f

        state = stepVinylPhysics(state, spinning = true, dtSeconds = dt)
        assertTrue("Expected gradual acceleration, got ${state.velocityDegPerSec}", state.velocityDegPerSec in 0.1f..5f)

        var prevVelocity = state.velocityDegPerSec
        repeat(160) {
            state = stepVinylPhysics(state, spinning = true, dtSeconds = dt)
            assertTrue(state.velocityDegPerSec >= prevVelocity)
            assertTrue(state.angleDeg in 0f..<360f)
            prevVelocity = state.velocityDegPerSec
        }
        assertTrue("Expected near-target speed, got ${state.velocityDegPerSec}", state.velocityDegPerSec > 30f)

        // Advance enough to wrap past 360 degrees.
        repeat(720) {
            state = stepVinylPhysics(state, spinning = true, dtSeconds = dt)
            assertTrue("Angle must stay normalized in [0, 360)", state.angleDeg in 0f..<360f)
        }
    }

    @Test
    fun coastsDownByInertiaAndPreservesAngleAcrossStopAndResume() {
        var state = VinylPhysicsState(angleDeg = 127.5f, velocityDegPerSec = VINYL_TARGET_DEG_PER_SEC)
        val dt = 1f / 60f

        val angleAtPause = state.angleDeg
        repeat(18) {
            state = stepVinylPhysics(state, spinning = false, dtSeconds = dt)
        }
        assertTrue("Should still coast after 0.3s", state.velocityDegPerSec > 10f)
        assertTrue("Angle should advance during coasting", state.angleDeg > angleAtPause)

        repeat(300) {
            state = stepVinylPhysics(state, spinning = false, dtSeconds = dt)
        }
        assertEquals(0f, state.velocityDegPerSec, 0.0001f)
        val restingAngle = state.angleDeg

        // Further idle steps must preserve the exact resting angle without resetting to 0.
        repeat(30) {
            state = stepVinylPhysics(state, spinning = false, dtSeconds = dt)
        }
        assertEquals(restingAngle, state.angleDeg, 0.0001f)

        // Resuming playback must spin up from the preserved resting angle, never resetting to 0.
        val resumed = stepVinylPhysics(state, spinning = true, dtSeconds = dt)
        assertTrue(resumed.velocityDegPerSec > 0f)
        assertTrue(resumed.angleDeg >= restingAngle)
    }

    @Test
    fun zeroOrNegativeDtPreservesStateExactly() {
        val initial = VinylPhysicsState(angleDeg = 213.4f, velocityDegPerSec = 18.2f)
        assertEquals(initial, stepVinylPhysics(initial, spinning = true, dtSeconds = 0f))
        assertEquals(initial, stepVinylPhysics(initial, spinning = false, dtSeconds = -0.5f))
    }

    @Test
    fun reducedMotionClampsVelocityAndFreezesAngle() {
        val moving = VinylPhysicsState(angleDeg = 88.25f, velocityDegPerSec = 24f)
        val clamped = stepVinylPhysics(moving, spinning = true, dtSeconds = 1f / 60f, reducedMotion = true)
        assertEquals(88.25f, clamped.angleDeg, 0.0001f)
        assertEquals(0f, clamped.velocityDegPerSec, 0.0001f)

        val still = stepVinylPhysics(clamped, spinning = true, dtSeconds = 1f / 60f, reducedMotion = true)
        assertEquals(88.25f, still.angleDeg, 0.0001f)
        assertEquals(0f, still.velocityDegPerSec, 0.0001f)
    }
}
