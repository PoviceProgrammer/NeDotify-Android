package ru.nedotify.app.data

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Property-style invariants for the existing search ranker
 * ([SmartSearchRanker.score] / [SmartSearchRanker.isRelevant] /
 * [SmartSearchRanker.rank] / [rankMusicSearch]).
 *
 * Only pre-existing APIs are used, so this file compiles against the ranker
 * both before and after the parallel intent/history work. Where current
 * behaviour is known to be input-order sensitive (exact-score ties), the test
 * asserts the set-level property and documents the observation instead of
 * pinning the accidental order.
 */
class SearchRankingInvariantsTest {

    private fun recording(
        id: String, title: String, artist: String, album: String = "First Release",
        durationMs: Long = 200_000, source: String = "soundcloud", sourceId: String = id,
        localUri: String = "", importedPlayCount: Int = 0,
        cataloguePlayable: Boolean? = null, popularity: Int = 0,
    ) = MusicSearchHit.Recording(
        Track(
            id = id, title = title, artist = artist, album = album, durationMs = durationMs,
            source = source, sourceId = sourceId, localUri = localUri,
            importedPlayCount = importedPlayCount,
        ),
        cataloguePlayable = cataloguePlayable, popularity = popularity,
    )

    private fun artistHit(id: String, title: String, source: String = "soundcloud", verified: Boolean = false) =
        MusicSearchHit.Catalog(CatalogArtist(CatalogKey(source, id), title, verified = verified))

    private fun fixtureId(hit: MusicSearchHit): String = when (hit) {
        is MusicSearchHit.Recording -> hit.track.id
        is MusicSearchHit.Catalog -> hit.entry.key.id
        is MusicSearchHit.Playlist -> hit.id
    }

    private fun ids(hits: List<MusicSearchHit>) = hits.map(::fixtureId)

    // ------------------------------------------------------------ popularity

    @Test fun popularityCannotOvertakeExactTitleEvenAtIntMax() {
        val exact = recording("exact", "Aurora Lines", "Mirea Dawn")
        val popular = recording(
            "popular", "Aurora Line", "Nima Karo",
            importedPlayCount = Int.MAX_VALUE,
        ).copy(popularity = Int.MAX_VALUE)
        val ranker = SmartSearchRanker("Aurora Lines")
        assertTrue("exact title must outscore the near-title", ranker.score(exact) > ranker.score(popular))
        assertEquals(exact, rankMusicSearch("Aurora Lines", listOf(popular, exact)).first())
        assertEquals(exact, rankMusicSearch("Aurora Lines", listOf(exact, popular)).first())
    }

    @Test fun popularityIsOnlyATieBreakBelowScore() {
        // Same metadata score (both exact titles), different artists: here, and
        // only here, popularity may decide. This pins popularity below score.
        val quiet = recording("quiet", "Aurora Lines", "Mirea Dawn")
        val loud = recording("loud", "Aurora Lines", "Nima Karo", importedPlayCount = 50_000)
        val ranker = SmartSearchRanker("Aurora Lines")
        assertEquals(ranker.score(quiet), ranker.score(loud))
        assertEquals(loud, rankMusicSearch("Aurora Lines", listOf(quiet, loud)).first())
    }

    // ------------------------------------------------------------ determinism

