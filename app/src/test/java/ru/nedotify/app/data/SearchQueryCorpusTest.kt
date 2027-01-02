package ru.nedotify.app.data

import kotlin.random.Random
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Frozen measurement corpus for [rankMusicSearch] against a synthetic catalog.
 *
 * Gate cases encode behaviour the current ranker already gets right; they are
 * asserted only through aggregate thresholds (calibrated just below the
 * measured baseline, see [MIN_GATE_TOP1] etc.) so a single intentional ranking
 * change does not turn the whole corpus red. Target cases encode *desired*
 * behaviour that the current ranker does not deliver yet; they live in
 * [targetCasesKnownGaps] and are expected to fail until the intent/ranker work
 * lands. Every case is ranked against a catalog shuffled with a per-case seed
 * (same scheme as SmartSearchQualityTest) so input order cannot leak the answer.
 *
 * Only pre-existing APIs are used (rankMusicSearch / SmartSearchRanker /
 * MusicSearchHit / CatalogArtist / CatalogAlbum / CatalogKey / Track) so this
 * file compiles unchanged before and after the parallel search work.
 */
class SearchQueryCorpusTest {

    private data class CorpusCase(
        val query: String,
        val expectedTop1: String?,
        val expectedInTop3: Set<String>,
    )

    private fun strict(query: String, top1: String) = CorpusCase(query, top1, setOf(top1))

    /** Ambiguous by design: any of [ids] in the top 3 is a pass, top-1 is not pinned. */
    private fun loose(query: String, vararg ids: String) = CorpusCase(query, null, ids.toSet())

    /** No fixture should be relevant at all (best score below SmartSearchRanker.RELEVANT). */
    private fun empty(query: String) = CorpusCase(query, null, emptySet())

    // ------------------------------------------------------------------ catalog

    private fun artist(id: String, title: String, source: String = "soundcloud", verified: Boolean = false) =
        MusicSearchHit.Catalog(CatalogArtist(CatalogKey(source, id), title, verified = verified))

    private fun album(id: String, title: String, artist: String, source: String = "youtube") =
        MusicSearchHit.Catalog(CatalogAlbum(CatalogKey(source, id), title, artists = listOf(AlbumArtist(artist))))

    private fun playlist(id: String, title: String, owner: String, source: String = "youtube") =
        MusicSearchHit.Playlist(source, id, title, owner = owner)

    private fun rec(
        id: String, title: String, artist: String, album: String = "", durationMs: Long = 200_000,
        source: String = "youtube", cataloguePlayable: Boolean? = null, popularity: Int = 0,
    ) = MusicSearchHit.Recording(
        Track(
            id = id, title = title, artist = artist, album = album, durationMs = durationMs,
            source = source, sourceId = id,
        ),
        cataloguePlayable = cataloguePlayable, popularity = popularity,
    )

    private val weeknd = "The Weeknd"
    private val kino = "Кино"

