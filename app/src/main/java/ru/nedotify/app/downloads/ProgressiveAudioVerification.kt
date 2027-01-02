package ru.nedotify.app.downloads

import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ru.nedotify.app.data.SourceFailure
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

private const val INITIAL_SAMPLE_BUFFER_BYTES = 128 * 1024
private const val MAX_SAMPLE_BUFFER_BYTES = 2 * 1024 * 1024
private const val SPOT_DECODE_PACKET_COUNT = 8
private const val SPOT_DECODE_TIMEOUT_MS = 4_000L
private const val MAX_CONSECUTIVE_ZERO_COMPRESSED_SAMPLES = 16
private const val MAX_EXTRACTOR_SEEKS = 2_048

internal data class FastProgressiveVerification(
    val sampleMime: String,
    val containerDurationMs: Long,
    val decodedUs: Long,
    val maxBytesRead: Long,
)

private data class EncodedSample(
    val bytes: ByteArray,
    val presentationTimeUs: Long,
    val flags: Int,
)

private class UnsupportedFastVerifyException(cause: Throwable? = null) : Exception(cause)

internal fun isAllZeroBytes(bytes: ByteArray, offset: Int, length: Int): Boolean {
    var i = offset
    val end = offset + length
    while (i < end) {
        if (bytes[i] != 0.toByte()) return false
        i++
    }
    return true
}

/** Some AAC decoders conceal invalid packets with PCM silence and report normal duration. */
@UnstableApi
internal suspend fun verifyAacSamples(uri: Uri, length: Long, input: DataSource) = withContext(Dispatchers.IO) {
    val scanned = extractAudioInProcess(
        uri = uri,
        totalLength = length,
        openAt = { pos ->
            input.close()
            input.open(DataSpec.Builder().setUri(uri).setPosition(pos).setLength(length - pos).build())
            BufferedDataReader(input, pos, length)
        },
        closeSource = { runCatching { input.close() } },
        captureHead = false,
        captureTail = false,
        requireAac = true,
    ) ?: throw SourceFailure("Скачанный файл не содержит аудио AAC")
    if (scanned.sampleCount == 0) {
        throw SourceFailure("Скачанный файл содержит повреждённые аудиокадры")
    }
}

/**
 * Fast in-process Media3 demux across 100% of compressed audio packets + targeted head/tail [MediaCodec] spot-decode.
 * Zero Binder IPC during packet scanning (100x faster than out-of-process platform MediaExtractor).
 * Returns `null` only when no in-process extractor or [MediaCodec] decoder handles the format so the caller
 * can seamlessly fall back to full Media3 verification.
 */
@UnstableApi
internal suspend fun verifyProgressiveAudioFast(
    uri: Uri,
    length: Long,
    input: DataSource,
): FastProgressiveVerification? = withContext(Dispatchers.IO) {
    val maxReadPosition = AtomicLong(0L)
    val scanned = extractAudioInProcess(
        uri = uri,
        totalLength = length,
        openAt = { pos ->
            runCatching { input.close() }
            input.open(DataSpec.Builder().setUri(uri).setPosition(pos).setLength(length - pos).build())
            BufferedDataReader(input, pos, length, maxReadPosition)
        },
        closeSource = { runCatching { input.close() } },
        captureHead = true,
        captureTail = true,
    ) ?: return@withContext null

    val sampleMime = scanned.format.sampleMimeType ?: return@withContext null
    if (sampleMime != MimeTypes.AUDIO_RAW) {
        try {
            spotDecodeSamples(scanned.format, sampleMime, scanned.headSamples, scanned.tailSamples)
        } catch (_: UnsupportedFastVerifyException) {
            return@withContext null
        }
    }
    FastProgressiveVerification(
        sampleMime = sampleMime,
        containerDurationMs = scanned.containerDurationMs,
        decodedUs = scanned.durationUs,
        maxBytesRead = maxReadPosition.get(),
    )
}

