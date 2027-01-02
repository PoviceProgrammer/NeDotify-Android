package ru.nedotify.app.player

import android.graphics.Bitmap
import androidx.media3.common.util.UnstableApi
import coil3.request.CachePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import ru.nedotify.app.data.ImageHttp
import ru.nedotify.app.downloads.warmTrackArtworkCache
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.ExecutionException

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
class CoilBitmapLoaderTest {

    private fun testLoader(
        offline: () -> Boolean = { false },
        filesDir: File? = null,
        scope: CoroutineScope,
        maxDimensionPx: Int = CoilBitmapLoader.DEFAULT_MAX_DIMENSION_PX,
        fetchImage: suspend (ArtworkRequestSpec) -> Bitmap = { error("not expected") },
        decodeBytes: suspend (ByteArray, Int) -> Bitmap = { _, _ -> error("not expected") },
    ): CoilBitmapLoader = CoilBitmapLoader(
        maxDimensionPx = maxDimensionPx,
        isOffline = offline,
        filesDir = filesDir,
        scope = scope,
        ownsScope = false,
        fetchImage = fetchImage,
        decodeBytes = decodeBytes,
    )

    @Test
    fun `online https artwork uses memory disk and network caches`() {
        val spec = resolveArtworkRequest(
            uriString = "https://cdn.example.com/cover.jpg",
            offline = false,
            filesDir = null,
        )
        assertNotNull(spec)
        assertEquals("https://cdn.example.com/cover.jpg", spec!!.model)
        assertEquals("https", spec.scheme)
        assertEquals(CachePolicy.ENABLED, spec.memoryCachePolicy)
        assertEquals(CachePolicy.ENABLED, spec.diskCachePolicy)
        assertEquals(CachePolicy.ENABLED, spec.networkCachePolicy)
        assertEquals(512, spec.maxDimensionPx)
    }

    @Test
    fun `offline https artwork keeps memory and disk cache enabled and disables network`() {
        val spec = resolveArtworkRequest(
            uriString = "https://cdn.example.com/cover.jpg",
            offline = true,
            filesDir = null,
        )
        assertNotNull(spec)
        assertEquals("https://cdn.example.com/cover.jpg", spec!!.model)
        assertEquals("https", spec.scheme)
        assertEquals(CachePolicy.ENABLED, spec.memoryCachePolicy)
        assertEquals(CachePolicy.ENABLED, spec.diskCachePolicy)
        assertEquals(CachePolicy.DISABLED, spec.networkCachePolicy)
    }

