package ru.nedotify.app.data

import java.text.Normalizer
import java.util.Locale
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartSearchQualityTest {
    @Test fun pairedRankingQualityOnFrozenCatalog() {
        val cases = listOf(
            Case("медкид", "madkid"),
            Case("мадкид", "madkid"),
            Case("мад кид", "madkid"),
            Case("плейбой карти", "playboi"),
            Case("скриптонит", "scriptonite"),
            Case("зе викенд", "weeknd"),
            Case("мияги", "miyagi"),
            Case("kino", "kino"),
            Case("gruppa krovi", "blood"),
            Case("bez tebya Teplov", "teplov"),
            Case("без тебя Teplov", "teplov"),
            Case("ьшнфпш", "miyagi"),
            Case("crhbgnjybn", "scriptonite"),
            Case("Miygai", "miyagi"),
            Case("Altiaren Wvaes", "waves"),
            Case("freshsignal", "fresh"),
            Case("last neon", "last"),
            Case("blue hour", "blue"),
            Case("arlen fox pale velocity", "pale"),
            Case("atlas nocturne live", "live"),
            Case("tin witness volt remix", "remix"),
            Case("station cut", "orbital"),
            Case("hinterland notebooks", "notebooks"),
            Case("Мелодняр", "melody"),
        )
        val catalog = listOf(
            artist("madkid", "madk1d"),
            artist("playboi", "Playboi Carti"),
            artist("scriptonite", "Scriptonite"),
            artist("weeknd", "The Weeknd"),
            artist("miyagi", "Miyagi"),
            artist("kino", "Кино"),
            track("blood", "Группа крови", "Кино"),
            track("teplov", "Без тебя", "Teplov"),
            track("waves", "Altairen Waves", "Wellspring"),
            track("fresh", "Fresh Signal", "Perigee"),
            track("last", "Last Neon Transmission", "North Pier"),
            track("blue", "Blue Hour", "Soneth Studio"),
            track("pale", "Pale Velocity", "Arlen Fox, Noor Vale"),
            track("studio", "Atlas Nocturne", "Naoko Sun"),
            track("live", "Atlas Nocturne (Live)", "Naoko Sun"),
            track("remix", "Tin Witness (Volt Remix)", "Hollow Cabin"),
            track("original", "Tin Witness", "Hollow Cabin"),
            track("orbital", "Orbital State (Station Cut)", "Liora Vale"),
            album("notebooks", "Hinterland Notebooks", "West Crossing"),
            artist("melody", "Мелодняр"),
            track("summer", "Summer Signal", "Noor Vale"),
            track("green", "Green Hour", "Tin Valley"),
            track("dawn", "Nocturne at Dawn", "Arlen Fox"),
            track("tender", "Tender Streets", "Pine Sky"),
            track("waypoint", "Waypoint 17", "Echo Harbor"),
            track("borrow", "Borrowed Voices", "Argo Trio"),
            album("winter", "Winter Notebooks", "North Pier"),
            album("chapters", "First Chapters", "Teplov"),
            artist("mirea", "Mirea Dawn"),
            artist("nima", "Nima Karo"),
            artist("aster", "Aster Tide"),
        )
        val inputs = cases.mapIndexed { index, case -> case to catalog.shuffled(Random(47 + index)) }
        val baseline = measure(inputs, ::legacyRank)
        val smart = measure(inputs, ::rankMusicSearch)

        println("SMART_SEARCH_FROZEN ${cases.size} queries / ${catalog.size} candidates per query")
        println("baseline $baseline")
        println("smart $smart")
        assertTrue("Expected a clear Top 1 improvement: $baseline -> $smart", smart.top1 >= baseline.top1 + 5)
        assertTrue("Top 3 regressed: $baseline -> $smart", smart.top3 >= baseline.top3)
        assertTrue("Top 5 regressed: $baseline -> $smart", smart.top5 >= baseline.top5)
        assertEquals("blue", rankMusicSearch("blue hour", catalog).first().fixtureId())
    }

    private fun measure(
        inputs: List<Pair<Case, List<MusicSearchHit>>>,
        rank: (String, List<MusicSearchHit>) -> List<MusicSearchHit>,
    ): Metrics {
        val ranks = inputs.map { (case, catalog) ->
            val index = rank(case.query, catalog).indexOfFirst { it.fixtureId() == case.expected }
            if (index == -1) Int.MAX_VALUE else index + 1
        }
        val nanos = inputs.flatMap { (case, catalog) ->
            List(5) {
                val start = System.nanoTime()
                rank(case.query, catalog)
                System.nanoTime() - start
            }
        }.sorted()
        return Metrics(ranks.count { it <= 1 }, ranks.count { it <= 3 }, ranks.count { it <= 5 },
            nanos[nanos.size / 2] / 1_000, nanos[nanos.size * 95 / 100] / 1_000)
    }

    // Frozen pre-Smart Search weighting, with no duplicate groups in this fixture.
    private fun legacyRank(query: String, candidates: List<MusicSearchHit>): List<MusicSearchHit> {
        val term = legacyText(query)
        val words = term.split(' ')
        return candidates.map { hit ->
            val (title, artist, source) = when (hit) {
                is MusicSearchHit.Recording -> Triple(hit.track.title, hit.track.artist, hit.track.source)
                is MusicSearchHit.Catalog -> Triple(hit.entry.title, (hit.entry as? CatalogAlbum)?.artistLabel.orEmpty(), hit.entry.key.source)
                is MusicSearchHit.Playlist -> Triple(hit.title, hit.owner, hit.source)
            }
            val name = legacyText(title)
            val author = legacyText(artist)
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
            val sourceOrder = when (source) { "local" -> 0; "soundcloud" -> 1; else -> 2 }
            BaselineHit(hit, score, sourceOrder, if (score in 82..90) name.length - term.length else 0)
        }.sortedWith(compareByDescending<BaselineHit> { it.score }.thenBy { it.sourceOrder }
            .thenBy { if (it.hit.section == SearchSection.TRACKS) 0 else 1 }
            .thenBy { it.hit.section.ordinal }.thenBy { it.titleExtra }).map { it.hit }
    }

    private fun legacyText(value: String): String {
        val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё', 'е').trim()
        return normalized.replace(separators, " ").trim().ifEmpty { normalized }
    }

    private fun artist(id: String, title: String) = MusicSearchHit.Catalog(CatalogArtist(CatalogKey("soundcloud", id), title))
    private fun album(id: String, title: String, artist: String) =
        MusicSearchHit.Catalog(CatalogAlbum(CatalogKey("youtube", id), title, artists = listOf(AlbumArtist(artist))))
    private fun track(id: String, title: String, artist: String) =
        MusicSearchHit.Recording(Track(id, title, artist = artist, source = "youtube", addedAt = 0))

    private fun MusicSearchHit.fixtureId(): String = when (this) {
        is MusicSearchHit.Recording -> track.id
        is MusicSearchHit.Catalog -> entry.key.id
        is MusicSearchHit.Playlist -> id
    }

    private data class Case(val query: String, val expected: String)
    private data class BaselineHit(val hit: MusicSearchHit, val score: Int, val sourceOrder: Int, val titleExtra: Int)
    private data class Metrics(val top1: Int, val top3: Int, val top5: Int, val medianUs: Long, val p95Us: Long)
    private val separators = Regex("[^\\p{L}\\p{N}]+")
}
