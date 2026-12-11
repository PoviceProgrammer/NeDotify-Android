package ru.nedotify.app.ui

import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Captures Android-rendered production content/chrome, never browser images or real library data. */
@RunWith(Parameterized::class)
class LiquidNativeScreenshotTest(private val screen:String,private val theme:String,private val fontScale:Float) {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()

    @Test fun captureProductionNativeContent() {
        compose.activityRule.scenario.onActivity {
            WindowCompat.setDecorFitsSystemWindows(it.window, false)
            WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        }
        compose.setContent {LiquidFixtureScene(screen,theme,fontScale)}
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        val image=compose.onNodeWithTag("liquid-native-canvas",useUnmergedTree=true).captureToImage()
        assertEquals("Native fixture width",fixtureWidth(),image.width)
        assertEquals("Native fixture height",fixtureHeight(),image.height)
        val coverSuffix = playerCover().takeUnless { it == "dream" || screen != "player" }?.let { "_$it" }.orEmpty()
        val name="${screen}_${theme}_font${if(fontScale==1f)100 else 200}$coverSuffix"
        LiquidScreenshotFiles.save(name,image,screen,theme,fontScale)
        if(screen.startsWith("mini-")) {
            val crop=compose.onNodeWithTag("liquid-mini-player",useUnmergedTree=true).captureToImage()
            LiquidScreenshotFiles.save("${name}_crop",crop,screen,theme,fontScale)
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name="{0}_{1}_font{2}")
        fun cases():List<Array<Any>> {
            val screens=listOf("home","library","playlists","playlist","search","player")
            val arguments = InstrumentationRegistry.getArguments()
            if (arguments.getString("playerOnly") == "true") {
                return listOf(arrayOf<Any>("player", "dark", 1f), arrayOf<Any>("player", "light", 1f),
                    arrayOf<Any>("player", "dark", 2f))
            }
            if (arguments.getString("compactMatrix") == "true") {
                val fontScale = arguments.getString("compactFontScale")?.toFloatOrNull() ?: 1f
                return screens.map { arrayOf<Any>(it, "dark", fontScale) }
            }
            return screens.flatMap {screen->listOf("dark","light").map {theme->arrayOf<Any>(screen,theme,1f)}}+
                screens.map {arrayOf<Any>(it,"dark",2f)}+
                listOf(arrayOf<Any>("mini-paused","dark",1f),arrayOf<Any>("mini-playing","dark",1f))
        }
    }
}

private fun fixtureWidth()=InstrumentationRegistry.getArguments().getString("fixtureWidth")?.toIntOrNull()?.coerceIn(320,840)?:360
private fun fixtureHeight()=InstrumentationRegistry.getArguments().getString("fixtureHeight")?.toIntOrNull()?.coerceIn(360,1200)?:800
private fun playerCover() = InstrumentationRegistry.getArguments().getString("playerCover")
    ?.takeIf { it in setOf("night", "clouds", "mono") } ?: "dream"

