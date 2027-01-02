package ru.nedotify.app.downloads

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.inspector.MetadataRetriever
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.Transformer
import coil3.imageLoader
import coil3.request.CachePolicy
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

internal const val AUDIO_EXPORTS_CACHE_DIR = "audio-exports"
internal const val TRACK_PUBLICATION_PREFIX = "track:"
internal const val PENDING_EXPORT_PREFIX = "pending:"

internal suspend fun publishAudioExportAtomically(
    trackId: String,
    operationId: UUID?,
    readOperationUri: (UUID) -> String?,
    writeOperationUri: (UUID, String) -> Unit,
    readTrackUri: (String) -> String?,
    writeTrackUri: (String, String) -> Unit,
    isPending: (String) -> Boolean?,
    insertPending: () -> String,
    writeToUri: suspend (String) -> Unit,
    markPublished: (String) -> Boolean,
    deleteUri: (String) -> Unit,
    renameBestEffort: (String) -> Unit = {},
): String {
    val recorded = operationId?.let(readOperationUri)
    val recordedPending = recorded?.let(isPending)
    if (recorded != null && recordedPending == false) return recorded
    val previousTrackUri = readTrackUri(trackId)
    val targetUri = if (recorded != null && recordedPending == true) recorded else insertPending()
    var published = false
    try {
        if (operationId != null) {
            writeOperationUri(operationId, targetUri)
        }
        writeToUri(targetUri)
        currentCoroutineContext().ensureActive()
        if (!markPublished(targetUri)) throw IOException("Не удалось опубликовать аудиофайл")
        published = true
        writeTrackUri(trackId, targetUri)
        if (previousTrackUri != null && previousTrackUri != targetUri) {
            runCatching { deleteUri(previousTrackUri) }
            runCatching { renameBestEffort(targetUri) }
        }
        return targetUri
    } finally {
        if (!published) {
            runCatching { deleteUri(targetUri) }
        }
    }
}