    private val catalog: List<MusicSearchHit> = listOf(
        // Artists, including the Atlas homonyms on different sources with different keys.
        artist("weeknd", "The Weeknd", source = "youtube", verified = true),
        artist("madk1d", "madk1d"),
        artist("medkit-boys", "Medkit Boys"),
        artist("miyagi", "Miyagi", source = "youtube", verified = true),
        artist("miyagi-cy", "Мияги", source = "youtube"),
        artist("scriptonite", "Scriptonite"),
        artist("kino", "Кино", source = "youtube", verified = true),
        artist("atlas-verified", "Atlas", source = "youtube", verified = true),
        artist("atlas-unverified", "Atlas"),
        artist("onda-andar", "Onda Andar", source = "youtube", verified = true),
        artist("zivert", "Zivert", source = "youtube", verified = true),
        artist("luna", "Luna"),
        artist("lunda", "Lunda"),
        artist("ab-artist", "AB"),
        artist("xxxtentacion", "XXXTENTACION", source = "youtube"),
        artist("teplov", "Teplov"),
        artist("melody-cy", "Мелодняр"),

        // Albums.
        album("after-hours", "After Hours", weeknd),
        album("gruppa-krovi-album", "Группа крови", kino),
        album("MPREb_1013", "10:13", "PHARAOH"),
        album("hinterland-notebooks", "Hinterland Notebooks", "West Crossing"),
        album("winter-notebooks", "Winter Notebooks", "North Pier"),

        // Playlists.
        playlist("playlist-weeknd-mix", "Weeknd Mix", owner = "Soneth"),
        playlist("playlist-kino", "Кино лучшее", owner = "Я"),
        playlist("playlist-morning", "Morning Training", owner = "Gym", source = "soundcloud"),

        // The Weeknd / Blinding Lights: original plus every common edition.
        rec("blinding-original", "Blinding Lights", weeknd, album = "After Hours", cataloguePlayable = true),
        rec("blinding-remix", "Blinding Lights (Remix)", weeknd, album = "After Hours", durationMs = 212_000),
        rec("blinding-live", "Blinding Lights (Live)", weeknd, album = "After Hours", durationMs = 215_000),
        rec("blinding-acoustic", "Blinding Lights (Acoustic)", weeknd, album = "After Hours", durationMs = 198_000),
        rec("blinding-slowed", "Blinding Lights (Slowed)", weeknd, album = "After Hours", durationMs = 230_000),
        rec("blinding-spedup", "Blinding Lights (Sped Up)", weeknd, album = "After Hours", durationMs = 165_000),
        rec("blinding-nightcore", "Blinding Lights (Nightcore)", weeknd, album = "After Hours", durationMs = 170_000),
        rec("blinding-instrumental", "Blinding Lights (Instrumental)", weeknd, album = "After Hours"),
        rec("blinding-cover", "Blinding Lights (Cover)", "Cover Artist", album = "Covers", source = "soundcloud"),
        rec("blinding-remastered", "Blinding Lights (Remastered 2020)", weeknd, album = "After Hours"),
        rec("blinding-radio", "Blinding Lights (Radio Edit)", weeknd, album = "After Hours", durationMs = 185_000),
        rec("blinding-extended", "Blinding Lights (Extended)", weeknd, album = "After Hours", durationMs = 320_000),
        rec("weeknd-starboy", "Starboy", weeknd, album = "Starboy"),

        // Кино. The Topic-prefixed copy must dedup into gruppa-original (playable wins).
        rec("gruppa-original", "Группа крови", kino, album = "Группа крови", durationMs = 285_000, cataloguePlayable = true),
        rec("gruppa-topic-dup", "Кино - Группа крови", "Кино - Topic", album = "Группа крови", durationMs = 285_000),
        rec("gruppa-remastered", "Группа крови (Remastered 2012)", kino, album = "Группа крови", durationMs = 285_000),
        rec("gruppa-acoustic", "Группа крови (Acoustic)", kino, album = "Группа крови (Acoustic)", durationMs = 250_000),
        rec("kino-zvezda", "Звезда по имени Солнце", kino, album = "Группа крови", durationMs = 280_000),
        rec("kino-peremen", "Перемен!", kino, album = "Группа крови", durationMs = 270_000),

        // Same title, different artists (never deduped, order between them is not pinned).
        rec("alone-mirea", "Alone", "Mirea Dawn", album = "First Release", source = "soundcloud"),
        rec("alone-hollow", "Alone", "Hollow Cabin", album = "First Release", source = "soundcloud"),
        rec("alone-atlas", "Alone", "Atlas", album = "First Release", source = "soundcloud"),
        rec("love-norah", "Love", "Norah Vale", album = "First Release", source = "soundcloud"),
        rec("love-owl", "Love", "Owl Parade", album = "First Release", source = "soundcloud"),
        rec("love-mirea", "Love", "Mirea Dawn", album = "First Release", source = "soundcloud"),
        rec("toxic-britney", "Toxic", "Britney Spears", album = "In the Zone", durationMs = 199_000,
            source = "soundcloud", cataloguePlayable = true),
        rec("toxic-coverband", "Toxic", "Cover Band Nine", album = "Covers", durationMs = 201_000, source = "soundcloud"),
        rec("portrety-original", "Портреты", "Filatov?", album = "First Release",
            source = "soundcloud", cataloguePlayable = true),
        rec("portrety-cover", "Портреты", "zhanulka", album = "First Release", source = "soundcloud"),
        rec("portrety-acoustic", "Портреты (Acoustic)", "zhanulka", album = "First Release", source = "soundcloud"),

        // Named-artist tracks.
        rec("madk1d-night", "Night Letters", "madk1d", album = "First Release", source = "soundcloud"),
        rec("miyagi-love", "I Got Love", "Miyagi", album = "First Release", source = "soundcloud"),
        rec("scriptonite-polyusa", "Полюса", "Scriptonite", album = "First Release", source = "soundcloud"),
        rec("bez-tebya", "Без тебя", "Teplov", album = "First Release", source = "soundcloud"),
        rec("bez-tebya-cover", "Без тебя (Cover)", "Cover Artist", album = "Covers", source = "soundcloud"),
        rec("ogon-elka", "Огонь", "Ёлка", album = "Пятница", source = "soundcloud"),
        rec("onda-andar-track", "Andar", "Onda Andar", album = "First Release", source = "soundcloud"),
        rec("onda-distractor", "Onda", "Other Artist", album = "First Release", source = "soundcloud"),

        // Generic / distractor tracks.
        rec("waves", "Altairen Waves", "Wellspring", album = "First Release", source = "soundcloud"),
        rec("blue-hour", "Blue Hour", "Soneth Studio", album = "First Release", source = "soundcloud"),
        rec("green-hour", "Green Hour", "Tin Valley", album = "First Release", source = "soundcloud"),
        rec("summer-signal", "Summer Signal", "Noor Vale", album = "First Release", source = "soundcloud"),
        rec("fresh-signal", "Fresh Signal", "Perigee", album = "First Release", source = "soundcloud"),
        rec("winter-signal", "Winter Signal", "North Pier", album = "First Release", source = "soundcloud"),
        rec("pale-velocity", "Pale Velocity", "Arlen Fox, Noor Vale", album = "First Release", source = "soundcloud"),
        rec("last-neon", "Last Neon Transmission", "North Pier", album = "First Release", source = "soundcloud"),
        rec("tin-witness-original", "Tin Witness", "Hollow Cabin", album = "First Release", source = "soundcloud"),
        rec("tin-witness-remix", "Tin Witness (Volt Remix)", "Hollow Cabin", album = "First Release", source = "soundcloud"),
        rec("atlas-nocturne-studio", "Atlas Nocturne", "Naoko Sun", album = "First Release", source = "soundcloud"),
        rec("atlas-nocturne-live", "Atlas Nocturne (Live)", "Naoko Sun", album = "First Release", source = "soundcloud"),
        rec("orbital-station", "Orbital State (Station Cut)", "Liora Vale", album = "First Release", source = "soundcloud"),
        rec("waypoint", "Waypoint 17", "Echo Harbor", album = "First Release", source = "soundcloud"),
        rec("borrowed", "Borrowed Voices", "Argo Trio", album = "First Release", source = "soundcloud"),
        rec("tender", "Tender Streets", "Pine Sky", album = "First Release", source = "soundcloud"),
        rec("dawn-track", "Nocturne at Dawn", "Arlen Fox", album = "First Release", source = "soundcloud"),
        rec("hello-track", "Hello", "Adele Vale", album = "First Release", source = "youtube"),
        rec("bang-track", "!!!", "Artist One", album = "First Release", source = "soundcloud"),
        rec("pink-track", "Pink", "Alicia Hart", album = "First Release", source = "soundcloud"),
        rec("short-a", "A", "Someone Else", album = "First Release", source = "soundcloud"),
        rec("neon-original", "Neon Sky", "Mirea Dawn", album = "First Release", source = "soundcloud"),
        rec("neon-cover", "Neon Sky (Cover)", "Mirea Dawn", album = "First Release", source = "soundcloud"),
        rec("neon-spedup", "Neon Sky (Sped Up)", "Mirea Dawn", album = "First Release", source = "soundcloud"),

        // Lyric-line titles: a multi-word invented line that *is* the track title.
        rec("paper-boats", "Paper Boats on a Frozen River at Midnight", "Elsa Mor", album = "First Release", source = "soundcloud"),
        rec("serebryanaya-doroga", "Серебряная дорога ведёт нас к рассвету домой", "Тихий Хор", album = "First Release", source = "soundcloud"),

        // Lyric-fragment targets (title/artist share only part of the line) — see targetCases.
        rec("silver-lanterns", "Silver Lanterns", "Norah Vale", album = "Quiet Bridges", source = "soundcloud"),
        rec("city-track", "Город у старой пристани", "Речной Хор", album = "Тихие огни", source = "soundcloud"),
    )

