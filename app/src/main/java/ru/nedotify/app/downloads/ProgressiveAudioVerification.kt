package ru.nedotify.app.downloads

import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ru.nedotify.app.data.SourceFailure
import java.nio.ByteBuffer

/** Some AAC decoders conceal invalid packets with PCM silence and report normal duration. */
@UnstableApi
internal suspend fun verifyAacSamples(uri: Uri, length: Long, input: DataSource) = withContext(Dispatchers.IO) {
    val extractor = MediaExtractor()
    CachedAudioInput(uri, length, input).use { data ->
        try {
            extractor.setDataSource(data)
            val track = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) == MimeTypes.AUDIO_AAC
            } ?: throw SourceFailure("Скачанный файл не содержит аудио AAC")
            extractor.selectTrack(track)
            val sample = ByteBuffer.allocateDirect(64 * 1024)
            do {
                currentCoroutineContext().ensureActive()
                sample.clear()
                val size = extractor.sampleSize
                if (size !in 1L..sample.capacity().toLong() ||
                    extractor.readSampleData(sample, 0).toLong() != size ||
                    (0 until size.toInt()).none { sample.get(it) != 0.toByte() }
                ) throw SourceFailure("Скачанный файл содержит повреждённые аудиокадры")
            } while (extractor.advance())
        } finally {
            extractor.release()
        }
    }
}

/** Seekable access to the already verified cache ranges. No upstream or temporary copy. */
@UnstableApi
private class CachedAudioInput(
    private val uri: Uri,
    private val length: Long,
    private val input: DataSource,
) : MediaDataSource() {
    private var nextByte = -1L

    override fun getSize(): Long = length

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position >= length) return -1
        if (nextByte != position) {
            close()
            input.open(DataSpec.Builder().setUri(uri).setPosition(position).setLength(length - position).build())
            nextByte = position
        }
        val requested = minOf(size.toLong(), length - position).toInt()
        var read = 0
        while (read < requested) {
            val count = input.read(buffer, offset + read, requested - read)
            if (count <= 0) break
            nextByte += count
            read += count
        }
        return if (read == 0) -1 else read
    }

    @Synchronized
    override fun close() {
        nextByte = -1L
        input.close()
    }
}
