package ru.nedotify.app.data

import android.content.Context
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Path.Companion.toOkioPath
import okio.buffer
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * The HTTP client of the cover art.
 *
 * Coil's own network fetcher falls back to a **stock** `OkHttpClient` when
 * the app installs no image loader of its own: no connect timeout, no read
 * timeout and no bound on the size of the response. A cover is a small
 * image; a server that answers with an endless stream must not be able to
 * fill the heap of the app.
 */
object ImageHttp {
    /** The largest cover the app accepts. */
    const val MAX_IMAGE_BYTES = 4L * 1024 * 1024
    const val CONNECT_TIMEOUT_SECONDS = 10L
    const val READ_TIMEOUT_SECONDS = 15L
    const val CALL_TIMEOUT_SECONDS = 30L

    /** The client: explicit timeouts and a hard cap on the response size. */
    fun client(baseClient: OkHttpClient? = null): OkHttpClient = (baseClient?.newBuilder()?.cache(null) ?: OkHttpClient.Builder())
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .addInterceptor(ResponseSizeLimitInterceptor(MAX_IMAGE_BYTES))
        .build()

    /** The image loader the app installs. */
    fun loader(context: Context, baseClient: OkHttpClient? = null): ImageLoader = ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(client(baseClient))) }
        .memoryCache {
            MemoryCache.Builder()
                .maxSizePercent(context, 0.15)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(java.io.File(context.cacheDir, "image_cache").toOkioPath())
                .maxSizeBytes(100L * 1024 * 1024)
                .build()
        }
        .build()
}

/**
 * Refuses a response that is larger than the cap.
 *
 * The declared length is checked first, so an oversized image is refused
 * before its body is read at all. A body that declares no length is counted
 * while it is read, so a chunked answer cannot slip through.
 */
class ResponseSizeLimitInterceptor(private val maxBytes: Long) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val body = response.body ?: return response
        if (body.contentLength() > maxBytes) {
            response.close()
            throw IOException("The image is larger than $maxBytes bytes")
        }
        return response.newBuilder().body(LimitedResponseBody(body, maxBytes)).build()
    }
}

private class LimitedResponseBody(private val delegate: ResponseBody, private val maxBytes: Long) : ResponseBody() {
    override fun contentType(): MediaType? = delegate.contentType()
    override fun contentLength(): Long = delegate.contentLength()
    override fun source(): BufferedSource {
        val source = delegate.source()
        return object : ForwardingSource(source) {
            private var read = 0L
            override fun read(sink: Buffer, byteCount: Long): Long {
                val count = super.read(sink, byteCount)
                if (count > 0L) {
                    read += count
                    if (read > maxBytes) throw IOException("The image is larger than $maxBytes bytes")
                }
                return count
            }
        }.buffer()
    }
}

private val ARTWORK_FILE_NAME = Regex("[0-9a-f]{64}\\.img")

@Volatile
private var cachedArtworkDirKey: String? = null

@Volatile
private var cachedArtworkDirCanonical: java.io.File? = null

private fun canonicalArtworkDir(filesDir: java.io.File): java.io.File {
    val key = filesDir.path
    val cached = cachedArtworkDirCanonical
    if (cached != null && cachedArtworkDirKey == key) return cached
    return java.io.File(filesDir, "artwork").canonicalFile.also {
        cachedArtworkDirKey = key
        cachedArtworkDirCanonical = it
    }
}

/** Only network artwork and Android media/document URIs may reach the image loader. */
internal fun artworkModel(
    value: String,
    offline: Boolean,
    filesDir: java.io.File? = null,
    allowCachedNetwork: Boolean = false,
): String? {
    if (value.isBlank() || value.length > 8192) return null
    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    return when (uri.scheme?.lowercase(java.util.Locale.ROOT)) {
        "https" -> value.takeIf { (!offline || allowCachedNetwork) && !uri.host.isNullOrBlank() && uri.userInfo == null }
        "content" -> value.takeIf { !uri.authority.isNullOrBlank() }
        "file" -> runCatching {
            val directory = canonicalArtworkDir(filesDir ?: return null)
            if (!uri.authority.isNullOrBlank() || uri.query != null || uri.fragment != null) return null
            val rawPath = uri.path ?: return null
            if (!rawPath.contains("..")) {
                val sep = rawPath.lastIndexOf('/')
                if (sep > 0) {
                    val parentPath = rawPath.substring(0, sep)
                    val fileName = rawPath.substring(sep + 1)
                    if (parentPath == directory.path && ARTWORK_FILE_NAME.matches(fileName)) {
                        return@runCatching value
                    }
                }
            }
            val file = java.io.File(uri).canonicalFile
            value.takeIf { file.parentFile == directory && ARTWORK_FILE_NAME.matches(file.name) }
        }.getOrNull()
        else -> null
    }
}
