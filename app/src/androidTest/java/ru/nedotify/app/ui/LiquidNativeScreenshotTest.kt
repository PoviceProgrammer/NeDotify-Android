package ru.nedotify.app.ui

import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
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
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.data.*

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
        if (screen == "home" && InstrumentationRegistry.getArguments().getString("typographyAudit") != null) {
            compose.onNodeWithTag("branded-home").performScrollToNode(hasText("For you"))
            val recommendations = compose.onNodeWithTag("liquid-native-canvas").captureToImage()
            LiquidScreenshotFiles.save("${name}_recommendations", recommendations, screen, theme, fontScale)
        }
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
            val audit = arguments.getString("typographyAudit")
            if (audit != null) {
                val coverage = screens + listOf("mini-playing", "profile", "settings", "artist", "album", "lyrics",
                    "queue", "menu", "dialog", "empty")
                val compact = listOf("home", "library", "playlist", "settings", "artist", "album", "lyrics", "player", "mini-playing", "dialog")
                if (audit == "compact") return compact.map { arrayOf<Any>(it, "light", 2f) }
                if (audit == "wide") return listOf("home", "artist", "lyrics", "player").map { arrayOf<Any>(it, "dynamic", 1f) }
                return coverage.map { arrayOf<Any>(it, "dark", 1f) } +
                    compact.map { arrayOf<Any>(it, "light", 2f) } +
                    listOf("home", "player", "settings").map { arrayOf<Any>(it, "dynamic", 1f) }
            }
            if (arguments.getString("miniOnly") == "true") {
                return listOf(arrayOf<Any>("mini-paused", "light", 1f),
                    arrayOf<Any>("mini-playing", "dark", 1f), arrayOf<Any>("mini-playing", "dark", 2f))
            }
            if (arguments.getString("settingsOnly") == "true") {
                return listOf(arrayOf<Any>("settings", "light", 1f), arrayOf<Any>("settings", "dark", 1f))
            }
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
    val accent=if (theme == "dynamic") "system" else "neutral"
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
    val typographyAudit = InstrumentationRegistry.getArguments().getString("typographyAudit") != null
    val uiStyle = if (typographyAudit || screen == "settings" || screen.startsWith("mini-")) UiStyle.Branded else UiStyle.Classic
    CompositionLocalProvider(LocalDensity provides Density(1f,fontScale),LocalGlass provides true,
        LocalPowerSave provides false,LocalOffline provides true,LocalBackdrop provides haze) {
        NeDotifyTheme(dark,accent,artworkColor=null,uiStyle=uiStyle) {
            Box(Modifier.requiredSize(fixtureWidth().dp,fixtureHeight().dp).testTag("liquid-native-canvas").background(MaterialTheme.colorScheme.background)) {
                if(screen=="player") {
                    val now = LiquidNativeFixtures.now().copy(canSkipNext = true,
                        title = if (typographyAudit) "Æther / 夜 ☆ 🎵 · Северный ветер" else LiquidNativeFixtures.now().title)
                    val painter = remember(cover) {
                        if (monochrome != null) BitmapPainter(monochrome.asImageBitmap()) else LiquidNativeFixtures.painter(cover)
                    }
                    PlayerAtmosphere(atmosphere, enabled = true, frosted = true, dark = dark) {
                        LiquidPlayerContent(now,true,{}, {},{},{},{},{},{},{},{},
                            timeline={PlayerTimelineContent(now.id,rememberUpdatedState(LiquidNativeFixtures.positionMs),now.duration,{})},
                            modifier=Modifier.fillMaxSize().windowInsetsPadding(WindowInsets(top=24.dp,bottom=24.dp)),
                            artworkPainter=painter,sourceLabel="Из вашей музыки")
                    }
                } else if (screen == "lyrics") {
                    TypographyAuditContent(screen)
                } else {
                    LiquidBackdrop(atmosphere, Modifier.fillMaxSize().hazeSource(haze), enabled = false, tint = null)
                    val tab=when(screen){"library","playlists","playlist"->RootTab.LIBRARY;"search"->RootTab.SEARCH;else->RootTab.HOME}
                    LiquidAppChrome(tab,title=when(screen){"library"->"Библиотека";"playlists"->"Плейлисты";"search"->"Поиск";"settings"->"Настройки"
                            "profile"->"Профиль";"album"->"Альбом";"lyrics"->"Текст песни";"queue"->"Очередь";else->"NeDotify"},
                        showHeader=screen!="playlist" && screen!="artist" && !(typographyAudit && screen=="home"),
                        onTab={},insets=WindowInsets(top=24.dp,bottom=24.dp),
                        miniPlayer={MiniPlayerBar(LiquidNativeFixtures.now(playing=screen!="mini-paused"),LiquidNativeFixtures.positionMs,true,{},{},{},
                            artworkPainter=LiquidNativeFixtures.painter(), artworkAccent=atmosphere?.accent)}) {
                        when(screen) {
                            "profile" -> ProfileAboutContent {}
                            "settings" -> ProfilePage { profileSettingsItems {} }
                            "library" -> LibraryOverview({}, LiquidNativeFixtures.playlists, {}, {}, LiquidNativeFixtures::Cover)
                            "playlists"->LiquidLibraryContent(LiquidNativeFixtures.library,LiquidLibraryActions({},{},{},{},{}),cover=LiquidNativeFixtures::Cover)
                            "playlist"->LiquidPlaylistContent(LiquidNativeFixtures.playlist,LiquidPlaylistActions({},{},{},{},download={},sort={},playTrack={},trackMore={}),cover=LiquidNativeFixtures::Cover)
                            "search"->LiquidSearchContent(LiquidSearchState(history=listOf("Liora Vale","Late Night Drive","Ocean Mind"),discoveries=LiquidNativeFixtures.tracks),
                                LiquidSearchActions({},{},{},{},{_,_->}),cover=LiquidNativeFixtures::Cover)
                            "artist", "album", "lyrics", "queue", "menu", "dialog", "empty" -> TypographyAuditContent(screen)
                            else -> if (typographyAudit) BrandedHomeContent(LiquidNativeFixtures.home.copy(
                                recommendations = LiquidNativeFixtures.tracks, recommendationTitle = "For you"),
                                LiquidHomeActions({_,_->},{},{},{},{},{}, startWave = {}), true, "Soneth", {}) { track ->
                                TypographyAuditTrack(track)
                            } else LiquidHomeContent(LiquidNativeFixtures.home,LiquidHomeActions({_,_->},{},{},{},{},{}),cover=LiquidNativeFixtures::Cover)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TypographyAuditContent(screen: String) {
    val now = LiquidNativeFixtures.now()
    val artistKey = CatalogKey("soundcloud", "10")
    val artist = "Northern Signal и друзья"
    val tracks = LiquidNativeFixtures.tracks
    val album = CatalogAlbum(CatalogKey("soundcloud", "20"), "Всё, что мы оставили на рассвете", "",
        listOf(AlbumArtist(artist, artistKey)), year = 2026, trackCount = tracks.size)
    when (screen) {
        "artist" -> ArtistProfileContent(CatalogLoad(ArtistPage(CatalogArtist(artistKey, artist, verified = true),
            "Инди-проект с севера. Песни о дороге и доме.", tracks, audience = "1 300 слушателей")),
            CatalogLoad(listOf(album)), CatalogLoad(tracks), true, {}, {}) { track, _, explicit ->
            TypographyAuditTrack(track, explicit)
        }
        "album" -> Column(Modifier.padding(16.dp)) {
            AlbumIdentity(album, onArtist = {})
            LiquidSectionHeading("Треки")
            tracks.take(3).forEach { TypographyAuditTrack(it) }
        }
        "lyrics" -> LyricsPanel(now, LyricsState(trackId = now.id, lines = listOf(
            LrcLine(0, "Ночь опускается на город"),
            LrcLine(2_000, "And the night falls over the city"),
            LrcLine(4_000, "Будто мы снова в начале пути"),
            LrcLine(6_000, "The road takes us somewhere new ♪"),
        )), rememberUpdatedState(2_500L), true, LiquidNativeFixtures.artworkColor,
            onBack = {}, onQueue = {}, onClose = {}, onRetry = {}, onSeek = {}, onPrevious = {}, onToggle = {},
            onNext = {}, onShuffle = {}, onRepeat = {}, onAutoScroll = {})
        "queue" -> PlaybackQueueList(now, Modifier.padding(horizontal = 16.dp), false, { now }, {}) { _, item, _ ->
            TypographyAuditTrack(Track(item.id, item.title, item.artist, source = "local", localUri = "fixture"))
        }
        "menu" -> TrackActionSheet(remember { MutableTransitionState(true) }, now,
            TrackActions(onFavorite = {}, onAddToPlaylist = {}, onShare = {}, onArtist = {}, onDownload = {}), {}, {}, {})
        "dialog" -> Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
            WindowTheme {
                WindowPanel {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        WindowTitle { Text("Удалить плейлист?") }
                        Text("Треки останутся в библиотеке. Это действие нельзя отменить.", style = MaterialTheme.typography.bodyMedium)
                        WindowAction({}) { Text("Отмена") }
                    }
                }
            }
        }
        "empty" -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            EmptyState("Здесь пока пусто", "Добавьте свою музыку, чтобы начать слушать.")
            EmptyState("Не удалось загрузить треки", "Проверьте соединение и попробуйте ещё раз.", "Повторить")
            ru.nedotify.app.ui.style.controls.BrandedLinearProgress(null, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun TypographyAuditTrack(track: Track, explicit: Boolean = false) {
    TrackRowContent(TrackRowUiState(track, playlistLayout = true, explicit = explicit),
        TrackRowActions({}, {}, {}), swipeToQueue = false)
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
