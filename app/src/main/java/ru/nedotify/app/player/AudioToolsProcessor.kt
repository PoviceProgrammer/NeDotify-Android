package ru.nedotify.app.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import ru.nedotify.app.data.AudioEnhancer
import ru.nedotify.app.data.AudioToolsSettings

@UnstableApi
internal class AudioToolsRenderers(context: Context, private val tools: AudioToolsProcessor) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
        DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(tools)).build()
}

/** Each decoder has its own filter and delay history. Settings cross threads as an immutable snapshot. */
@UnstableApi
internal class AudioToolsProcessor(
    private val demandGated: Boolean = false,
) : BaseAudioProcessor() {
    @Volatile var settings = AudioToolsSettings()
    @Volatile var trackGain = 1f
    private var rack: AudioToolsRack? = null
    private var meterLow = 0f
    private var meterPrev = 0f
    private var meterHigh = 0f
    private var envBass = 0f
    private var envMid = 0f
    private var envHigh = 0f
    private var envRms = 0f
    private var lastPublishMs = 0L
    private var hasPublished = false

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        rack = AudioToolsRack(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        resetMeter()
    }

    override fun onReset() {
        rack = null
        resetMeter()
    }

    private fun resetMeter() {
        meterLow = 0f
        meterPrev = 0f
        meterHigh = 0f
        envBass = 0f
        envMid = 0f
        envHigh = 0f
        envRms = 0f
        lastPublishMs = 0L
        if (hasPublished) {
            hasPublished = false
            AudioLevelBridge.reset()
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // Media3 uses the shared empty buffer to drain stages of the pipeline.
        if (!inputBuffer.hasRemaining()) return
        val rack = checkNotNull(rack)
        if (!demandGated || AudioLevelBridge.hasActiveConsumers()) {
            observeLevels(inputBuffer)
        } else if (hasPublished) {
            resetMeter()
        }
        rack.update(settings, trackGain)
        val output = replaceOutputBuffer(inputBuffer.remaining())
        if (rack.dry) output.put(inputBuffer)
        else while (inputBuffer.remaining() >= 2) {
            val sample = inputBuffer.short / 32768f
            output.putShort((rack.sample(sample) * 32768f).roundToInt().coerceIn(-32768, 32767).toShort())
        }
        output.flip()
    }

    private fun observeLevels(buffer: ByteBuffer) {
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val rate = inputAudioFormat.sampleRate.coerceAtLeast(8_000)
        val start = buffer.position()
        val end = buffer.limit()
        val frameBytes = channels * 2
        if (end - start < frameBytes) return

        // Simple 1-pole filters at ~240 Hz (bass) and ~2400 Hz (high), zero allocations.
        val lpAlpha = (2f * PI.toFloat() * 240f / (rate + 2f * PI.toFloat() * 240f)).coerceIn(0.001f, 0.5f)
        val hpAlpha = (rate / (rate + 2f * PI.toFloat() * 2400f)).coerceIn(0.5f, 0.999f)

        var sumSq = 0f
        var sumBassSq = 0f
        var sumMidSq = 0f
        var sumHighSq = 0f
        var frames = 0
        var low = meterLow
        var prev = meterPrev
        var high = meterHigh

        var offset = start
        while (offset + frameBytes <= end) {
            var mono = 0f
            var ch = 0
            while (ch < channels) {
                mono += buffer.getShort(offset + ch * 2) / 32768f
                ch++
            }
            mono /= channels.toFloat()

            low += lpAlpha * (mono - low)
            high = hpAlpha * (high + mono - prev)
            prev = mono
            val mid = mono - low - high

            sumSq += mono * mono
            sumBassSq += low * low
            sumMidSq += mid * mid
            sumHighSq += high * high
            frames++
            offset += frameBytes
        }

        meterLow = low
        meterPrev = prev
        meterHigh = high
        if (frames == 0) return

        val inv = 1f / frames.toFloat()
        val rms = sqrt(sumSq * inv).coerceIn(0f, 1f)
        val bass = (sqrt(sumBassSq * inv) * 1.45f).coerceIn(0f, 1f)
        val mid = (sqrt(sumMidSq * inv) * 1.55f).coerceIn(0f, 1f)
        val treble = (sqrt(sumHighSq * inv) * 1.85f).coerceIn(0f, 1f)

        envRms = if (rms > envRms) envRms + (rms - envRms) * 0.55f else envRms * 0.78f + rms * 0.22f
        envBass = if (bass > envBass) envBass + (bass - envBass) * 0.55f else envBass * 0.78f + bass * 0.22f
        envMid = if (mid > envMid) envMid + (mid - envMid) * 0.55f else envMid * 0.78f + mid * 0.22f
        envHigh = if (treble > envHigh) envHigh + (treble - envHigh) * 0.55f else envHigh * 0.78f + treble * 0.22f

        val nowMs = AudioLevelBridge.elapsedClockMs()
        if (nowMs - lastPublishMs >= 33L) {
            lastPublishMs = nowMs
            hasPublished = true
            AudioLevelBridge.update(envBass, envMid, envHigh, envRms, nowMs)
        }
    }
}

/** PCM processing stays on Media3's playback thread. The dry path skips all sample processing. */
internal class AudioToolsRack(private val rate: Int, private val channels: Int) {
    private var settings: AudioToolsSettings? = null
    private var filters: Array<Array<ToneFilter>> = emptyArray()
    private var echo: DelayLine? = null
    private var room: Array<DelayLine> = emptyArray()
    private var channel = 0
    private var gain = 1f
    private var targetGain = 1f
    private val gainStep = (105f / (rate.toFloat() * channels).coerceAtLeast(1f)).coerceAtMost(1f)
    private var wetEcho = 0f
    private var wetRoom = 0f
    private var drive = 0f
    private var harmonic = 0f
    private var compression = 0f

    val dry: Boolean get() = filters.isEmpty() && echo == null && room.isEmpty() && drive == 0f &&
        harmonic == 0f && targetGain == 1f && gain == 1f

    fun update(value: AudioToolsSettings, normalizationGain: Float) {
        targetGain = value.gain * if (value.normalizeLoudness) normalizationGain else 1f
        if (settings == value) return
        val previous = settings
        settings = value
        wetEcho = value.echo
        wetRoom = value.reverb
        drive = value.distortion
        echo = if (wetEcho > 0f) echo ?: DelayLine(rate, channels, .30f, .35f) else null
        room = if (wetRoom == 0f) emptyArray() else room.takeIf { it.isNotEmpty() } ?: arrayOf(
            DelayLine(rate, channels, .037f, .69f), DelayLine(rate, channels, .053f, .65f),
            DelayLine(rate, channels, .071f, .59f),
        )
        harmonic = if (!value.enhancerEnabled) 0f else if (value.enhancer == AudioEnhancer.HARMONIC) .10f else .04f
        compression = if (value.enhancer == AudioEnhancer.DEPTH) .50f else .33f
        if (previous != null && previous.equalizer == value.equalizer && previous.low == value.low &&
            previous.mid == value.mid && previous.high == value.high && previous.enhancerEnabled == value.enhancerEnabled &&
            previous.enhancer == value.enhancer && previous.vocal == value.vocal && previous.air == value.air &&
            previous.depth == value.depth) return
        val bands = buildList {
            add(Band(200, value.low, FilterShape.LOW))
            add(Band(1000, value.mid))
            add(Band(4000, value.high, FilterShape.HIGH))
            AudioToolsSettings.frequencies.forEachIndexed { index, frequency -> add(Band(frequency, value.equalizer[index])) }
            if (value.enhancerEnabled) {
                val extraBass = if (value.enhancer == AudioEnhancer.DEPTH) 3f else 0f
                val extraAir = if (value.enhancer == AudioEnhancer.CLARITY) 2.5f else 0f
                add(Band(80, (extraBass + value.depth * .08f).coerceIn(-4f, 4f), FilterShape.LOW))
                add(Band(2500, value.vocal * .08f))
                add(Band(9000, (extraAir + value.air * .08f).coerceIn(-4f, 4f), FilterShape.HIGH))
            }
        }.filter { it.gain != 0f && it.frequency < rate * .48f }
        filters = if (bands.isEmpty()) emptyArray() else Array(channels) { bands.map { ToneFilter(rate, it) }.toTypedArray() }
    }

    fun sample(input: Float): Float {
        var signal = input
        if (filters.isNotEmpty()) for (filter in filters[channel]) signal = filter.apply(signal)
        if (harmonic > 0f) {
            val peak = abs(signal)
            if (peak > .25f) signal *= 1f - compression * (peak - .25f) / peak
            val shaped = signal.coerceIn(-1f, 1f)
            signal = shaped - harmonic * shaped * shaped * shaped
        }
        var result = signal
        if (drive > 0f) {
            val driven = signal * (1f + 18f * drive)
            result = signal * (1f - .4f * drive) + driven / (1f + abs(driven)) * .75f * drive
        }
        echo?.let { result += it.apply(channel, signal) * wetEcho }
        if (room.isNotEmpty()) {
            var reflected = 0f
            for (delay in room) reflected += delay.apply(channel, signal)
            result += reflected * wetRoom * .28f
        }
        gain = if (abs(targetGain - gain) < .001f) targetGain else gain + (targetGain - gain) * gainStep
        channel = if (channel + 1 == channels) 0 else channel + 1
        return (result * gain).coerceIn(-1f, 1f)
    }
}

private class DelayLine(rate: Int, channels: Int, seconds: Float, private val feedback: Float) {
    private val data = Array(channels) { FloatArray((rate * seconds).roundToInt().coerceAtLeast(1)) }
    private val cursor = IntArray(channels)

    fun apply(channel: Int, input: Float): Float {
        val buffer = data[channel]
        val index = cursor[channel]
        val delayed = buffer[index]
        buffer[index] = input + delayed * feedback
        cursor[channel] = if (index + 1 == buffer.size) 0 else index + 1
        return delayed
    }
}

private enum class FilterShape { PEAK, LOW, HIGH }
private data class Band(val frequency: Int, val gain: Float, val shape: FilterShape = FilterShape.PEAK)

private class ToneFilter(rate: Int, band: Band) {
    private val b0: Float
    private val b1: Float
    private val b2: Float
    private val a1: Float
    private val a2: Float
    private var z1 = 0f
    private var z2 = 0f

    init {
        val w = 2 * PI * band.frequency / rate
        val a = 10.0.pow(band.gain / 40.0)
        val c = cos(w)
        val alpha = sin(w) / 2
        val shelf = 2 * sqrt(a) * sqrt(2.0) * alpha
        val plus = a + 1
        val minus = a - 1
        val coefficients = when (band.shape) {
            FilterShape.PEAK -> doubleArrayOf(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
            FilterShape.LOW -> doubleArrayOf(
                a * (plus - minus * c + shelf), 2 * a * (minus - plus * c), a * (plus - minus * c - shelf),
                plus + minus * c + shelf, -2 * (minus + plus * c), plus + minus * c - shelf,
            )
            FilterShape.HIGH -> doubleArrayOf(
                a * (plus + minus * c + shelf), -2 * a * (minus + plus * c), a * (plus + minus * c - shelf),
                plus - minus * c + shelf, 2 * (minus - plus * c), plus - minus * c - shelf,
            )
        }
        b0 = (coefficients[0] / coefficients[3]).toFloat()
        b1 = (coefficients[1] / coefficients[3]).toFloat()
        b2 = (coefficients[2] / coefficients[3]).toFloat()
        a1 = (coefficients[4] / coefficients[3]).toFloat()
        a2 = (coefficients[5] / coefficients[3]).toFloat()
    }

    fun apply(input: Float): Float {
        val output = b0 * input + z1
        z1 = b1 * input - a1 * output + z2
        z2 = b2 * input - a2 * output
        return output
    }
}

@UnstableApi
internal fun Tracks.normalizationGain(): Float {
    var replayGain = 1f
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_AUDIO || !group.isSelected) continue
        for (index in 0 until group.length) {
            if (!group.isTrackSelected(index)) continue
            val metadata = group.getTrackFormat(index).metadata ?: continue
            for (entryIndex in 0 until metadata.length()) {
                val entry = metadata[entryIndex]
                val (key, value) = when (entry) {
                    is VorbisComment -> entry.key to entry.value
                    is TextInformationFrame -> entry.description.orEmpty() to entry.values.firstOrNull().orEmpty()
                    else -> continue
                }
                val number = value.trim().substringBefore(' ').toFloatOrNull()?.takeIf(Float::isFinite) ?: continue
                when (key.uppercase()) {
                    "LOUDNESS_LUFS", "LUFS" -> if (number in -100f..0f) return decibelGain(-14f - number)
                    "REPLAYGAIN_TRACK_GAIN" -> replayGain = decibelGain(number + 4f)
                }
            }
        }
    }
    return replayGain
}

private fun decibelGain(decibels: Float): Float = 10f.pow(decibels / 20f).coerceIn(.1f, 2f)