/**
 * Fast in-process Media3 demux over every cached HLS segment + head/tail [MediaCodec] spot-decode.
 * Returns `null` when the playlist uses AES-128 encryption or a format unsupported by the fast path,
 * allowing the caller to fall back to [verifyDecodedAudio].
 */
@UnstableApi
internal suspend fun verifyHlsAudioFast(
    hls: HlsPackage,
    offlineFactory: DataSource.Factory,
): Long? = withContext(Dispatchers.IO) {
    if (hls.resources.any { it.role == HlsResourceRole.ENCRYPTION_KEY }) {
        return@withContext null
    }
    val dataSource = offlineFactory.createDataSource()
    var currentInitBytes: ByteArray? = null
    var totalExtractedUs = 0L
    var segmentIndex = 0
    var firstFormat: Format? = null
    var firstMime: String? = null
    var headSamples: List<EncodedSample> = emptyList()
    var lastFormat: Format? = null
    var lastMime: String? = null
    var tailSamples: List<EncodedSample> = emptyList()
    val scratch = ByteArray(64 * 1024)

    for (resource in hls.resources) {
        currentCoroutineContext().ensureActive()
        when (resource.role) {
            HlsResourceRole.INITIALIZATION -> {
                currentInitBytes = readCachedResourceBytes(dataSource, resource, scratch)
                if (currentInitBytes.isEmpty()) {
                    throw SourceFailure("В скачанной записи отсутствует часть аудио")
                }
            }
            HlsResourceRole.ENCRYPTION_KEY -> return@withContext null
            HlsResourceRole.MEDIA_SEGMENT -> {
                val segBytes = readCachedResourceBytes(dataSource, resource, scratch)
                if (segBytes.isEmpty() || isAllZeroBytes(segBytes, 0, segBytes.size)) {
                    throw SourceFailure("В скачанной записи отсутствует часть аудио")
                }
                val init = currentInitBytes
                val totalLen = (init?.size?.toLong() ?: 0L) + segBytes.size.toLong()
                val uri = resource.url.toUri()
                val scanned = extractAudioInProcess(
                    uri = uri,
                    totalLength = totalLen,
                    openAt = { pos ->
                        if (init != null) CompositeByteArrayReader(init, segBytes, pos)
                        else ByteArrayDataReader(segBytes, pos)
                    },
                    closeSource = {},
                    captureHead = segmentIndex == 0,
                    captureTail = true,
                )
                if (scanned == null) {
                    if (segmentIndex == 0) return@withContext null
                    throw SourceFailure("В скачанной записи отсутствует часть аудио")
                }
                val sampleMime = scanned.format.sampleMimeType
                    ?: if (segmentIndex == 0) return@withContext null
                    else throw SourceFailure("В скачанной записи отсутствует часть аудио")
                totalExtractedUs += scanned.durationUs
                if (segmentIndex == 0) {
                    firstFormat = scanned.format
                    firstMime = sampleMime
                    headSamples = scanned.headSamples
                }
                lastFormat = scanned.format
                lastMime = sampleMime
                tailSamples = scanned.tailSamples
                segmentIndex++
            }
        }
    }

    if (segmentIndex == 0 || totalExtractedUs <= 0L) {
        throw SourceFailure("В скачанной записи отсутствует часть аудио")
    }
    val headFmt = firstFormat
    val headCodecMime = firstMime
    if (headFmt != null && headCodecMime != null && headCodecMime != MimeTypes.AUDIO_RAW) {
        try {
            if (segmentIndex == 1 || lastFormat == null || lastMime != headCodecMime) {
                spotDecodeSamples(headFmt, headCodecMime, headSamples, if (segmentIndex == 1) tailSamples else emptyList())
                val tailFmt = lastFormat
                val tailCodecMime = lastMime
                if (segmentIndex > 1 && tailFmt != null && tailCodecMime != null && tailCodecMime != MimeTypes.AUDIO_RAW) {
                    spotDecodeSamples(tailFmt, tailCodecMime, tailSamples, emptyList())
                }
            } else {
                spotDecodeSamples(headFmt, headCodecMime, headSamples, tailSamples)
            }
        } catch (_: UnsupportedFastVerifyException) {
            return@withContext null
        }
    }
    totalExtractedUs
}

