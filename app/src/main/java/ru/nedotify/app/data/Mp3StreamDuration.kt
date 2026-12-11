package ru.nedotify.app.data

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.mp3.Mp3Extractor
import java.io.IOException
import java.io.InputStream

internal const val MP3_DURATION_PROBE_BYTES = 64 * 1024
internal const val ID3_HEADER_BYTES = 10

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

/** Reads MPEG headers and seek metadata from a bounded prefix. */
@UnstableApi
internal fun mp3StreamDurationMs(body: InputStream, contentLength: Long): Long? {
    if (contentLength <= 0) return null
    var remaining = MP3_DURATION_PROBE_BYTES
    val input = DefaultExtractorInput({ bytes, offset, length ->
        if (remaining <= 0) -1 else body.read(bytes, offset, minOf(remaining, length)).also {
            if (it > 0) remaining -= it
        }
    }, 0, contentLength)
    val extractor = Mp3Extractor(
        Mp3Extractor.FLAG_DISABLE_ID3_METADATA or Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING,
    )
    return try {
        if (!extractor.sniff(input)) return null
        var durationUs = 0L
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int) = DiscardingTrackOutput()
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) { durationUs = seekMap.durationUs }
        })
        val position = PositionHolder()
        while (durationUs <= 0 && extractor.read(input, position) == Extractor.RESULT_CONTINUE) { }
        durationUs.takeIf { it > 0 }?.div(1_000)
    } catch (_: IOException) {
        null
    } finally {
        extractor.release()
    }
}