internal suspend fun reapExportJournalEntries(
    entries: Map<String, Any?>,
    isFinished: suspend (UUID) -> Boolean,
    isPending: (String) -> Boolean?,
    deleteUri: (String) -> Int,
    deleteTempFiles: (UUID) -> Unit,
    removeJournalKey: (String) -> Unit,
) {
    for ((key, value) in entries) {
        try {
            if (key.startsWith(TRACK_PUBLICATION_PREFIX) || key.startsWith(PENDING_EXPORT_PREFIX)) continue
            val entry = value as? String ?: continue
            val separator = entry.indexOf('|')
            if (separator <= 0) continue
            val operationId = runCatching { UUID.fromString(entry.substring(0, separator)) }.getOrNull() ?: continue
            if (!isFinished(operationId)) continue
            val uriText = entry.substring(separator + 1)
            val confirmedRemoved = if (uriText.isBlank()) {
                true
            } else {
                when (isPending(uriText)) {
                    null, false -> true
                    true -> deleteUri(uriText) > 0 || isPending(uriText) == null
                }
            }
            deleteTempFiles(operationId)
            if (confirmedRemoved) {
                removeJournalKey(key)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Preserve the journal entry across transient ContentResolver or IO failures
            // so a subsequent reap pass can clean up an orphaned IS_PENDING MediaStore row.
        }
    }
}

@UnstableApi
internal class AudioFileExporter(private val context: Context) {
    private val journal get() = context.getSharedPreferences("audio-export-publications", Context.MODE_PRIVATE)

    fun markPendingExport(trackId: String) {
        journal.edit(commit = true) { putBoolean(PENDING_EXPORT_PREFIX + trackId, true) }
    }

    fun clearPendingExport(trackId: String): Boolean {
        val key = PENDING_EXPORT_PREFIX + trackId
        val existed = journal.contains(key)
        journal.edit(commit = true) { remove(key) }
        return existed
    }

    fun isPendingExport(trackId: String): Boolean =
        journal.getBoolean(PENDING_EXPORT_PREFIX + trackId, false)

    fun pendingExportTrackIds(): Set<String> =
        journal.all.entries
            .filter { (key, value) -> key.startsWith(PENDING_EXPORT_PREFIX) && value == true }
            .mapTo(linkedSetOf()) { (key, _) -> key.removePrefix(PENDING_EXPORT_PREFIX) }

    suspend fun reapPublications(isFinished: suspend (UUID) -> Boolean) {
        val exportDir = File(context.cacheDir, AUDIO_EXPORTS_CACHE_DIR)
        reapExportJournalEntries(
            entries = journal.all,
            isFinished = isFinished,
            isPending = { uriText -> pending(uriText.toUri()) },
            deleteUri = { uriText -> context.contentResolver.delete(uriText.toUri(), null, null) },
            deleteTempFiles = { operationId ->
                File(exportDir, "audio-export-$operationId.m4a").delete()
                File(context.cacheDir, "audio-export-$operationId.m4a").delete()
            },
            removeJournalKey = { key -> journal.edit(commit = true) { remove(key) } },
        )
        for (dir in listOf(exportDir, context.cacheDir)) {
            for (file in dir.listFiles().orEmpty()) {
                val name = file.name
                if (!name.startsWith("audio-export-") || !name.endsWith(".m4a")) continue
                val operationId = runCatching { UUID.fromString(name.removePrefix("audio-export-").removeSuffix(".m4a")) }
                    .getOrNull() ?: continue
                if (isFinished(operationId)) file.delete()
            }
        }
    }

    suspend fun export(track: Track, asset: OfflineAsset, storage: DownloadStorage, offline: Boolean,
        operationId: UUID? = null) = withContext(Dispatchers.IO) {
            val recorded = operationId?.let(::readOperationUri)?.toUri()
            if (recorded != null && pending(recorded) == false) return@withContext recorded
            val exportDir = File(context.cacheDir, AUDIO_EXPORTS_CACHE_DIR).apply { mkdirs() }
            val output = if (operationId == null) File.createTempFile("audio-export-", ".m4a", exportDir)
                else File(exportDir, "audio-export-$operationId.m4a")
            try {
                val source = DefaultMediaSourceFactory(storage.factory(asset.id, online = false))
                val input = MediaItem.Builder().setUri(asset.uri).setMimeType(asset.mime.ifBlank { null }).build()
                withTimeoutOrNull(10 * 60_000L) {
                    val preferRemux = canRemuxAac(input, source, asset.mime)
                    transcode(input, source, output, preferRemux)
                }
                    ?: throw SourceFailure("Не удалось подготовить аудиофайл за отведённое время")
                if (output.length() == 0L) throw SourceFailure("Не удалось подготовить аудиофайл")
                writeAudioFileTags(output, track.title, track.artist, track.album, cover(track.coverUrl, offline))
                publish(output, track.id, audioExportName(track.artist, track.title), operationId)
            } finally {
                output.delete()
            }
        }

    private fun readOperationUri(id: UUID): String? =
        journal.getString(id.toString(), null)
            ?.takeIf { it.startsWith("$id|") }
            ?.substringAfter('|')

    private suspend fun canRemuxAac(input: MediaItem, source: DefaultMediaSourceFactory, assetMime: String): Boolean {
        if (assetMime.equals(MimeTypes.AUDIO_AAC, ignoreCase = true)) return true
        return try {
            MetadataRetriever.Builder(context, input).setMediaSourceFactory(source).build().use { retriever ->
                val groups = retriever.retrieveTrackGroups().awaitResult()
                val audioFormats = (0 until groups.length)
                    .map(groups::get)
                    .filter { it.type == C.TRACK_TYPE_AUDIO }
                    .flatMap { group -> (0 until group.length).map(group::getFormat) }
                audioFormats.isNotEmpty() && audioFormats.all { it.sampleMimeType == MimeTypes.AUDIO_AAC }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun transcode(
        input: MediaItem,
        source: DefaultMediaSourceFactory,
        output: File,
        preferRemux: Boolean,
    ) {
        if (preferRemux) {
            try {
                runTransformer(input, source, output, transcodeToAac = false)
                return
            } catch (error: SourceFailure) {
                if (error.cause !is ExportException) throw error
                output.delete()
            }
        }
        runTransformer(input, source, output, transcodeToAac = true)
    }

    private suspend fun runTransformer(
        input: MediaItem,
        source: DefaultMediaSourceFactory,
        output: File,
        transcodeToAac: Boolean,
    ): Unit = withContext(Dispatchers.Main.immediate) {
        val finished = CompletableDeferred<Unit>()
        val builder = Transformer.Builder(context)
            .setAssetLoaderFactory(
                ExoPlayerAssetLoader.Factory(context, DefaultDecoderFactory.Builder(context).build(), Clock.DEFAULT, source)
            )
            .setMuxerFactory(InAppMp4Muxer.Factory().setAttemptStreamableOutputEnabled(false))
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finished.complete(Unit)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    finished.completeExceptionally(
                        SourceFailure("Не удалось преобразовать трек в аудиофайл").also { it.initCause(exportException) }
                    )
                }
            })
        if (transcodeToAac) builder.setAudioMimeType(MimeTypes.AUDIO_AAC)
        val transformer = builder.build()
        try {
            transformer.start(EditedMediaItem.Builder(input).setRemoveVideo(true).build(), output.absolutePath)
            finished.await()
        } finally {
            transformer.cancel()
        }
    }

    private suspend fun cover(url: String, offline: Boolean): ByteArray? {
        val model = artworkModel(url, offline, context.filesDir, allowCachedNetwork = true) ?: return null
        val request = ImageRequest.Builder(context)
            .data(model)
            .size(600, 600)
            .allowHardware(false)
            .diskCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(if (offline) CachePolicy.DISABLED else CachePolicy.ENABLED)
            .build()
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

    private suspend fun publish(file: File, trackId: String, name: String, operationId: UUID?): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/NeDotify")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        return publishAudioExportAtomically(
            trackId = trackId,
            operationId = operationId,
            readOperationUri = ::readOperationUri,
            writeOperationUri = { id, uriText ->
                val editor = journal.edit()
                editor.putString(id.toString(), "$id|$uriText")
                if (!editor.commit()) throw IOException("Не удалось сохранить состояние экспорта")
            },
            readTrackUri = { id -> journal.getString(TRACK_PUBLICATION_PREFIX + id, null) },
            writeTrackUri = { id, uriText ->
                journal.edit().putString(TRACK_PUBLICATION_PREFIX + id, uriText).commit()
            },
            isPending = { uriText -> pending(uriText.toUri()) },
            insertPending = {
                (resolver.insert(collection, values) ?: throw IOException("Не удалось создать аудиофайл")).toString()
            },
            writeToUri = { uriText ->
                val stream = resolver.openOutputStream(uriText.toUri(), "wt")
                    ?: throw IOException("Не удалось открыть аудиофайл")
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
            },
            markPublished = { uriText ->
                val ready = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                resolver.update(uriText.toUri(), ready, null, null) == 1
            },
            deleteUri = { uriText -> resolver.delete(uriText.toUri(), null, null) },
            renameBestEffort = { uriText ->
                val rename = ContentValues().apply { put(MediaStore.Audio.Media.DISPLAY_NAME, name) }
                resolver.update(uriText.toUri(), rename, null, null)
            },
        ).toUri()
    }
}