    // ------------------------------------------------------------------ cases

    private val gateCases: List<CorpusCase> = listOf(
        // Required named queries (verbatim).
        strict("onda andar", "onda-andar"),
        strict("madk1d", "madk1d"),
        strict("medkid", "madk1d"),
        strict("The Weeknd", "weeknd"),
        strict("Blinding Lights", "blinding-original"),
        strict("The Weeknd Blinding Lights", "blinding-original"),
        strict("Blinding Lights The Weeknd", "blinding-original"),
        strict("Blinding Lights slowed", "blinding-slowed"),
        strict("Blinding Lights live", "blinding-live"),
        strict("Blinding Lights remix", "blinding-remix"),
        strict("Кино - Группа крови", "gruppa-original"),
        strict("Группа крови - Кино", "gruppa-original"),

        // madk1d spelling family (official transliteration aliases).
        strict("madkid", "madk1d"),
        strict("mad kid", "madk1d"),
        strict("med kid", "madk1d"),
        strict("медкид", "madk1d"),
        strict("мадкид", "madk1d"),
        strict("мад кид", "madk1d"),

        // The Weeknd spelling family + artist/title orders.
        strict("зе викенд", "weeknd"),
        strict("зе уикенд", "weeknd"),
        strict("The Weeknd - Blinding Lights", "blinding-original"),
        strict("Weeknd Starboy", "weeknd-starboy"),
        strict("Starboy", "weeknd-starboy"),

        // Requested editions of Blinding Lights.
        strict("Blinding Lights acoustic", "blinding-acoustic"),
        strict("Blinding Lights instrumental", "blinding-instrumental"),
        strict("Blinding Lights sped up", "blinding-spedup"),
        strict("Blinding Lights nightcore", "blinding-nightcore"),
        strict("Blinding Lights cover", "blinding-cover"),
        strict("Blinding Lights remastered", "blinding-remastered"),
        strict("Blinding Lights radio edit", "blinding-radio"),
        strict("Blinding Lights extended", "blinding-extended"),
        strict("Blinding Lights (Slowed)", "blinding-slowed"),
        strict("The Weeknd Blinding Lights slowed", "blinding-slowed"),

        // Typos (1-2 edits) and missing-letter queries.
        strict("Blinding Lghts", "blinding-original"),
        strict("Blinding Ligths", "blinding-original"),
        strict("Blinding Light", "blinding-original"),
        strict("The Weekndd Blinding Lights", "blinding-original"),
        strict("Weeknd Blinding Light", "blinding-original"),
        strict("Miygai", "miyagi"),
        strict("Altiaren Wvaes", "waves"),
        strict("Кино Группа крвои", "gruppa-original"),

        // Transliteration, both directions.
        strict("miyagi", "miyagi"),
        // "мияги" -> miyagi-cy lives in targetCases: artist promotion must
        // not lift the verified Latin "Miyagi" (score <1000) over the exact
        // Cyrillic title match (1000). Guarded in SmartSearchRanker.
        strict("kino", "kino"),
        strict("gruppa krovi", "gruppa-original"),
        strict("скриптонит", "scriptonite"),
        strict("Scriptonite", "scriptonite"),
        strict("неон скай", "neon-original"),

        // Wrong keyboard layout (typed in the other layout, decodes to a fixture).
        strict("ьшнфпш", "miyagi"),
        strict("crhbgnjybn", "scriptonite"),
        strict("руддщ", "hello-track"),

        // Cyrillic and mixed-script metadata queries.
        strict("группа крови", "gruppa-original"),
        strict("кино группа крови", "gruppa-original"),
        strict("звезда по имени солнце", "kino-zvezda"),
        strict("Кино Звезда по имени Солнце", "kino-zvezda"),
        strict("без тебя", "bez-tebya"),
        strict("без тебя Teplov", "bez-tebya"),
        strict("bez tebya Teplov", "bez-tebya"),
        strict("Teplov Без тебя", "bez-tebya"),
        strict("перемен!", "kino-peremen"),
        strict("елка огонь", "ogon-elka"),
        strict("портреты", "portrety-original"),
        strict("zhanulka портреты", "portrety-cover"),
        strict("группа крови remastered", "gruppa-remastered"),
        strict("группа крови acoustic", "gruppa-acoustic"),
        strict("Кино - Группа крови (Remastered)", "gruppa-remastered"),

        // Exact artist / album / playlist names.
        strict("xxxtentacion", "xxxtentacion"),
        strict("xxxtent", "xxxtentacion"),
        strict("After Hours", "after-hours"),
        strict("PHARAOH 10:13", "MPREb_1013"),
        strict("10:13", "MPREb_1013"),
        strict("Weeknd Mix", "playlist-weeknd-mix"),
        strict("Кино лучшее", "playlist-kino"),
        strict("Morning Training", "playlist-morning"),
        strict("hinterland notebooks", "hinterland-notebooks"),
        strict("Zivert", "zivert"),
        strict("Teplov", "teplov"),
        strict("Мелодняр", "melody-cy"),

        // ("Atlas" homonym case lives in targetCases: see there.)

        // Punctuation and very short queries.
        strict("!!!", "bang-track"),
        strict("P!nk", "pink-track"),
        strict("a", "short-a"),
        strict("ab", "ab-artist"),

        // Artist+title in both orders for assorted fixtures.
        strict("Britney Spears Toxic", "toxic-britney"),
        strict("Toxic Britney Spears", "toxic-britney"),
        strict("Toxic", "toxic-britney"),
        strict("Hollow Cabin Tin Witness Remix", "tin-witness-remix"),
        strict("tin witness volt remix", "tin-witness-remix"),
        strict("atlas nocturne live", "atlas-nocturne-live"),
        strict("atlas nocturne", "atlas-nocturne-studio"),
        strict("Pale Velocity Arlen Fox", "pale-velocity"),
        strict("Arlen Fox Pale Velocity", "pale-velocity"),
        strict("last neon transmission", "last-neon"),
        strict("Fresh Signal Perigee", "fresh-signal"),
        strict("orbital state station cut", "orbital-station"),
        strict("Miyagi I Got Love", "miyagi-love"),
        strict("Night Letters madk1d", "madk1d-night"),
        strict("Scriptonite Полюса", "scriptonite-polyusa"),
        strict("Onda", "onda-distractor"),
        strict("Andar", "onda-andar-track"),
        strict("Neon Sky", "neon-original"),

        // Prefix / compact / generic exact titles.
        strict("freshsignal", "fresh-signal"),
        strict("last neon", "last-neon"),
        strict("blue hour", "blue-hour"),
        strict("station cut", "orbital-station"),
        strict("Waypoint 17", "waypoint"),
        strict("Borrowed Voices", "borrowed"),
        strict("Tender Streets", "tender"),
        strict("Nocturne at Dawn", "dawn-track"),

        // Long queries (6+ words) whose words all live in title+artist+album.
        strict("blinding lights the weeknd after hours", "blinding-original"),
        strict("paper boats on a frozen river at midnight", "paper-boats"),
        strict("серебряная дорога ведёт нас к рассвету домой", "serebryanaya-doroga"),
        strict("Elsa Mor Paper Boats", "paper-boats"),

        // Ambiguous one-word queries: top-3 containment only.
        loose("Alone", "alone-mirea", "alone-hollow", "alone-atlas"),
        loose("Love", "love-norah", "love-owl", "love-mirea"),
        loose("Lunna", "luna", "lunda"),
        loose("Signal", "summer-signal", "fresh-signal", "winter-signal"),
        loose("Hour", "blue-hour", "green-hour"),

        // Nothing in the frozen catalog is relevant to these.
        empty("zxqwvkj"),
        empty("qqqqqq"),
        empty("рудпкы"),
    )