    @Test fun distinctScoresRankIdenticallyRegardlessOfInputOrder() {
        // Scores for "Neon Sky" are 1000 (exact title), 868 (title starts with
        // the query phrase), 833 (title starts with the query term) and 0 —
        // pairwise distinct, so no comparator tie-break or stable-sort input
        // order can leak into the result.
        val query = "Neon Sky"
        val hits = listOf(
            recording("orig", "Neon Sky", "Mirea Dawn"),
            recording("nights", "Neon Sky Nights", "Mirea Dawn"),
            recording("skyline", "Neon Skyline", "Other Artist"),
            recording("far", "Winter Papers", "North Pier"),
        )
        val ranker = SmartSearchRanker(query)
        val scores = hits.map { ranker.score(it) }
        // Precondition: distinct scores at/above the corroboration/intent band
        // would also work, but keep the fixture unambiguous (>= STRONG band is
        // not required; we only need the four observed scores to differ).
        assertEquals("fixture scores must be distinct: $scores", scores.size, scores.toSet().size)

        val expected = ids(ranker.rank(hits))
        assertTrue("distinct-score ranking must be input-order independent", expected.size == 4)
        for (seed in 1..8) {
            assertEquals("seed=$seed", expected, ids(ranker.rank(hits.shuffled(Random(seed)))))
        }
        assertEquals(expected, ids(ranker.rank(hits.reversed())))
        // rank(rank(x)) is a fixed point, and rank does not mutate its input.
        assertEquals(expected, ids(ranker.rank(ranker.rank(hits))))
        val mutableInput = hits.toMutableList()
        ranker.rank(mutableInput)
        assertEquals(hits, mutableInput)
    }

    @Test fun exactScoreTiesAreIndependentOfInputOrder() {
        // Observed on the current ranker: two recordings with the same exact
        // title score, same source, same reliability and zero popularity keep
        // input order (the sort is stable and no comparator key separates
        // them). The invariant that must hold regardless is the *set* and the
        // equal scores — pinning one accidental order would break as soon as a
        // deterministic tie-break lands, so assert only the set here and print
        // the observed orders for the report.
        val a = recording("tie-a", "Alone", "Mirea Dawn")
        val b = recording("tie-b", "Alone", "Hollow Cabin")
        val ranker = SmartSearchRanker("Alone")
        assertEquals(ranker.score(a), ranker.score(b))
        val forward = ids(ranker.rank(listOf(a, b)))
        val reversed = ids(ranker.rank(listOf(b, a)))
        println("INVARIANT tie order forward=$forward reversed=$reversed (both exact-score ties)")
        assertEquals(setOf("tie-a", "tie-b"), forward.toSet())
        assertEquals(setOf("tie-a", "tie-b"), reversed.toSet())
        assertEquals(forward, reversed)
        // Re-ranking is still a fixed point for a fixed input order.
        assertEquals(forward, ids(ranker.rank(ranker.rank(listOf(a, b)))))
    }

    @Test fun verifiedAudioWinsOverTechnicalTitleCatalogueDuplicates() {
        val metadata = recording(
            "deezer:listing", "Blue Hour", "Aurora", source = "deezer", sourceId = "listing",
        ).copy(temporaryUnverified = true)
        val video = recording(
            "youtube:video", "Blue Hour (Official Video) [4K]", "AuroraVEVO",
            source = "youtube", sourceId = "video", cataloguePlayable = true,
        )
        val ranker = SmartSearchRanker("Blue Hour Aurora")
        for (candidates in listOf(listOf(metadata, video), listOf(video, metadata))) {
            assertEquals(video, ranker.rank(candidates).single())
            val group = ranker.recordingGroups(candidates).single()
            assertEquals(video, group.representative)
            assertEquals(setOf(metadata, video), group.members.toSet())
        }
    }

    @Test fun longerClipsAndAlternateEditionsRemainDistinctGroups() {
        val studio = recording("studio", "Blue Hour", "Aurora", source = "soundcloud")
        val video = recording("video", "Blue Hour (Official Video)", "Aurora - Topic",
            durationMs = 230_000, source = "youtube")
        val remix = recording("remix", "Blue Hour (Radio Edit)", "Aurora")
        val extended = recording("extended", "Blue Hour (Extended Mix)", "Aurora")
        val cover = recording("cover", "Blue Hour", "Other Artist")
        val ranker = SmartSearchRanker("Blue Hour")
        val candidates = listOf(studio, video, remix, extended, cover)
        assertEquals(5, ranker.recordingGroups(candidates).size)
        assertEquals(5, ranker.rank(candidates).size)
    }

    // ------------------------------------------------------------ dedup

