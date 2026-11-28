package ru.nedotify.app.data

import java.text.Normalizer
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

enum class SearchSection(val label: String, val previewSize: Int) {
    ARTISTS("Исполнители", 2),
    TRACKS("Треки", 3),
    ALBUMS("Альбомы", 3),
}

sealed interface MusicSearchHit {
    val section: SearchSection

    data class Recording(
        val track: Track, val cataloguePlayable: Boolean? = null, val externalOnly: Boolean = false,
        val temporaryUnverified: Boolean = false,
        val lyricsMatch: Boolean = false,
        val lyricsConfidence: Int = 0,
        val popularity: Int = 0,
    ) : MusicSearchHit {
        override val section = SearchSection.TRACKS
    }

    data class Catalog(val entry: CatalogHit) : MusicSearchHit {
        override val section = when (entry) {
            is CatalogArtist -> SearchSection.ARTISTS
            is CatalogAlbum -> SearchSection.ALBUMS
        }
    }
}

internal sealed interface SearchBatch {
    data class Results(
        val hits: List<MusicSearchHit>,
        val suggestedQuery: String? = null,
    ) : SearchBatch
    data object Unavailable : SearchBatch
}

internal data class SearchPage<T>(val results: List<T>, val next: String? = null)

internal suspend fun publishAvailableSearchHits(
    hits: List<MusicSearchHit>,
    slots: Semaphore,
    probe: suspend (Track) -> Track?,
    onUnverified: suspend () -> Unit = {},
    publish: suspend (List<MusicSearchHit>) -> Unit,
) = coroutineScope {
    val (unverified, ready) = hits.filterNot { it is MusicSearchHit.Recording && it.cataloguePlayable == false }
        .partition { it is MusicSearchHit.Recording && it.cataloguePlayable == null && !it.externalOnly }
    if (ready.isNotEmpty()) publish(ready)
    suspend fun publishUnverified(hit: MusicSearchHit.Recording) {
        onUnverified()
        publish(listOf(hit.copy(externalOnly = hit.track.source == "lmusic", temporaryUnverified = true)))
    }
    for (hit in unverified.filterIsInstance<MusicSearchHit.Recording>()) {
        launch {
            val available = try {
                withTimeout(7_000) { slots.withPermit { probe(hit.track) } }
            } catch (timeout: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                publishUnverified(hit)
                return@launch
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IOException) {
                if (error is SourceConnectionFailure || error !is SourceFailure ||
                    error.httpCode in setOf(401, 403, 408, 429) || (error.httpCode ?: 0) in 500..599) {
                    publishUnverified(hit)
                    return@launch
                } else null
            }
            if (available != null) {
                publish(listOf(hit.copy(track = available)))
            } else if (hit.track.source == "lmusic") {
                publish(listOf(hit.copy(externalOnly = true)))
            } else if (catalogueAudioSources(hit.track.source).isNotEmpty() && canDownloadTrack(hit.track)) {
                // A catalogue track may still have downloadable audio via another route.
                publish(listOf(hit.copy(temporaryUnverified = true)))
            }
        }
    }
}

internal fun rankMusicSearch(query: String, hits: List<MusicSearchHit>): List<MusicSearchHit> =
    SmartSearchRanker(query).rank(hits)

private val searchSeparators = Regex("[^\\p{L}\\p{N}]+")

internal fun searchText(value: String): String {
    val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё', 'е').trim()
    return normalized.replace(searchSeparators, " ").trim().ifEmpty { normalized }
}