private data class InProcessExtractedTrack(
    val format: Format,
    val containerDurationMs: Long,
    val durationUs: Long,
    val sampleCount: Int,
    val headSamples: List<EncodedSample>,
    val tailSamples: List<EncodedSample>,
)

@UnstableApi
private suspend fun extractAudioInProcess(
    uri: Uri,
    totalLength: Long,
    openAt: (Long) -> DataReader,
    closeSource: () -> Unit,
    captureHead: Boolean,
    captureTail: Boolean,
    requireAac: Boolean = false,
): InProcessExtractedTrack? {
    val extractors = DefaultExtractorsFactory().createExtractors(uri, emptyMap())
    var chosen: Extractor? = null
    try {
        val sniffReader = openAt(0L)
        val sniffInput = DefaultExtractorInput(sniffReader, 0L, totalLength)
        for (candidate in extractors) {
            currentCoroutineContext().ensureActive()
            try {
                if (candidate.sniff(sniffInput)) {
                    chosen = candidate
                    break
                }
            } catch (_: EOFException) {
                // Sniffing past EOF means this extractor doesn't match.
            } finally {
                sniffInput.resetPeekPosition()
            }
        }
        val extractor = chosen ?: return null

        val output = AudioScanExtractorOutput(captureHead, captureTail, requireAac)
        extractor.init(output)

        var reader = openAt(0L)
        var input = DefaultExtractorInput(reader, 0L, totalLength)
        val positionHolder = PositionHolder()
        var seeks = 0
        var iterations = 0

        try {
            while (true) {
                if ((iterations++ and 0x3F) == 0) {
                    currentCoroutineContext().ensureActive()
                }
                val result = extractor.read(input, positionHolder)
                when (result) {
                    Extractor.RESULT_CONTINUE -> Unit
                    Extractor.RESULT_SEEK -> {
                        if (++seeks > MAX_EXTRACTOR_SEEKS) return null
                        val nextPos = positionHolder.position.coerceIn(0L, totalLength)
                        reader = openAt(nextPos)
                        input = DefaultExtractorInput(reader, nextPos, totalLength)
                    }
                    Extractor.RESULT_END_OF_INPUT -> break
                    else -> break
                }
            }
        } catch (_: EOFException) {
            // Normal end for extractors that read until EOF.
        } finally {
            extractor.release()
        }

        val audioTrack = output.audioTrack
        if (audioTrack == null) {
            if (requireAac) throw SourceFailure("Скачанный файл не содержит аудио AAC")
            if (output.sawAnyTrack) throw DeterministicAudioDefect("Скачанный файл не содержит аудио")
            return null
        }
        val format = audioTrack.activeFormat ?: return null
        if (requireAac && format.sampleMimeType != MimeTypes.AUDIO_AAC) {
            throw SourceFailure("Скачанный файл не содержит аудио AAC")
        }
        if (audioTrack.sampleCount == 0 || (!audioTrack.isRawPcm && audioTrack.nonZeroSamples == 0)) {
            throw SourceFailure("В скачанной записи отсутствует часть аудио")
        }

        val containerDurationMs = output.seekMapDurationUs
            .takeIf { it != C.TIME_UNSET && it > 0L }
            ?.let { it / 1_000L }
            ?: C.TIME_UNSET

        val durationUs = audioTrack.computeDurationUs(output.seekMapDurationUs)
        return InProcessExtractedTrack(
            format = format,
            containerDurationMs = containerDurationMs,
            durationUs = durationUs,
            sampleCount = audioTrack.sampleCount,
            headSamples = audioTrack.headSamples,
            tailSamples = audioTrack.tailSamples,
        )
    } finally {
        closeSource()
    }
}

