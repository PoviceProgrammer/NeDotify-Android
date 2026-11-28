package ru.nedotify.app.ui

import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual Media3 Player.Listener events -> production mapper -> production native content.
 * Uses no decoder, service, repository, network or installed profile. */
@UnstableApi
class Media3LiquidMirrorTest {
    @get:Rule val compose=createComposeRule()
    private lateinit var player:FixturePlayer
    private val mirror=mutableStateOf(NowPlaying())
    private var events=0

    @After fun releasePlayer() {if(::player.isInitialized)onMain {player.release()}}

    @Test fun actualPlayPauseEventsDriveMiniShapeAndReuseTheUnchangedQueue() {
        createPlayer();val queue=mirror.value.queue
        mini()
        compose.onNodeWithContentDescription("Пауза").performClick()
        compose.waitUntil(5_000) {!mirror.value.playWhenReady && !mirror.value.playing}
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithContentDescription("Воспроизвести").assertExists()
        onMain {assertEquals(1,player.pauseCalls);assertSame(queue,mirror.value.queue);assertTrue(events>0)}
        val paused=compose.onNodeWithTag("liquid-mini-toggle-shape",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        assertEquals(40f,paused.height,.5f)
        compose.onNodeWithContentDescription("Воспроизвести").performClick()
        compose.waitUntil(5_000) {mirror.value.playing}
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithContentDescription("Пауза").assertExists()
        onMain {assertSame(queue,mirror.value.queue)}
    }

    @Test fun realMetadataEventsReplaceOnlyTheChangedQueueRowAndUpdateMiniText() {
        createPlayer();val before=mirror.value.queue
        mini()
        onMain {player.renameFirst("Renamed Echoes")}
        compose.waitUntil(5_000) {mirror.value.title=="Renamed Echoes"}
        compose.onNodeWithText("Renamed Echoes").assertExists()
        onMain {
            assertNotSame(before,mirror.value.queue)
            assertNotSame(before[0],mirror.value.queue[0])
            assertSame(before[1],mirror.value.queue[1])
            assertEquals("Liora Vale",mirror.value.artist)
            assertEquals(276_000L,mirror.value.duration)
        }
    }

    @Test fun fullPlayerNextAndPreviousIssueRealMedia3CommandsAndMirrorTheSelectedTrack() {
        createPlayer()
        frame {
            val now=mirror.value
            LiquidPlayerContent(now,false,{}, {player.shuffleModeEnabled=!player.shuffleModeEnabled},
                {player.seekToPreviousMediaItem()},{if(player.playWhenReady)player.pause() else player.play()},
                {player.seekToNextMediaItem()},{player.repeatMode=Player.REPEAT_MODE_ALL},{},{},{},
                timeline={PlayerTimelineContent(now.id,player.currentPosition,now.duration,{player.seekTo(it)},flatTrack=true)},
                artworkPainter=LiquidNativeFixtures.painter(if(now.activeIndex==0)"dream" else "tree"))
        }
        compose.onNodeWithContentDescription("Следующий трек").performScrollTo().performClick()
        compose.waitUntil(5_000) {mirror.value.activeIndex==1}
        compose.onNodeWithText("Golden Hour").assertExists()
        compose.onNodeWithContentDescription("Предыдущий трек").performScrollTo().performClick()
        compose.waitUntil(5_000) {mirror.value.activeIndex==0}
        compose.onNodeWithText("Echoes of a Dream").assertExists()
        onMain {assertEquals(2,player.seekCalls)}
        compose.onNodeWithContentDescription("Позиция воспроизведения").performScrollTo()
            .performTouchInput { click(center) }
        onMain {
            assertEquals(3, player.seekCalls)
            assertEquals(138_000.0, player.currentPosition.toDouble(), 1_000.0)
        }
    }

    @Test fun fullPlayerVolumeChangesTheMediaStreamAndReflectsExternalChanges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
        val stream = AudioManager.STREAM_MUSIC
        val original = audio.getStreamVolume(stream)
        val minVolume = audio.getStreamMinVolume(stream)
        val maxVolume = audio.getStreamMaxVolume(stream)
        val raiseVolume = original <= (minVolume + maxVolume) / 2f
        val tapFraction = if (raiseVolume) .75f else .25f
        frame { FullPlayerTransport(NowPlaying(id = "fixture"), {}, {}, {}, {}, {}) }
        val volume = compose.onNodeWithContentDescription("Громкость мультимедиа").assertIsDisplayed()
        try {
            volume.performTouchInput { click(center.copy(x = width * tapFraction)) }
            compose.waitUntil(5_000) {
                val level = audio.getStreamVolume(stream)
                if (raiseVolume) level > original else level < original
            }
            audio.setStreamVolume(stream, original, 0)
            compose.waitUntil(5_000) {
                volume.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current == original.toFloat()
            }
        } finally {
            audio.setStreamVolume(stream, original, 0)
        }
    }

