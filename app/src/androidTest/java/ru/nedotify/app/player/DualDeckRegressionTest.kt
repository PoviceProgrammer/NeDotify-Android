package ru.nedotify.app.player

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import ru.nedotify.app.data.AudioSettings
import ru.nedotify.app.data.AudioToolsSettings
import ru.nedotify.app.downloads.OfflineAsset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real-ExoPlayer regressions for PL-01 (offline detach index shift) and PL-02 (crossfade boundary-pause commands). */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DualDeckRegressionTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun audioToolsUpdateBothDecodersAndSleepStopsBeforeTheNextTrack() {
        AudioToolsProcessor().queueInput(AudioProcessor.EMPTY_BUFFER)
        withFixture(durationMs = 3_000L, withAudioTools = true) { fixture ->
            val sleepFinished = CountDownLatch(1)
            onMain {
                val deck = fixture.deck
                deck.configure(AudioSettings(crossfadeSeconds = 2, autoplay = true,
                    tools = AudioToolsSettings().withLinkedSpeed(1.25f).withSemitones(12)))
                assertEquals(2.5f, deck.active.playbackParameters.speed, 0f)
                assertEquals(2.5f, fixture.inactiveDeck().playbackParameters.pitch, 0f)
                deck.configure(AudioSettings(crossfadeSeconds = 2, autoplay = true,
                    tools = AudioToolsSettings().withSpeed(1.5f)))
                assertEquals(1f, deck.active.playbackParameters.pitch, 0f)
                assertEquals(1.5f, fixture.inactiveDeck().playbackParameters.speed, 0f)
                deck.onSleepTrackEnd = { sleepFinished.countDown() }
                deck.setMediaItems(listOf(onlineItem("a"), onlineItem("b")), 0, 0L)
                deck.setSleepAtTrackEnd(true)
                deck.prepare()
                deck.play()
            }
            val finished = sleepFinished.await(12, TimeUnit.SECONDS)
            onMain {
                assertNull(fixture.deck.active.playerError)
                assertTrue("Sleep command did not stop at the item boundary", finished)
                assertFalse(fixture.deck.playWhenReady)
                assertFalse(fixture.inactiveDeck().isPlaying)
                assertEquals("a", fixture.deck.active.currentMediaItem?.mediaId)
            }
        }
    }

    @Test fun playNextKeepsTheLiveCursorAndTheShuffledSuccessor() {
        withFixture(durationMs = 12_000L) { fixture ->
            onMain {
                val deck = fixture.deck
                val player = deck.active
                deck.setMediaItems(listOf("a", "b", "c", "d").map(::onlineItem), 1, 3_000L)
                deck.shuffleModeEnabled = true
                player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(intArrayOf(2, 1, 3, 0), 0L))

                deck.enqueueNext(onlineItem("x"))
                deck.enqueueNext(onlineItem("x"))

                assertEquals(listOf("a", "b", "x", "c", "d"),
                    (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId })
                assertEquals("b", player.currentMediaItem?.mediaId)
                assertEquals(3_000L, player.currentPosition)
                assertFalse(player.playWhenReady)
                assertEquals(2, player.nextMediaItemIndex)
                assertArrayEquals(intArrayOf(3, 1, 2, 4, 0), DualDeckPlayer.shuffleTraversal(player))
            }
        }
    }

    @Test fun qualityRecreatesQueuedRemoteSourcesWithoutReplacingTheCurrentSourceOrShuffleOrder() {
        withFixture(durationMs = 12_000L) { fixture ->
            onMain {
                val deck = fixture.deck
                val player = deck.active
                val items = listOf("a", "b", "c").map { id ->
                    MediaItem.Builder().setMediaId(id).setUri("nedotify://track/$id").build()
                }
                deck.setMediaItems(items, 1, 3_000L)
                deck.shuffleModeEnabled = true
                val order = intArrayOf(2, 1, 0)
                player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, 0L))
                fixture.createdRemoteSources.clear()

                deck.configure(AudioSettings(quality = "dataSaver"))

                assertEquals(listOf("a", "c"), fixture.createdRemoteSources)
                assertEquals("b", player.currentMediaItem?.mediaId)
                assertEquals(3_000L, player.currentPosition)
                assertEquals(0, player.nextMediaItemIndex)
                assertArrayEquals(order, DualDeckPlayer.shuffleTraversal(player))
            }
        }
    }

    @Test fun waveTailPreservesPauseAndPreparedSuccessorAndRejectsLateManualEdit() {
        withFixture(durationMs = 12_000L) { fixture ->
            onMain {
                val deck = fixture.deck
                val initial = listOf("a", "b", "c", "d", "e").map(::onlineItem)
                deck.setMediaItems(initial, 0, 3_000L)
                val tail = initial.drop(2)
                val replacement = tail.reversed()
                val edits = mutableListOf<String>()
                deck.onManualWaveEdit = { moved, removed -> edits += (moved + removed).map { it.mediaId } }
                assertFalse(deck.replaceUpcoming(1, initial.drop(1), initial.drop(1).reversed()))
                assertTrue(deck.replaceUpcoming(2, tail, replacement))
                assertEquals(3000L, deck.active.currentPosition)
                assertFalse(deck.playWhenReady)
                assertEquals("b", deck.active.getMediaItemAt(1).mediaId)
                assertEquals("e", deck.active.getMediaItemAt(2).mediaId)
                deck.moveMediaItem(2, 4)
                assertFalse(deck.replaceUpcoming(2, replacement, tail))
                deck.removeMediaItem(4)
                assertEquals(listOf("e", "e"), edits)
                assertFalse(deck.playWhenReady)
            }
        }
    }

    @Test fun playNextCanPopulateAnEmptyQueueWithoutStartingPlayback() {
        withFixture(durationMs = 12_000L) { fixture ->
            onMain {
                fixture.deck.shuffleModeEnabled = true
                fixture.deck.enqueueNext(onlineItem("first"))
                assertEquals("first", fixture.deck.active.currentMediaItem?.mediaId)
                assertEquals(1, fixture.deck.active.mediaItemCount)
                assertFalse(fixture.deck.playWhenReady)
            }
        }
    }

    @Test fun libraryRemovalClearsUntaggedTrackFromBothDecks() {
        withFixture(durationMs = 12_000L) { fixture ->
            onMain {
                val target = onlineItem("target")
                fixture.deck.setMediaItems(listOf(target, onlineItem("keep"), target))
                fixture.inactiveDeck().setMediaItem(target)
                fixture.deck.removeTrackFromQueue("target")
                assertEquals(1, fixture.deck.active.mediaItemCount)
                assertEquals("keep", fixture.deck.active.getMediaItemAt(0).mediaId)
                assertEquals(0, fixture.inactiveDeck().mediaItemCount)
            }
        }
    }

    @Test fun detachOfflineSourceNullReplacementBeforePlayingItemPreservesTrackAndPositionUnshuffled() {
        verifyDetachBeforeCurrent(shuffled = false)
    }

    @Test fun detachOfflineSourceNullReplacementBeforePlayingItemPreservesTrackPositionAndShuffleOrder() {
        verifyDetachBeforeCurrent(shuffled = true)
    }

    private fun verifyDetachBeforeCurrent(shuffled: Boolean) {
        withFixture(durationMs = 12_000L) { fixture ->
            onMain {
                fixture.deck.setMediaItems(
                    listOf(offlineItem("a"), onlineItem("b"), onlineItem("c")),
                    1,
                    3_000L,
                )
                if (shuffled) {
                    fixture.deck.shuffleModeEnabled = true
                    fixture.deck.active.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(intArrayOf(2, 1, 0), 0L))
                }
                fixture.deck.prepare()
                fixture.deck.play()
            }
            awaitCondition(description = "Initial playback on 'b' did not start") {
                fixture.deck.active.playbackState == Player.STATE_READY &&
                    fixture.deck.active.isPlaying &&
                    fixture.deck.active.currentMediaItem?.mediaId == "b"
            }

            onMain {
                assertEquals(1, fixture.deck.active.currentMediaItemIndex)
                fixture.deck.detachOfflineSource("a", null)
                assertEquals(0, fixture.inactiveDeck().mediaItemCount)
                assertEquals(2, fixture.deck.active.mediaItemCount)
                assertEquals(0, fixture.deck.active.currentMediaItemIndex)
                assertEquals("b", fixture.deck.active.currentMediaItem?.mediaId)
                assertTrue(fixture.deck.playWhenReady)
                assertTrue(fixture.deck.active.playWhenReady)
                val order = DualDeckPlayer.shuffleTraversal(fixture.deck.active)
                assertEquals(2, fixture.deck.active.shuffleOrder.length)
                assertEquals(listOf(0, 1), order.sorted())
                if (shuffled) {
                    assertArrayEquals(intArrayOf(1, 0), order)
                }
            }

            awaitCondition(description = "Playback did not resume on 'b' after detaching preceding offline item") {
                fixture.deck.active.playbackState == Player.STATE_READY &&
                    fixture.deck.active.isPlaying &&
                    fixture.deck.active.currentMediaItem?.mediaId == "b"
            }

            onMain {
                assertEquals(0, fixture.deck.active.currentMediaItemIndex)
                assertEquals("b", fixture.deck.active.currentMediaItem?.mediaId)
                val pos = fixture.deck.active.currentPosition
                assertTrue("Expected 'b' to resume near 3000ms, got $pos", pos in 2_900L..11_000L)
                assertTrue(fixture.deck.playWhenReady)
                assertTrue(fixture.deck.isPlaying)
                assertTrue(fixture.deck.active.playWhenReady)
                assertTrue(fixture.deck.active.isPlaying)
                assertEquals(0, fixture.inactiveDeck().mediaItemCount)
            }
        }
    }

    @Test fun detachOfflineSourceNullReplacementOnCurrentItemPausesNextTrackAtZero() {
        withFixture(durationMs = 12_000L) { fixture ->
            onMain {
                fixture.deck.setMediaItems(listOf(offlineItem("a"), onlineItem("b")), 0, 2_500L)
                fixture.deck.prepare()
                fixture.deck.play()
            }
            awaitCondition(description = "Playback on 'a' did not start") {
                fixture.deck.active.playbackState == Player.STATE_READY &&
                    fixture.deck.active.isPlaying &&
                    fixture.deck.active.currentMediaItem?.mediaId == "a"
            }

            onMain {
                fixture.deck.detachOfflineSource("a", null)
                assertEquals(0, fixture.inactiveDeck().mediaItemCount)
                assertEquals(1, fixture.deck.active.mediaItemCount)
                assertEquals(0, fixture.deck.active.currentMediaItemIndex)
                assertEquals("b", fixture.deck.active.currentMediaItem?.mediaId)
                assertEquals(0L, fixture.deck.active.currentPosition)
                assertFalse(fixture.deck.playWhenReady)
                assertFalse(fixture.deck.active.playWhenReady)
                assertFalse(fixture.deck.active.isPlaying)
            }

            Thread.sleep(150)
            onMain {
                assertEquals(0, fixture.deck.active.currentMediaItemIndex)
                assertEquals("b", fixture.deck.active.currentMediaItem?.mediaId)
                assertEquals(0L, fixture.deck.active.currentPosition)
                assertFalse(fixture.deck.playWhenReady)
                assertFalse(fixture.deck.active.playWhenReady)
                assertFalse(fixture.deck.active.isPlaying)
            }
        }
    }

    @Test fun detachOfflineSourceNullReplacementOnSoleItemLeavesEmptyQueuePausedCleanly() {
        withFixture(durationMs = 12_000L) { fixture ->
            onMain {
                fixture.deck.setMediaItems(listOf(offlineItem("a")), 0, 1_500L)
                fixture.deck.prepare()
                fixture.deck.play()
            }
            awaitCondition(description = "Playback on sole offline item did not start") {
                fixture.deck.active.playbackState == Player.STATE_READY && fixture.deck.active.isPlaying
            }

            onMain {
                fixture.deck.detachOfflineSource("a", null)
                assertEquals(0, fixture.inactiveDeck().mediaItemCount)
                assertEquals(0, fixture.deck.active.mediaItemCount)
                assertEquals(0, fixture.deck.mediaItemCount)
                assertNull(fixture.deck.currentMediaItem)
                assertFalse(fixture.deck.playWhenReady)
                assertFalse(fixture.deck.active.playWhenReady)
                assertFalse(fixture.deck.active.isPlaying)
            }
        }
    }

    @Test fun repeatModeChangeDuringCrossfadeBoundaryPauseResumesPlayback() {
        withBoundaryPausedFixture(listOf("a", "b")) { fixture ->
            onMain {
                fixture.deck.repeatMode = Player.REPEAT_MODE_ALL
                assertTrue(fixture.deck.playWhenReady)
                assertTrue(fixture.deck.active.playWhenReady)
            }
            awaitCondition(description = "Repeat mode change during boundary pause left active deck paused") {
                fixture.deck.active.playWhenReady && fixture.deck.active.isPlaying
            }
            onMain {
                assertEquals(Player.REPEAT_MODE_ALL, fixture.deck.repeatMode)
                assertTrue(fixture.deck.playWhenReady)
                assertTrue(fixture.deck.isPlaying)
                assertTrue(fixture.deck.active.playWhenReady)
                assertTrue(fixture.deck.active.isPlaying)
            }
        }
    }

    @Test fun seekToDuringCrossfadeBoundaryPauseSeeksAndResumesPlayback() {
        withBoundaryPausedFixture(listOf("a", "b")) { fixture ->
            onMain {
                fixture.deck.seekTo(1_000L)
                assertTrue(fixture.deck.playWhenReady)
                assertTrue(fixture.deck.active.playWhenReady)
            }
            awaitCondition(description = "seekTo during boundary pause left active deck paused") {
                fixture.deck.active.playWhenReady && fixture.deck.active.isPlaying
            }
            onMain {
                assertEquals(0, fixture.deck.active.currentMediaItemIndex)
                assertEquals("a", fixture.deck.active.currentMediaItem?.mediaId)
                val pos = fixture.deck.active.currentPosition
                assertTrue("Expected position near 1000ms after seek, got $pos", pos in 850L..3_000L)
                assertTrue(fixture.deck.playWhenReady)
                assertTrue(fixture.deck.isPlaying)
                assertTrue(fixture.deck.active.playWhenReady)
                assertTrue(fixture.deck.active.isPlaying)
            }
        }
    }

    @Test fun shuffleModeChangeDuringCrossfadeBoundaryPauseResumesPlayback() {
        withBoundaryPausedFixture(listOf("a", "b", "c"), repeatMode = Player.REPEAT_MODE_ALL) { fixture ->
            onMain {
                fixture.deck.shuffleModeEnabled = true
                assertTrue(fixture.deck.playWhenReady)
                assertTrue(fixture.deck.active.playWhenReady)
            }
            awaitCondition(description = "shuffleModeEnabled change during boundary pause left active deck paused") {
                fixture.deck.active.playWhenReady && fixture.deck.active.isPlaying
            }
            onMain {
                assertTrue(fixture.deck.shuffleModeEnabled)
                assertTrue(fixture.deck.playWhenReady)
                assertTrue(fixture.deck.isPlaying)
                assertTrue(fixture.deck.active.playWhenReady)
                assertTrue(fixture.deck.active.isPlaying)
            }
        }
    }

    @Test fun moveMediaItemDuringCrossfadeBoundaryPauseResumesPlayback() {
        withBoundaryPausedFixture(listOf("a", "b", "c")) { fixture ->
            onMain {
                fixture.deck.moveMediaItem(2, 1)
                assertTrue(fixture.deck.playWhenReady)
                assertTrue(fixture.deck.active.playWhenReady)
            }
            awaitCondition(description = "moveMediaItem during boundary pause left active deck paused") {
                fixture.deck.active.playWhenReady && fixture.deck.active.isPlaying
            }
            onMain {
                assertEquals("c", fixture.deck.getMediaItemAt(1).mediaId)
                assertTrue(fixture.deck.playWhenReady)
                assertTrue(fixture.deck.isPlaying)
                assertTrue(fixture.deck.active.playWhenReady)
                assertTrue(fixture.deck.active.isPlaying)
            }
        }
    }

    @Test fun setMediaItemsAndStopDuringCrossfadeBoundaryPauseDoNotResumeOldTrack() {
        withBoundaryPausedFixture(listOf("a", "b")) { fixture ->
            var oldResumed = false
            onMain {
                fixture.deck.active.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) oldResumed = true
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        if (mediaItem?.mediaId == "b") oldResumed = true
                    }
                })
                fixture.deck.setMediaItems(listOf(onlineItem("x")), 0, 0L)
                assertEquals("x", fixture.deck.active.currentMediaItem?.mediaId)
                assertFalse(fixture.deck.active.playWhenReady)
                assertFalse(fixture.deck.active.isPlaying)
            }
            Thread.sleep(150)
            onMain {
                assertFalse("handleSetMediaItems must not resume the old track during boundary pause", oldResumed)
                assertEquals("x", fixture.deck.active.currentMediaItem?.mediaId)
                assertFalse(fixture.deck.active.playWhenReady)
                assertFalse(fixture.deck.active.isPlaying)
            }
        }

        withBoundaryPausedFixture(listOf("a", "b")) { fixture ->
            var resumedAfterStop = false
            onMain {
                fixture.deck.active.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) resumedAfterStop = true
                    }
                })
                fixture.deck.stop()
                assertFalse(fixture.deck.playWhenReady)
                assertFalse(fixture.deck.active.playWhenReady)
                assertFalse(fixture.deck.active.isPlaying)
                assertEquals(Player.STATE_IDLE, fixture.deck.playbackState)
                assertEquals(Player.STATE_IDLE, fixture.deck.active.playbackState)
            }
            Thread.sleep(150)
            onMain {
                assertFalse(resumedAfterStop)
                assertFalse(fixture.deck.playWhenReady)
                assertFalse(fixture.deck.active.playWhenReady)
                assertFalse(fixture.deck.active.isPlaying)
                assertEquals(Player.STATE_IDLE, fixture.deck.playbackState)
            }
        }
    }

    private fun withBoundaryPausedFixture(
        ids: List<String>,
        repeatMode: Int = Player.REPEAT_MODE_OFF,
        block: (Fixture) -> Unit,
    ) {
        withFixture(durationMs = 6_000L) { fixture ->
            val started = CountDownLatch(1)
            val boundaryPaused = CountDownLatch(1)
            var sawPlaying = false
            onMain {
                fixture.deck.configure(AudioSettings(crossfadeSeconds = 2))
                fixture.deck.repeatMode = repeatMode
                fixture.deck.active.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) {
                            sawPlaying = true
                            started.countDown()
                        }
                    }

                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        if (sawPlaying && !playWhenReady &&
                            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
                        ) {
                            boundaryPaused.countDown()
                        }
                    }
                })
                fixture.deck.setMediaItems(ids.map(::onlineItem), 0, 3_600L)
                fixture.deck.prepare()
                fixture.deck.play()
            }
            assertTrue("Initial track did not start playing", started.await(10, TimeUnit.SECONDS))
            assertTrue("Outgoing deck did not hit crossfade boundary pause", boundaryPaused.await(10, TimeUnit.SECONDS))
            onMain {
                assertTrue(fixture.deck.playWhenReady)
                assertFalse(fixture.deck.active.playWhenReady)
                assertFalse(fixture.deck.active.isPlaying)
                assertEquals(Player.STATE_READY, fixture.deck.active.playbackState)
                assertTrue(fixture.inactiveDeck().isPlaying)
            }
            block(fixture)
        }
    }

    private inner class Fixture(durationMs: Long, withAudioTools: Boolean) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var nowMs = 1_000L
        lateinit var first: ExoPlayer
        lateinit var second: ExoPlayer
        lateinit var deck: DualDeckPlayer
        val createdRemoteSources = mutableListOf<String>()

        init {
            onMain {
                val base = DefaultMediaSourceFactory(context)
                val factory = object : MediaSource.Factory by base {
                    override fun createMediaSource(item: MediaItem): MediaSource {
                        val silence = SilenceMediaSource.Factory()
                            .setDurationUs(durationMs * 1_000L)
                            .createMediaSource()
                            .apply { updateMediaItem(item) }
                        if (item.localConfiguration?.uri?.scheme != "nedotify") return silence
                        createdRemoteSources += item.mediaId
                        return ResolvingMediaSource(item) { silence }
                    }
                }
                fun decoder(): ExoPlayer {
                    val builder = if (withAudioTools) ExoPlayer.Builder(context, AudioToolsRenderers(context, AudioToolsProcessor()))
                    else ExoPlayer.Builder(context)
                    return builder.setMediaSourceFactory(factory).build()
                }
                first = decoder()
                second = decoder()
                deck = DualDeckPlayer(context, first, second, scope, elapsed = { nowMs })
                deck.volume = 0f
            }
        }

        fun inactiveDeck(): ExoPlayer = if (deck.active === first) second else first

        fun close() {
            onMain {
                deck.release()
                scope.cancel()
            }
        }
    }

    private fun withFixture(durationMs: Long, withAudioTools: Boolean = false, block: (Fixture) -> Unit) {
        val fixture = Fixture(durationMs, withAudioTools)
        try {
            block(fixture)
        } finally {
            fixture.close()
        }
    }

    private fun offlineItem(id: String): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri("memory://offline-$id.wav")
        .setMimeType(MimeTypes.AUDIO_WAV)
        .setTag(OfflineAsset(id, "memory://offline-$id.wav", MimeTypes.AUDIO_WAV, "g"))
        .build()

    private fun onlineItem(id: String): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri("memory://online-$id.wav")
        .setMimeType(MimeTypes.AUDIO_WAV)
        .build()

    private fun awaitCondition(timeoutMs: Long = 10_000L, description: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            var matched = false
            onMain { matched = check() }
            if (matched) return
            Thread.sleep(25)
        }
        onMain { assertTrue(description, check()) }
    }

    private fun onMain(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }
}
