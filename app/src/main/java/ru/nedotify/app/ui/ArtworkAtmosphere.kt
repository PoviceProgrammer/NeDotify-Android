package ru.nedotify.app.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.util.LruCache
import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.nedotify.app.data.Appearance
import kotlin.math.roundToInt

internal data class CoverAtmosphere(val accent:Color,val blurred:Bitmap)

/** At most sixteen 32px images; work happens once per artwork change, never per progress tick. */
internal object CoverAtmospheres {
    private val cache=object:LruCache<String,CoverAtmosphere>(16){}
    private val lock=Mutex()
    suspend fun load(context:Context,uri:String):CoverAtmosphere?=lock.withLock {
        cache.get(uri)?.let {return@withLock it}
        try {
            val result=context.imageLoader.execute(ImageRequest.Builder(context).data(uri).size(32,32).allowHardware(false).build())
            if(result !is SuccessResult)return@withLock null
            val atmosphere=withContext(Dispatchers.Default){fromBitmap(result.image.toBitmap(32,32))}
            cache.put(uri,atmosphere)
            atmosphere
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){null}
    }
    internal fun fromBitmap(input:Bitmap):CoverAtmosphere {
        val bitmap=Bitmap.createScaledBitmap(input,32,32,true)
        var pixels=IntArray(1024).also {bitmap.getPixels(it,0,32,0,0,32,32)}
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
        // A tiny cached box blur avoids allocating a screen-sized GPU blur surface.
        repeat(3){
            val next=IntArray(1024)
            for(y in 0..31)for(x in 0..31){var r=0;var g=0;var b=0;var count=0
                for(dy in -2..2)for(dx in -2..2){val p=pixels[(y+dy).coerceIn(0,31)*32+(x+dx).coerceIn(0,31)];r+=AndroidColor.red(p);g+=AndroidColor.green(p);b+=AndroidColor.blue(p);count++}
                next[y*32+x]=AndroidColor.rgb(r/count,g/count,b/count)
            };pixels=next
        }
        val blurred=Bitmap.createBitmap(pixels,32,32,Bitmap.Config.ARGB_8888)
        return CoverAtmosphere(lerp(dominant,Color.White,.60f),blurred)
    }
}

@Composable
internal fun rememberCoverAtmosphere(artwork:String,offline:Boolean=LocalOffline.current):CoverAtmosphere? {
    val context=LocalContext.current.applicationContext
    val model=remember(artwork,offline){artworkModel(artwork,offline)}
    return produceState<CoverAtmosphere?>(null,model){value=null;if(model!=null)value=CoverAtmospheres.load(context,model)}.value
}

/** Background reads only cover identity; timeline updates are confined to player leaf nodes. */
@Composable
fun LiquidAmbient(artwork:String,modifier:Modifier=Modifier,enabled:Boolean=true,tint:Color?=null) {
    val atmosphere=rememberCoverAtmosphere(if(enabled)artwork else "")
    LiquidBackdrop(atmosphere,modifier,enabled,tint)
}

@Composable
internal fun LiquidBackdrop(atmosphere:CoverAtmosphere?,modifier:Modifier=Modifier,enabled:Boolean=true,tint:Color?=null) {
    val colors=MaterialTheme.colorScheme
    Box(modifier.background(colors.background)) {
        if(enabled){
            val image=remember(atmosphere?.blurred){atmosphere?.blurred?.asImageBitmap()}
            if(image!=null)Image(image,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop,alpha=.44f,filterQuality=FilterQuality.Low)
            val color=tint?:atmosphere?.accent?:colors.primary
            Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(color.copy(alpha=.24f),Color.Transparent))))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(colors.background.copy(alpha=.40f),colors.background.copy(alpha=.72f),colors.background))))
        }
    }
}

internal fun appearanceIsDark(appearance:Appearance,systemDark:Boolean):Boolean=when(appearance.mode){"light"->false;"material","system"->systemDark;else->true}
internal fun appearanceAccent(appearance:Appearance):String=if(appearance.mode=="material")"system" else appearance.accent
