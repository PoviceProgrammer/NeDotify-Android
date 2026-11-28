package ru.nedotify.app.downloads

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.Transformer
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.*
import ru.nedotify.app.data.SourceFailure
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.artworkModel
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

@UnstableApi
internal class AudioFileExporter(private val context: Context) {
    private val journal get() = context.getSharedPreferences("audio-export-publications", Context.MODE_PRIVATE)

    suspend fun reapPublications(isFinished: suspend (UUID) -> Boolean) {
        for ((key, value) in journal.all) {
            val entry = value as? String ?: continue
            val operationId = runCatching { UUID.fromString(entry.substringBefore('|')) }.getOrNull() ?: continue
            if (isFinished(operationId)) {
                val uri = entry.substringAfter('|').toUri()
                if (pending(uri) == true) context.contentResolver.delete(uri, null, null)
                File(context.cacheDir, "audio-export-$operationId.m4a").delete()
                journal.edit { remove(key) }
            }
        }
        for (file in context.cacheDir.listFiles().orEmpty()) {
            val name = file.name
            if (!name.startsWith("audio-export-") || !name.endsWith(".m4a")) continue
            val operationId = runCatching { UUID.fromString(name.removePrefix("audio-export-").removeSuffix(".m4a")) }
                .getOrNull() ?: continue
            if (isFinished(operationId)) file.delete()
        }
    }

    suspend fun export(track: Track, asset: OfflineAsset, storage: DownloadStorage, offline: Boolean,
        operationId: UUID? = null) = withContext(Dispatchers.IO) {
            val recorded = operationId?.let { id ->
                (journal.getString(id.toString(), null) ?: journal.getString(track.id, null))
                    ?.takeIf { it.startsWith("$id|") }
                    ?.substringAfter('|')?.toUri()
            }
            val isPending = recorded?.let(::pending)
            if (isPending == false) return@withContext checkNotNull(recorded)
            val output = if (operationId == null) File.createTempFile("audio-export-", ".m4a", context.cacheDir)
                else File(context.cacheDir, "audio-export-$operationId.m4a")
            try {
                val source = DefaultMediaSourceFactory(storage.factory(asset.id, online = false))
                val input = MediaItem.Builder().setUri(asset.uri).setMimeType(asset.mime.ifBlank { null }).build()
                withTimeoutOrNull(10 * 60_000L) { transcode(input, source, output) }
                    ?: throw SourceFailure("Не удалось подготовить аудиофайл за отведённое время")
                if (output.length() == 0L) throw SourceFailure("Не удалось подготовить аудиофайл")
                writeAudioFileTags(output, track.title, track.artist, track.album, cover(track.coverUrl, offline))
                publish(output, audioExportName(track.artist, track.title), operationId,
                    recorded.takeIf { isPending == true })
            } finally {
                output.delete()
            }
        }

    private suspend fun transcode(input: MediaItem, source: DefaultMediaSourceFactory, output: File): Unit =
        withContext(Dispatchers.Main.immediate) {
            val finished = CompletableDeferred<Unit>()
            val transformer = Transformer.Builder(context)
                .setAssetLoaderFactory(ExoPlayerAssetLoader.Factory(context, DefaultDecoderFactory.Builder(context).build(), Clock.DEFAULT, source))
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setMuxerFactory(InAppMp4Muxer.Factory().setAttemptStreamableOutputEnabled(false))
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        finished.complete(Unit)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        finished.completeExceptionally(
                            SourceFailure("Не удалось преобразовать трек в аудиофайл").also { it.initCause(exportException) })
                    }
                })
                .build()
            try {
                transformer.start(EditedMediaItem.Builder(input).setRemoveVideo(true).build(), output.absolutePath)
                finished.await()
            } finally {
                transformer.cancel()
            }
        }

    private suspend fun cover(url: String, offline: Boolean): ByteArray? {
        val model = artworkModel(url, offline, context.filesDir) ?: return null
        val request = ImageRequest.Builder(context).data(model).size(600, 600).allowHardware(false).build()
        val image = (context.imageLoader.execute(request) as? SuccessResult)?.image ?: return null
        return ByteArrayOutputStream().use { bytes ->
            if (image.toBitmap().compress(Bitmap.CompressFormat.JPEG, 85, bytes)) bytes.toByteArray() else null
        }
    }

    private fun pending(uri: Uri): Boolean? {
        val column = MediaStore.Audio.Media.IS_PENDING
        return context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) != 0 else null
        }
    }

    private suspend fun publish(file: File, name: String, operationId: UUID?, existing: Uri?): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/NeDotify")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = existing ?: resolver.insert(collection, values) ?: throw IOException("Не удалось создать аудиофайл")
        var published = false
        try {
            if (operationId != null) {
                val editor = journal.edit()
                editor.putString(operationId.toString(), "$operationId|$uri")
                if (!editor.commit()) throw IOException("Не удалось сохранить состояние экспорта")
            }
            val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("Не удалось открыть аудиофайл")
            stream.use { destination ->
                file.inputStream().use { source ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val size = source.read(buffer)
                        if (size < 0) break
                        destination.write(buffer, 0, size)
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            val ready = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
            if (resolver.update(uri, ready, null, null) != 1) throw IOException("Не удалось опубликовать аудиофайл")
            published = true
            return uri
        } finally {
            if (!published) runCatching { resolver.delete(uri, null, null) }
        }
    }
}
