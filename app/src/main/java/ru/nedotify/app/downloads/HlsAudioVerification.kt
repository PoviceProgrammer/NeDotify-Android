package ru.nedotify.app.downloads

import android.content.Context
import android.media.MediaCodec
import android.media.metrics.LogSessionId
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.transformer.AssetLoader
import androidx.media3.transformer.Codec
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.SampleConsumer
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import ru.nedotify.app.data.SourceFailure
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private const val NO_OUTPUT_FORMAT_POST_EOS_GRACE_MS = 2_500L
private const val NO_OUTPUT_FORMAT_START_TIMEOUT_MS = 15_000L
private const val PROGRESS_POLL_INTERVAL_MS = 200L

/**
 * Pure state machine governing [verifyDecodedAudio] lifecycle callbacks so that
 * containers ending without audio or without invoking `onOutputFormat` complete
 * immediately rather than stalling until the full decode budget expires.
 */
internal class AudioVerificationState(
    val deferred: CompletableDeferred<Long> = CompletableDeferred(),
) {
    private var expectedTrackCount: Int? = null
    private var addedTrackCount: Int = 0
    private var sawAudioTrack: Boolean = false

    @Volatile var sawOutputFormat: Boolean = false
        private set

    @Volatile var decoderCreated: Boolean = false
        private set

    @Volatile var decoderInputEos: Boolean = false
        private set

    fun onTrackCount(trackCount: Int) {
        expectedTrackCount = trackCount
        if (trackCount <= 0) {
            deferred.completeExceptionally(DeterministicAudioDefect("Скачанный файл не содержит аудио"))
        } else if (addedTrackCount >= trackCount && !sawAudioTrack) {
            deferred.completeExceptionally(DeterministicAudioDefect("Скачанный файл не содержит аудио"))
        }
    }

    fun onTrackAdded(isAudio: Boolean): Boolean {
        addedTrackCount++
        if (isAudio) sawAudioTrack = true
        val expected = expectedTrackCount
        if (expected != null && addedTrackCount >= expected && !sawAudioTrack) {
            deferred.completeExceptionally(DeterministicAudioDefect("Скачанный файл не содержит аудио"))
        }
        return true
    }

    fun onDecoderCreated() {
        decoderCreated = true
    }

    fun onDecoderInputEos() {
        decoderInputEos = true
    }

    fun onDecoderEnded() {
        if (!sawOutputFormat) {
            deferred.complete(0L)
        }
    }

    fun onContainerFinishedWithoutOutputFormat() {
        if (!sawOutputFormat) {
            deferred.complete(0L)
        }
    }

    fun onOutputFormat(frameSize: Int, sampleRate: Int): Boolean {
        sawOutputFormat = true
        if (frameSize <= 0 || sampleRate <= 0) {
            deferred.completeExceptionally(
                DeterministicAudioDefect("Некорректные параметры декодированного аудио")
            )
            return false
        }
        return true
    }

    fun onDecodedEndOfStream(frames: Long, sampleRate: Int) {
        deferred.complete(frames * C.MICROS_PER_SECOND / sampleRate)
    }

    fun onError(error: Throwable) {
        deferred.completeExceptionally(
            if (error is SourceFailure) error
            else SourceFailure("Не удалось декодировать скачанное аудио").also { it.initCause(error) }
        )
    }
}

@UnstableApi
internal fun validateHlsDecodedAudio(
    expectedMs: Long,
    manifestDurationUs: Long,
    decodedUs: Long,
    toleranceUs: Long,
) {
    if (decodedUs <= 0L || (manifestDurationUs > 0L && decodedUs < manifestDurationUs - toleranceUs)) {
        throw SourceFailure("В скачанной записи отсутствует часть аудио")
    }
    audioDurationDefect(expectedMs, decodedUs / 1_000L)?.let { throw DeterministicAudioDefect(it) }
}