    @Test fun bufferingEventsKeepPauseIntentUntilTheUserActuallyPauses() {
        createPlayer();mini()
        onMain {player.buffering()}
        compose.waitUntil(5_000) {mirror.value.buffering}
        assertFalse(mirror.value.playing);assertTrue(mirror.value.playWhenReady)
        compose.onNodeWithContentDescription("Пауза").performClick()
        compose.waitUntil(5_000) {!mirror.value.playWhenReady}
        compose.onNodeWithContentDescription("Воспроизвести").assertExists()
        assertTrue(mirror.value.buffering)
    }

    @Test fun playbackParametersPropagatePlaybackSpeedIntoNowPlayingMirror() {
        createPlayer()
        assertEquals(1f,mirror.value.playbackSpeed,0.001f)
        onMain {player.setPlaybackSpeed(1.5f)}
        compose.waitUntil(5_000) {kotlin.math.abs(mirror.value.playbackSpeed-1.5f)<0.001f}
        assertEquals(1.5f,mirror.value.playbackSpeed,0.001f)
    }

    private fun mini()=frame {
        MiniPlayerBar(mirror.value,116_000,false,{}, {if(player.playWhenReady)player.pause() else player.play()}, {},
            artworkPainter=LiquidNativeFixtures.painter())
    }
    private fun frame(body:@Composable ()->Unit) {
        compose.setContent {CompositionLocalProvider(LocalDensity provides Density(1f),LocalGlass provides false,LocalPowerSave provides true) {
            NeDotifyTheme(true,accent="neutral") {Box(Modifier.requiredSize(360.dp,800.dp)) {body()}}
        }}
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
    }
    private fun createPlayer()=onMain {
        player=FixturePlayer()
        mirror.value=playbackSnapshot(player,NowPlaying(),true,null)
        player.addListener(object:Player.Listener {
            override fun onEvents(player:Player,event:Player.Events) {
                mirror.value=playbackSnapshot(player,mirror.value,event.containsAny(Player.EVENT_TIMELINE_CHANGED,Player.EVENT_MEDIA_METADATA_CHANGED),null,player.playbackParameters.speed)
                events++
            }
        })
    }
    private fun onMain(action:()->Unit)=InstrumentationRegistry.getInstrumentation().runOnMainSync(action)

    private class FixturePlayer:SimpleBasePlayer(Looper.getMainLooper()) {
        var pauseCalls=0
        var seekCalls=0
        private var items=listOf(item("liquid-fixture:5","Echoes of a Dream","Liora Vale","dream",276_000),
            item("liquid-fixture:0","Golden Hour","Mira Solis","tree",228_000))
        private var value=State.Builder().setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(items).setCurrentMediaItemIndex(0).setContentPositionMs(116_000L)
            .setPlaybackState(Player.STATE_READY).setPlayWhenReady(true,Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST).build()
        override fun getState()=value
        override fun handleSetPlayWhenReady(playWhenReady:Boolean):ListenableFuture<*> {
            if(!playWhenReady)pauseCalls++
            value=value.buildUpon().setPlayWhenReady(playWhenReady,Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST).build()
            invalidateState();return Futures.immediateVoidFuture()
        }
        override fun handleSeek(mediaItemIndex:Int,positionMs:Long,seekCommand:Int):ListenableFuture<*> {
            seekCalls++
            value=value.buildUpon().setCurrentMediaItemIndex(mediaItemIndex).setContentPositionMs(positionMs.takeIf {it!=C.TIME_UNSET}?:0L).build()
            invalidateState();return Futures.immediateVoidFuture()
        }
        override fun handleSetPlaybackParameters(playbackParameters:PlaybackParameters):ListenableFuture<*> {
            value=value.buildUpon().setPlaybackParameters(playbackParameters).build()
            invalidateState();return Futures.immediateVoidFuture()
        }
        override fun handleRelease():ListenableFuture<*> = Futures.immediateVoidFuture()
        fun buffering() {value=value.buildUpon().setPlaybackState(Player.STATE_BUFFERING).build();invalidateState()}
        fun renameFirst(title:String) {
            items=listOf(item("liquid-fixture:5",title,"Liora Vale","dream",276_000),items[1])
            value=value.buildUpon().setPlaylist(items).build();invalidateState()
        }
        private fun item(id:String,title:String,artist:String,art:String,duration:Long)=MediaItemData.Builder(id)
            .setMediaItem(MediaItem.Builder().setMediaId(id).setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist)
                .setArtworkUri(Uri.parse("fixture:$art")).setDurationMs(duration).build()).build())
            .setDurationUs(duration*1000).setIsSeekable(true).build()
    }
}
