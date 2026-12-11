package ru.nedotify.app.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.graphics.scale
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.BitmapUtil
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.size.Scale
import coil3.toBitmap
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import ru.nedotify.app.data.ImageHttp
import ru.nedotify.app.data.artworkModel
import java.io.File
import java.net.URI
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Resolved Coil request parameters for a validated artwork URI.
 */
internal data class ArtworkRequestSpec(
    val model: String,
    val scheme: String,
    val memoryCachePolicy: CachePolicy,
    val diskCachePolicy: CachePolicy,
    val networkCachePolicy: CachePolicy,
    val maxDimensionPx: Int,
)

/**
 * Media3 [BitmapLoader] backed by Coil's application [coil3.ImageLoader] (`ImageHttp`).
 *
 * Enforces [artworkModel] URI scheme/path security, bounds decoded bitmaps to [maxDimensionPx],
 * always produces software `ARGB_8888` bitmaps safe for Notification/Binder parceling, and blocks
 * network fetches for `https://` artwork when [isOffline] returns `true` while still allowing
 * Coil memory/disk cache hits and local `content://`/`file://` artwork.
 */
@UnstableApi
class CoilBitmapLoader internal constructor(
    private val maxDimensionPx: Int,
    private val isOffline: () -> Boolean,
    private val filesDir: File?,
    private val scope: CoroutineScope,
    private val ownsScope: Boolean,
    private val fetchImage: suspend (ArtworkRequestSpec) -> Bitmap,
    private val decodeBytes: suspend (ByteArray, Int) -> Bitmap,
) : BitmapLoader {

    constructor(
        context: Context,
        isOffline: () -> Boolean,
        maxDimensionPx: Int = DEFAULT_MAX_DIMENSION_PX,
        scope: CoroutineScope? = null,
    ) : this(
        maxDimensionPx = maxDimensionPx,
        isOffline = isOffline,
        filesDir = context.applicationContext.filesDir,
        scope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO),
        ownsScope = scope == null,
        fetchImage = { spec -> fetchWithCoil(context.applicationContext, spec) },
        decodeBytes = { bytes, maxDim -> decodeArtworkBytes(bytes, maxDim) },
    )

    constructor(
        context: Context,
        offline: StateFlow<Boolean>,
        maxDimensionPx: Int = DEFAULT_MAX_DIMENSION_PX,
        scope: CoroutineScope? = null,
    ) : this(
        context = context,
        isOffline = { offline.value },
        maxDimensionPx = maxDimensionPx,
        scope = scope,
    )

    init {
        require(maxDimensionPx > 0) { "maxDimensionPx must be positive" }
    }

    override fun supportsMimeType(mimeType: String): Boolean =
        Util.isBitmapFactorySupportedMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        if (data.isEmpty()) {
            return Futures.immediateFailedFuture(IllegalArgumentException("Empty artwork bytes"))
        }
        if (data.size.toLong() > ImageHttp.MAX_IMAGE_BYTES) {
            return Futures.immediateFailedFuture(
                IllegalArgumentException("Artwork bytes exceed maximum allowed size")
            )
        }
        return launchFuture { decodeBytes(data, maxDimensionPx) }
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val spec = resolveArtworkRequest(
            uriString = uri.toString(),
            offline = isOffline(),
            filesDir = filesDir,
            maxDimensionPx = maxDimensionPx,
        ) ?: return Futures.immediateFailedFuture(
            IllegalArgumentException("Unsupported or disallowed artwork URI")
        )
        return launchFuture { fetchImage(spec) }
    }

    fun release() {
        if (ownsScope) {
            scope.cancel()
        }
    }

    private fun launchFuture(block: suspend () -> Bitmap): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        val job = scope.launch {
            try {
                val bitmap = block()
                ensureActive()
                future.set(bitmap)
            } catch (cancelled: CancellationException) {
                future.cancel(false)
                throw cancelled
            } catch (error: Throwable) {
                future.setException(error)
            }
        }
        future.addListener(
            { if (future.isCancelled) job.cancel() },
            MoreExecutors.directExecutor(),
        )
        return future
    }

    companion object {
        const val DEFAULT_MAX_DIMENSION_PX = 512
    }
}

