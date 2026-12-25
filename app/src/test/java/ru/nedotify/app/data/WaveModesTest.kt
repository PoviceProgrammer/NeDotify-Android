package ru.nedotify.app.data

import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WaveModesTest {
    @get:Rule val tempFolder = TemporaryFolder()
    private val now = 1_800_000_000_000L
    private val ready = WavePlaybackRoute("local", Long.MAX_VALUE, ready = true)
    private val config = WaveRankingConfig(tieJitter = 0.0)

    @After
    fun tearDown() {
        WaveMetadataCache.clearForTests()
    }

    @Test
    fun newModeExcludesFamiliarTracksWhenUnheardCandidatesExist() {
        val familiar = (1L..4L).map { id ->
            candidate(id, "fav-$id", familiar = true, returnReason = "Избранное", taste = 0.95)
        }
        val unheard = (10L..14L).map { id ->
            candidate(id, "new-$id", familiar = false, related = setOf("seed"), affinity = 0.7)
        }
        val selection = WaveSelection(settings = WaveSettings(WaveMode.NEW))
        val picked = WaveRanking(config, Random(42)).next(familiar + unheard, selection, now, 4)
        assertEquals(4, picked.size)
        assertTrue("NEW mode must pick unheard tracks first", picked.none { it.familiar })
    }

    @Test
    fun familiarModePrioritizesFavoritesRelaxesWaveCooldownAndStillRespectsBlockedAndSkips() {
        val blockedId = 1L
        val skippedId = 2L
        val cooledFamiliarId = 3L
        val freshFamiliarId = 4L
        val discoveryId = 5L
        val candidates = listOf(
            candidate(blockedId, "a1", familiar = true, favorite = true, returnReason = "Избранное"),
            candidate(skippedId, "a2", familiar = true, favorite = true, returnReason = "Избранное"),
            candidate(cooledFamiliarId, "a3", familiar = true, favorite = true, returnReason = "Любимый трек", taste = 0.9),
            candidate(freshFamiliarId, "a4", familiar = true, favorite = true, returnReason = "Вы слушали запись", taste = 0.8),
            candidate(discoveryId, "a5", familiar = false, related = setOf("seed"), affinity = 0.5),
        )
        val memory = WaveMemory(
            mapOf(
                cooledFamiliarId to WaveRecall(heard = now - 1_000L, waveUntil = now + 100_000L),
                skippedId to WaveRecall(skipUntil = now + 100_000L),
            ),
        )
        val selection = WaveSelection(
            blocked = setOf(blockedId),
            memory = memory,
            feedback = listOf(WaveFeedback(skippedId, "a2", WaveEventKind.EARLY_SKIP, now - 1_000L, 2_500L)),
            settings = WaveSettings(WaveMode.FAMILIAR),
        )
        val picked = WaveRanking(config, Random(7)).next(candidates, selection, now, 3)
        val ids = picked.map { it.recordingId }
        assertFalse(blockedId in ids)
        assertFalse(skippedId in ids)
        assertTrue(freshFamiliarId in ids)
        assertTrue("FAMILIAR mode may relax waveUntil cooldown when needed", cooledFamiliarId in ids)
        assertTrue(picked.first().familiar)
    }

    @Test
    fun energyModeBoostsHighBpmAndEnergeticTagsOverCalmTracks() {
        val energetic = candidate(1L, "artist-e", title = "Run Faster (Workout Remix)", related = setOf("s1"), affinity = 0.6)
        val calm = candidate(2L, "artist-c", title = "Midnight Rain (Ambient Piano)", related = setOf("s2"), affinity = 0.6)
        WaveMetadataCache.putTrack(
            energetic.track.id,
            WaveTrackMetadata(bpm = 132.0, genre = "Electronic", tags = setOf("workout", "energetic")),
        )
        WaveMetadataCache.putTrack(
            calm.track.id,
            WaveTrackMetadata(bpm = 68.0, genre = "Ambient", tags = setOf("sleep", "calm", "piano")),
        )
        val selection = WaveSelection(settings = WaveSettings(WaveMode.ENERGY))
        val picked = WaveRanking(config, Random(11)).next(listOf(calm, energetic), selection, now, 2)
        assertEquals(listOf(1L, 2L), picked.map { it.recordingId })
    }

    @Test
    fun calmModeBoostsLowBpmAndCalmTagsOverHeavyTracks() {
        val heavy = candidate(1L, "artist-h", title = "Gym Phonk Hardstyle", related = setOf("s1"), affinity = 0.6)
        val calm = candidate(2L, "artist-c", title = "Quiet Forest (Acoustic)", related = setOf("s2"), affinity = 0.6)
        WaveMetadataCache.putTrack(
            heavy.track.id,
            WaveTrackMetadata(bpm = 148.0, genre = "Phonk", tags = setOf("gym", "workout", "hardstyle")),
        )
        WaveMetadataCache.putTrack(
            calm.track.id,
            WaveTrackMetadata(bpm = 74.0, genre = "Ambient", tags = setOf("lofi", "chill", "acoustic")),
        )
        val selection = WaveSelection(settings = WaveSettings(WaveMode.CALM))
        val picked = WaveRanking(config, Random(11)).next(listOf(heavy, calm), selection, now, 2)
        assertEquals(listOf(2L, 1L), picked.map { it.recordingId })
    }

    @Test
    fun moodModeAlignsWithEachSelectedMoodUsingRealSignalsAndPlaylistNames() {
        val bright = candidate(1L, "a-bright", title = "Summer Disco", related = setOf("s1"), affinity = 0.6)
        val sad = candidate(2L, "a-sad", title = "Autumn Rain Ballad", related = setOf("s2"), affinity = 0.6)
        val focus = candidate(3L, "a-focus", title = "Deep Study Instrumental", related = setOf("s3"), affinity = 0.6)
        val romantic = candidate(4L, "a-rom", title = "Velvet Love Song", related = setOf("s4"), affinity = 0.6)
        val night = candidate(5L, "a-night", title = "Midnight Synthwave", related = setOf("s5"), affinity = 0.6)

        WaveMetadataCache.putTrack(bright.track.id, WaveTrackMetadata(bpm = 120.0, tags = setOf("happy", "disco", "pop")))
        WaveMetadataCache.putTrack(sad.track.id, WaveTrackMetadata(bpm = 78.0, tags = setOf("sad", "melancholy", "rain")))
        WaveMetadataCache.putTrack(focus.track.id, WaveTrackMetadata(bpm = 92.0, tags = setOf("instrumental", "focus", "lofi")))
        WaveMetadataCache.putTrack(romantic.track.id, WaveTrackMetadata(bpm = 82.0, tags = setOf("romantic", "soul", "rnb")))
        WaveMetadataCache.putTrack(night.track.id, WaveTrackMetadata(bpm = 108.0, tags = setOf("night", "synthwave", "dark")))

        val pool = listOf(bright, sad, focus, romantic, night)
        val playlistNames = mapOf(focus.track.id to listOf("Для работы и фокуса"))
        val ranker = WaveRanking(config, Random(1))

        assertEquals(1L, ranker.next(pool, WaveSelection(settings = WaveSettings(WaveMode.MOOD, WaveMood.BRIGHT)), now, 1).single().recordingId)
        assertEquals(2L, ranker.next(pool, WaveSelection(settings = WaveSettings(WaveMode.MOOD, WaveMood.MELANCHOLY)), now, 1).single().recordingId)
        assertEquals(3L, ranker.next(pool, WaveSelection(settings = WaveSettings(WaveMode.MOOD, WaveMood.FOCUS), playlistNamesByTrack = playlistNames), now, 1).single().recordingId)
        assertEquals(4L, ranker.next(pool, WaveSelection(settings = WaveSettings(WaveMode.MOOD, WaveMood.ROMANTIC)), now, 1).single().recordingId)
        assertEquals(5L, ranker.next(pool, WaveSelection(settings = WaveSettings(WaveMode.MOOD, WaveMood.NIGHT)), now, 1).single().recordingId)
    }

    @Test
    fun repeatProtectionAndSparseFallbackWorkAcrossAllModes() {
        val pool = (1L..16L).map { id ->
            candidate(id, "artist-${id % 6}", related = setOf("seed"), affinity = 0.6, taste = 0.5)
        }
        val ranker = WaveRanking(config, Random(99))
        for (mode in WaveMode.entries) {
            val selection = WaveSelection(settings = WaveSettings(mode, WaveMood.FOCUS))
            val result = ranker.next(pool, selection, now, 6)
            assertTrue("Mode $mode should still produce tracks when metadata is sparse", result.isNotEmpty())
            assertEquals("Mode $mode must not duplicate recordings", result.size, result.map { it.recordingId }.distinct().size)
            for (i in result.indices) {
                for (j in i + 1 until minOf(i + 4, result.size)) {
                    assertNotEquals("Artist gap violated in $mode", result[i].artistKey, result[j].artistKey)
                }
            }
        }
    }

    @Test
    fun modeChangeTailReplacementPreservesPinnedSlotsAndUpdatesOnlyUnprotectedTail() {
        val queue = (1L..6L).map { id ->
            candidate(id, "artist-$id", related = setOf("seed"), affinity = 0.6)
        }
        val calmNew = candidate(20L, "artist-calm", title = "Ambient Piano Chill", related = setOf("seed"), affinity = 0.7)
        val calmNew2 = candidate(21L, "artist-calm2", title = "Lofi Sleep Acoustic", related = setOf("seed"), affinity = 0.7)
        WaveMetadataCache.putTrack(calmNew.track.id, WaveTrackMetadata(bpm = 70.0, tags = setOf("ambient", "chill")))
        WaveMetadataCache.putTrack(calmNew2.track.id, WaveTrackMetadata(bpm = 68.0, tags = setOf("lofi", "acoustic")))

        val fixedIndex = 1 // slot index 1 in tail (recording 3) is pinned by user
        val slots = queue.drop(1).mapIndexed { idx, row ->
            WaveTailSlot(row.exposure(), fixed = idx == fixedIndex)
        }
        val selection = WaveSelection(
            history = listOf(WaveExposure(99L, "prev")),
            queued = listOf(queue.first().exposure()),
            settings = WaveSettings(WaveMode.CALM),
        )
        val replacement = waveReplacement(
            WaveRanking(config, Random(3)),
            config,
            selection,
            slots,
            queue + calmNew + calmNew2,
            now,
            modeChanged = true,
        )
        assertNotNull(replacement)
        assertNull("Pinned slot must remain untouched", replacement!![fixedIndex])
        assertTrue(replacement.filterNotNull().any { it.recordingId in setOf(20L, 21L) })
    }

    @Test
    fun soundCloudTagsAndReleaseDatesNeverFabricateMissingData() {
        val tags = WaveTrackSignals.parseSoundCloudTagList("""electronic "deep house" chillout""")
        assertEquals(setOf("electronic", "deep house", "chillout"), tags)

        val rawTrack = Track("local:plain", "Untitled Track", "Artist", source = "local")
        val signal = WaveTrackSignals.analyze(rawTrack)
        assertNull(signal.bpm)
        assertNull(signal.energy)
        assertNull(signal.calmness)
        assertEquals("", signal.releaseDate)
        assertEquals(0L, signal.releaseTimestampMs)

        assertNull(WaveReleaseDateParser.parse("", null))
        val iso = WaveReleaseDateParser.parse("2026-12-12", null)
        assertNotNull(iso)
        assertEquals("12 дек 2026", iso!!.formatted)
        assertEquals(2026, iso.year)

        val uploadOnlyRow = org.json.JSONObject()
            .put("kind", "playlist")
            .put("id", 777)
            .put("title", "Upload Only EP")
            .put("set_type", "ep")
            .put("created_at", "2024-03-10T00:00:00Z")
        val parsedUploadOnly = SoundCloudCatalog.album(uploadOnlyRow)
        assertNotNull(parsedUploadOnly)
        assertNull(parsedUploadOnly!!.year)
        assertNull(WaveMetadataCache.getTrack("album:${parsedUploadOnly.key}"))
    }

    @Test fun dictionariesMatchWholeWordsAndPhrasesInTagsAndTitles() {
        fun analyze(tag: String, title: String = "Track") = WaveTrackSignals.analyze(
            candidate(1, "artist", title).track, metadata = WaveTrackMetadata(tags = setOf(tag)),
            artistTags = emptySet(),
        )
        assertNull(analyze("rocksteady").energy)
        assertNull(analyze("ener").energy)
        assertNull(analyze("урок").energy)
        for (tag in listOf("hard rock", "classic rock", "русский рок", "ТРЕНИРОВКА")) {
            assertTrue(tag, requireNotNull(analyze(tag).energy) > 0.5)
        }
        for (tag in listOf("lo-fi", "lofi", "тихая музыка")) {
            assertTrue(tag, requireNotNull(analyze(tag).calmness) > 0.5)
        }
        assertTrue(requireNotNull(analyze("музыка без слов").moodScores[WaveMood.FOCUS]) > 0.0)
        assertTrue(requireNotNull(analyze("", "Rocksteady / rock").energy) > 0.5)
    }

    @Test fun forYouPrefersTheSmoothNextTempoWithinOneBatch() {
        val pool = listOf(candidate(1, "start", taste = 1.0), candidate(2, "jump"), candidate(3, "smooth"))
        val state = WaveSelection(trackSignals = pool.zip(listOf(100.0, 140.0, 102.0)).associate { (row, bpm) ->
            row.track.id to TrackMoodSignal(bpm = bpm)
        })
        val chosen = WaveRanking(config, Random(42)).next(pool, state, now, 2)
        assertEquals(listOf(1L, 3L), chosen.map { it.recordingId })
    }

    @Test fun transitionsUseQueueTailAcrossRefillsAndAllModes() {
        val start = candidate(9, "start")
        val tail = WaveRanking(config, Random(1)).next(listOf(start), WaveSelection(
            trackSignals = mapOf(start.track.id to TrackMoodSignal(energy = 0.8))), now, 1).single().exposure()
        val pool = listOf(candidate(1, "jump"), candidate(2, "smooth"))
        for (mode in WaveMode.entries) {
            val selection = WaveSelection(history = listOf(WaveExposure(8, "old", energy = 0.1)),
                queued = listOf(tail), settings = WaveSettings(mode),
                trackSignals = mapOf("test:1" to TrackMoodSignal(energy = 0.1), "test:2" to TrackMoodSignal(energy = 0.8)))
            val picked = WaveRanking(config, Random(1)).next(pool, selection, now, 1).single()
            assertEquals(mode.name, 2L, picked.recordingId)
        }
    }

    @Test fun missingOrFoldedTemposAreNeutralAndTransitionCostIsBounded() {
        val row = candidate(1, "next")
        fun penalty(previous: Double?, next: Double?): Double {
            WaveMetadataCache.clearForTests()
            if (next != null) WaveMetadataCache.putTrack(row.track.id, WaveTrackMetadata(bpm = next))
            val state = WaveSelection(history = listOf(WaveExposure(9, "prev", bpm = previous,
                energy = previous?.let { if (it < 100.0) 0.1 else 0.9 })))
            return WaveRanking(config, Random(0)).next(listOf(row), state, now, 1).single().explanation!!.transitionPenalty
        }
        assertEquals(0.0, penalty(null, 120.0), 0.0)
        assertEquals(0.0, penalty(120.0, null), 0.0)
        assertEquals(0.0, penalty(80.0, 160.0), 0.0)
        assertEquals(0.0, penalty(160.0, 80.0), 0.0)
        assertEquals(config.transitionWeight, penalty(160.0, 220.0), 0.0)
        val plain = (1L..8L).map { candidate(it, "artist-$it") }
        fun order(weight: Double) = WaveRanking(WaveRankingConfig(transitionWeight = weight), Random(7))
            .next(plain, WaveSelection(), now, 6).map { it.recordingId }
        assertEquals(order(0.0), order(config.transitionWeight))
        assertThrows(IllegalArgumentException::class.java) { config.copy(transitionWeight = 0.16) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(transitionBpmRange = 0.0) }
    }

    @Test fun unknownMoodEvidenceRanksBelowWeakMatchesWithoutBlockingSparseQueues() {
        val unknown = candidate(1, "unknown", taste = 0.55)
        val match = candidate(2, "match")
        val signal = TrackMoodSignal(energy = 0.51, calmness = 0.51, moodScores = mapOf(WaveMood.BRIGHT to 0.01))
        val signals = mapOf(match.track.id to signal, unknown.track.id to TrackMoodSignal(tags = setOf("unrelated")))
        for (mode in listOf(WaveMode.ENERGY, WaveMode.CALM, WaveMode.MOOD, WaveMode.FOR_YOU)) {
            val state = WaveSelection(settings = WaveSettings(mode), trackSignals = signals)
            val ids = WaveRanking(config, Random(5)).next(listOf(unknown, match), state, now, 2).map { it.recordingId }
            assertEquals(mode.name, if (mode == WaveMode.FOR_YOU) listOf(1L, 2L) else listOf(2L, 1L), ids)
        }
    }

    @Test fun twoTagSearchesRotateIndependentlyBetweenModes() {
        val rotation = WaveTagRotation()
        val calm = WaveTrackSignals.searchTagsFor(WaveMode.CALM, WaveMood.BRIGHT)
        val focus = WaveTrackSignals.searchTagsFor(WaveMode.MOOD, WaveMood.FOCUS)
        assertEquals(calm.take(2), rotation.next(calm, 2))
        assertEquals(focus.take(2), rotation.next(focus, 2))
        assertEquals(calm.drop(2), rotation.next(calm, 2))
        assertEquals(calm.take(2), rotation.next(calm, 2))
        assertThrows(IllegalArgumentException::class.java) { config.copy(unknownModePenalty = -0.1) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(moodCatalogLimit = 11) }
    }

    @Test
    fun metadataCacheNormalizesArtistKeysWithHomeRecordingIdentity() {
        WaveMetadataCache.putArtistTags("Måneskin", setOf("rock"))
        assertEquals(setOf("rock"), WaveMetadataCache.getArtistTags("måneskin"))
        assertEquals(setOf("rock"), WaveMetadataCache.getArtistTags(HomeRecordingIdentity.artistKey("Måneskin")))

        WaveMetadataCache.putArtistTags("AC/DC", setOf("hard rock"))
        assertEquals(setOf("hard rock"), WaveMetadataCache.getArtistTags("ac dc"))
        assertEquals(setOf("hard rock"), WaveMetadataCache.getArtistTags(HomeRecordingIdentity.artistKey("AC/DC")))

        WaveMetadataCache.putArtistTags("Artist - Topic", setOf("indie"))
        assertEquals(setOf("indie"), WaveMetadataCache.getArtistTags("Artist"))
        assertEquals(setOf("indie"), WaveMetadataCache.getArtistTags(HomeRecordingIdentity.artistKey("Artist - Topic")))

        WaveMetadataCache.putArtistTags("Artist feat. Guest", setOf("pop"))
        assertEquals(setOf("indie", "pop"), WaveMetadataCache.getArtistTags("Artist"))
        assertEquals(setOf("indie", "pop"), WaveMetadataCache.getArtistTags(HomeRecordingIdentity.artistKey("Artist feat. Guest")))
    }

    @Test
    fun metadataCachePersistsAcrossRestartsAndPrunesExpiredEntries() {
        val file = tempFolder.newFile("wave-metadata-cache.json")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            var currentNow = now
            WaveMetadataCache.installDiskCache(file, scope, clock = { currentNow })

            val expiredMeta = WaveTrackMetadata(bpm = 90.0, genre = "ambient", tags = setOf("old"))
            WaveMetadataCache.putTrack("track:expired", expiredMeta)
            WaveMetadataCache.putArtistTags("Old Artist", setOf("ambient"))

            currentNow = now + 2L * 86_400_000L
            val freshMeta = WaveTrackMetadata(
                bpm = 124.0,
                gainDb = -4.5,
                genre = "Electronic",
                tags = setOf("synthwave", "night"),
                releaseDate = "12 дек 2026",
                releaseTimestampMs = 1_797_033_600_000L,
            )
            WaveMetadataCache.putTrack("track:fresh", freshMeta)
            WaveMetadataCache.putArtistTags("Måneskin", setOf("glam rock", "rock"))

            // Both entries are within TTL when flushed, so both are genuinely written to disk.
            WaveMetadataCache.flushDiskForTests()
            val persisted = org.json.JSONObject(file.readText())
            assertTrue(persisted.getJSONObject("tracks").has("track:expired"))
            assertTrue(persisted.getJSONObject("tracks").has("track:fresh"))
            assertTrue(persisted.getJSONObject("artistTags").has(HomeRecordingIdentity.artistKey("Old Artist")))

            WaveMetadataCache.clearForTests()
            assertNull(WaveMetadataCache.getTrack("track:fresh"))
            assertTrue(WaveMetadataCache.getArtistTags("Måneskin").isEmpty())

            // Reload 31 days after t0: expired entries (31d old) are pruned while fresh entries (29d old) survive.
            currentNow = now + 31L * 86_400_000L
            WaveMetadataCache.installDiskCache(file, scope, clock = { currentNow })
            assertEquals(freshMeta, WaveMetadataCache.getTrack("track:fresh"))
            assertEquals(setOf("glam rock", "rock"), WaveMetadataCache.getArtistTags("måneskin"))
            assertNull("Expired track entry must be pruned on disk load", WaveMetadataCache.getTrack("track:expired"))
            assertTrue(
                "Expired artist tags must be pruned on disk load",
                WaveMetadataCache.getArtistTags("Old Artist").isEmpty(),
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun bpmOnlyMoodScoreStaysGentleTiebreakerWhileTagMatchScoresHigh() {
        val plain = candidate(1L, "artist-plain", title = "Untitled")
        val unknownScore = WaveTrackSignals.scoreForSettings(
            plain,
            WaveSettings(WaveMode.MOOD, WaveMood.BRIGHT),
            signal = null,
            config = config,
        )
        assertEquals(-config.unknownModePenalty, unknownScore, 1e-9)

        val moodBpms = mapOf(
            WaveMood.BRIGHT to 120.0,
            WaveMood.MELANCHOLY to 80.0,
            WaveMood.FOCUS to 90.0,
            WaveMood.ROMANTIC to 84.0,
            WaveMood.NIGHT to 108.0,
        )
        for ((mood, bpm) in moodBpms) {
            val bpmOnly = WaveTrackSignals.analyze(
                plain.track,
                metadata = WaveTrackMetadata(bpm = bpm),
                artistTags = emptySet(),
            )
            val bpmScore = WaveTrackSignals.scoreForSettings(
                plain,
                WaveSettings(WaveMode.MOOD, mood),
                bpmOnly,
                config,
            )
            assertTrue("$mood BPM-only score $bpmScore must stay <= 0.04 * 0.85", bpmScore <= 0.04 * 0.85 + 1e-9)
            assertTrue("$mood BPM-only score $bpmScore must stay <= 0.05", bpmScore <= 0.05)
            assertTrue("$mood BPM-only score $bpmScore must beat unknown $unknownScore", bpmScore > unknownScore)
        }

        val tagMatched = WaveTrackSignals.analyze(
            plain.track,
            metadata = WaveTrackMetadata(bpm = 120.0, tags = setOf("happy", "pop")),
            artistTags = emptySet(),
        )
        val tagScore = WaveTrackSignals.scoreForSettings(
            plain,
            WaveSettings(WaveMode.MOOD, WaveMood.BRIGHT),
            tagMatched,
            config,
        )
        assertTrue("Tag-matched mood score $tagScore must exceed 0.05", tagScore > 0.05)
    }

    @Test
    fun tier3FallbackRespectsFamiliarAndNewModePreferences() {
        val fam1 = candidate(1L, "a1", familiar = true, returnReason = "Избранное", taste = 0.8)
        val new1 = candidate(2L, "a2", familiar = false, related = setOf("seed"), affinity = 0.7)
        val fam2 = candidate(3L, "a3", familiar = true, returnReason = "В избранном", taste = 0.7)
        val new2 = candidate(4L, "a4", familiar = false, related = setOf("seed"), affinity = 0.6)
        val ranker = WaveRanking(config, Random(13))

        // All candidates are in history (< recordingWindow), forcing Tier-3 fallback; lastRecording is excluded.
        val newSelection = WaveSelection(
            history = listOf(fam1.exposure(), new1.exposure(), fam2.exposure()),
            settings = WaveSettings(WaveMode.NEW),
        )
        val pickedNew = ranker.next(listOf(fam1, new1, fam2), newSelection, now, 1, allowFallback = true).single()
        assertEquals("Tier-3 NEW fallback must prefer unheard over older familiar track", new1.recordingId, pickedNew.recordingId)

        val familiarSelection = WaveSelection(
            history = listOf(new1.exposure(), fam1.exposure(), new2.exposure()),
            settings = WaveSettings(WaveMode.FAMILIAR),
        )
        val pickedFamiliar = ranker.next(listOf(new1, fam1, new2), familiarSelection, now, 1, allowFallback = true).single()
        assertEquals("Tier-3 FAMILIAR fallback must prefer familiar over older unheard track", fam1.recordingId, pickedFamiliar.recordingId)
    }

    private fun candidate(
        id: Long,
        artist: String,
        title: String = "Track $id",
        familiar: Boolean = false,
        favorite: Boolean = false,
        returnReason: String? = null,
        related: Set<String> = emptySet(),
        taste: Double = 0.5,
        affinity: Double = 0.5,
    ) = WaveCandidate(
        recordingId = id,
        artistKey = artist,
        track = Track("test:$id", title, artist, source = "local", favorite = favorite),
        taste = taste,
        affinity = affinity,
        route = ready,
        relatedArtists = related,
        familiar = familiar,
        favoriteArtist = favorite,
        returnReason = returnReason,
    )
}