    /**
     * Desired behaviour the current metadata ranker does not deliver. Each case
     * is asserted at its correct expectation; failures here are the known gaps
     * for the intent/ranker work (see report). Lyric-fragment cases can only
     * pass once lyric evidence reaches the ranker (lyricsMatch hits), because
     * rankMusicSearch alone sees metadata only.
     */
    private val targetCases: List<CorpusCase> = listOf(
        // Lyric fragments: only part of the line appears in title/artist/album.
        strict("we watch silver lanterns under quiet bridges", "silver-lanterns"),
        strict("ночной город зажигает тихие огни у старой пристани", "city-track"),

        // A bare artist name should surface the artist, not a playlist mentioning it.
        strict("Weeknd", "weeknd"),

        // Wrong-layout repair for a 4-letter word ("kino" typed on an EN layout).
        strict("rbyj", "kino"),

        // Long natural query with filler words that name no metadata field.
        strict("the weeknd blinding lights after hours original version", "blinding-original"),

        // Combined edition tags: no fixture carries both words.
        strict("blinding lights slowed reverb", "blinding-slowed"),

        // Typo inside a requested-edition query.
        strict("Blinding Lghts slowed", "blinding-slowed"),

        // Russian edition tag against an English-tagged fixture title.
        strict("группа крови акустика", "gruppa-acoustic"),

        // Homonym artists: the verified exact-name artist must win (pre-existing
        // aud028 behaviour). Intent promotion sorts confirmed artists by
        // score, then verified, then corroboration, so the verified "Atlas"
        // beats the merely recording-corroborated unverified homonym.
        CorpusCase("Atlas", "atlas-verified", setOf("atlas-verified", "atlas-unverified")),

        // Exact Cyrillic artist name must beat the promoted Latin spelling:
        // "Мияги" scores 1000 for this query, "Miyagi" only via transliteration.
        strict("мияги", "miyagi-cy"),
    )

