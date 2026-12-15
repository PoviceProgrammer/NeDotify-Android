package ru.nedotify.app.ui

import ru.nedotify.app.data.artworkModel
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.util.LruCache
import android.content.Context
import androidx.core.graphics.scale
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.toBitmap
import kotlinx.coroutines.*
import ru.nedotify.app.data.Appearance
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
    private val cache=object:LruCache<String,CoverAtmosphere>(24){}
    private val inFlight = ConcurrentHashMap<String, Deferred<CoverAtmosphere?>>()
    fun cached(uri: String, radius: Int = BlurRadius): CoverAtmosphere? = cache.get("$radius:$uri")
    suspend fun load(context:Context,uri:String, radius: Int = BlurRadius):CoverAtmosphere? {
        val key = "$radius:$uri"
        cache.get(key)?.let {return it}
        val existing = inFlight[key]
        if (existing != null) {
            return try {
                existing.await()
            } catch (_: CancellationException) {
                if (currentCoroutineContext().isActive) null else throw CancellationException()
            }
        }
        return coroutineScope {
            val created = async(Dispatchers.IO) {
                try {
                    val result = context.imageLoader.execute(
                        ImageRequest.Builder(context).data(uri)
                            .size(SampleSize, SampleSize).scale(Scale.FIT).allowHardware(false).build(),
                    )
                    if (result !is SuccessResult) return@async null
                    val atmosphere = withContext(Dispatchers.Default) {
                        val (width, height) = sampleDimensions(result.image.width, result.image.height)
                        fromBitmap(result.image.toBitmap(width, height), radius)
                    }
                    cache.put(key, atmosphere)
                    atmosphere
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } finally {
                    inFlight.remove(key)
                }
            }
            val prev = inFlight.putIfAbsent(key, created)
            if (prev != null) {
                created.cancel()
                prev.await()
            } else {
                created.await()
            }
        }
    }

    private fun sampleDimensions(width:Int,height:Int):Pair<Int,Int> {
        val scale=SampleSize.toFloat()/maxOf(width,height,1)
        return (width*scale).roundToInt().coerceAtLeast(1) to (height*scale).roundToInt().coerceAtLeast(1)
    }

    internal fun fromBitmap(input:Bitmap, radius: Int = BlurRadius):CoverAtmosphere {
        val (width,height)=sampleDimensions(input.width,input.height)
        val bitmap=input.scale(width,height)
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
        repeat(2){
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

    private fun blur(source:IntArray,destination:IntArray,width:Int,height:Int,horizontal:Boolean,radius: Int) {
        val count=radius*2+1
        for(y in 0 until height)for(x in 0 until width){
            var red=0
            var green=0
            var blue=0
            for(offset in -radius..radius){
                val index=if(horizontal)y*width+(x+offset).coerceIn(0,width-1)
                    else (y+offset).coerceIn(0,height-1)*width+x
                val pixel=source[index]
                red+=AndroidColor.red(pixel)
                green+=AndroidColor.green(pixel)
                blue+=AndroidColor.blue(pixel)
            }
            destination[y*width+x]=AndroidColor.rgb(red/count,green/count,blue/count)
        }
    }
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
        val atmosphere by produceState<CoverAtmosphere?>(cached, artwork, offline, context) {
            if (artwork.isBlank()) {
                value = null
                return@produceState
            }
            val model = directModel ?: withContext(Dispatchers.IO) { artworkModel(artwork, offline, context.filesDir) }
            value = model?.let { CoverAtmospheres.load(context, it) }
        }
        return atmosphere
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
    val showArtwork = enabled && !LocalPowerSave.current
    val reduced = LocalReduceMotion.current
    val dark = colors.background.luminance() < .5f
    val artworkOpacity = if (prominentArtwork) {
        if (dark) .46f else .30f
    } else {
        if (dark) .11f else .077f
    }
    Box(modifier.background(colors.background)) {
        Crossfade(
            if (showArtwork) atmosphere?.blurred else null,
            Modifier.fillMaxSize(),
            animationSpec = tween(if (reduced) 0 else 300, easing = LiquidEase),
            label = "cover-atmosphere",
        ) { bitmap ->
            val image = remember(bitmap) { bitmap?.asImageBitmap() }
            if (image != null) {
                val extraBlur = LocalGlassStyle.current.backgroundBlurPx
                val blurDp = if (prominentArtwork) (28 + extraBlur).dp else extraBlur.dp
                val imageModifier = if (blurDp > 0.dp && !LocalPowerSave.current && !reduced) {
                    Modifier.fillMaxSize().blur(blurDp, BlurredEdgeTreatment.Rectangle)
                } else {
                    Modifier.fillMaxSize()
                }
                Image(image, null,
                    imageModifier,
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
