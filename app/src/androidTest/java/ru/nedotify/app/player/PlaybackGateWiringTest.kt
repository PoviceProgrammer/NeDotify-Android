package ru.nedotify.app.player

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import ru.nedotify.app.data.OfflineDownload
import ru.nedotify.app.data.AudioSettings
import ru.nedotify.app.data.Track

/** Tests the playback gate against two real Media3 player instances. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaybackGateWiringTest {
    private val context:Context get()=InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun aRefusedPlayFailsTheCommandAndReportsTheReason() = onMain {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        val deck=DualDeckPlayer(context,ExoPlayer.Builder(context).build(),ExoPlayer.Builder(context).build(),scope)
        var refusal:String?=null
        deck.playRefusal={PLAYBACK_REFUSED}
        deck.onPlaybackRefused={refusal=it}
        deck.setPlayWhenReady(true)
        assertEquals(PLAYBACK_REFUSED,refusal)
        // The play did not start: the player is still paused.
        assertFalse(deck.playWhenReady)
        deck.release();scope.cancel()
    }

    @Test fun aFreshPlayIsNotRefused() = onMain {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        val deck=DualDeckPlayer(context,ExoPlayer.Builder(context).build(),ExoPlayer.Builder(context).build(),scope)
        var refusal:String?=null
        deck.playRefusal={null}
        deck.onPlaybackRefused={refusal=it}
        deck.setPlayWhenReady(true)
        assertNull(refusal)
        deck.release();scope.cancel()
    }

    @Test fun aClosedGateInstallsTheQueuePaused() = onMain {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        val deck=DualDeckPlayer(context,ExoPlayer.Builder(context).build(),ExoPlayer.Builder(context).build(),scope)
        deck.canStartPlayback={false}
        val item=MediaItem.Builder().setMediaId("a").setUri("https://example.invalid/a.mp3").build()
        deck.setMediaItems(listOf(item),0,0L)
        assertFalse(deck.playWhenReady)
        deck.release();scope.cancel()
    }

    @Test fun aSelectionStampReachesTheInstallGateAndStaysOutOfTheLiveQueue() = onMain {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        val deck=DualDeckPlayer(context,ExoPlayer.Builder(context).build(),ExoPlayer.Builder(context).build(),scope)
        try {
            val original=MediaItem.Builder().setMediaId("a").setUri("https://example.invalid/a.mp3").build()
            val items=listOf(original).withPlaybackStartGeneration(12)
            val serialized=MediaItem.fromBundle(items.single().toBundle())
            assertEquals(12L,listOf(serialized).playbackStartGeneration())
            var checked:Long?=null
            deck.canStartPlayback={itemsToSet->checked=itemsToSet.playbackStartGeneration();false}
            deck.setMediaItems(items,0,0L)
            assertEquals(12L,checked)
            val installed = checkNotNull(deck.active.currentMediaItem)
            assertNull(listOf(installed).playbackStartGeneration())
            assertEquals(original.mediaId, installed.mediaId)
            assertEquals(original.localConfiguration, installed.localConfiguration)
        } finally {deck.release();scope.cancel()}
    }

    @Test fun searchLocalOnlySelectionSurvivesSerializationAndSourceRefresh() = onMain {
        val selected = MediaItem.Builder().setMediaId("yandex:fixture")
            .setUri("nedotify://yandex/fixture").build().withSearchLocalOnly().withSearchSelectedAt(42)
        val restored = MediaItem.fromBundle(selected.toBundle())
        assertTrue(restored.searchLocalOnly())
        assertEquals(42L, restored.searchSelectedAt())
        val refreshed = MediaItem.Builder().setMediaId(selected.mediaId)
            .setUri("nedotify://missing").build().withSearchSelectionOf(restored)
        assertTrue(refreshed.searchLocalOnly())
        assertEquals(42L, refreshed.searchSelectedAt())
    }

    @Test fun appendKeepsBothShuffleOrdersWithoutStoppingThePreparedStandby() = onMain {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        val first=ExoPlayer.Builder(context).build()
        val second=ExoPlayer.Builder(context).build()
        val deck=DualDeckPlayer(context,first,second,scope)
        try {
            val fixture=(0..3).map {index->
                MediaItem.Builder().setMediaId("track-$index").setUri("asset:///track-$index.mp3").build()
            }
            deck.configure(AudioSettings(crossfadeSeconds=6))
            val initial=intArrayOf(1,0)
            first.setMediaItems(fixture.take(2))
            first.shuffleModeEnabled=true
            first.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(initial,2))
            second.setMediaItems(fixture.take(2))
            second.shuffleModeEnabled=true
            second.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(initial,1))
            second.prepare()
            deck.appendMediaItems(fixture.drop(2))

            val expected=intArrayOf(1,0,2,3)
            assertArrayEquals(expected,DualDeckPlayer.shuffleTraversal(first))
            assertArrayEquals(expected,DualDeckPlayer.shuffleTraversal(second))
            assertNotEquals(androidx.media3.common.Player.STATE_IDLE,second.playbackState)
        } finally {deck.release();scope.cancel()}
    }

    @Test fun theLiveQueueItemAlwaysCarriesAUri() {
        val track=Track("soundcloud:1","Название","Исполнитель","Альбом",1000L,"soundcloud")
        val plain=trackMediaItem(track)
        assertNotNull(plain.localConfiguration)
        assertNotNull(plain.localConfiguration!!.uri)
        val saved=OfflineDownload(trackId="soundcloud:1",generation="g",state="complete",uri="content://media/1")
        val offline=trackMediaItem(track,saved)
        assertNotNull(offline.localConfiguration)
        assertNotNull(offline.localConfiguration!!.uri)
    }

    private fun onMain(block:()->Unit) {InstrumentationRegistry.getInstrumentation().runOnMainSync(block)}
}
