package ru.nedotify.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import ru.nedotify.app.data.Track

/** All records and photos are fixture-only. No repository, network or library is accessed. */
internal object LiquidNativeFixtures {
    private const val ARTWORK_URI = "content://ru.nedotify.liquid.fixture/artwork/"
    private val names=listOf("tree","night","ocean","focus","mountain","dream","dusk")
    private val titles=listOf("Golden Hour","Late Night Drive","Ocean Mind","Focus Flow","Northern Lights","Echoes of a Dream","Distant Shores")
    private val artists=listOf("Mira Solis","Kairo","Selan","Vera Nix","Aeris","Liora Vale","Soren Yu")
    private val durations=listOf(228_000L,260_000L,236_000L,242_000L,317_000L,276_000L,250_000L)
    val tracks=names.indices.map {i->Track("liquid-fixture:$i",titles[i],artists[i],durationMs=durations[i],
        source="soundcloud",sourceId="fixture-$i",coverUrl=ARTWORK_URI+names[i],favorite=i in setOf(0,2,5),addedAt=i.toLong())}
    val hero=tracks[5]
    val playlists=listOf(
        LiquidPlaylistCard("dusk","Dusk Horizons",64,ARTWORK_URI+"dusk"),
        LiquidPlaylistCard("night","Late Night Drive",36,ARTWORK_URI+"night"),
        LiquidPlaylistCard("focus","Focus Flow",28,ARTWORK_URI+"focus"),
        LiquidPlaylistCard("ocean","Ocean Mind",42,ARTWORK_URI+"ocean")
    )
    val home=LiquidHomeState(hero.copy(coverUrl=ARTWORK_URI+"dream_clean"),listOf(tracks[5],tracks[0],tracks[1]),playlists,tracks.filter {it.favorite},offlineCount=12,localCount=7)
    val library=LiquidLibraryState(playlists)
    val playlistTracks=(0 until 64).map {index->tracks[index%tracks.size].copy(id="liquid-playlist-fixture:$index")}
    val playlist=LiquidPlaylistState("Dusk Horizons",playlistTracks,ARTWORK_URI+"dusk",playlistTracks[0].id)
    const val positionMs=116_000L
    fun now(playing:Boolean=true,buffering:Boolean=false,playWhenReady:Boolean=playing)=NowPlaying(
        id=hero.id,title=hero.title,artist=hero.artist,artwork=hero.coverUrl,playing=playing,
        buffering=buffering,duration=hero.durationMs,playWhenReady=playWhenReady,activeIndex=0,
        queue=listOf(hero,tracks[0],tracks[1]).map {QueueRow(it.id,it.title,it.artist,it.coverUrl,it.durationMs)}
    )
    private val bitmaps=mutableMapOf<String,Bitmap>()
    private val atmospheres=mutableMapOf<String,CoverAtmosphere>()
    fun atmosphere(name:String="dream"):CoverAtmosphere=atmospheres.getOrPut(name){CoverAtmospheres.fromBitmap(bitmap(name))}
    private val painters=mutableMapOf<String,Painter>()
    private fun bitmap(name:String):Bitmap=synchronized(bitmaps) {bitmaps.getOrPut(name) {
        require(name in names || name in setOf("clouds","dream_clean"))
        InstrumentationRegistry.getInstrumentation().context.assets.open("liquid-reference/$name.jpg").use {
            requireNotNull(BitmapFactory.decodeStream(it)) {"Cannot decode fixture artwork $name"}
        }
    }}
    fun painter(name:String="dream"):Painter=synchronized(painters) {painters.getOrPut(name) {BitmapPainter(bitmap(name).asImageBitmap())}}
    val artworkColor:Color by lazy {
        val image=bitmap("dream");var red=0L;var green=0L;var blue=0L;var count=0
        for(y in 0 until image.height step (image.height/16).coerceAtLeast(1))for(x in 0 until image.width step (image.width/16).coerceAtLeast(1)) {
            val pixel=image.getPixel(x,y)
            red+=(pixel shr 16) and 255;green+=(pixel shr 8) and 255;blue+=pixel and 255;count++
        }
        Color(red.toFloat()/count/255f,green.toFloat()/count/255f,blue.toFloat()/count/255f)
    }

    @Composable
    fun Cover(url:String,modifier:Modifier) {
        val name=url.removePrefix(ARTWORK_URI)
        if(name in names || name in setOf("clouds","dream_clean"))
            Image(painter(name),null,modifier.clip(RoundedCornerShape(12.dp)),contentScale=ContentScale.Crop)
        else Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh))
    }
}
