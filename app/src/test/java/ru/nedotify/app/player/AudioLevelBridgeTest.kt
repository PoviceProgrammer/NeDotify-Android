package ru.nedotify.app.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioLevelBridgeTest {
    @After
    fun tearDown() {
        AudioLevelBridge.reset()
    }

    @Test
    fun clampsValuesEnforcesMaxAgeAndResetsCleanly() {
        AudioLevelBridge.update(bass = 2.5f, mid = -0.5f, high = Float.NaN, rms = 0.6f, nowMs = 1_000L)
        val fresh = AudioLevelBridge.current(nowMs = 1_200L, maxAgeMs = 350L)
        assertNotNull(fresh)
        assertEquals(1f, fresh!!.bass, 0.0001f)
        assertEquals(0f, fresh.mid, 0.0001f)
        assertEquals(0f, fresh.high, 0.0001f)
        assertEquals(0.6f, fresh.rms, 0.0001f)

        assertNull("Expired levels must return null", AudioLevelBridge.current(nowMs = 1_400L, maxAgeMs = 350L))

        AudioLevelBridge.reset()
        assertNull(AudioLevelBridge.current(nowMs = 1_200L, maxAgeMs = 350L))
    }

    @Test
    fun processorPublishesLevelsWithoutAlteringDryPcmAndResetsOnFlush() {
        val processor = AudioToolsProcessor()
        val format = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(format, processor.configure(format))
        processor.flush()

        // Generate >40ms of 120 Hz stereo PCM16 so throttling interval (>=33ms) is satisfied.
        val frames = 2_400 // 50 ms at 48 kHz
        val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        val expected = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val s = (sin(2.0 * PI * 120.0 * i / 48_000.0) * 16_000.0).toInt().toShort()
            expected[i * 2] = s
            expected[i * 2 + 1] = s
            input.putShort(s)
            input.putShort(s)
        }
        input.flip()

        // First buffer establishes baseline timestamp; wait >35ms or send two chunks spaced out.
        processor.queueInput(input)
        val output = processor.output
        assertEquals(frames * 4, output.remaining())
        for (idx in expected.indices) {
            assertEquals("Dry path must not alter output PCM", expected[idx], output.short)
        }

        // Wait 40ms so second queueInput definitely crosses the 33ms ~30Hz publish window.
        Thread.sleep(40)
        input.clear()
        for (idx in expected.indices) input.putShort(expected[idx])
        input.flip()
        processor.queueInput(input)

        val levels = AudioLevelBridge.current(maxAgeMs = 500L)
        assertNotNull("Expected published audio levels", levels)
        assertTrue("Expected positive RMS for 120Hz sine", levels!!.rms > 0.05f)
        assertTrue("Expected bass dominance at 120Hz", levels.bass > levels.high)

        processor.flush()
        assertNull("Flush must reset published levels", AudioLevelBridge.current(maxAgeMs = 500L))
    }
}
