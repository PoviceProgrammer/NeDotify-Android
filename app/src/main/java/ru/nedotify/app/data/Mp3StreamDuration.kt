package ru.nedotify.app.data

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.mp3.Mp3Extractor
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

internal const val MP3_DURATION_PROBE_BYTES = 64 * 1024
internal const val ID3_HEADER_BYTES = 10

internal data class Mp3DurationProbe(
    val durationMs: Long?,
    val hasSeekHeader: Boolean,
    val validAudio: Boolean = durationMs != null,
    val audioVerified: Boolean = durationMs != null,
)

internal fun leadingId3TagLength(header: ByteArray): Long {
    if (header.size < ID3_HEADER_BYTES || header[0] != 0x49.toByte() ||
        header[1] != 0x44.toByte() || header[2] != 0x33.toByte() || header[3].toInt() !in 2..4) return 0
    var size = 0L
    for (index in 6..9) {
        val byte = header[index].toInt()
        if (byte < 0) return 0
        size = (size shl 7) or byte.toLong()
    }
    val footer = header[3] == 4.toByte() && header[5].toInt() and 0x10 != 0
    return size + ID3_HEADER_BYTES + if (footer) ID3_HEADER_BYTES else 0
}

internal fun matchesRecordingDuration(expectedMs: Long, actualMs: Long?): Boolean =
    expectedMs > 0 && actualMs != null &&
        kotlin.math.abs(expectedMs - actualMs) <= maxOf(1_000L, expectedMs.coerceAtMost(600_000L) / 50)

internal fun matchesLMusicRecordingDuration(expectedMs: Long, actualMs: Long?): Boolean {
    if (expectedMs <= 0 || actualMs == null) return false
    val min = maxOf(0L, expectedMs - maxOf(5_000L, expectedMs / 20))
    val max = expectedMs + maxOf(8_000L, expectedMs / 4)
    return actualMs in min..max
}

/** Reads MPEG headers and seek metadata from a bounded prefix. */
@UnstableApi
internal fun mp3StreamDurationMs(body: InputStream, contentLength: Long): Long? =
    mp3StreamDurationProbe(body, contentLength).durationMs

/** Reads MPEG headers and distinguishes Xing/Info/VBRI seek headers from CBR estimates. */
@UnstableApi
internal fun mp3StreamDurationProbe(body: InputStream, contentLength: Long): Mp3DurationProbe {
    val effectiveLength = if (contentLength > 0) contentLength else C.LENGTH_UNSET.toLong()
    val captured = ByteArrayOutputStream()
    var remaining = MP3_DURATION_PROBE_BYTES
    val input = DefaultExtractorInput({ bytes, offset, length ->
        if (remaining <= 0) -1 else body.read(bytes, offset, minOf(remaining, length)).also { count ->
            if (count > 0) {
                remaining -= count
                captured.write(bytes, offset, count)
            }
        }
    }, 0, effectiveLength)
    val durationMs = extractMp3DurationMs(
        input = input,
        flags = Mp3Extractor.FLAG_DISABLE_ID3_METADATA or Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING,
    ) ?: return Mp3DurationProbe(durationMs = null, hasSeekHeader = false)

    if (contentLength <= 0) {
        return Mp3DurationProbe(durationMs = durationMs, hasSeekHeader = true)
    }

    val buffered = captured.toByteArray()
    var offsetPos = 0
    val seekInput = DefaultExtractorInput({ bytes, offset, length ->
        if (offsetPos >= buffered.size) -1 else {
            val count = minOf(buffered.size - offsetPos, length)
            System.arraycopy(buffered, offsetPos, bytes, offset, count)
            offsetPos += count
            count
        }
    }, 0, C.LENGTH_UNSET.toLong())
    val seekDurationMs = extractMp3DurationMs(
        input = seekInput,
        flags = Mp3Extractor.FLAG_DISABLE_ID3_METADATA,
    )
    return Mp3DurationProbe(
        durationMs = seekDurationMs ?: durationMs,
        hasSeekHeader = seekDurationMs != null,
    )
}

@UnstableApi
private fun extractMp3DurationMs(input: DefaultExtractorInput, flags: Int): Long? {
    val extractor = Mp3Extractor(flags)
    return try {
        if (!extractor.sniff(input)) return null
        var seekMapReceived = false
        var durationUs = C.TIME_UNSET
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int) = DiscardingTrackOutput()
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) {
                seekMapReceived = true
                durationUs = seekMap.durationUs
            }
        })
        val position = PositionHolder()
        while (!seekMapReceived && extractor.read(input, position) == Extractor.RESULT_CONTINUE) { }
        durationUs.takeIf { it > 0 }?.div(1_000)
    } catch (_: IOException) {
        null
    } finally {
        extractor.release()
    }
}

/**
 * Verifies that a bounded HTTP prefix represents valid MP3 audio (ID3v2 tag or valid MPEG frames,
 * including streams with leading zero padding), while rejecting text/HTML/JSON/HLS payloads.
 */
@UnstableApi
internal fun sniffMp3Prefix(prefix: ByteArray): Boolean {
    if (prefix.size < 3) return false
    if (prefix[0] == 0x49.toByte() && prefix[1] == 0x44.toByte() && prefix[2] == 0x33.toByte()) {
        return true
    }
    var hasSyncByte = false
    for (i in 0 until prefix.size - 1) {
        val b0 = prefix[i].toInt() and 0xff
        val b1 = prefix[i + 1].toInt() and 0xff
        if (b0 == 0xff && (b1 and 0xe0) == 0xe0) {
            hasSyncByte = true
            break
        }
    }
    if (!hasSyncByte) return false
    var offset = 0
    val input = DefaultExtractorInput({ target, targetOffset, length ->
        if (offset >= prefix.size) -1 else {
            val count = minOf(prefix.size - offset, length)
            System.arraycopy(prefix, offset, target, targetOffset, count)
            offset += count
            count
        }
    }, 0, prefix.size.toLong())
    val extractor = Mp3Extractor(Mp3Extractor.FLAG_DISABLE_ID3_METADATA)
    return try {
        extractor.sniff(input)
    } catch (_: IOException) {
        false
    } finally {
        extractor.release()
    }
}
