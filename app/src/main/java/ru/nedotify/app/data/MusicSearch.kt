package ru.nedotify.app.data

import java.text.Normalizer
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

enum class SearchSection(val label: String, val previewSize: Int) {
    ARTISTS("Исполнители", 2),
    TRACKS("Треки", 3),
    ALBUMS("Альбомы", 3),
    PLAYLISTS("Плейлисты", 3),
}

internal fun CatalogKind?.searchSection(): SearchSection = when (this) {
    null -> SearchSection.TRACKS
    CatalogKind.ARTIST -> SearchSection.ARTISTS
    CatalogKind.ALBUM -> SearchSection.ALBUMS
    CatalogKind.PLAYLIST -> SearchSection.PLAYLISTS
}

enum class SearchAvailability {
    LOCAL_VERIFIED, STREAM_VERIFIED, CATALOG_PLAYABLE, UNVERIFIED, TEMPORARY_FAILURE, UNAVAILABLE, EXTERNAL_ONLY
}

sealed interface MusicSearchHit {
    val section: SearchSection

    data class Recording(
        val track: Track, val cataloguePlayable: Boolean? = null, val externalOnly: Boolean = false,
        val temporaryUnverified: Boolean = false,
        val lyricsMatch: Boolean = false,
        val lyricsConfidence: Int = 0,
        val popularity: Int = 0,
        val lyricEvidence: LyricSearchEvidence? = null,
        val availability: SearchAvailability? = null,
        val recordingIds: SearchRecordingIds = SearchRecordingIds(),
    ) : MusicSearchHit {
        override val section = SearchSection.TRACKS
    }

    data class Catalog(val entry: CatalogHit) : MusicSearchHit {
        override val section = when (entry) {
            is CatalogArtist -> SearchSection.ARTISTS
            is CatalogAlbum -> SearchSection.ALBUMS
        }
    }

    data class Playlist(
        val source: String, val id: String, val title: String, val artwork: String = "",
        val owner: String = "", val trackCount: Int? = null, val url: String? = null, val smart: Boolean = false,
    ) : MusicSearchHit {
        override val section = SearchSection.PLAYLISTS
    }
}

internal data class SearchCursor(val provider: String, val query: String, val kind: CatalogKind?, val token: String)

internal sealed interface SearchBatch {
    data class Results(
        val hits: List<MusicSearchHit>,
        val suggestedQuery: String? = null,
        val local: Boolean = false,
        val artistVerdicts: Map<CatalogKey, ArtistCatalogVerdict> = emptyMap(),
        val removed: Set<String> = emptySet(),
        val localAppend: Boolean = false,
    ) : SearchBatch
    data class Continuation(val previous: SearchCursor?, val next: SearchCursor?) : SearchBatch
    data object Unavailable : SearchBatch
}

internal data class SearchPage<T>(val results: List<T>, val next: String? = null)

internal suspend fun publishAvailableSearchHits(
    hits: List<MusicSearchHit>,
    slots: Semaphore,
    probe: suspend (Track) -> Track?,
    publish: suspend (List<MusicSearchHit>) -> Unit,
) = coroutineScope {
    val (unverified, ready) = hits.filterNot { it is MusicSearchHit.Recording && it.cataloguePlayable == false }
        .partition { it is MusicSearchHit.Recording && it.cataloguePlayable == null && !it.externalOnly }
    if (ready.isNotEmpty()) publish(ready)
    val recordingsToProbe = unverified.filterIsInstance<MusicSearchHit.Recording>()
    if (recordingsToProbe.isEmpty()) return@coroutineScope

    val probeOutputs = Channel<MusicSearchHit>(Channel.UNLIMITED)
    var flushedFirst = ready.isNotEmpty()
    val batcher = launch {
        val buffer = mutableListOf<MusicSearchHit>()
        while (true) {
            val first = probeOutputs.receiveCatching().getOrNull() ?: break
            buffer += first
            if (!flushedFirst) {
                while (true) {
                    val extra = probeOutputs.tryReceive().getOrNull() ?: break
                    buffer += extra
                }
                publish(buffer.toList())
                buffer.clear()
                flushedFirst = true
                continue
            }
            var closed = false
            withTimeoutOrNull(80L) {
                while (true) {
                    val next = probeOutputs.receiveCatching()
                    if (next.isClosed) {
                        closed = true
                        break
                    }
                    buffer += next.getOrThrow()
                }
            }
            if (buffer.isNotEmpty()) {
                publish(buffer.toList())
                buffer.clear()
            }
            if (closed) break
        }
    }

    suspend fun queueUnverified(hit: MusicSearchHit.Recording) {
        probeOutputs.send(hit.copy(externalOnly = hit.track.source == "lmusic", temporaryUnverified = true))
    }

    try {
        coroutineScope {
            for (hit in recordingsToProbe) {
                launch {
                    val available = try {
                        withTimeout(7_000) { slots.withPermit { probe(hit.track) } }
                    } catch (_: TimeoutCancellationException) {
                        currentCoroutineContext().ensureActive()
                        queueUnverified(hit)
                        return@launch
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: IOException) {
                        val hasFallback = DownloadAndPlaybackPolicy.fallbackSources(hit.track.source).isNotEmpty()
                        val keepYouTubeFallback = hit.track.source == "youtube" && hasFallback &&
                            error is SourceFailure && error.httpCode !in setOf(400, 404, 410)
                        if (error is YouTubeGuestAudioUnavailable || error is SourceConnectionFailure || error !is SourceFailure ||
                            error.httpCode in setOf(401, 403, 408, 429) || (error.httpCode ?: 0) in 500..599 ||
                            keepYouTubeFallback) {
                            queueUnverified(hit)
                            return@launch
                        } else null
                    }
                    if (available != null) {
                        probeOutputs.send(hit.copy(track = available, cataloguePlayable = true))
                    } else if (hit.track.source == "lmusic") {
                        probeOutputs.send(hit.copy(externalOnly = true))
                    } else if (catalogueAudioSources(hit.track.source).isNotEmpty() && canDownloadTrack(hit.track)) {
                        // A catalogue track may still have downloadable audio via another route.
                        probeOutputs.send(hit.copy(temporaryUnverified = true))
                    }
                }
            }
        }
    } finally {
        probeOutputs.close()
    }
    batcher.join()
}

internal fun rankMusicSearch(
    query: String,
    hits: List<MusicSearchHit>,
    artistVerdicts: Map<CatalogKey, ArtistCatalogVerdict> = emptyMap(),
): List<MusicSearchHit> =
    SmartSearchRanker(query).rank(hits, artistVerdicts = artistVerdicts)

private val searchSeparators = Regex("[^\\p{L}\\p{N}]+")

internal fun searchText(value: String): String {
    val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё', 'е').trim()
    return normalized.replace(searchSeparators, " ").trim().ifEmpty { normalized }
}

internal fun matchesLocalSearch(query: String, vararg fields: String): Boolean {
    val words = searchText(query).split(' ').filter(String::isNotEmpty)
    if (words.isEmpty()) return true
    val haystack = fields.joinToString(" ") { searchText(it) }
    return words.all { it in haystack }
}