    @Test fun sameRecordingFromYouTubeAndSoundCloudCollapsesToOne() {
        val youtube = recording(
            "youtube:yt1", "Tin Witness", "Hollow Cabin", album = "First Release",
            durationMs = 221_000, source = "youtube", sourceId = "yt1",
        )
        val soundcloud = recording(
            "soundcloud:sc1", "Tin Witness", "Hollow Cabin", album = "First Release",
            durationMs = 221_000, source = "soundcloud", sourceId = "sc1",
        )
        val ranked = rankMusicSearch("Tin Witness Hollow Cabin", listOf(youtube, soundcloud))
        assertEquals(listOf(ranked.single().let(::fixtureId)), ids(ranked))
        assertTrue(ids(ranked).single() in setOf("youtube:yt1", "soundcloud:sc1"))
    }

    @Test fun playableCopyOfSameRecordingSurvivesDedup() {
        val unverified = recording(
            "youtube:yt2", "Tin Witness", "Hollow Cabin", durationMs = 221_000,
            source = "youtube", sourceId = "yt2",
        )
        val playable = recording(
            "soundcloud:sc2", "Tin Witness", "Hollow Cabin", durationMs = 221_000,
            source = "soundcloud", sourceId = "sc2", cataloguePlayable = true,
        )
        val ranked = rankMusicSearch("Tin Witness", listOf(unverified, playable))
        assertEquals(listOf("soundcloud:sc2"), ids(ranked))
    }

    @Test fun remixAndOriginalAreNeverCollapsed() {
        val original = recording("orig", "Tin Witness", "Hollow Cabin", durationMs = 221_000)
        val remix = recording("remix", "Tin Witness (Volt Remix)", "Hollow Cabin", durationMs = 235_000)
        val ranked = rankMusicSearch("Tin Witness", listOf(original, remix))
        assertEquals(setOf("orig", "remix"), ids(ranked).toSet())
    }

    @Test fun sameTitleDifferentArtistsAreNeverCollapsed() {
        val mine = recording("mine", "Alone", "Mirea Dawn", durationMs = 200_000)
        val theirs = recording("theirs", "Alone", "Hollow Cabin", durationMs = 200_000)
        val ranked = rankMusicSearch("Alone", listOf(mine, theirs))
        assertEquals(setOf("mine", "theirs"), ids(ranked).toSet())
    }

    @Test fun localCopyOfSameRecordingWinsAndCollapsesRemote() {
        // Identity path (existing MusicSearchTest behaviour): same source/sourceId,
        // the localUri copy is the playable survivor.
        val remote = recording("soundcloud:1", "Портреты", "Filatov?", source = "soundcloud", sourceId = "1")
        val local = remote.copy(track = remote.track.copy(id = "saved:1", localUri = "content://music/1"))
        assertEquals(
            listOf(local),
            rankMusicSearch("портреты", listOf(remote, local)),
        )

        // Metadata path: a genuinely local row (source=local) with the same
        // title/artist/album/duration also collapses the remote listing.
        val localRow = recording(
            "saved:2", "Портреты", "Filatov?", source = "local", sourceId = "",
            localUri = "content://music/2",
        )
        val ranked = rankMusicSearch("портреты", listOf(remote, localRow))
        assertEquals(listOf("saved:2"), ids(ranked))
    }

    @Test fun twoDistinctLocalCopiesAreNotCollapsed() {
        // Documented current behaviour: sameRecording() refuses to merge two
        // local rows, so both device copies stay visible.
        val first = recording(
            "saved:1", "Огонь", "Ёлка", album = "Пятница", source = "local", sourceId = "",
            localUri = "content://music/1",
        )
        val second = recording(
            "saved:2", "Огонь", "Ёлка", album = "Пятница", source = "local", sourceId = "",
            localUri = "content://music/2",
        )
        val ranked = rankMusicSearch("елка огонь", listOf(first, second))
        assertEquals(setOf("saved:1", "saved:2"), ids(ranked).toSet())
    }

    // ------------------------------------------------------------ versions