private fun monochromeCover(): Bitmap {
    val size = 48
    val pixels = IntArray(size * size) { index ->
        val gray = 255 * (index % size + index / size) / (size * 2 - 2)
        android.graphics.Color.rgb(gray, gray, gray)
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

@Composable
internal fun LiquidFixtureScene(screen:String,theme:String="dark",fontScale:Float=1f) {
    val dark=theme!="light"
    val accent="neutral"
    val cover = when (screen) {
        "player" -> playerCover()
        "playlist" -> "dusk"
        else -> "dream"
    }
    val monochrome = remember(cover) { if (cover == "mono") monochromeCover() else null }
    val atmosphere = remember(cover) {
        if (monochrome != null) CoverAtmospheres.fromBitmap(monochrome) else LiquidNativeFixtures.atmosphere(cover)
    }
    val haze=remember {HazeState()}
    CompositionLocalProvider(LocalDensity provides Density(1f,fontScale),LocalGlass provides true,
        LocalPowerSave provides false,LocalOffline provides true,LocalBackdrop provides haze) {
        NeDotifyTheme(dark,accent,artworkColor=null) {
            Box(Modifier.requiredSize(fixtureWidth().dp,fixtureHeight().dp).testTag("liquid-native-canvas").background(MaterialTheme.colorScheme.background)) {
                if(screen=="player") {
                    val now = LiquidNativeFixtures.now().copy(canSkipNext = true)
                    val painter = remember(cover) {
                        if (monochrome != null) BitmapPainter(monochrome.asImageBitmap()) else LiquidNativeFixtures.painter(cover)
                    }
                    PlayerAtmosphere(atmosphere, enabled = true, frosted = true, dark = dark) {
                        LiquidPlayerContent(now,true,{}, {},{},{},{},{},{},{},{},
                            timeline={PlayerTimelineContent(now.id,LiquidNativeFixtures.positionMs,now.duration,{},flatTrack=true)},
                            modifier=Modifier.fillMaxSize().windowInsetsPadding(WindowInsets(top=24.dp,bottom=24.dp)),
                            artworkPainter=painter,sourceLabel="Из вашей музыки")
                    }
                } else {
                    LiquidBackdrop(atmosphere, Modifier.fillMaxSize().hazeSource(haze), enabled = false, tint = null)
                    val tab=when(screen){"library","playlists","playlist"->RootTab.LIBRARY;"search"->RootTab.SEARCH;else->RootTab.HOME}
                    LiquidAppChrome(tab,title=when(screen){"library"->"Библиотека";"playlists"->"Плейлисты";"search"->"Поиск";else->"NeDotify"},
                        showHeader=screen!="playlist",onTab={},insets=WindowInsets(top=24.dp,bottom=24.dp),
                        miniPlayer={MiniPlayerBar(LiquidNativeFixtures.now(playing=screen!="mini-paused"),LiquidNativeFixtures.positionMs,true,{},{},{},
                            artworkPainter=LiquidNativeFixtures.painter())}) {
                        when(screen) {
                            "library" -> LibraryOverview({}, LiquidNativeFixtures.playlists, {}, {}, LiquidNativeFixtures::Cover)
                            "playlists"->LiquidLibraryContent(LiquidNativeFixtures.library,LiquidLibraryActions({},{},{},{},{}),cover=LiquidNativeFixtures::Cover)
                            "playlist"->LiquidPlaylistContent(LiquidNativeFixtures.playlist,LiquidPlaylistActions({},{},{},{},download={},sort={},playTrack={},trackMore={}),cover=LiquidNativeFixtures::Cover)
                            "search"->LiquidSearchContent(LiquidSearchState(history=listOf("Liora Vale","Late Night Drive","Ocean Mind"),discoveries=LiquidNativeFixtures.tracks),
                                LiquidSearchActions({},{},{},{},{_,_->}),cover=LiquidNativeFixtures::Cover)
                            else->LiquidHomeContent(LiquidNativeFixtures.home,LiquidHomeActions({_,_->},{},{},{},{},{}),cover=LiquidNativeFixtures::Cover)
                        }
                    }
                }
            }
        }
    }
}

/** Files live in the isolated runner cache. Every render has its own native metadata record. */
private object LiquidScreenshotFiles {
    private val directory:File by lazy {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        File(context.externalCacheDir?:context.cacheDir,"liquid-native-${UUID.randomUUID()}").apply {check(mkdirs())}
    }
    fun save(name:String,image:ImageBitmap,screen:String,theme:String,fontScale:Float) {
        require(name.matches(Regex("[a-zA-Z0-9_-]+")))
        val png=File(directory,"$name.png")
        png.outputStream().use {check(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it))}
        val digest=MessageDigest.getInstance("SHA-256").digest(png.readBytes()).joinToString("") {"%02x".format(it.toInt() and 255)}
        val arguments=InstrumentationRegistry.getArguments()
        val json=JSONObject().put("renderer","Android Compose production Content + LiquidAppChrome")
            .put("fixtureData",true).put("productionLibraryAccessed",false)
            .put("sourceSha",arguments.getString("sourceSha")?:JSONObject.NULL)
            .put("screen",screen).put("theme",theme).put("fontScale",fontScale.toDouble())
            .put("density",1).put("widthPx",image.width).put("heightPx",image.height)
            .put("safeInsetsDp",JSONObject().put("top",24).put("bottom",24))
            .put("systemUiPainted",false).put("api",Build.VERSION.SDK_INT).put("model",Build.MODEL)
            .put("pngSha256",digest).put("assetSource","androidTest/assets/liquid-reference (supplied JPGs)")
        File(directory,"$name.json").writeText(json.toString(2))
        InstrumentationRegistry.getInstrumentation().sendStatus(0,Bundle().apply {
            putString("liquidScreenshotDirectory",directory.absolutePath)
            putString("liquidScreenshotFile",png.name)
        })
    }
}