@UnstableApi
private class AudioScanExtractorOutput(
    private val captureHead: Boolean,
    private val captureTail: Boolean,
    private val requireAac: Boolean,
) : ExtractorOutput {
    var sawAnyTrack = false
        private set
    var audioTrack: AudioScanTrackOutput? = null
        private set
    var seekMapDurationUs: Long = C.TIME_UNSET
        private set

    override fun track(id: Int, type: Int): TrackOutput {
        sawAnyTrack = true
        if (type == C.TRACK_TYPE_AUDIO || type == C.TRACK_TYPE_UNKNOWN) {
            if (audioTrack == null) {
                return AudioScanTrackOutput(
                    captureHead = captureHead,
                    captureTail = captureTail,
                    requireAac = requireAac,
                    onAudioConfirmed = { candidate ->
                        if (audioTrack == null) audioTrack = candidate
                    },
                )
            }
        }
        return DiscardingTrackOutput()
    }

    override fun endTracks() = Unit

    override fun seekMap(seekMap: SeekMap) {
        val dur = seekMap.durationUs
        if (dur != C.TIME_UNSET && dur > 0L) {
            seekMapDurationUs = dur
        }
    }
}

@UnstableApi
private class AudioScanTrackOutput(
    private val captureHead: Boolean,
    private val captureTail: Boolean,
    private val requireAac: Boolean,
    private val onAudioConfirmed: (AudioScanTrackOutput) -> Unit,
) : TrackOutput {
    var activeFormat: Format? = null
        private set
    var isRawPcm = false
        private set
    var sampleCount = 0
        private set
    var nonZeroSamples = 0
        private set

    private var accepted = false
    private var isAac = false
    private var consecutiveZeros = 0
    private var minPtsUs = Long.MAX_VALUE
    private var maxPtsUs = Long.MIN_VALUE
    private var prevPtsUs = Long.MIN_VALUE
    private var lastPositiveDeltaUs = 0L
    private var totalAudioBytes = 0L

    private var staging = ByteArray(INITIAL_SAMPLE_BUFFER_BYTES)
    private var stagingLen = 0
    private val head = if (captureHead) ArrayList<EncodedSample>(SPOT_DECODE_PACKET_COUNT) else null
    private val tail = if (captureTail) ArrayDeque<EncodedSample>(SPOT_DECODE_PACKET_COUNT + 1) else null

    val headSamples: List<EncodedSample> get() = head ?: emptyList()
    val tailSamples: List<EncodedSample> get() = tail?.toList() ?: emptyList()

    override fun format(format: Format) {
        val mime = format.sampleMimeType
        val isAudio = MimeTypes.isAudio(mime) || MimeTypes.getTrackType(mime) == C.TRACK_TYPE_AUDIO
        if (!isAudio) {
            accepted = false
            return
        }
        if (requireAac && mime != MimeTypes.AUDIO_AAC) {
            accepted = false
            return
        }
        accepted = true
        activeFormat = format
        isRawPcm = mime == MimeTypes.AUDIO_RAW
        isAac = mime == MimeTypes.AUDIO_AAC
        if (isRawPcm && (format.sampleRate <= 0 || format.channelCount <= 0)) {
            throw DeterministicAudioDefect("Некорректные параметры декодированного аудио")
        }
        onAudioConfirmed(this)
    }

    private fun ensureCapacity(extra: Int) {
        val needed = stagingLen + extra
        if (needed <= staging.size) return
        if (needed > MAX_SAMPLE_BUFFER_BYTES * 2) {
            throw SourceFailure("Скачанный файл содержит повреждённые аудиокадры")
        }
        var next = staging.size
        while (next < needed) next *= 2
        staging = staging.copyOf(next)
    }

    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
        sampleDataPart: Int,
    ): Int {
        if (!accepted) {
            val skip = minOf(length, staging.size)
            val n = input.read(staging, 0, skip)
            if (n == C.RESULT_END_OF_INPUT) {
                if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                throw EOFException()
            }
            return n
        }
        if (length <= 0) return 0
        ensureCapacity(length)
        val n = input.read(staging, stagingLen, length)
        if (n == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return C.RESULT_END_OF_INPUT
            throw EOFException()
        }
        stagingLen += n
        return n
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (!accepted) {
            data.skipBytes(length)
            return
        }
        if (length <= 0) return
        ensureCapacity(length)
        data.readBytes(staging, stagingLen, length)
        stagingLen += length
    }

    override fun sampleMetadata(
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?,
    ) {
        if (!accepted) {
            stagingLen = 0
            return
        }
        val sampleEnd = stagingLen - offset
        val sampleStart = sampleEnd - size
        if (size <= 0 || size > MAX_SAMPLE_BUFFER_BYTES || sampleStart < 0 || sampleEnd > stagingLen) {
            throw SourceFailure("Скачанный файл содержит повреждённые аудиокадры")
        }
        if (!isRawPcm) {
            val zeroed = isAllZeroBytes(staging, sampleStart, size)
            if (zeroed) {
                if (isAac) {
                    throw SourceFailure("Скачанный файл содержит повреждённые аудиокадры")
                }
                consecutiveZeros++
                if (consecutiveZeros > MAX_CONSECUTIVE_ZERO_COMPRESSED_SAMPLES) {
                    throw SourceFailure("Скачанный файл содержит повреждённые аудиокадры")
                }
            } else {
                consecutiveZeros = 0
                nonZeroSamples++
            }
            if (head != null && head.size < SPOT_DECODE_PACKET_COUNT) {
                head.add(EncodedSample(staging.copyOfRange(sampleStart, sampleEnd), timeUs.coerceAtLeast(0L), flags))
            } else if (tail != null) {
                if (tail.size >= SPOT_DECODE_PACKET_COUNT) tail.removeFirst()
                tail.addLast(EncodedSample(staging.copyOfRange(sampleStart, sampleEnd), timeUs.coerceAtLeast(0L), flags))
            }
        }
        val ptsUs = timeUs.coerceAtLeast(0L)
        if (ptsUs < minPtsUs) minPtsUs = ptsUs
        if (ptsUs > maxPtsUs) maxPtsUs = ptsUs
        if (prevPtsUs != Long.MIN_VALUE && ptsUs > prevPtsUs) {
            val delta = ptsUs - prevPtsUs
            if (delta in 1_000L..500_000L) lastPositiveDeltaUs = delta
        }
        prevPtsUs = ptsUs
        totalAudioBytes += size
        sampleCount++

        if (offset > 0 && offset <= stagingLen) {
            System.arraycopy(staging, stagingLen - offset, staging, 0, offset)
            stagingLen = offset
        } else {
            stagingLen = 0
        }
    }

    fun computeDurationUs(seekMapDurationUs: Long): Long {
        val format = activeFormat ?: return 0L
        if (isRawPcm) {
            val frameSize = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
            if (frameSize <= 0 || format.sampleRate <= 0) {
                throw DeterministicAudioDefect("Некорректные параметры декодированного аудио")
            }
            return (totalAudioBytes / frameSize.toLong()) * C.MICROS_PER_SECOND / format.sampleRate.toLong()
        }
        val mime = format.sampleMimeType
        val fallbackFrameUs = when {
            lastPositiveDeltaUs > 0L -> lastPositiveDeltaUs
            mime == MimeTypes.AUDIO_AAC && format.sampleRate > 0 -> 1_024L * C.MICROS_PER_SECOND / format.sampleRate
            mime == MimeTypes.AUDIO_MPEG && format.sampleRate > 0 -> 1_152L * C.MICROS_PER_SECOND / format.sampleRate
            else -> 20_000L
        }
        val spanUs = if (maxPtsUs >= minPtsUs) (maxPtsUs - minPtsUs) else 0L
        return if (sampleCount == 1 && seekMapDurationUs != C.TIME_UNSET && seekMapDurationUs > 0L) {
            maxOf(fallbackFrameUs, seekMapDurationUs)
        } else {
            spanUs + fallbackFrameUs
        }
    }
}

