package ru.nedotify.app.data

import kotlin.math.pow

enum class AudioEnhancer(val label: String) {
    HARMONIC("Harmonic Restorer"),
    CLARITY("High-End Upscaler"),
    DEPTH("Dynamic Depth"),
}

data class AudioToolsSettings(
    val speed: Float = 1f,
    val linkedSpeed: Float = 1f,
    val semitones: Int = 0,
    val gain: Float = 1f,
    val reverb: Float = 0f,
    val echo: Float = 0f,
    val distortion: Float = 0f,
    val enhancerEnabled: Boolean = false,
    val enhancer: AudioEnhancer = AudioEnhancer.HARMONIC,
    val vocal: Float = 0f,
    val air: Float = 0f,
    val depth: Float = 0f,
    val low: Float = 0f,
    val mid: Float = 0f,
    val high: Float = 0f,
    val equalizer: List<Float> = List(10) { 0f },
    val normalizeLoudness: Boolean = false,
) {
    fun withSpeed(value: Float) = copy(speed = value, linkedSpeed = 1f, semitones = 0)
    fun withLinkedSpeed(value: Float) = copy(speed = 1f, linkedSpeed = value)
    fun withSemitones(value: Int) = copy(speed = 1f, semitones = value)

    val playbackRate: Float
        get() = if (linkedSpeed != 1f || semitones != 0) linkedSpeed * 2f.pow(semitones / 12f) else speed
    val playbackPitch: Float
        get() = if (linkedSpeed != 1f || semitones != 0) playbackRate else 1f

    fun normalized() = copy(
        speed = speed.bounded(.5f, 2f, 1f),
        linkedSpeed = linkedSpeed.bounded(.5f, 2f, 1f),
        semitones = semitones.coerceIn(-12, 12),
        gain = gain.bounded(0f, 2f, 1f),
        reverb = reverb.bounded(0f, 1f), echo = echo.bounded(0f, 1f), distortion = distortion.bounded(0f, 1f),
        vocal = vocal.bounded(-50f, 50f), air = air.bounded(-50f, 50f), depth = depth.bounded(-50f, 50f),
        low = low.bounded(-12f, 12f), mid = mid.bounded(-12f, 12f), high = high.bounded(-12f, 12f),
        equalizer = List(frequencies.size) { equalizer.getOrNull(it)?.bounded(-20f, 20f) ?: 0f },
    )

    companion object {
        val frequencies = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    }
}

private fun Float.bounded(min: Float, max: Float, default: Float = 0f) = if (isFinite()) coerceIn(min, max) else default
