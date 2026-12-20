package ru.nedotify.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.*
import ru.nedotify.app.downloads.OfflineAsset
import ru.nedotify.app.downloads.OfflineReadLeases
import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Synthetic memory-only sources: no application library, network or downloads are used. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaybackSourcesTest {
    @Test fun renewedHlsManifestsBypassNormalizedSegmentCache() {
        var manifestReads=0
        val network=DataSource.Factory {
            manifestReads++
            ByteArrayDataSource("#EXTM3U\nsegment.aac?Signature=manifest-$manifestReads\n".toByteArray())
        }
        val cached=DataSource.Factory {ByteArrayDataSource("cached-segment".toByteArray())}
        val factory=playbackHlsDataSources(network,cached)
        fun read(type:Int,url:String):String {
            val dataSource=factory.createDataSource(type)
            try {
                val size=dataSource.open(DataSpec(Uri.parse(url))).toInt()
                val bytes=ByteArray(size)
                assertEquals(size,dataSource.read(bytes,0,size))
                return bytes.decodeToString()
            } finally {dataSource.close()}
        }

        val manifest="https://synthetic.sndcdn.com/playlist.m3u8"
        assertTrue(read(C.DATA_TYPE_MANIFEST,"$manifest?Signature=old").contains("manifest-1"))
        assertTrue(read(C.DATA_TYPE_MANIFEST,"$manifest?Signature=new").contains("manifest-2"))
        assertEquals("cached-segment",read(C.DATA_TYPE_MEDIA,"https://synthetic.sndcdn.com/segment.aac"))
        assertEquals(2,manifestReads)
    }

    @Test fun selectedSyntheticAudioMeasuresTimeToFirstAudioPosition() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val started = java.util.concurrent.atomic.AtomicLong()
        val elapsed = java.util.concurrent.atomic.AtomicLong(-1)
        val played = CountDownLatch(1)
        lateinit var player: ExoPlayer
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val factory = DefaultMediaSourceFactory(DataSource.Factory { ByteArrayDataSource(wav()) })
            player = ExoPlayer.Builder(context).setMediaSourceFactory(factory).build()
            player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                override fun onAudioPositionAdvancing(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                                                      playoutStartSystemTimeMs: Long) {
                    if (elapsed.compareAndSet(-1, android.os.SystemClock.elapsedRealtime() - started.get())) played.countDown()
                }
            })
            started.set(android.os.SystemClock.elapsedRealtime())
            player.setMediaItem(MediaItem.Builder().setUri("memory://fixture.wav").setMediaId("search:fixture")
                .build().withSearchSelectedAt(started.get()))
            player.prepare()
            player.play()
        }
        try {
            assertTrue("Media3 did not advance audio position", played.await(10, TimeUnit.SECONDS))
            android.util.Log.i("SmartSearchFixture", "SYNTHETIC_TIME_TO_PLAY ms=${elapsed.get()}")
            assertTrue(elapsed.get() >= 0)
        } finally {
            instrumentation.runOnMainSync { player.release() }
        }
    }

    @Test fun offlineDetachAcknowledgmentWaitsForTheRealLoaderToClose() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val leases=OfflineReadLeases()
        val reading=CountDownLatch(1);val closed=CountDownLatch(1);val acknowledged=CountDownLatch(1)
        val error=AtomicReference<Throwable?>()
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        lateinit var deck:DualDeckPlayer
        instrumentation.runOnMainSync {
            val factory=DataSource.Factory {object:DataSource {
                private var position=0
                private var lease:AutoCloseable?=null
                private val header=wav().copyOf(44)
                override fun addTransferListener(listener:TransferListener) {}
                override fun open(spec:DataSpec):Long {lease=leases.acquire("fixture");return C.LENGTH_UNSET.toLong()}
                override fun getUri():Uri=Uri.parse("memory://offline.wav")
                override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
                    if(position<header.size) {
                        val count=minOf(length,header.size-position);header.copyInto(buffer,offset,position,position+count);position+=count;return count
                    }
                    reading.countDown()
                    try {CountDownLatch(1).await(10,TimeUnit.SECONDS);throw InterruptedIOException("Synthetic loader was not cancelled")}
                    catch(_:InterruptedException){throw InterruptedIOException("Synthetic cancellation")}
                }
                override fun close() {lease?.close();lease=null;closed.countDown()}
            }}
            fun decoder()=ExoPlayer.Builder(instrumentation.targetContext).setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build()
            deck=DualDeckPlayer(instrumentation.targetContext,decoder(),decoder(),scope)
            deck.setMediaItem(MediaItem.Builder().setMediaId("fixture").setUri("memory://offline.wav")
                .setMimeType(MimeTypes.AUDIO_WAV).setTag(OfflineAsset("fixture","memory://offline.wav",MimeTypes.AUDIO_WAV,"g")).build())
            deck.prepare()
        }
        try {
            assertTrue("Synthetic source did not hold a live loader",reading.await(5,TimeUnit.SECONDS))
            assertEquals(1L,closed.count)
            instrumentation.runOnMainSync {scope.launch {
                try {
                    val online=MediaItem.Builder().setMediaId("fixture").setUri("memory://online.wav").setMimeType(MimeTypes.AUDIO_WAV).build()
                    deck.detachOfflineSource("fixture",online)
                    withTimeout(5000){deck.awaitPendingDecoderCommands();leases.awaitClosed("fixture")}
                    assertEquals("Acknowledged before DataSource.close",0L,closed.count)
                    assertFalse(deck.playWhenReady)
                    assertNull(deck.currentMediaItem?.localConfiguration?.tag)
                } catch(failure:Throwable){error.set(failure)}
                finally {acknowledged.countDown()}
            }}
            assertTrue("Decoder-close acknowledgment timed out",acknowledged.await(7,TimeUnit.SECONDS))
            assertNull(error.get())
        } finally {instrumentation.runOnMainSync {deck.release();scope.cancel()}}
    }
    @Test fun anHlsCatalogItemCanPrepareAProgressiveFallback() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val ready=CountDownLatch(1)
        val error=AtomicReference<PlaybackException?>()
        lateinit var player:ExoPlayer
        instrumentation.runOnMainSync {
            val actual=DefaultMediaSourceFactory(DataSource.Factory {ByteArrayDataSource(wav())})
            val fallback=object:MediaSource.Factory by actual {
                override fun createMediaSource(item:MediaItem):MediaSource = ResolvingMediaSource(item) {
                    delay(20)
                    actual.createMediaSource(it.buildUpon().setUri("memory://fallback.wav").setMimeType(MimeTypes.AUDIO_WAV).build())
                }
            }
            player=ExoPlayer.Builder(instrumentation.targetContext).setMediaSourceFactory(fallback).build()
            player.addListener(object:Player.Listener {
                override fun onPlaybackStateChanged(state:Int) {if(state==Player.STATE_READY)ready.countDown()}
                override fun onPlayerError(failure:PlaybackException) {error.set(failure);ready.countDown()}
            })
            player.setMediaItem(MediaItem.Builder().setMediaId("synthetic-fallback").setUri("nedotify://track/test")
                .setMimeType(MimeTypes.APPLICATION_M3U8).build())
            player.prepare()
        }
        try {
            assertTrue("Decoder did not prepare",ready.await(8,TimeUnit.SECONDS))
            assertNull("Fallback picked the catalog format instead of the resolved format",error.get())
            instrumentation.runOnMainSync {assertEquals(Player.STATE_READY,player.playbackState);assertTrue(player.duration>0)}
        } finally {instrumentation.runOnMainSync {player.release()}}
    }

    @Test fun afterAResolvedStreamFailsTheDecoderPreparesAReplacementAtTheSamePosition() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val failed = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val firstError = AtomicReference<PlaybackException?>()
        val fallbackOpened = CountDownLatch(1)
        lateinit var player: ExoPlayer
        val item = MediaItem.Builder().setMediaId("retry").setUri("nedotify://track/retry").build()
        val retryTag = Any()
        val order = intArrayOf(2, 1, 0)
        instrumentation.runOnMainSync {
            val concrete = DefaultMediaSourceFactory(DataSource.Factory {
                val delegate = ByteArrayDataSource(wav(samples = 40_000))
                object : DataSource by delegate {
                    override fun open(dataSpec: DataSpec): Long {
                        when (dataSpec.uri.host) {
                            "expired" -> throw DataSourceException(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
                            "fallback" -> fallbackOpened.countDown()
                        }
                        return delegate.open(dataSpec)
                    }
                }
            }).setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
            val sourceFactory = object : MediaSource.Factory by concrete {
                override fun createMediaSource(item: MediaItem): MediaSource = ResolvingMediaSource(item) {
                    val host = when {
                        it.localConfiguration?.tag === retryTag -> "fallback"
                        it.mediaId == "retry" -> "expired"
                        else -> "adjacent"
                    }
                    concrete.createMediaSource(it.buildUpon().setUri("memory://$host/tone.wav")
                        .setMimeType(MimeTypes.AUDIO_WAV).build())
                }
            }
            player = ExoPlayer.Builder(instrumentation.targetContext).setMediaSourceFactory(sourceFactory).build()
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    firstError.compareAndSet(null, error)
                    failed.countDown()
                }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) ready.countDown()
                }
            })
            player.setMediaItems(listOf(item.buildUpon().setMediaId("before").build(), item,
                item.buildUpon().setMediaId("after").build()), 1, 150)
            player.shuffleModeEnabled = true
            player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, 0L))
            player.prepare()
        }
        try {
            assertTrue(failed.await(8, TimeUnit.SECONDS))
            assertEquals(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, firstError.get()?.errorCode)
            instrumentation.runOnMainSync {
                assertEquals(item, player.currentMediaItem)
                player.replaceFailedSource(1, player.currentPosition, item.buildUpon().setTag(retryTag).build())
            }
            assertTrue("The replacement stream was never opened", fallbackOpened.await(8, TimeUnit.SECONDS))
            assertTrue("The decoder did not become ready after opening the replacement stream", ready.await(8, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertEquals("retry", player.currentMediaItem?.mediaId)
                assertEquals(item.localConfiguration?.uri, player.currentMediaItem?.localConfiguration?.uri)
                assertEquals(150L, player.currentPosition)
                assertEquals(1, player.currentMediaItemIndex)
                assertFalse(player.playWhenReady)
                assertArrayEquals(order, DualDeckPlayer.shuffleTraversal(player))
            }
        } finally {
            instrumentation.runOnMainSync { player.release() }
        }
    }
    @Test fun localAudioNeverAcquiresTheStreamingCache() {
        var cacheAcquisitions=0
        val factory=DataSource.Factory {ByteArrayDataSource(byteArrayOf(1,2,3))}
        val source=PlaybackDataSource(factory){cacheAcquisitions++;factory}
        assertEquals(0,cacheAcquisitions)
        try {
            assertEquals(3L,source.open(DataSpec(Uri.parse("content://synthetic/audio"))))
            val bytes=ByteArray(3)
            assertEquals(3,source.read(bytes,0,3));assertArrayEquals(byteArrayOf(1,2,3),bytes)
            assertEquals(0,cacheAcquisitions)
        } finally {source.close()}
    }
    @Test fun remoteAudioAcquiresTheCacheOnlyWhenTheLoaderOpensIt() {
        var cacheAcquisitions=0
        val factory=DataSource.Factory {ByteArrayDataSource(byteArrayOf(7))}
        val source=PlaybackDataSource(factory){cacheAcquisitions++;factory}
        assertEquals(0,cacheAcquisitions)
        try {
            source.open(DataSpec(Uri.parse("https://synthetic.invalid/audio")))
            assertEquals(1,cacheAcquisitions)
        } finally {source.close()}
    }
    private fun wav(samples: Int = 8_000):ByteArray {
        return ByteBuffer.allocate(44+samples*2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray());putInt(36+samples*2);put("WAVEfmt ".toByteArray());putInt(16)
            putShort(1.toShort());putShort(1.toShort());putInt(8000);putInt(16000);putShort(2.toShort());putShort(16.toShort())
            put("data".toByteArray());putInt(samples*2)
            repeat(samples){putShort(0.toShort())}
        }.array()
    }
}