    @Test
    fun `local content and private artwork file schemes remain allowed in offline mode`() {
        val root = Files.createTempDirectory("coil-loader-artwork").toFile()
        try {
            val artworkDir = File(root, "artwork").apply { mkdirs() }
            val fileUri = File(artworkDir, "b".repeat(64) + ".img").toURI().toString()

            val fileSpec = resolveArtworkRequest(fileUri, offline = true, filesDir = root)
            assertNotNull(fileSpec)
            assertEquals("file", fileSpec!!.scheme)
            assertEquals(CachePolicy.ENABLED, fileSpec.diskCachePolicy)
            assertEquals(CachePolicy.DISABLED, fileSpec.networkCachePolicy)

            val contentSpec = resolveArtworkRequest(
                "content://media/external/audio/albumart/42",
                offline = true,
                filesDir = root,
            )
            assertNotNull(contentSpec)
            assertEquals("content", contentSpec!!.scheme)
            assertEquals(CachePolicy.ENABLED, contentSpec.diskCachePolicy)
            assertEquals(CachePolicy.DISABLED, contentSpec.networkCachePolicy)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `disallowed and unsafe schemes are rejected`() {
        val root = Files.createTempDirectory("coil-loader-reject").toFile()
        try {
            val invalid = listOf(
                "",
                "   ",
                "http://cdn.example.com/cover.jpg",
                "file:///etc/passwd",
                File(root, "a".repeat(64) + ".img").toURI().toString(),
                File(root, "artwork/other.jpg").toURI().toString(),
                "https://user:secret@cdn.example.com/cover.jpg",
                "https:///missing-host.jpg",
                "content:/missing-authority",
                "javascript:alert(1)",
                "data:image/png;base64,AA==",
                "https://cdn.example.com/" + "x".repeat(8192),
            )
            for (uri in invalid) {
                assertNull("Expected rejection for $uri", resolveArtworkRequest(uri, offline = false, filesDir = root))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `bitmap dimensions are bounded proportionally to maxDimensionPx`() {
        assertEquals(256 to 256, boundBitmapDimensions(256, 256, 512))
        assertEquals(512 to 256, boundBitmapDimensions(2048, 1024, 512))
        assertEquals(256 to 512, boundBitmapDimensions(1000, 2000, 512))
        assertEquals(512 to 1, boundBitmapDimensions(10_000, 1, 512))
    }

    @Test
    fun `decodeBitmap rejects empty and oversized byte arrays without invoking decoder`() = runTest {
        var decoderCalled = false
        val loader = testLoader(
            scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
            decodeBytes = { _, _ ->
                decoderCalled = true
                error("should not be called")
            },
        )

        val emptyFuture = loader.decodeBitmap(ByteArray(0))
        assertTrue(emptyFuture.isDone)
        try {
            emptyFuture.get()
            fail("Expected ExecutionException for empty bytes")
        } catch (expected: ExecutionException) {
            assertTrue(expected.cause is IllegalArgumentException)
        }

        val oversized = ByteArray(ImageHttp.MAX_IMAGE_BYTES.toInt() + 1)
        val oversizedFuture = loader.decodeBitmap(oversized)
        assertTrue(oversizedFuture.isDone)
        try {
            oversizedFuture.get()
            fail("Expected ExecutionException for oversized bytes")
        } catch (expected: ExecutionException) {
            assertTrue(expected.cause is IllegalArgumentException)
        }

        assertFalse(decoderCalled)
    }

    @Test
    fun `decodeBitmap propagates decoder failure asynchronously`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val loader = testLoader(
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            decodeBytes = { _, _ -> throw IOException("corrupt image") },
        )

        val future = loader.decodeBitmap(byteArrayOf(1, 2, 3))
        assertFalse(future.isDone)
        advanceUntilIdle()
        assertTrue(future.isDone)
        try {
            future.get()
            fail("Expected ExecutionException")
        } catch (expected: ExecutionException) {
            assertTrue(expected.cause is IOException)
        }
    }

    @Test
    fun `cancelling ListenableFuture cancels underlying decode coroutine`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        val loader = testLoader(
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            decodeBytes = { _, _ ->
                started.complete(Unit)
                try {
                    CompletableDeferred<Bitmap>().await()
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                }
            },
        )

        val future = loader.decodeBitmap(byteArrayOf(1, 2, 3))
        advanceUntilIdle()
        assertTrue(started.isCompleted)
        assertFalse(future.isDone)

        assertTrue(future.cancel(true))
        advanceUntilIdle()
        assertTrue(future.isCancelled)
        assertTrue(cancelled)
    }

    @Test
    fun `supportsMimeType accepts standard image mime types and rejects audio or video`() = runTest {
        val loader = testLoader(scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))
        assertTrue(loader.supportsMimeType("image/jpeg"))
        assertTrue(loader.supportsMimeType("image/png"))
        assertTrue(loader.supportsMimeType("image/webp"))
        assertFalse(loader.supportsMimeType("audio/mpeg"))
        assertFalse(loader.supportsMimeType("video/mp4"))
    }

    @Test
    fun `warmTrackArtworkCache skips non-https or offline and swallows fetch failures`() = runTest {
        val fetched = mutableListOf<String>()
        val root = Files.createTempDirectory("warm-cache").toFile()
        try {
            val localArtwork = File(File(root, "artwork").apply { mkdirs() }, "c".repeat(64) + ".img").toURI().toString()
            warmTrackArtworkCache("", { false }, root) { fetched += it }
            warmTrackArtworkCache("http://insecure.example/a.jpg", { false }, root) { fetched += it }
            warmTrackArtworkCache(localArtwork, { false }, root) { fetched += it }
            warmTrackArtworkCache("https://cdn.example.com/a.jpg", { true }, root) { fetched += it }
            assertTrue(fetched.isEmpty())

            warmTrackArtworkCache("https://cdn.example.com/a.jpg", { false }, root) { fetched += it }
            assertEquals(listOf("https://cdn.example.com/a.jpg"), fetched)

            // Fetch errors must never propagate out of warmTrackArtworkCache.
            warmTrackArtworkCache("https://cdn.example.com/fail.jpg", { false }, root) {
                throw IOException("timeout")
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
