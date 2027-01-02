package ru.nedotify.app.player

import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.data.AudioToolsSettings
import kotlin.math.PI
import kotlin.math.sin

class AudioToolsTest {
    @Test fun timingModesMatchTheDesktopAndResetEachOther() {
        val plain = AudioToolsSettings().withSpeed(1.5f)
        assertEquals(1.5f, plain.playbackRate, 0f)
        assertEquals(1f, plain.playbackPitch, 0f)
        val linked = plain.withLinkedSpeed(1.25f).withSemitones(12)
        assertEquals(1f, linked.speed, 0f)
        assertEquals(2.5f, linked.playbackRate, 0f)
        assertEquals(2.5f, linked.playbackPitch, 0f)
        val slowed = linked.withSpeed(.75f)
        assertEquals(.75f, slowed.playbackRate, 0f)
        assertEquals(1f, slowed.linkedSpeed, 0f)
        assertEquals(0, slowed.semitones)
    }

    @Test fun normalizesCorruptNumbersAndRestoresTenBands() {
        val settings = AudioToolsSettings(speed = Float.NaN, gain = 5f, reverb = -2f, equalizer = listOf(27f)).normalized()
        assertEquals(1f, settings.speed, 0f)
        assertEquals(2f, settings.gain, 0f)
        assertEquals(0f, settings.reverb, 0f)
        assertEquals(listOf(20f) + List(9) { 0f }, settings.equalizer)
    }

    @Test fun gainAndNormalizationAreAppliedWithoutOverflow() {
        val rack = AudioToolsRack(8_000, 1)
        rack.update(AudioToolsSettings(), 1f)
        assertTrue(rack.dry)
        rack.update(AudioToolsSettings(gain = 2f, normalizeLoudness = true), .75f)
        repeat(2_000) { rack.sample(0f) }
        assertEquals(.375f, rack.sample(.25f), .001f)
        assertEquals(1f, rack.sample(.9f), 0f)
        assertEquals(-1f, rack.sample(-.9f), 0f)
    }

    @Test fun echoAndRoomHaveTailsAndKeepTheChannelsSeparate() {
        val rack = AudioToolsRack(8_000, 2)
        rack.update(AudioToolsSettings(echo = 1f, reverb = .8f), 1f)
        var reverberated = false
        var echoed = false
        repeat(2_800) { index ->
            val left = rack.sample(if (index == 0) .5f else 0f)
            assertEquals(0f, rack.sample(0f), 0f)
            if (index in 1..900 && left > .01f) reverberated = true
            if (index == 2_400 && left > .49f) echoed = true
        }
        assertTrue(reverberated)
        assertTrue(echoed)
    }

    @Test fun equalizerBoostsItsBandAndDistortionChangesTheSignal() {
        val rack = AudioToolsRack(48_000, 1)
        rack.update(AudioToolsSettings(equalizer = List(10) { if (it == 5) 6f else 0f }), 1f)
        val peak = (0 until 5_000).maxOf { frame -> rack.sample((.1 * sin(2 * PI * 1000 * frame / 48_000)).toFloat()) }
        assertTrue("1 kHz band peak was $peak", peak in 0.18f..0.22f)
        rack.update(AudioToolsSettings(distortion = 1f), 1f)
        assertTrue(rack.sample(.1f) > .3f)
    }
}
