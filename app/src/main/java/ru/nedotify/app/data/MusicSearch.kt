package ru.nedotify.app.data

import java.text.Normalizer
import java.util.Locale

enum class SearchSection(val label: String, val previewSize: Int) {
    ARTISTS("Исполнители", 2),
    TRACKS("Треки", 3),
    ALBUMS("Альбомы", 3),
}

sealed interface MusicSearchHit {
    val section: SearchSection

    data class Recording(val track: Track) : MusicSearchHit {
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
    data class Results(val hits: List<MusicSearchHit>) : SearchBatch
    data object Unavailable : SearchBatch
}

internal data class SearchPage<T>(val results: List<T>, val next: String? = null)

internal fun rankMusicSearch(query: String, hits: List<MusicSearchHit>): List<MusicSearchHit> {
    val term = searchText(query)
    val words = term.split(' ')
    return hits.groupBy { hit ->
        when (hit) {
            is MusicSearchHit.Recording -> hit.track.let {
                if (it.sourceId.isBlank() || it.source == "local") it.id else "${it.source}:${it.sourceId}"
            } to hit.section
            is MusicSearchHit.Catalog -> hit.entry.key.toString() to hit.section
        }
    }.values.map { duplicates ->
        val hit = duplicates.firstOrNull { it is MusicSearchHit.Recording && it.track.localUri.isNotBlank() }
            ?: duplicates.first()
        val (title, artist, source) = when (hit) {
            is MusicSearchHit.Recording -> hit.track.let { Triple(it.title, it.artist, it.source) }
            is MusicSearchHit.Catalog -> hit.entry.let { Triple(it.title, (it as? CatalogAlbum)?.artistLabel.orEmpty(), it.key.source) }
        }
        val name = searchText(title)
        val author = searchText(artist)
        val full = "$name $author"
        val score = when {
            name == term -> 100
            author.isNotEmpty() && term in setOf(full, "$author $name") -> 98
            name.startsWith("$term ") -> 90
            name.startsWith(term) -> 86
            term in name -> 82
            author == term -> 78
            words.all { it in full } -> 72
            term in author -> 64
            else -> 0
        }
        RankedHit(hit, score, when (source) {
            "local" -> 0
            "soundcloud" -> 1
            else -> 2
        }, if (score in 82..90) name.length - term.length else 0)
    }.sortedWith(compareByDescending<RankedHit> { it.score }.thenBy { it.sourceOrder }
        .thenBy { if (it.hit.section == SearchSection.TRACKS) 0 else 1 }
        .thenBy { it.hit.section.ordinal }.thenBy { it.titleExtra }).map { it.hit }
}

private data class RankedHit(val hit: MusicSearchHit, val score: Int, val sourceOrder: Int, val titleExtra: Int)
private val searchSeparators = Regex("[^\\p{L}\\p{N}]+")

private fun searchText(value: String): String {
    val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё', 'е').trim()
    return normalized.replace(searchSeparators, " ").trim().ifEmpty { normalized }
}