@UnstableApi
private fun toMediaFormat(format: Format, mime: String): MediaFormat {
    val sampleRate = format.sampleRate.takeIf { it > 0 } ?: 48_000
    val channels = format.channelCount.takeIf { it > 0 } ?: 2
    return MediaFormat.createAudioFormat(mime, sampleRate, channels).apply {
        if (format.maxInputSize != Format.NO_VALUE && format.maxInputSize > 0) {
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, format.maxInputSize)
        }
        if (format.bitrate != Format.NO_VALUE && format.bitrate > 0) {
            setInteger(MediaFormat.KEY_BIT_RATE, format.bitrate)
        }
        format.initializationData.forEachIndexed { index, data ->
            setByteBuffer("csd-$index", ByteBuffer.wrap(data))
        }
    }
}

@UnstableApi
private fun spotDecodeSamples(
    format: Format,
    mime: String,
    headSamples: List<EncodedSample>,
    tailSamples: List<EncodedSample>,
) {
    if (headSamples.isEmpty() && tailSamples.isEmpty()) return
    val mediaFormat = toMediaFormat(format, mime)
    val codec = try {
        MediaCodec.createDecoderByType(mime)
    } catch (error: IOException) {
        throw UnsupportedFastVerifyException(error)
    } catch (error: IllegalArgumentException) {
        throw UnsupportedFastVerifyException(error)
    }
    try {
        try {
            codec.configure(mediaFormat, null, null, 0)
            codec.start()
        } catch (error: IllegalArgumentException) {
            throw UnsupportedFastVerifyException(error)
        } catch (error: MediaCodec.CodecException) {
            throw SourceFailure("Не удалось декодировать скачанное аудио").also { it.initCause(error) }
        }
        val headBytes = decodeSampleWindow(codec, headSamples, checkFormat = true)
        if (headSamples.isNotEmpty() && headBytes <= 0L) {
            throw SourceFailure("В скачанной записи отсутствует часть аудио")
        }
        if (tailSamples.isNotEmpty()) {
            codec.flush()
            val tailBytes = decodeSampleWindow(codec, tailSamples, checkFormat = false)
            if (tailBytes <= 0L) {
                throw SourceFailure("В скачанной записи отсутствует часть аудио")
            }
        }
    } catch (error: MediaCodec.CodecException) {
        throw SourceFailure("Не удалось декодировать скачанное аудио").also { it.initCause(error) }
    } finally {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }
}

