package ru.nedotify.app.downloads

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.transformer.AssetLoader
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.SampleConsumer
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

@UnstableApi
internal suspend fun verifyDecodedAudio(
    context: Context,
    item: MediaItem,
    source: DefaultMediaSourceFactory,
    durationUs: Long,
    toleranceUs: Long,
) {
    val thread = HandlerThread("nedotify-audio-verify").apply { start() }
    val looper = thread.looper
    val handler = Handler(looper)
    val processed = CompletableDeferred<Long>()
    val loaderRef = AtomicReference<AssetLoader?>(null)
    val cancelled = AtomicBoolean(false)
    val released = CountDownLatch(1)

    val listener = object : AssetLoader.Listener {
        override fun onDurationUs(durationUs: Long) = Unit
        override fun onTrackCount(trackCount: Int) = Unit
        override fun onTrackAdded(inputFormat: Format, supportedOutputTypes: Int) = true
        override fun onError(exportException: ExportException) {
            processed.completeExceptionally(
                SourceFailure("Не удалось декодировать скачанное аудио").also { it.initCause(exportException) }
            )
        }

        override fun onOutputFormat(format: Format): SampleConsumer {
            val frameSize = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
            if (frameSize <= 0 || format.sampleRate <= 0) {
                processed.completeExceptionally(
                    DeterministicAudioDefect("Некорректные параметры декодированного аудио")
                )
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
                        processed.complete(frames * C.MICROS_PER_SECOND / format.sampleRate)
                    } else {
                        frames += checkNotNull(buffer.data).remaining() / frameSize
                    }
                    buffer.clear()
                    return true
                }
            }
        }
    }

    try {
        val posted = handler.post {
            if (cancelled.get()) return@post
            try {
                val factory = ExoPlayerAssetLoader.Factory(
                    context,
                    DefaultDecoderFactory.Builder(context).build(),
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
            } catch (error: Throwable) {
                processed.completeExceptionally(
                    if (error is SourceFailure) error
                    else SourceFailure("Не удалось декодировать скачанное аудио").also { it.initCause(error) }
                )
            }
        }
        if (!posted) throw SourceFailure("Не удалось запустить проверку аудио")
        val decodedUs = processed.await()
        if (decodedUs <= 0 || decodedUs < durationUs - toleranceUs) {
            throw SourceFailure("В скачанной записи отсутствует часть аудио")
        }
    } finally {
        cancelled.set(true)
        withContext(NonCancellable + Dispatchers.IO) {
            val postedRelease = handler.post {
                try {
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
