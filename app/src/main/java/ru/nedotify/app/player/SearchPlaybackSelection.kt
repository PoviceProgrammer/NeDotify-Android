package ru.nedotify.app.player

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.nedotify.app.NeDotifyApp
import ru.nedotify.app.data.SearchPlaybackHints
import ru.nedotify.app.data.Track
import ru.nedotify.app.downloads.downloadCacheKey

private const val SEARCH_LOCAL_ONLY = "ru.nedotify.app.SEARCH_LOCAL_ONLY"
private const val SEARCH_SELECTED_AT = "ru.nedotify.app.SEARCH_SELECTED_AT"

/** Search selections retain a local-only restriction across MediaSession queue rebuilding. */
internal fun MediaItem.withSearchLocalOnly(): MediaItem = withSearchExtra {
    putBoolean(SEARCH_LOCAL_ONLY, true)
}.withoutRemoteArtwork()

internal fun MediaItem.searchLocalOnly(): Boolean =
    requestMetadata.extras?.getBoolean(SEARCH_LOCAL_ONLY) == true

internal fun MediaItem.withSearchSelectedAt(elapsedMs: Long): MediaItem = withSearchExtra {
    putLong(SEARCH_SELECTED_AT, elapsedMs)
}

internal fun MediaItem.searchSelectedAt(): Long? =
    requestMetadata.extras?.takeIf { it.containsKey(SEARCH_SELECTED_AT) }?.getLong(SEARCH_SELECTED_AT)

internal fun MediaItem.withSearchSelectionOf(previous: MediaItem): MediaItem {
    val localOnly = previous.searchLocalOnly()
    val selectedAt = previous.searchSelectedAt()
    if (!localOnly && selectedAt == null) return this
    val selected = withSearchExtra {
        if (localOnly) putBoolean(SEARCH_LOCAL_ONLY, true)
        if (selectedAt != null) putLong(SEARCH_SELECTED_AT, selectedAt)
    }
    return if (localOnly) selected.withoutRemoteArtwork() else selected
}

private fun MediaItem.withoutRemoteArtwork(): MediaItem =
    if (mediaMetadata.artworkUri?.scheme in setOf("http", "https"))
        buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setArtworkUri(null).build()).build()
    else this

private fun MediaItem.withSearchExtra(update: Bundle.() -> Unit): MediaItem {
    val extras = Bundle(requestMetadata.extras ?: Bundle.EMPTY).apply(update)
    return buildUpon().setRequestMetadata(requestMetadata.buildUpon().setExtras(extras.takeUnless { it.isEmpty }).build()).build()
}

/** Recheck the live library at selection time, including on a history-row selection. */
@androidx.annotation.OptIn(UnstableApi::class)
internal suspend fun searchLocalYandexAvailable(app: NeDotifyApp, track: Track): Boolean {
    if (track.source !in SearchPlaybackHints.yandexSources) return true
    return withContext(Dispatchers.IO) {
        val current = app.repository.dao.track(track.id) ?: return@withContext false
        if (app.repository.searchReadableLocalAsset(current)) return@withContext true
        val download = app.repository.dao.download(track.id)
            ?.takeIf { it.state == "complete" && it.bytes > 0 && it.uri.isNotBlank() }
            ?: return@withContext false
        val storage = app.downloads.storage
        val key = storage.resolveOfflineKey(track.id, download.uri)
        val keys = storage.keys(track.id)
        if (key !in keys || storage.bytes(track.id) < download.bytes || !storage.resourceComplete(key))
            return@withContext false
        // A SimpleCache index can still describe a span whose backing file was
        // removed by the system. Check the actual files before allowing playback.
        keys.all { resource ->
            val spans = storage.cache.getCachedSpans(resource)
            spans.isNotEmpty() && spans.all { span ->
                val file = span.file
                file != null && file.isFile && file.length() >= span.length
            }
        }
    }
}
