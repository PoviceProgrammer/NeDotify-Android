package ru.nedotify.app.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercises actual Media3 per-controller queues, rather than assuming callback order. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SessionGateOrderingTest {
    @Test fun failedSetCannotRunItsTrailingPlayOnTheOldPausedItem() {
        val fixture=Fixture()
        try {
            val controller=fixture.connect()
            fixture.main {controller.setMediaItems(listOf(fixture.item("new")));controller.prepare();controller.play()}
            assertTrue(fixture.resolving.await(5,TimeUnit.SECONDS))
            fixture.main {fixture.gate.fail(fixture.selection);fixture.selection.setException(IllegalStateException("synthetic selection failure"))}
            assertTrue(fixture.finished.await(5,TimeUnit.SECONDS))
            fixture.main {assertEquals(1,fixture.refusals);assertFalse(fixture.deck.playWhenReady)}
        } finally {fixture.close()}
    }
    @Test fun freshControllerDoesNotConsumeAnotherControllersInterruptedPlay() {
        val fixture=Fixture()
        try {
            val slow=fixture.connect();val fresh=fixture.connect()
            fixture.main {slow.setMediaItems(listOf(fixture.item("new")));slow.prepare();slow.play()}
            assertTrue(fixture.resolving.await(5,TimeUnit.SECONDS))
            fixture.main {fixture.gate.interruptPlay();fresh.play()}
            assertTrue(fixture.finished.await(5,TimeUnit.SECONDS))
            fixture.main {assertEquals("Fresh controller consumed the slow controller's stale command",0,fixture.refusals)}
            fixture.finished=CountDownLatch(1)
            fixture.main {fixture.selection.set(MediaSession.MediaItemsWithStartPosition(listOf(fixture.item("new")),0,0))}
            assertTrue(fixture.finished.await(5,TimeUnit.SECONDS))
            fixture.main {assertEquals(1,fixture.refusals);assertFalse(fixture.deck.playWhenReady)}
        } finally {fixture.close()}
    }
    private class Fixture {
        private val instrumentation=InstrumentationRegistry.getInstrumentation()
        val gate=PendingSelectionGate()
        val selection=SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        val resolving=CountDownLatch(1)
        var finished=CountDownLatch(1)
        var refusals=0
        lateinit var deck:DualDeckPlayer
        private lateinit var session:MediaSession
        private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        private val controllers=mutableListOf<MediaController>()
        init {main {
            val context=instrumentation.targetContext
            val base=DefaultMediaSourceFactory(context)
            val silence=object:MediaSource.Factory by base {
                override fun createMediaSource(item:MediaItem):MediaSource=SilenceMediaSource.Factory().setDurationUs(60_000_000).createMediaSource()
            }
            fun decoder()=ExoPlayer.Builder(context).setMediaSourceFactory(silence).build()
            deck=DualDeckPlayer(context,decoder(),decoder(),scope)
            deck.setMediaItem(item("old"));deck.volume=0f
            deck.playRefusal={playing->playbackRefusal(playing,gate.evaluatePlay(playing,session.controllerForCurrentRequest))}
            deck.canStartPlayback={gate.canStartPlayback(session.controllerForCurrentRequest)}
            deck.onPlaybackInterrupted={gate.interruptPlay()}
            deck.onPlaybackRefused={refusals++}
            session=MediaSession.Builder(context,deck).setId("gate-fixture-${System.nanoTime()}")
                .setCallback(object:MediaSession.Callback {
                    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                    override fun onPlayerCommandRequest(session:MediaSession,controller:MediaSession.ControllerInfo,command:Int):Int {
                        if(command==Player.COMMAND_PLAY_PAUSE)gate.expectQueuedPlay(controller)
                        if(command==Player.COMMAND_CHANGE_MEDIA_ITEMS || command==Player.COMMAND_SET_MEDIA_ITEM)gate.expectQueueChange(controller)
                        return SessionResult.RESULT_SUCCESS
                    }
                    override fun onSetMediaItems(session:MediaSession,controller:MediaSession.ControllerInfo,items:MutableList<MediaItem>,index:Int,position:Long):ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                        gate.begin(selection,controller);resolving.countDown();return selection
                    }
                    override fun onPlayerInteractionFinished(session:MediaSession,controller:MediaSession.ControllerInfo,commands:Player.Commands) {
                        gate.finishCommands(controller);finished.countDown()
                    }
                }).build()
        }}
        fun item(id:String)=MediaItem.Builder().setMediaId(id).setUri("memory://$id").build()
        fun main(block:()->Unit)=instrumentation.runOnMainSync(block)
        fun connect():MediaController {
            lateinit var future:ListenableFuture<MediaController>
            main {future=MediaController.Builder(instrumentation.targetContext,session.token).buildAsync()}
            return future.get(5,TimeUnit.SECONDS).also {controllers+=it}
        }
        fun close()=main {controllers.forEach(MediaController::release);session.release();deck.release();scope.cancel()}
    }
}
