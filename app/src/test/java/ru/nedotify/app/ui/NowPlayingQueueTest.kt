package ru.nedotify.app.ui

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.C
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class NowPlayingQueueTest {
    @Test fun `unprepared restored queue uses the saved metadata duration`() {
        val item=MediaItem.Builder().setMediaId("restored").setMediaMetadata(MediaMetadata.Builder().setDurationMs(12_000).build()).build()
        val player=Proxy.newProxyInstance(Player::class.java.classLoader,arrayOf(Player::class.java)){_,method,_->
            when(method.name) {
                "getCurrentMediaItem"->item
                "getDuration"->C.TIME_UNSET
                "getPlaybackState"->Player.STATE_IDLE
                "getCurrentMediaItemIndex","getRepeatMode","getMediaItemCount"->0
                "isPlaying","getShuffleModeEnabled","getPlayWhenReady","isCommandAvailable"->false
                else->throw AssertionError("Unexpected projection call ${method.name}")
            }
        } as Player
        assertEquals(12_000L,playbackSnapshot(player,NowPlaying(),false,null).duration)
    }
    @Test fun `next requires a successor in the actual traversal and an available command`() {
        fun player(next:Boolean,allowed:Boolean)=Proxy.newProxyInstance(
            Player::class.java.classLoader,arrayOf(Player::class.java),
        ){_,method,args->
            when(method.name) {
                "isCommandAvailable"->{assertEquals(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,args.single());allowed}
                "hasNextMediaItem"->next
                else->throw AssertionError("Unexpected next command lookup ${method.name}")
            }
        } as Player
        assertFalse(canSkipToNext(player(next=false,allowed=true)))
        assertFalse(canSkipToNext(player(next=true,allowed=false)))
        assertTrue(canSkipToNext(player(next=true,allowed=true)))
    }
    private fun media(id:String,title:String,artist:String="")=MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).build()).build()

    @Test fun `an unchanged row keeps its instance`() {
        val old=QueueRow("a","Title","Artist","")
        assertSame(old,queueRow(media("a","Title","Artist"),old))
    }
    @Test fun `a changed row is a new instance`() {
        val old=QueueRow("a","Title","Artist","")
        assertNotSame(old,queueRow(media("a","Other","Artist"),old))
        assertNotSame(old,queueRow(media("b","Title","Artist"),old))
        assertNotSame(old,queueRow(media("a","Title","Other"),old))
    }
    @Test fun `an unchanged queue keeps its list, so the mirror comparison stays cheap`() {
        val rows=listOf(QueueRow("a","Title","Artist",""),QueueRow("b","Other","Artist2",""))
        val rebuilt=rows.map {queueRow(media(it.id,it.title,it.artist),it)}
        assertEquals(rows,rebuilt)
        assertSame(rows[0],rebuilt[0]);assertSame(rows[1],rebuilt[1])
        // The whole list is equal, so the state flow does not emit a new value.
        assertEquals(NowPlaying(id="a",queue=rows),NowPlaying(id="a",queue=rebuilt))
    }
    @Test fun `the row still reads as the pair the player screen expects`() {
        val row=QueueRow("a","Title","Artist","art")
        assertEquals("a",row.first);assertEquals("Title",row.second)
    }
    @Test fun `duration is carried by the queue mirror and changing it invalidates only its row`() {
        val item=media("a","Title").buildUpon().setMediaMetadata(MediaMetadata.Builder().setTitle("Title").setDurationMs(180_000L).build()).build()
        val row=queueRow(item,null)
        assertEquals(180_000L,row.durationMs)
        assertSame(row,queueRow(item,row))
        assertNotSame(row,queueRow(media("a","Title"),row))
    }
}