    private fun neonVersions(): List<MusicSearchHit.Recording> = listOf(
        recording("cover", "Neon Sky (Cover)", "Mirea Dawn"),
        recording("karaoke", "Neon Sky (Karaoke)", "Mirea Dawn"),
        recording("remix", "Neon Sky (Volt Remix)", "Mirea Dawn"),
        recording("live", "Neon Sky (Live)", "Mirea Dawn"),
        recording("acoustic", "Neon Sky (Acoustic)", "Mirea Dawn"),
        recording("instrumental", "Neon Sky (Instrumental)", "Mirea Dawn"),
        recording("slowed", "Neon Sky (Slowed)", "Mirea Dawn"),
        recording("sped", "Neon Sky (Sped Up)", "Mirea Dawn"),
        recording("nightcore", "Neon Sky (Nightcore)", "Mirea Dawn"),
        recording("reverb", "Neon Sky (Reverb)", "Mirea Dawn"),
    )

    @Test fun penalizedVersionsStayWellBelowOriginalOnPlainQuery() {
        val original = recording("original", "Neon Sky", "Mirea Dawn")
        val ranker = SmartSearchRanker("Neon Sky")
        for (version in neonVersions()) {
            assertEquals(
                "${version.track.title} must not beat the original on a plain query",
                original, ranker.rank(listOf(version, original)).first(),
            )
            assertTrue(
                "${version.track.title} must stay >=80 below the original " +
                    "(original=${ranker.score(original)}, version=${ranker.score(version)})",
                ranker.score(original) - ranker.score(version) >= 80,
            )
        }
    }

    @Test fun neutralEditionsStayBelowOriginalOnPlainQuery() {
        // Remastered / radio edit / extended are not in the penalized group:
        // the original must still win on a plain query, but the score gap is
        // legitimately smaller (remastered is close to a decorative suffix).
        val original = recording("original", "Neon Sky", "Mirea Dawn")
        val ranker = SmartSearchRanker("Neon Sky")
        val neutral = listOf(
            recording("remastered", "Neon Sky (Remastered 2020)", "Mirea Dawn"),
            recording("radio", "Neon Sky (Radio Edit)", "Mirea Dawn"),
            recording("extended", "Neon Sky (Extended)", "Mirea Dawn"),
        )
        for (version in neutral) {
            assertEquals(
                "${version.track.title} must not beat the original on a plain query",
                original, ranker.rank(listOf(version, original)).first(),
            )
            assertTrue(
                "${version.track.title} must score below the original",
                ranker.score(version) < ranker.score(original),
            )
        }
    }

    @Test fun requestedEditionWinsWhenTheQueryAsksForIt() {
        val original = recording("original", "Neon Sky", "Mirea Dawn")
        val remix = recording("remix", "Neon Sky (Volt Remix)", "Mirea Dawn")
        val live = recording("live", "Neon Sky (Live)", "Mirea Dawn")
        val slowed = recording("slowed", "Neon Sky (Slowed)", "Mirea Dawn")
        assertEquals(remix, rankMusicSearch("Neon Sky Volt Remix", listOf(original, remix)).first())
        assertEquals(remix, rankMusicSearch("Mirea Dawn Neon Sky Remix", listOf(original, remix)).first())
        assertEquals(live, rankMusicSearch("Neon Sky Live", listOf(original, live)).first())
        assertEquals(slowed, rankMusicSearch("Neon Sky Slowed", listOf(original, slowed)).first())
    }

    @Test fun unrequestedEditionTagDoesNotLeakIntoOtherRequestedQueries() {
        // Asking for the remix must not promote the slowed cut (per-tag rule).
        val remix = recording("remix", "Neon Sky (Volt Remix)", "Mirea Dawn")
        val slowed = recording("slowed", "Neon Sky (Slowed)", "Mirea Dawn")
        assertEquals(remix, rankMusicSearch("Neon Sky Remix", listOf(slowed, remix)).first())
    }

    @Test fun russianUnrequestedEditionTagsStayBelowOriginal() {
        val original = recording("original", "Тишина", "Mirea Dawn")
        val sped = recording("sped", "Тишина (Ускоренная)", "Mirea Dawn")
        val slowed = recording("slowed", "Тишина (Замедленная)", "Mirea Dawn")
        val ranker = SmartSearchRanker("Тишина")
        assertEquals(original, ranker.rank(listOf(sped, slowed, original)).first())
        assertTrue(ranker.score(original) - ranker.score(sped) >= 80)
        assertTrue(ranker.score(original) - ranker.score(slowed) >= 80)
    }

