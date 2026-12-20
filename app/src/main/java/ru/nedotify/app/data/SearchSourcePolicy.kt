package ru.nedotify.app.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Propagated through search children and the explicitly warmed playback flight. */
internal object SearchTransport : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    object Key : kotlin.coroutines.CoroutineContext.Key<SearchTransport>
}

internal object SearchSourcePolicy {
    fun localOnly(source: String): Boolean = source == "yandex" || source == "yandex-public"

    fun forbiddenHost(host: String): Boolean {
        val domain = host.lowercase()
        return domain == "yandex.ru" || domain.endsWith(".yandex.ru") ||
            domain == "yandex.net" || domain.endsWith(".yandex.net") ||
            domain == "yandex.com" || domain.endsWith(".yandex.com") ||
            domain == "yastatic.net" || domain.endsWith(".yastatic.net")
    }

    fun artwork(url: String): String =
        url.takeUnless { it.toHttpUrlOrNull()?.host?.let(::forbiddenHost) == true }.orEmpty()

    fun admit(hit: MusicSearchHit, local: Boolean): MusicSearchHit? = when (hit) {
        is MusicSearchHit.Recording -> if (localOnly(hit.track.source) &&
            ((!local && hit.availability != SearchAvailability.LOCAL_VERIFIED) || hit.cataloguePlayable != true || hit.temporaryUnverified)) null
        else hit.copy(track = hit.track.copy(coverUrl = artwork(hit.track.coverUrl)))
        is MusicSearchHit.Catalog -> if (localOnly(hit.entry.key.source)) null else when (val entry = hit.entry) {
            is CatalogArtist -> hit.copy(entry = entry.copy(artwork = artwork(entry.artwork)))
            is CatalogAlbum -> hit.copy(entry = entry.copy(artwork = artwork(entry.artwork)))
        }
        is MusicSearchHit.Playlist -> if (localOnly(hit.source)) null else hit.copy(artwork = artwork(hit.artwork))
    }
}

internal fun MusicSearchHit.searchIdentity(): String = when (this) {
    is MusicSearchHit.Recording -> "track:${track.id}"
    is MusicSearchHit.Catalog -> "${section.name}:${entry.key}"
    is MusicSearchHit.Playlist -> "playlist:$source:$smart:$id"
}

/** Merge fresh metadata and lyric evidence without downgrading an available copy. */
internal fun mergeSearchHit(old: MusicSearchHit?, fresh: MusicSearchHit): MusicSearchHit {
    if (old !is MusicSearchHit.Recording || fresh !is MusicSearchHit.Recording) return fresh
    val preferred = when {
        fresh.availability in setOf(SearchAvailability.UNAVAILABLE, SearchAvailability.TEMPORARY_FAILURE) -> fresh
        old.availability == SearchAvailability.STREAM_VERIFIED || old.availability == SearchAvailability.LOCAL_VERIFIED -> old
        old.cataloguePlayable == true && fresh.cataloguePlayable != true -> old
        else -> fresh
    }
    val lyric = if (fresh.lyricsConfidence >= old.lyricsConfidence) fresh else old
    return preferred.copy(lyricsMatch = old.lyricsMatch || fresh.lyricsMatch,
        lyricsConfidence = maxOf(old.lyricsConfidence, fresh.lyricsConfidence),
        lyricEvidence = lyric.lyricEvidence ?: old.lyricEvidence ?: fresh.lyricEvidence,
        popularity = maxOf(old.popularity, fresh.popularity),
        recordingIds = SearchRecordingIds(fresh.recordingIds.isrc ?: old.recordingIds.isrc, fresh.recordingIds.mbid ?: old.recordingIds.mbid))
}

internal class SearchPageCache(
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    data class Key(val provider: String, val query: String, val kind: CatalogKind?, val cursor: String?, val account: Long)
    private data class Entry(val page: SearchPage<MusicSearchHit>, val at: Long)
    private val items = LinkedHashMap<Key, Entry>(64, 0.75f, true)

    @Synchronized fun get(key: Key): SearchPage<MusicSearchHit>? {
        val entry = items[key] ?: return null
        if (now() - entry.at >= 180_000) {
            items.remove(key)
            return null
        }
        return entry.page
    }

    @Synchronized fun put(key: Key, page: SearchPage<MusicSearchHit>) {
        items[key] = Entry(page, now())
        while (items.size > 64) items.remove(items.keys.first())
    }
}
