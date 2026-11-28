package ru.nedotify.app.player

import android.os.Bundle
import androidx.media3.common.MediaItem
import ru.nedotify.app.data.youtubeWatchPage

/** Shared by the in-process controller and session, on their main looper. */
internal class PlaybackStartIntent {
    var generation = 0L
        private set
    private var youtubeFallbackTrackId: String? = null

    fun interrupt() {
        generation++
        clearYouTubeFallback()
    }
    fun permits(request: Long) = request == generation

    fun armYouTubeFallback(trackId: String) {
        youtubeFallbackTrackId = trackId.takeIf { youtubeWatchPage(it) != null }
    }

    fun clearYouTubeFallback() {
        youtubeFallbackTrackId = null
    }

    fun takeYouTubeFallback(trackId: String): String? {
        if (youtubeFallbackTrackId != trackId) return null
        clearYouTubeFallback()
        return youtubeWatchPage(trackId)
    }
}

private const val START_GENERATION = "ru.nedotify.app.PLAYBACK_START_GENERATION"

internal fun MediaItem.withPlaybackStartGeneration(generation: Long): MediaItem {
    val extras = Bundle(requestMetadata.extras ?: Bundle.EMPTY).apply {
        putLong(START_GENERATION, generation)
    }
    return buildUpon().setRequestMetadata(requestMetadata.buildUpon().setExtras(extras).build()).build()
}

internal fun List<MediaItem>.playbackStartGeneration(): Long? =
    firstOrNull()?.requestMetadata?.extras?.takeIf { it.containsKey(START_GENERATION) }?.getLong(START_GENERATION)

internal fun List<MediaItem>.withPlaybackStartGeneration(generation: Long?): List<MediaItem> =
    if (generation == null) this
    else mapIndexed { index, item -> if (index == 0) item.withPlaybackStartGeneration(generation) else item }

/** The selection stamp belongs to the session command, not the installed source. */
internal fun List<MediaItem>.withoutPlaybackStartGeneration(): List<MediaItem> =
    if (playbackStartGeneration() == null) this
    else mapIndexed { index, item ->
        if (index != 0) item
        else {
            val extras = Bundle(item.requestMetadata.extras).apply { remove(START_GENERATION) }
            item.buildUpon().setRequestMetadata(
                item.requestMetadata.buildUpon().setExtras(extras.takeUnless { it.isEmpty }).build()
            ).build()
        }
    }
