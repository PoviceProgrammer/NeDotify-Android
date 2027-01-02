package ru.nedotify.app.ui

import ru.nedotify.app.data.artworkModel
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.util.LruCache
import android.content.Context
import androidx.core.graphics.scale
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.toBitmap
import kotlinx.coroutines.*
import ru.nedotify.app.data.Appearance
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

internal data class CoverAtmosphere(
    val accent: Color,
    val blurred: Bitmap,
    val playerPalette: PlayerArtworkPalette,
)

internal data class PlayerArtworkPalette(val base: Color, val upper: Color, val lower: Color)

/** Blur small, proportionally scaled copies once per artwork change. */
internal object CoverAtmospheres {
    private const val SampleSize=112
    private const val BlurRadius=4
    private const val MaxExtraBlurRadius = 14
    private data class SoftBlurKey(val identity: Int, val radius: Int)
    private class SoftBlurEntry(
        val sourceRef: WeakReference<Bitmap>,
        val radius: Int,
        val image: ImageBitmap,
    )
    private val cache=object:LruCache<String,CoverAtmosphere>(24){}
    private val softBlurCache = object : LruCache<SoftBlurKey, SoftBlurEntry>(24) {}
    fun trimMemory() {
        cache.evictAll()
        softBlurCache.evictAll()
    }
    private val loaderScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<String, Deferred<CoverAtmosphere?>>()
    fun cached(uri: String, radius: Int = BlurRadius): CoverAtmosphere? = cache.get("$radius:$uri")
    fun putIfAbsent(uri: String, atmosphere: CoverAtmosphere, radius: Int = BlurRadius): CoverAtmosphere {
        val key = "$radius:$uri"
        cache.get(key)?.let { return it }
        cache.put(key, atmosphere)
        return atmosphere
    }
    suspend fun load(context:Context,uri:String, radius: Int = BlurRadius):CoverAtmosphere? {
        val key = "$radius:$uri"
        cache.get(key)?.let {return it}
        val existing = inFlight[key]
        if (existing != null) return awaitLoad(existing)
        val created = loaderScope.async(start = CoroutineStart.LAZY) {
            try {
                val result = context.imageLoader.execute(
                    ImageRequest.Builder(context).data(uri)
                        .size(SampleSize, SampleSize).scale(Scale.FIT).allowHardware(false).build(),
                )
                if (result !is SuccessResult) return@async null
                withContext(Dispatchers.Default) {
                    val (width, height) = sampleDimensions(result.image.width, result.image.height)
                    fromBitmap(result.image.toBitmap(width, height), radius)
                }.also { cache.put(key, it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        created.invokeOnCompletion { inFlight.remove(key, created) }
        val previous = inFlight.putIfAbsent(key, created)
        if (previous != null) {
            created.cancel()
            return awaitLoad(previous)
        }
        created.start()
        return awaitLoad(created)
    }
    private suspend fun awaitLoad(deferred: Deferred<CoverAtmosphere?>): CoverAtmosphere? = try {
        deferred.await()
    } catch (cancelled: CancellationException) {
        // A cancelled caller must not cancel the shared decode owned by loaderScope.
        currentCoroutineContext().ensureActive()
        null
    } catch (_: Exception) {
        null
    }
    fun prefetch(context: Context, artwork: String, offline: Boolean = false) {
        if (artwork.isBlank()) return
        val appContext = context.applicationContext
        loaderScope.launch {
            try {
                val model = artworkModel(artwork, offline, appContext.filesDir) ?: return@launch
                load(appContext, model)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
        }
    }

    private fun sampleDimensions(width:Int,height:Int):Pair<Int,Int> {
        val scale=SampleSize.toFloat()/maxOf(width,height,1)
        return (width*scale).roundToInt().coerceAtLeast(1) to (height*scale).roundToInt().coerceAtLeast(1)
    }

    internal fun fromBitmap(input:Bitmap, radius: Int = BlurRadius, passes: Int = 2):CoverAtmosphere {
        val (width,height)=sampleDimensions(input.width,input.height)
        val bitmap=if(input.width==width && input.height==height) input else input.scale(width,height)
        val pixels=IntArray(width*height).also {bitmap.getPixels(it,0,width,0,0,width,height)}
        val weights=FloatArray(36);val red=FloatArray(36);val green=FloatArray(36);val blue=FloatArray(36)
        val hsv=FloatArray(3)
        for(pixel in pixels){
            AndroidColor.colorToHSV(pixel,hsv)
            if(hsv[2]<.12f || hsv[2]>.95f || hsv[1]<.12f)continue
            val bin=(hsv[0]/10).toInt().coerceIn(0,35);val weight=hsv[1]*(.3f+hsv[2])
            weights[bin]+=weight;red[bin]+=AndroidColor.red(pixel)*weight;green[bin]+=AndroidColor.green(pixel)*weight;blue[bin]+=AndroidColor.blue(pixel)*weight
        }
        val best=weights.indices.maxByOrNull {weights[it]}?:0
        fun swatch(bin: Int) = Color(AndroidColor.rgb(
            (red[bin] / weights[bin]).roundToInt(),
            (green[bin] / weights[bin]).roundToInt(),
            (blue[bin] / weights[bin]).roundToInt(),
        ))
        val dominant = if (weights[best] > 0) swatch(best) else Color(0xFF818EAD)
        val bins = mutableListOf<Int>()
        for (bin in weights.indices.sortedByDescending { weights[it] }) {
            if (weights[bin] <= 0f || weights[bin] < weights[best] * .12f) break
            if (bins.any { selected ->
                val distance = kotlin.math.abs(selected - bin)
                minOf(distance, weights.size - distance) < 3
            }) continue
            bins += bin
            if (bins.size == 3) break
        }
        // Two separable passes soften the cover while retaining its larger shapes.
        val scratch=IntArray(pixels.size)
        repeat(passes.coerceAtLeast(0)){
            blur(pixels,scratch,width,height,horizontal=true,radius)
            blur(scratch,pixels,width,height,horizontal=false,radius)
        }
        val blurred=Bitmap.createBitmap(pixels,width,height,Bitmap.Config.ARGB_8888)
        var highlight = pixels.first()
        var highlightValue = -1
        for (y in 0 until height step 4) for (x in 0 until width step 4) {
            val pixel = pixels[y * width + x]
            val value = AndroidColor.red(pixel) * 2 + AndroidColor.green(pixel) * 6 + AndroidColor.blue(pixel)
            if (value > highlightValue) {
                highlight = pixel
                highlightValue = value
            }
        }
        val regional = PlayerArtworkPalette(
            base = Color(pixels[height / 2 * width + width / 2]),
            upper = lerp(Color(pixels[height / 4 * width + width / 4]), Color(highlight), .38f),
            lower = Color(pixels[(height - 1 - height / 4) * width + width - 1 - width / 4]),
        )
        val palette = PlayerArtworkPalette(
            base = if (bins.isEmpty()) regional.base else lerp(regional.base, dominant, .65f),
            upper = bins.getOrNull(1)?.let { lerp(regional.upper, swatch(it), .42f) }
                ?: if (bins.isEmpty()) regional.upper else lerp(regional.upper, dominant, .35f),
            lower = bins.getOrNull(2)?.let { lerp(regional.lower, swatch(it), .42f) }
                ?: if (bins.isEmpty()) regional.lower else lerp(regional.lower, dominant, .35f),
        )
        return CoverAtmosphere(lerp(dominant,Color.White,.60f),blurred,palette)
    }

    internal fun cachedSoftBlur(bitmap: Bitmap, extraRadius: Int): ImageBitmap? {
        val r = extraRadius.coerceIn(1, MaxExtraBlurRadius)
        val key = SoftBlurKey(System.identityHashCode(bitmap), r)
        val entry = softBlurCache.get(key) ?: return null
        return if (entry.sourceRef.get() === bitmap && entry.radius == r) entry.image else null
    }

    internal fun computeSoftBlur(bitmap: Bitmap, extraRadius: Int, passes: Int = 2): ImageBitmap {
        val r = extraRadius.coerceIn(1, MaxExtraBlurRadius)
        cachedSoftBlur(bitmap, r)?.let { return it }
        val width = bitmap.width
        val height = bitmap.height
        val image = if (width <= 0 || height <= 0) {
            bitmap.asImageBitmap()
        } else {
            val pixels = IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
            val scratch = IntArray(pixels.size)
            repeat(passes.coerceAtLeast(1)) {
                blur(pixels, scratch, width, height, horizontal = true, r)
                blur(scratch, pixels, width, height, horizontal = false, r)
            }
            Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
        val key = SoftBlurKey(System.identityHashCode(bitmap), r)
        softBlurCache.put(key, SoftBlurEntry(WeakReference(bitmap), r, image))
        return image
    }

    private fun blur(source:IntArray,destination:IntArray,width:Int,height:Int,horizontal:Boolean,radius: Int) {
        val r = radius.coerceAtLeast(0)
        val count=r*2+1
        if (horizontal) {
            for(y in 0 until height) {
                val row=y*width
                var red=0
                var green=0
                var blue=0
                for(offset in -r..r) {
                    val pixel=source[row+offset.coerceIn(0,width-1)]
                    red+=AndroidColor.red(pixel)
                    green+=AndroidColor.green(pixel)
                    blue+=AndroidColor.blue(pixel)
                }
                for(x in 0 until width) {
                    destination[row+x]=AndroidColor.rgb(red/count,green/count,blue/count)
                    if(x+1<width) {
                        val out=source[row+(x-r).coerceIn(0,width-1)]
                        val into=source[row+(x+r+1).coerceIn(0,width-1)]
                        red+=AndroidColor.red(into)-AndroidColor.red(out)
                        green+=AndroidColor.green(into)-AndroidColor.green(out)
                        blue+=AndroidColor.blue(into)-AndroidColor.blue(out)
                    }
                }
            }
        } else {
            for(x in 0 until width) {
                var red=0
                var green=0
                var blue=0
                for(offset in -r..r) {
                    val pixel=source[offset.coerceIn(0,height-1)*width+x]
                    red+=AndroidColor.red(pixel)
                    green+=AndroidColor.green(pixel)
                    blue+=AndroidColor.blue(pixel)
                }
                for(y in 0 until height) {
                    destination[y*width+x]=AndroidColor.rgb(red/count,green/count,blue/count)
                    if(y+1<height) {
                        val out=source[(y-r).coerceIn(0,height-1)*width+x]
                        val into=source[(y+r+1).coerceIn(0,height-1)*width+x]
                        red+=AndroidColor.red(into)-AndroidColor.red(out)
                        green+=AndroidColor.green(into)-AndroidColor.green(out)
                        blue+=AndroidColor.blue(into)-AndroidColor.blue(out)
                    }
                }
            }
        }
    }
}

@Composable
internal fun rememberSoftBlurredBitmap(bitmap: Bitmap?, extraRadius: Int): ImageBitmap? {
    if (bitmap == null) return null
    val fallback = remember(bitmap) { bitmap.asImageBitmap() }
    val clampedRadius = extraRadius.coerceIn(0, 14)
    if (clampedRadius <= 0) return fallback
    val cached = remember(bitmap, clampedRadius) {
        CoverAtmospheres.cachedSoftBlur(bitmap, clampedRadius)
    }
    if (cached != null) return cached
    val blurred = remember(bitmap, clampedRadius) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(bitmap, clampedRadius) {
        blurred.value = withContext(Dispatchers.Default) {
            CoverAtmospheres.computeSoftBlur(bitmap, clampedRadius)
        }
    }
    return blurred.value ?: fallback
}

@Composable
internal fun rememberArtworkModel(artwork:String,offline:Boolean,allowCachedNetwork:Boolean=false):String? {
    val context=LocalContext.current.applicationContext
    if (!artwork.trimStart().startsWith("file:", ignoreCase = true)) {
        return remember(artwork,offline,context,allowCachedNetwork){
            artworkModel(artwork,offline,context.filesDir,allowCachedNetwork)
        }
    }
    val model=remember(artwork,offline,context){mutableStateOf<String?>(null)}
    LaunchedEffect(model) {
        model.value=withContext(Dispatchers.IO){artworkModel(artwork,offline,context.filesDir)}
    }
    return model.value
}

@Composable
internal fun rememberCoverAtmosphere(
    artwork: String,
    offline: Boolean = LocalOffline.current,
    retainWhileLoading: Boolean = false,
): CoverAtmosphere? {
    val context=LocalContext.current.applicationContext
    if (retainWhileLoading) {
        val directModel = remember(artwork, offline, context) {
            if (artwork.isBlank() || artwork.trimStart().startsWith("file:", ignoreCase = true)) null
            else artworkModel(artwork, offline, context.filesDir)
        }
        val cached = remember(directModel) { directModel?.let { CoverAtmospheres.cached(it) } }
        val retained = remember { mutableStateOf<CoverAtmosphere?>(null) }
        LaunchedEffect(artwork, offline, context, directModel) {
            if (artwork.isBlank()) {
                retained.value = null
                return@LaunchedEffect
            }
            val model = directModel ?: withContext(Dispatchers.IO) { artworkModel(artwork, offline, context.filesDir) }
            if (model == null) {
                retained.value = null
                return@LaunchedEffect
            }
            val hit = CoverAtmospheres.cached(model)
            if (hit != null) {
                retained.value = hit
                return@LaunchedEffect
            }
            retained.value = CoverAtmospheres.load(context, model)
        }
        return if (artwork.isBlank()) null else cached ?: retained.value
    }
    val model=rememberArtworkModel(artwork,offline)
    val initialCached = remember(model) { model?.let { CoverAtmospheres.cached(it) } }
    val atmosphere = remember(context, model) { mutableStateOf(initialCached) }
    LaunchedEffect(atmosphere, model) {
        if (atmosphere.value == null && model != null) {
            atmosphere.value = CoverAtmospheres.load(context, model)
        }
    }
    return atmosphere.value
}

/** Background reads only cover identity; timeline updates are confined to player leaf nodes. */
@Composable
fun LiquidAmbient(artwork:String,modifier:Modifier=Modifier,enabled:Boolean=true,tint:Color?=null) {
    val atmosphere=rememberCoverAtmosphere(if(enabled)artwork else "")
    LiquidBackdrop(atmosphere,modifier,enabled,tint)
}

@Composable
internal fun LiquidBackdrop(
    atmosphere: CoverAtmosphere?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color? = null,
    prominentArtwork: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val anim = LocalAnimatedPalette.current
    val showArtwork = enabled && !LocalPowerSave.current
    val reduced = LocalReduceMotion.current
    val dark = colors.background.luminance() < .5f
    val artworkOpacity = if (prominentArtwork) {
        if (dark) .46f else .30f
    } else {
        if (dark) .11f else .077f
    }
    Box(modifier.drawBehind { drawRect(anim?.background?.value ?: colors.background) }) {
        Crossfade(
            if (showArtwork) atmosphere?.blurred else null,
            Modifier.fillMaxSize(),
            animationSpec = if (reduced) snap() else tween(300, easing = LiquidEase),
            label = "cover-atmosphere",
        ) { bitmap ->
            val extraBlur = LocalGlassStyle.current.backgroundBlurPx
            val image = rememberSoftBlurredBitmap(
                bitmap,
                extraRadius = if (prominentArtwork) (7 + extraBlur / 3).coerceIn(7, 14) else (extraBlur / 3).coerceIn(0, 10),
            )
            if (image != null) {
                Image(image, null,
                    Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    alpha = artworkOpacity, filterQuality = FilterQuality.Low)
            }
        }
        if (showArtwork && atmosphere != null) {
            val accent = tint ?: atmosphere.accent
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                accent.copy(alpha = .04f),
                Color.Transparent,
                if (prominentArtwork) colors.background.copy(alpha = .72f) else colors.background,
            ))))
        }
    }
}

internal fun appearanceIsDark(appearance: Appearance, systemDark: Boolean = false): Boolean = when (appearance.mode) {
    "light" -> false
    "system" -> systemDark
    else -> true
}