    private val requiredQueries = listOf(
        "onda andar", "madk1d", "medkid", "The Weeknd", "Blinding Lights",
        "The Weeknd Blinding Lights", "Blinding Lights The Weeknd",
        "Blinding Lights slowed", "Blinding Lights live", "Blinding Lights remix",
        "Кино - Группа крови", "Группа крови - Кино", "zxqwvkj", "ьшнфпш", "рудпкы",
    )

    // Calibrated from the measured run of 2026-12-13 against the then-current
    // ranker (intent promotion already present): with the two cases moved to
    // targetCases above, the gate measured top1/top3/top10 = full marks over
    // the scored cases (111 strict + 5 loose; the pre-move run measured
    // top1=111/113, top3=118/118, top10=118/118, empty 3/3). Thresholds sit a
    // couple of cases below the observed counts so the corpus is a regression
    // gate, not an exact snapshot. Update after re-measuring.
    private val minGateTop1 = 111
    private val minGateTop3 = 116
    private val minGateTop10 = 114

    @Test fun corpusIsCompleteAndContainsRequiredQueriesVerbatim() {
        val all = gateCases + targetCases
        println("CORPUS cases=${all.size} gate=${gateCases.size} target=${targetCases.size} catalog=${catalog.size}")
        assertTrue("corpus must hold >=100 cases, has ${all.size}", all.size >= 100)
        val queries = all.map { it.query }.toSet()
        for (required in requiredQueries) {
            assertTrue("required query missing verbatim: $required", required in queries)
        }
        // The Atlas homonyms are distinct fixtures on different sources.
        val atlases = catalog.filterIsInstance<MusicSearchHit.Catalog>()
            .filter { (it.entry as? CatalogArtist)?.title == "Atlas" }
        assertTrue("expected 2 Atlas artists, got $atlases", atlases.size == 2)
        assertTrue(
            "Atlas keys/sources must differ: $atlases",
            atlases.map { it.entry.key }.toSet().size == 2,
        )
    }