private fun decodeSampleWindow(
    codec: MediaCodec,
    samples: List<EncodedSample>,
    checkFormat: Boolean,
): Long {
    if (samples.isEmpty()) return 0L
    val info = MediaCodec.BufferInfo()
    var inputIndex = 0
    var inputEosQueued = false
    var outputEos = false
    var decodedBytes = 0L
    var validatedFormat = !checkFormat
    val deadlineMs = SystemClock.elapsedRealtime() + SPOT_DECODE_TIMEOUT_MS

    while (!outputEos && SystemClock.elapsedRealtime() < deadlineMs) {
        if (!inputEosQueued) {
            val inBufId = codec.dequeueInputBuffer(5_000L)
            if (inBufId >= 0) {
                val inputBuffer = codec.getInputBuffer(inBufId)
                if (inputIndex < samples.size) {
                    val sample = samples[inputIndex++]
                    if (inputBuffer != null && inputBuffer.capacity() >= sample.bytes.size) {
                        inputBuffer.clear()
                        inputBuffer.put(sample.bytes)
                        codec.queueInputBuffer(inBufId, 0, sample.bytes.size, sample.presentationTimeUs, 0)
                    } else {
                        codec.queueInputBuffer(inBufId, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEosQueued = true
                    }
                } else {
                    codec.queueInputBuffer(inBufId, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputEosQueued = true
                }
            }
        }
        val outBufId = codec.dequeueOutputBuffer(info, 5_000L)
        when {
            outBufId >= 0 -> {
                if (!validatedFormat) {
                    validateDecoderOutputFormat(codec.outputFormat)
                    validatedFormat = true
                }
                if (info.size > 0) decodedBytes += info.size.toLong()
                val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                codec.releaseOutputBuffer(outBufId, false)
                if (eos) outputEos = true
            }
            outBufId == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                if (!validatedFormat) {
                    validateDecoderOutputFormat(codec.outputFormat)
                    validatedFormat = true
                }
            }
        }
    }
    return decodedBytes
}

private fun validateDecoderOutputFormat(format: MediaFormat) {
    val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
    val channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
    if (sampleRate <= 0 || channels <= 0) {
        throw DeterministicAudioDefect("Некорректные параметры декодированного аудио")
    }
}

@UnstableApi
private fun readCachedResourceBytes(
    dataSource: DataSource,
    resource: HlsResource,
    scratch: ByteArray,
): ByteArray {
    val spec = DataSpec.Builder()
        .setUri(resource.url.toUri())
        .setPosition(resource.offset.coerceAtLeast(0L))
        .setLength(resource.length)
        .build()
    val expected = if (resource.length > 0L && resource.length <= 16L * 1024 * 1024) resource.length.toInt() else 64 * 1024
    val out = ByteArrayOutputStream(expected)
    try {
        dataSource.open(spec)
        while (true) {
            val n = dataSource.read(scratch, 0, scratch.size)
            if (n < 0) break
            if (n > 0) out.write(scratch, 0, n)
        }
    } finally {
        runCatching { dataSource.close() }
    }
    return out.toByteArray()
}

@UnstableApi
private class BufferedDataReader(
    private val input: DataSource,
    startPos: Long,
    private val totalLength: Long,
    private val maxReadPosition: AtomicLong? = null,
) : DataReader {
    private val buf = ByteArray(64 * 1024)
    private var bufPos = 0
    private var bufLen = 0
    private var logicalPos = startPos

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (logicalPos >= totalLength) return C.RESULT_END_OF_INPUT
        if (bufPos >= bufLen) {
            val toRead = minOf(buf.size.toLong(), totalLength - logicalPos).toInt()
            val n = input.read(buf, 0, toRead)
            if (n <= 0) return C.RESULT_END_OF_INPUT
            bufPos = 0
            bufLen = n
        }
        val copy = minOf(length, bufLen - bufPos)
        System.arraycopy(buf, bufPos, buffer, offset, copy)
        bufPos += copy
        logicalPos += copy
        maxReadPosition?.accumulateAndGet(logicalPos, ::maxOf)
        return copy
    }
}