    // ------------------------------------------------------------ homonym artists

    // Note: SearchQueryCorpusTest carries the harder variant of this property
    // (unverified homonym corroborated by a same-source recording credited to
    // that name), currently a known target gap in intent promotion ordering.
    @Test fun verifiedHomonymArtistOutranksUnverifiedAndBothSurvive() {
        val verified = artistHit("atlas-verified", "Atlas", source = "youtube", verified = true)
        val unverified = artistHit("atlas-unverified", "Atlas", source = "soundcloud", verified = false)
        val popularTrack = recording(
            "track-atlas", "Atlas", "Someone Else", importedPlayCount = 1_000_000,
        ).copy(popularity = 1_000_000)

        val ranked = rankMusicSearch("Atlas", listOf(unverified, popularTrack, verified))
        val rankedIds = ids(ranked)
        assertTrue("both Atlas artists must survive: $rankedIds", "atlas-verified" in rankedIds)
        assertTrue("both Atlas artists must survive: $rankedIds", "atlas-unverified" in rankedIds)
        assertEquals(verified, ranked.first())

        // Input order must not flip the verified winner.
        val reversed = rankMusicSearch("Atlas", listOf(verified, popularTrack, unverified))
        assertEquals(verified, reversed.first())
    }

    @Test fun homonymArtistsWithoutVerifiedFlagBothSurviveWithoutCrashing() {
        val first = artistHit("atlas-a", "Atlas", source = "youtube")
        val second = artistHit("atlas-b", "Atlas", source = "soundcloud")
        val ranked = rankMusicSearch("Atlas", listOf(first, second))
        assertEquals(setOf("atlas-a", "atlas-b"), ids(ranked).toSet())
    }

    // ------------------------------------------------------------ score sanity

    @Test fun scoresStayInRangeAndRelevanceMatchesThe670Boundary() {
        assertEquals(670, SmartSearchRanker.RELEVANT)
        val hits: List<MusicSearchHit> = listOf(
            recording("orig", "Neon Sky", "Mirea Dawn"),
            recording("remix", "Neon Sky (Volt Remix)", "Mirea Dawn"),
            recording("bang", "!!!", "Artist One"),
            recording("a", "A", "Someone Else"),
            recording("kino", "Группа крови", "Кино", album = "Группа крови"),
            recording("lyric", "Silver Lanterns", "Norah Vale").copy(lyricsMatch = true, lyricsConfidence = 95),
            artistHit("weeknd", "The Weeknd", source = "youtube", verified = true),
            artistHit("madk1d", "madk1d"),
            MusicSearchHit.Catalog(CatalogAlbum(CatalogKey("youtube", "after-hours"), "After Hours",
                artists = listOf(AlbumArtist("The Weeknd")))),
            MusicSearchHit.Playlist("youtube", "playlist-weeknd-mix", "Weeknd Mix", owner = "Soneth"),
        )
        val queries = listOf(
            "Neon Sky", "Neon Sky Remix", "!!!", "a", "ab", "Группа крови", "Кино - Группа крови",
            "The Weeknd", "madk1d", "medkid", "ьшнфпш", "рудпкы", "zxqwvkj", "10:13", "", "  ",
            "we watch silver lanterns under quiet bridges", "Blinding Lights slowed",
        )
        for (query in queries) {
            val ranker = SmartSearchRanker(query)
            for (hit in hits) {
                val score = ranker.score(hit)
                assertTrue("score out of 0..1000 for query='$query' hit=$hit score=$score", score in 0..1000)
                assertEquals(
                    "isRelevant must equal score>=670 for query='$query' hit=$hit score=$score",
                    score >= SmartSearchRanker.RELEVANT, ranker.isRelevant(hit),
                )
            }
            // The (title, artist, album) overload shares the same range.
            for (hit in hits.filterIsInstance<MusicSearchHit.Recording>()) {
                val score = ranker.score(hit.track.title, hit.track.artist, hit.track.album)
                assertTrue("3-arg score out of range for query='$query': $score", score in 0..1000)
            }
        }
    }