    @Test fun gateCasesMeetCalibratedThresholds() {
        val failures = mutableListOf<String>()
        var strictTotal = 0
        var top1 = 0
        var top3 = 0
        var top10 = 0
        var looseTotal = 0
        var emptyTotal = 0
        var emptyCorrect = 0

        gateCases.forEachIndexed { index, case ->
            val shuffled = catalog.shuffled(Random(47 + index))
            val rankedIds = rankMusicSearch(case.query, shuffled).map { it.fixtureId() }
            when {
                case.expectedTop1 == null && case.expectedInTop3.isEmpty() -> {
                    emptyTotal++
                    val ranker = SmartSearchRanker(case.query)
                    if (catalog.none(ranker::isRelevant)) {
                        emptyCorrect++
                    } else {
                        failures += "empty[${case.query}] expected no relevant hit, top3=$rankedIds"
                    }
                }
                case.expectedTop1 == null -> {
                    looseTotal++
                    val inTop3 = case.expectedInTop3.any { it in rankedIds.take(3) }
                    val inTop10 = case.expectedInTop3.any { it in rankedIds.take(10) }
                    if (inTop3) top3++
                    if (inTop10) top10++
                    if (!inTop3) failures += "loose[${case.query}] expected one of ${case.expectedInTop3} in top3, top3=${rankedIds.take(3)}"
                }
                else -> {
                    strictTotal++
                    val expected = case.expectedTop1
                    if (rankedIds.firstOrNull() == expected) top1++
                    if (expected in rankedIds.take(3) || case.expectedInTop3.any { it in rankedIds.take(3) }) top3++
                    if (expected in rankedIds.take(10) || case.expectedInTop3.any { it in rankedIds.take(10) }) top10++
                    if (rankedIds.firstOrNull() != expected) {
                        failures += "strict[${case.query}] expectedTop1=$expected rank=${rankedIds.indexOf(expected) + 1} top3=${rankedIds.take(3)}"
                    }
                }
            }
        }

        val scored = strictTotal + looseTotal
        println(
            "CORPUS gate strict=$strictTotal loose=$looseTotal empty=$emptyTotal scored=$scored " +
                "top1=$top1/$strictTotal top3=$top3/$scored top10=$top10/$scored emptyCorrect=$emptyCorrect/$emptyTotal",
        )
        failures.forEach { println("CORPUS_FAIL $it") }

        assertTrue("gate top1 $top1 < calibrated minimum $minGateTop1 (strict=$strictTotal)", top1 >= minGateTop1)
        assertTrue("gate top3 $top3 < calibrated minimum $minGateTop3 (scored=$scored)", top3 >= minGateTop3)
        assertTrue("gate top10 $top10 < calibrated minimum $minGateTop10 (scored=$scored)", top10 >= minGateTop10)
        assertTrue(
            "empty-result cases regressed: $emptyCorrect/$emptyTotal correct; failures=$failures",
            emptyCorrect == emptyTotal,
        )
    }