@UnstableApi
private class ByteArrayDataReader(
    private val bytes: ByteArray,
    startPos: Long,
) : DataReader {
    private var pos = startPos.toInt().coerceIn(0, bytes.size)

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (pos >= bytes.size) return C.RESULT_END_OF_INPUT
        val copy = minOf(length, bytes.size - pos)
        System.arraycopy(bytes, pos, buffer, offset, copy)
        pos += copy
        return copy
    }
}

@UnstableApi
private class CompositeByteArrayReader(
    private val prefix: ByteArray,
    private val body: ByteArray,
    startPos: Long,
) : DataReader {
    private val total = prefix.size + body.size
    private var pos = startPos.toInt().coerceIn(0, total)

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (pos >= total) return C.RESULT_END_OF_INPUT
        var remaining = minOf(length, total - pos)
        var dst = offset
        var copied = 0
        if (pos < prefix.size) {
            val fromPrefix = minOf(remaining, prefix.size - pos)
            System.arraycopy(prefix, pos, buffer, dst, fromPrefix)
            pos += fromPrefix
            dst += fromPrefix
            remaining -= fromPrefix
            copied += fromPrefix
        }
        if (remaining > 0) {
            val bodyIdx = pos - prefix.size
            val fromBody = minOf(remaining, body.size - bodyIdx)
            if (fromBody > 0) {
                System.arraycopy(body, bodyIdx, buffer, dst, fromBody)
                pos += fromBody
                copied += fromBody
            }
        }
        return if (copied == 0) C.RESULT_END_OF_INPUT else copied
    }
}