@UnstableApi
internal suspend fun verifyDecodedAudio(
    context: Context,
    item: MediaItem,
    source: DefaultMediaSourceFactory,
): Long {
    val thread = HandlerThread("nedotify-audio-verify").apply { start() }
    val looper = thread.looper
    val handler = Handler(looper)
    val state = AudioVerificationState()
    val processed = state.deferred
    val loaderRef = AtomicReference<AssetLoader?>(null)
    val cancelled = AtomicBoolean(false)
    val released = CountDownLatch(1)
    val eosGuardScheduled = AtomicBoolean(false)

    fun schedulePostEosNoOutputGuard() {
        if (!eosGuardScheduled.compareAndSet(false, true)) return
        handler.postDelayed(
            {
                if (!cancelled.get() && !processed.isCompleted && !state.sawOutputFormat) {
                    state.onContainerFinishedWithoutOutputFormat()
                }
            },
            NO_OUTPUT_FORMAT_POST_EOS_GRACE_MS,
        )
    }

    val listener = object : AssetLoader.Listener {
        override fun onDurationUs(durationUs: Long) = Unit
        override fun onTrackCount(trackCount: Int) {
            state.onTrackCount(trackCount)
        }

        override fun onTrackAdded(inputFormat: Format, supportedOutputTypes: Int): Boolean {
            val isAudio = MimeTypes.isAudio(inputFormat.sampleMimeType) ||
                MimeTypes.getTrackType(inputFormat.sampleMimeType) == C.TRACK_TYPE_AUDIO
            return state.onTrackAdded(isAudio)
        }

        override fun onError(exportException: ExportException) {
            state.onError(exportException)
        }

        override fun onOutputFormat(format: Format): SampleConsumer {
            val frameSize = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
            if (!state.onOutputFormat(frameSize, format.sampleRate)) {
                return object : SampleConsumer {
                    private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
                        .apply { data = ByteBuffer.allocate(0) }
                    override fun getInputBuffer() = buffer
                    override fun queueInputBuffer(): Boolean {
                        buffer.clear()
                        return false
                    }
                }
            }
            return object : SampleConsumer {
                private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
                    .apply { data = ByteBuffer.allocate(0) }
                private var frames = 0L
                override fun getInputBuffer() = buffer
                override fun queueInputBuffer(): Boolean {
                    if (buffer.isEndOfStream) {
                        state.onDecodedEndOfStream(frames, format.sampleRate)
                    } else {
                        frames += checkNotNull(buffer.data).remaining() / frameSize
                    }
                    buffer.clear()
                    return true
                }
            }
        }
    }

    val baseDecoderFactory = DefaultDecoderFactory.Builder(context).build()
    val observingDecoderFactory = object : Codec.DecoderFactory {
        override fun createForAudioDecoding(format: Format, logSessionId: LogSessionId?): Codec {
            state.onDecoderCreated()
            val delegate = baseDecoderFactory.createForAudioDecoding(format, logSessionId)
            return object : Codec {
                override fun getConfigurationFormat(): Format = delegate.configurationFormat
                override fun getName(): String = delegate.name
                override fun getInputSurface(): Surface = delegate.inputSurface
                override fun getMaxPendingFrameCount(): Int = delegate.maxPendingFrameCount
                override fun maybeDequeueInputBuffer(inputBuffer: DecoderInputBuffer): Boolean =
                    delegate.maybeDequeueInputBuffer(inputBuffer)

                override fun queueInputBuffer(inputBuffer: DecoderInputBuffer) {
                    val isEos = inputBuffer.isEndOfStream
                    delegate.queueInputBuffer(inputBuffer)
                    if (isEos) {
                        state.onDecoderInputEos()
                        schedulePostEosNoOutputGuard()
                    }
                }

                override fun signalEndOfInputStream() {
                    delegate.signalEndOfInputStream()
                    state.onDecoderInputEos()
                    schedulePostEosNoOutputGuard()
                }

                override fun getInputFormat(): Format = delegate.inputFormat

                override fun getOutputFormat(): Format? {
                    val out = delegate.getOutputFormat()
                    if (out == null && delegate.isEnded) {
                        state.onDecoderEnded()
                    }
                    return out
                }

                override fun getOutputBuffer(): ByteBuffer? = delegate.outputBuffer
                override fun getOutputBufferInfo(): MediaCodec.BufferInfo? = delegate.outputBufferInfo
                override fun releaseOutputBuffer(render: Boolean) = delegate.releaseOutputBuffer(render)
                override fun releaseOutputBuffer(renderTimestampNs: Long) = delegate.releaseOutputBuffer(renderTimestampNs)

                override fun isEnded(): Boolean {
                    val ended = delegate.isEnded
                    if (ended) state.onDecoderEnded()
                    return ended
                }

                override fun release() {
                    if (state.decoderInputEos && !state.sawOutputFormat) {
                        state.onDecoderEnded()
                    }
                    delegate.release()
                }
            }
        }

        override fun createForVideoDecoding(
            format: Format,
            outputSurface: Surface,
            requestSdrToneMapping: Boolean,
            logSessionId: LogSessionId?,
        ): Codec = baseDecoderFactory.createForVideoDecoding(format, outputSurface, requestSdrToneMapping, logSessionId)
    }

    try {
        val posted = handler.post {
            if (cancelled.get()) return@post
            try {
                val factory = ExoPlayerAssetLoader.Factory(
                    context,
                    observingDecoderFactory,
                    Clock.DEFAULT,
                    source,
                )
                val loader = factory.createAssetLoader(
                    EditedMediaItem.Builder(item).setRemoveVideo(true).build(),
                    looper,
                    listener,
                    AssetLoader.CompositionSettings(Composition.HDR_MODE_KEEP_HDR, false),
                )
                loaderRef.set(loader)
                loader.start()
                val startedAt = SystemClock.elapsedRealtime()
                val holder = ProgressHolder()
                val poll = object : Runnable {
                    override fun run() {
                        if (cancelled.get() || processed.isCompleted || state.sawOutputFormat) return
                        val currentLoader = loaderRef.get() ?: return
                        val progressState = currentLoader.getProgress(holder)
                        val reachedEndWithoutDecoder = !state.decoderCreated &&
                            progressState == Transformer.PROGRESS_STATE_AVAILABLE &&
                            holder.progress >= 100
                        val timedOutWithoutOutputFormat =
                            SystemClock.elapsedRealtime() - startedAt >= NO_OUTPUT_FORMAT_START_TIMEOUT_MS
                        if (reachedEndWithoutDecoder || timedOutWithoutOutputFormat) {
                            state.onContainerFinishedWithoutOutputFormat()
                            return
                        }
                        handler.postDelayed(this, PROGRESS_POLL_INTERVAL_MS)
                    }
                }
                handler.postDelayed(poll, PROGRESS_POLL_INTERVAL_MS)
            } catch (error: Throwable) {
                state.onError(error)
            }
        }
        if (!posted) throw SourceFailure("Не удалось запустить проверку аудио")
        val decodedUs = processed.await()
        if (decodedUs <= 0L) {
            throw SourceFailure("В скачанной записи отсутствует часть аудио")
        }
        return decodedUs
    } finally {
        cancelled.set(true)
        withContext(NonCancellable + Dispatchers.IO) {
            val postedRelease = handler.post {
                try {
                    handler.removeCallbacksAndMessages(null)
                    loaderRef.getAndSet(null)?.release()
                } finally {
                    released.countDown()
                }
            }
            if (postedRelease) {
                released.await(5, TimeUnit.SECONDS)
            }
            thread.quitSafely()
        }
    }
}
