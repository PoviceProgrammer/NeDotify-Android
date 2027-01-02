package ru.nedotify.app.ui

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.C
import ru.nedotify.app.player.WAVE_TRACE

/** Read-only Media3 projection used by the process connection and native fixture tests. */
internal fun playbackSnapshot(player:Player,previous:NowPlaying,rebuildQueue:Boolean,error:String?,playbackSpeed:Float=1f):NowPlaying {
    val item=player.currentMediaItem
    val queue=if(!rebuildQueue)previous.queue else {
        val rows=ArrayList<QueueRow>(player.mediaItemCount)
        var changed=previous.queue.size!=player.mediaItemCount
        for(index in 0 until player.mediaItemCount) {
            val old=previous.queue.getOrNull(index)
            val row=queueRow(player.getMediaItemAt(index),old)
            if(row!==old)changed=true
            rows+=row
        }
        if(changed)rows else previous.queue
    }
    return NowPlaying(item?.mediaId.orEmpty(),item?.mediaMetadata?.title?.toString().orEmpty(),
        item?.mediaMetadata?.artist?.toString().orEmpty(),item?.mediaMetadata?.artworkUri?.toString().orEmpty(),
        player.isPlaying,player.playbackState==Player.STATE_BUFFERING,
        player.duration.takeIf {it!=C.TIME_UNSET && it>=0}?:item?.mediaMetadata?.durationMs?.coerceAtLeast(0)?:0,player.shuffleModeEnabled,player.repeatMode,
        player.currentMediaItemIndex,queue,player.playWhenReady,error,playbackSpeed.takeIf {it.isFinite() && it>0f}?:1f,
        canSkipNext = canSkipToNext(player), canSkipPrevious = canSkipToPrevious(player))
}

internal fun canSkipToNext(player:Player):Boolean =
    player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM) && player.hasNextMediaItem()

internal fun canSkipToPrevious(player:Player):Boolean =
    player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM) && player.hasPreviousMediaItem()

/**
 * The row of a queue item, reusing the previous row when nothing changed: the
 * now-playing mirror's equality check then compares instances, not strings.
 */
internal fun queueRow(media:MediaItem,old:QueueRow?):QueueRow {
    val metadata=media.mediaMetadata
    val duration=metadata.durationMs?.coerceAtLeast(0)?:0
    val waveTrace = metadata.extras?.getString(WAVE_TRACE)?.takeIf(String::isNotBlank)
    val artworkUri=metadata.artworkUri
    if(old!=null&&old.id==media.mediaId&&old.durationMs==duration&&old.waveTrace==waveTrace&&
        old.title.contentMatches(metadata.title)&&old.artist.contentMatches(metadata.artist)) {
        val artworkMatches = when {
            artworkUri!=null && old.artworkUri!=null -> artworkUri===old.artworkUri || artworkUri==old.artworkUri
            artworkUri==null -> old.artworkUri==null && old.artwork.isEmpty()
            old.artworkUri==null -> old.artwork==artworkUri.toString()
            else -> false
        }
        if(artworkMatches) {
            if(artworkUri!=null && old.artworkUri==null)old.artworkUri=artworkUri
            return old
        }
    }
    return QueueRow(media.mediaId,metadata.title?.toString().orEmpty(),metadata.artist?.toString().orEmpty(),
        artworkUri?.toString().orEmpty(),duration,waveTrace).also {it.artworkUri=artworkUri}
}

/** Compares a mirrored row string with Media3 metadata without allocating a copy first. */
private fun String.contentMatches(other:CharSequence?):Boolean {
    if(other==null)return isEmpty()
    if(length!=other.length)return false
    for(index in indices)if(this[index]!=other[index])return false
    return true
}