    @Test fun knownBoundaryScoresFromShortQueryRules() {
        // Pinned reference points (same values as SmartSearchRankerTest):
        // short queries only keep exact paths, so these scores are the
        // relevance boundary in practice.
        val short = SmartSearchRanker("ab")
        assertEquals(1000, short.score("AB", "Someone"))
        assertTrue(short.isRelevant(recording("x", "AB", "Someone")))
        assertEquals(0, short.score("Abacus", "Someone"))
        assertFalse(short.isRelevant(recording("y", "Abacus", "Someone")))
        assertEquals(1000, SmartSearchRanker("a").score("A", "Someone"))
        assertEquals(1000, SmartSearchRanker("!!!").score(recording("bang", "!!!", "Artist")))
    }

    // ------------------------------------------------------------ replay / performance smoke

    @Test fun replayRank300HitsRepeatedlyIsDeterministicAndCompletes() {
        val catalog = mutableListOf<MusicSearchHit>(
            recording("blinding-original", "Blinding Lights", "The Weeknd", album = "After Hours",
                source = "youtube", cataloguePlayable = true),
            recording("blinding-slowed", "Blinding Lights (Slowed)", "The Weeknd", album = "After Hours",
                source = "youtube"),
            recording("gruppa", "Группа крови", "Кино", album = "Группа крови", source = "youtube"),
            artistHit("miyagi", "Miyagi", source = "youtube", verified = true),
        )
        for (i in 0 until 296) {
            catalog += recording(
                "gen-$i", "Generated Track $i", "Artist ${i % 37}",
                album = "Generated Album ${i % 53}",
                durationMs = 180_000L + (i % 90) * 1_000L,
                source = if (i % 3 == 0) "youtube" else "soundcloud",
                importedPlayCount = i * 7,
            )
        }
        assertEquals(300, catalog.size)

        val queries = listOf("Blinding Lights", "Кино Группа крови", "miyagi", "zxqwvkj")
        val topOnes = mutableMapOf<String, MutableSet<String>>()
        val nanos = mutableListOf<Long>()
        repeat(20) { rep ->
            for (query in queries) {
                val shuffled = catalog.shuffled(Random(1000 + rep))
                val start = System.nanoTime()
                val ranked = rankMusicSearch(query, shuffled)
                nanos += System.nanoTime() - start
                assertEquals("rank must return at most the deduped catalog", 300, ranked.size.coerceAtMost(300))
                topOnes.getOrPut(query) { mutableSetOf() } += fixtureId(ranked.first())
            }
        }
        val sortedNanos = nanos.sorted()
        val medianMs = sortedNanos[sortedNanos.size / 2] / 1_000_000.0
        val p95Ms = sortedNanos[nanos.size * 95 / 100] / 1_000_000.0
        // Report only: wall-clock thresholds are flaky in CI and are not asserted.
        println("INVARIANT replay 300 hits x 20 reps x ${queries.size} queries: median=${"%.2f".format(medianMs)}ms p95=${"%.2f".format(p95Ms)}ms top1=$topOnes")

        assertEquals(setOf("blinding-original"), topOnes["Blinding Lights"])
        assertEquals(setOf("gruppa"), topOnes["Кино Группа крови"])
        assertEquals(setOf("miyagi"), topOnes["miyagi"])
    }

    @Test fun conflictingRecordingIdentifiersDoNotCollapseEvenWithIdenticalMetadata() {
        val first = recording("sc:one", "Blue Hour", "Aurora", source = "soundcloud")
            .copy(recordingIds = SearchRecordingIds("USABC2600001"))
        val second = recording("yt:two", "Blue Hour", "Aurora", source = "youtube")
            .copy(recordingIds = SearchRecordingIds("USABC2600002"))
        val ranker = SmartSearchRanker("Blue Hour Aurora")
        assertEquals(2, ranker.recordingGroups(listOf(first, second)).size)
        assertEquals(1, ranker.recordingGroups(listOf(first, second.copy(recordingIds = first.recordingIds))).size)
    }
}
