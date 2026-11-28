package ru.nedotify.app.downloads

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.media3.database.DatabaseProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.data.MusicNetwork
import ru.nedotify.app.data.Track
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioFileExporterTest {
    @Test fun exportsPlayableTaggedAudioFromOfflineBytes() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = java.nio.file.Files.createTempDirectory(target.cacheDir.toPath(), "export-test-").toFile()
        val context = object : ContextWrapper(target) {
            override fun getFilesDir() = directory
        }
        val database = SQLiteDatabase.create(null)
        val storage = DownloadStorage(context, MusicNetwork(), object : DatabaseProvider {
            override fun getReadableDatabase() = database
            override fun getWritableDatabase() = database
        })
        val id = "fixture:export"
        // A reserved host and an offline factory: only the injected cache span can supply audio.
        val url = "https://example.invalid/test.wav"
        try {
            val wav = wave()
            val key = downloadCacheKey(id, url)
            val hole = storage.cache.startReadWrite(key, 0, wav.size.toLong())
            try {
                val span = storage.cache.startFile(key, 0, wav.size.toLong())
                span.writeBytes(wav)
                storage.cache.commitFile(span, wav.size.toLong())
                val metadata = androidx.media3.datasource.cache.ContentMetadataMutations()
                androidx.media3.datasource.cache.ContentMetadataMutations.setContentLength(metadata, wav.size.toLong())
                storage.cache.applyContentMetadataMutations(key, metadata)
            } finally {
                storage.cache.releaseHoleSpan(hole)
            }
            val artwork = File(File(directory, "artwork").apply { mkdir() }, "${"a".repeat(64)}.img")
            val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(android.graphics.Color.BLUE)
                artwork.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                image.recycle()
            }
            val track = Track(id, "Проверка экспорта", "НеDotify тест", "Проверочный альбом",
                source = "youtube", coverUrl = artwork.toURI().toString())
            val asset = OfflineAsset(id, url, "audio/wav", "test")
            val operation = java.util.UUID.randomUUID()
            val uri = AudioFileExporter(context).export(track, asset, storage, offline = true, operationId = operation)
            try {
                MediaMetadataRetriever().use { media ->
                    media.setDataSource(context, uri)
                    assertEquals(track.title, media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE))
                    assertEquals(track.artist, media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST))
                    assertEquals(track.album, media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM))
                    assertTrue(media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() >= 900)
                    assertNotNull(media.embeddedPicture)
                }
                assertTrue(storage.resourceComplete(key))
                assertEquals(uri, AudioFileExporter(context).export(track, asset, storage, offline = true, operationId = operation))
            } finally {
                context.contentResolver.delete(uri, null, null)
            }
        } finally {
            storage.cache.release()
            database.close()
            directory.deleteRecursively()
        }
    }

    private fun wave(): ByteArray {
        val sampleRate = 44_100
        val dataSize = 2 * sampleRate
        return ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + dataSize); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(sampleRate); putInt(2 * sampleRate)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(dataSize)
            repeat(sampleRate) { putShort((kotlin.math.sin(it * 2 * Math.PI * 440 / sampleRate) * 8192).toInt().toShort()) }
        }.array()
    }
}
