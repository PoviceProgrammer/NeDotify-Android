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
import kotlin.math.roundToInt

internal data class CoverAtmosphere(val accent:Color,val blurred:Bitmap)

/** Blur small, proportionally scaled copies once per artwork change. */
internal object CoverAtmospheres {
    private const val SampleSize=112
    private const val BlurRadius=4
    private val cache=object:LruCache<String,CoverAtmosphere>(16){}
    suspend fun load(context:Context,uri:String):CoverAtmosphere? {
        cache.get(uri)?.let {return it}
        return try {
            val result=context.imageLoader.execute(ImageRequest.Builder(context).data(uri)
                .size(SampleSize,SampleSize).scale(Scale.FIT).allowHardware(false).build())
            if(result !is SuccessResult)return null
            val atmosphere=withContext(Dispatchers.Default){
                val (width,height)=sampleDimensions(result.image.width,result.image.height)
                fromBitmap(result.image.toBitmap(width,height))
            }
            cache.put(uri,atmosphere)
            atmosphere
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){null}
    }

    private fun sampleDimensions(width:Int,height:Int):Pair<Int,Int> {
        val scale=SampleSize.toFloat()/maxOf(width,height,1)
        return (width*scale).roundToInt().coerceAtLeast(1) to (height*scale).roundToInt().coerceAtLeast(1)
    }

    internal fun fromBitmap(input:Bitmap):CoverAtmosphere {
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
        val dominant=if(weights[best]>0)Color(AndroidColor.rgb((red[best]/weights[best]).roundToInt(),(green[best]/weights[best]).roundToInt(),(blue[best]/weights[best]).roundToInt())) else Color(0xFF818EAD)
        // Two separable passes soften the cover while retaining its larger shapes.
        val scratch=IntArray(pixels.size)
        repeat(2){
            blur(pixels,scratch,width,height,horizontal=true)
            blur(scratch,pixels,width,height,horizontal=false)
        }
        val blurred=Bitmap.createBitmap(pixels,width,height,Bitmap.Config.ARGB_8888)
        return CoverAtmosphere(lerp(dominant,Color.White,.60f),blurred)
    }

    private fun blur(source:IntArray,destination:IntArray,width:Int,height:Int,horizontal:Boolean) {
        val count=BlurRadius*2+1
        for(y in 0 until height)for(x in 0 until width){
            var red=0
            var green=0
            var blue=0
            for(offset in -BlurRadius..BlurRadius){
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
internal fun rememberArtworkModel(artwork:String,offline:Boolean):String? {
    val context=LocalContext.current.applicationContext
    if (!artwork.trimStart().startsWith("file:", ignoreCase = true)) {
        return remember(artwork,offline,context){artworkModel(artwork,offline,context.filesDir)}
    }
    val model=remember(artwork,offline,context){mutableStateOf<String?>(null)}
    LaunchedEffect(model) {
        model.value=withContext(Dispatchers.IO){artworkModel(artwork,offline,context.filesDir)}
    }
    return model.value
}

@Composable
internal fun rememberCoverAtmosphere(artwork:String,offline:Boolean=LocalOffline.current):CoverAtmosphere? {
    val context=LocalContext.current.applicationContext
    val model=rememberArtworkModel(artwork,offline)
    val atmosphere = remember(context, model) { mutableStateOf<CoverAtmosphere?>(null) }
    LaunchedEffect(atmosphere) {
        atmosphere.value = model?.let { CoverAtmospheres.load(context, it) }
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
                val imageModifier = Modifier.fillMaxSize()
                Image(image, null,
                    if (prominentArtwork) imageModifier.blur(28.dp, BlurredEdgeTreatment.Rectangle) else imageModifier,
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

internal fun appearanceIsDark(appearance:Appearance,systemDark:Boolean):Boolean=when(appearance.mode){"light"->false;"material","system"->systemDark;else->true}