@OptIn(UnstableApi::class)
internal fun resolveArtworkRequest(
    uriString: String,
    offline: Boolean,
    filesDir: File?,
    maxDimensionPx: Int = CoilBitmapLoader.DEFAULT_MAX_DIMENSION_PX,
): ArtworkRequestSpec? {
    // Pass offline = false here so ImageHttp.artworkModel validates scheme/host/path rules while
    // still permitting cached https:// lookups when offline = true via networkCachePolicy.
    val model = artworkModel(uriString, offline = false, filesDir = filesDir) ?: return null
    val scheme = runCatching { URI(model).scheme?.lowercase(Locale.ROOT) }.getOrNull() ?: return null
    val networkPolicy = if (scheme == "https" && !offline) CachePolicy.ENABLED else CachePolicy.DISABLED
    return ArtworkRequestSpec(
        model = model,
        scheme = scheme,
        memoryCachePolicy = CachePolicy.ENABLED,
        diskCachePolicy = CachePolicy.ENABLED,
        networkCachePolicy = networkPolicy,
        maxDimensionPx = maxDimensionPx,
    )
}

internal fun boundBitmapDimensions(width: Int, height: Int, maxDimensionPx: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0) return 1 to 1
    if (width <= maxDimensionPx && height <= maxDimensionPx) return width to height
    val scale = maxDimensionPx.toFloat() / maxOf(width, height)
    val targetWidth = (width * scale).roundToInt().coerceAtLeast(1)
    val targetHeight = (height * scale).roundToInt().coerceAtLeast(1)
    return targetWidth to targetHeight
}

private suspend fun fetchWithCoil(appContext: Context, spec: ArtworkRequestSpec): Bitmap {
    val request = ImageRequest.Builder(appContext)
        .data(spec.model)
        .size(spec.maxDimensionPx, spec.maxDimensionPx)
        .scale(Scale.FIT)
        .allowHardware(false)
        .bitmapConfig(Bitmap.Config.ARGB_8888)
        .memoryCachePolicy(spec.memoryCachePolicy)
        .diskCachePolicy(spec.diskCachePolicy)
        .networkCachePolicy(spec.networkCachePolicy)
        .build()
    return when (val result = appContext.imageLoader.execute(request)) {
        is SuccessResult -> ensureSoftwareBoundBitmap(
            source = result.image.toBitmap(),
            maxDimensionPx = spec.maxDimensionPx,
            recycleSourceOnCopy = false,
        )
        is ErrorResult -> throw result.throwable
    }
}

@OptIn(UnstableApi::class)
private fun decodeArtworkBytes(bytes: ByteArray, maxDimensionPx: Int): Bitmap {
    val options = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decoded = BitmapUtil.decode(bytes, bytes.size, options, maxDimensionPx)
    return ensureSoftwareBoundBitmap(
        source = decoded,
        maxDimensionPx = maxDimensionPx,
        recycleSourceOnCopy = true,
    )
}

private fun ensureSoftwareBoundBitmap(
    source: Bitmap,
    maxDimensionPx: Int,
    recycleSourceOnCopy: Boolean,
): Bitmap {
    val (targetWidth, targetHeight) = boundBitmapDimensions(source.width, source.height, maxDimensionPx)
    val needsSoftwareCopy = source.config == Bitmap.Config.HARDWARE || source.config != Bitmap.Config.ARGB_8888
    val needsScale = targetWidth != source.width || targetHeight != source.height
    if (!needsSoftwareCopy && !needsScale) return source

    val software = if (needsSoftwareCopy) {
        source.copy(Bitmap.Config.ARGB_8888, false)
            ?: throw IllegalStateException("Could not convert bitmap to ARGB_8888")
    } else {
        source
    }
    if (!needsScale) {
        if (recycleSourceOnCopy && software !== source) source.recycle()
        return software
    }
    val scaled = software.scale(targetWidth, targetHeight)
    if (software !== source) {
        if (scaled !== software) software.recycle()
        if (recycleSourceOnCopy) source.recycle()
    } else if (recycleSourceOnCopy && scaled !== source) {
        source.recycle()
    }
    return scaled
}