    @Test fun requiredNamedQueriesRankTheCorrectWinnerFirst() {
        // Only required queries whose gate case is strict: the correct fixture
        // must be top-1. Required queries classified as target/empty are
        // covered by targetCasesKnownGaps / the empty assertions above.
        val required = gateCases.filter { it.query in requiredQueries && it.expectedTop1 != null }
        val failures = mutableListOf<String>()
        required.forEachIndexed { index, case ->
            val rankedIds = rankMusicSearch(case.query, catalog.shuffled(Random(47 + index))).map { it.fixtureId() }
            if (rankedIds.firstOrNull() != case.expectedTop1) {
                failures += "[${case.query}] expected ${case.expectedTop1}, top3=${rankedIds.take(3)}"
            }
        }
        assertTrue("required named queries not ranked first: $failures", failures.isEmpty())
    }

    @Test fun targetCasesKnownGaps() {
        val failures = mutableListOf<String>()
        targetCases.forEachIndexed { index, case ->
            val shuffled = catalog.shuffled(Random(47 + index))
            val rankedIds = rankMusicSearch(case.query, shuffled).map { it.fixtureId() }
            when {
                case.expectedTop1 == null && case.expectedInTop3.isEmpty() -> {
                    val ranker = SmartSearchRanker(case.query)
                    if (catalog.any(ranker::isRelevant)) {
                        failures += "[${case.query}] expected no relevant hit, top3=${rankedIds.take(3)}"
                    }
                }
                case.expectedTop1 == null -> {
                    if (case.expectedInTop3.none { it in rankedIds.take(3) }) {
                        failures += "[${case.query}] expected one of ${case.expectedInTop3} in top3, top3=${rankedIds.take(3)}"
                    }
                }
                else -> {
                    if (rankedIds.firstOrNull() != case.expectedTop1) {
                        failures += "[${case.query}] expectedTop1=${case.expectedTop1} rank=${rankedIds.indexOf(case.expectedTop1) + 1} top3=${rankedIds.take(3)}"
                    }
                }
            }
        }
        failures.forEach { println("CORPUS_TARGET_FAIL $it") }
        println("CORPUS target passed=${targetCases.size - failures.size}/${targetCases.size}")
        assertTrue("target cases (desired behaviour) failing today: $failures", failures.isEmpty())
    }

    private fun MusicSearchHit.fixtureId(): String = when (this) {
        is MusicSearchHit.Recording -> track.id
        is MusicSearchHit.Catalog -> entry.key.id
        is MusicSearchHit.Playlist -> id
    }
}
