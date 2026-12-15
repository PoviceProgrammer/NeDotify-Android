package ru.nedotify.app.data

import androidx.lifecycle.SavedStateHandle
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.ui.state.SearchRequestController

@OptIn(ExperimentalCoroutinesApi::class)
class ArtistSearchResolutionTest {

    private class FakeArtistSource(
        override val name: String,
        override val isLocal: Boolean = false,
        private val probeHandler: suspend (CatalogKey) -> ArtistCatalogProbeResult,
        private val searchHandler: suspend (String) -> List<CatalogArtist> = { emptyList() },
    ) : ArtistCatalogSource {
        val probeCalls = AtomicInteger(0)
        val searchCalls = AtomicInteger(0)
        val activeProbes = AtomicInteger(0)
        val maxConcurrentProbes = AtomicInteger(0)

        override suspend fun probeArtist(key: CatalogKey): ArtistCatalogProbeResult {
            probeCalls.incrementAndGet()
            val concurrent = activeProbes.incrementAndGet()
            maxConcurrentProbes.accumulateAndGet(concurrent, ::maxOf)
            return try {
                probeHandler(key)
            } finally {
                activeProbes.decrementAndGet()
            }
        }

        override suspend fun searchArtists(query: String): List<CatalogArtist> {
            searchCalls.incrementAndGet()
            return searchHandler(query)
        }
    }

    private fun artistHit(id: String, title: String, source: String, verified: Boolean = false) =
        MusicSearchHit.Catalog(CatalogArtist(CatalogKey(source, id), title, verified = verified))

    private fun recordingHit(id: String, title: String, artist: String, source: String, album: String = "") =
        MusicSearchHit.Recording(
            Track("$source:$id", title, artist, album = album, durationMs = 210_000, source = source, sourceId = id),
            cataloguePlayable = true,
        )

    @Test fun emptyYouTubeArtistFallsBackToExistingSoundCloudHitWithoutExtraSearch() = runTest {
        val ytKey = CatalogKey("youtube", "UCemptyArtist00000000001")
        val scKey = CatalogKey("soundcloud", "777")
        val ytArtist = CatalogArtist(ytKey, "Aurora Vale", verified = true)
        val scArtist = CatalogArtist(scKey, "Aurora Vale", verified = false)
        val track1 = recordingHit("t1", "Midnight Train", "Aurora Vale", source = "youtube")
        val track2 = recordingHit("t2", "Paper Stars", "Aurora Vale", source = "soundcloud")

        val youtube = FakeArtistSource("youtube", probeHandler = {
            ArtistCatalogProbeResult.ConfirmedEmpty(ytKey, ytArtist)
        })
        val soundcloud = FakeArtistSource("soundcloud", probeHandler = {
            ArtistCatalogProbeResult.Available(
                key = scKey,
                artist = scArtist,
                trackCount = 12,
                sampleTracks = listOf(
                    ArtistTrackSignature("Midnight Train (Official Audio)", artist = "Aurora Vale"),
                    ArtistTrackSignature("Paper Stars", artist = "Aurora Vale"),
                ),
            )
        })

        val resolver = ArtistBestResultResolver(listOf(youtube, soundcloud))
        val hits = listOf(MusicSearchHit.Catalog(ytArtist), MusicSearchHit.Catalog(scArtist), track1, track2)
        val outcome = resolver.resolve("Aurora Vale", hits, online = true)

        assertEquals(ArtistCatalogVerdict.CONFIRMED_EMPTY, outcome.verdicts[ytKey])
        assertEquals(ArtistCatalogVerdict.AVAILABLE, outcome.verdicts[scKey])
        assertTrue("Existing hit must be reused without duplicating addedHits", outcome.addedHits.isEmpty())
        assertEquals("Must not run extra fallback search when existing hit matched", 0, soundcloud.searchCalls.get())

        val best = SmartSearchRanker("Aurora Vale").bestResult(hits, outcome.verdicts)
        assertEquals(MusicSearchHit.Catalog(scArtist), best)
    }

    @Test fun emptyYouTubeArtistTriggersCrossPlatformSearchAndMatchesAcrossScripts() = runTest {
        val ytKey = CatalogKey("youtube", "UCmiyagiEmpty0000000001")
        val scKey = CatalogKey("soundcloud", "555123")
        val ytArtist = CatalogArtist(ytKey, "Мияги", verified = true)
        val scArtist = CatalogArtist(scKey, "MiyaGi", verified = false)
        val track1 = recordingHit("t1", "Minor", "Мияги", source = "youtube")
        val track2 = recordingHit("t2", "Captain", "Мияги", source = "deezer")

        val youtube = FakeArtistSource("youtube", probeHandler = {
            ArtistCatalogProbeResult.ConfirmedEmpty(ytKey, ytArtist)
        })
        val soundcloud = FakeArtistSource(
            name = "soundcloud",
            probeHandler = {
                ArtistCatalogProbeResult.Available(
                    key = scKey,
                    artist = scArtist,
                    trackCount = 40,
                    sampleTracks = listOf(
                        ArtistTrackSignature("Minor", artist = "MiyaGi"),
                        ArtistTrackSignature("I Got Love", artist = "MiyaGi"),
                    ),
                )
            },
            searchHandler = { listOf(scArtist) },
        )

        val resolver = ArtistBestResultResolver(listOf(youtube, soundcloud))
        val hits = listOf(MusicSearchHit.Catalog(ytArtist), track1, track2)
        val outcome = resolver.resolve("Мияги", hits, online = true)

        assertEquals(ArtistCatalogVerdict.CONFIRMED_EMPTY, outcome.verdicts[ytKey])
        assertEquals(ArtistCatalogVerdict.AVAILABLE, outcome.verdicts[scKey])
        assertEquals(listOf(MusicSearchHit.Catalog(scArtist)), outcome.addedHits)

        val merged = hits + outcome.addedHits
        val best = SmartSearchRanker("Мияги").bestResult(merged, outcome.verdicts)
        assertEquals(MusicSearchHit.Catalog(scArtist), best)
    }

    @Test fun emptySoundCloudArtistFallsBackToYouTubeMusic() = runTest {
        val scKey = CatalogKey("soundcloud", "9001")
        val ytKey = CatalogKey("youtube", "UCrealYouTubeArtist0001")
        val scArtist = CatalogArtist(scKey, "Kino", verified = true)
        val ytArtist = CatalogArtist(ytKey, "Кино", verified = true)
        val track1 = recordingHit("t1", "Группа крови", "Кино", source = "youtube", album = "Группа крови")

        val soundcloud = FakeArtistSource("soundcloud", probeHandler = {
            ArtistCatalogProbeResult.ConfirmedEmpty(scKey, scArtist)
        })
        val youtube = FakeArtistSource(
            name = "youtube",
            probeHandler = {
                ArtistCatalogProbeResult.Available(
                    key = ytKey,
                    artist = ytArtist,
                    trackCount = 30,
                    sampleTracks = listOf(ArtistTrackSignature("Группа крови", album = "Группа крови", artist = "Кино")),
                    sampleReleases = listOf("Группа крови"),
                )
            },
            searchHandler = { listOf(ytArtist) },
        )

        val resolver = ArtistBestResultResolver(listOf(soundcloud, youtube))
        val hits = listOf(MusicSearchHit.Catalog(scArtist), track1)
        val outcome = resolver.resolve("Kino", hits, online = true)

        assertEquals(ArtistCatalogVerdict.CONFIRMED_EMPTY, outcome.verdicts[scKey])
        assertEquals(ArtistCatalogVerdict.AVAILABLE, outcome.verdicts[ytKey])
        val best = SmartSearchRanker("Kino").bestResult(hits + outcome.addedHits, outcome.verdicts)
        assertEquals(MusicSearchHit.Catalog(ytArtist), best)
    }

    @Test fun homonymArtistWithDifferentTracksIsNeverSubstituted() = runTest {
        val ytKey = CatalogKey("youtube", "UCnovaEmpty000000000001")
        val scHomonymKey = CatalogKey("soundcloud", "444")
        val ytNova = CatalogArtist(ytKey, "Nova", verified = true)
        val scHomonymNova = CatalogArtist(scHomonymKey, "Nova", verified = true)
        val realTrack1 = recordingHit("t1", "Solar Flare", "Nova", source = "youtube")
        val realTrack2 = recordingHit("t2", "Eclipse", "Nova", source = "deezer")

        val youtube = FakeArtistSource("youtube", probeHandler = {
            ArtistCatalogProbeResult.ConfirmedEmpty(ytKey, ytNova)
        })
        val soundcloud = FakeArtistSource(
            name = "soundcloud",
            probeHandler = {
                ArtistCatalogProbeResult.Available(
                    key = scHomonymKey,
                    artist = scHomonymNova,
                    trackCount = 15,
                    sampleTracks = listOf(
                        ArtistTrackSignature("Bedroom Beat 01", artist = "Nova"),
                        ArtistTrackSignature("Rain Loop", artist = "Nova"),
                    ),
                )
            },
            searchHandler = { listOf(scHomonymNova) },
        )

        val resolver = ArtistBestResultResolver(listOf(youtube, soundcloud))
        val hits = listOf(MusicSearchHit.Catalog(ytNova), MusicSearchHit.Catalog(scHomonymNova), realTrack1, realTrack2)
        val outcome = resolver.resolve("Nova", hits, online = true)

        assertEquals(ArtistCatalogVerdict.CONFIRMED_EMPTY, outcome.verdicts[ytKey])
        assertEquals(ArtistCatalogVerdict.IDENTITY_MISMATCH, outcome.verdicts[scHomonymKey])
        assertTrue(outcome.addedHits.isEmpty())

        // Neither the empty artist nor the homonym becomes Best Result: falls back to real playable track.
        val best = SmartSearchRanker("Nova").bestResult(hits, outcome.verdicts)
        assertTrue("Expected playable track as best result, got $best", best is MusicSearchHit.Recording)
        assertEquals("Nova", (best as MusicSearchHit.Recording).track.artist)
    }

    @Test fun emptyPrimaryArtistRejectsFallbackHomonymAndFallsBackToTrack() = runTest {
        val ytKey = CatalogKey("youtube", "UCnovaEmpty000000000002")
        val scHomonymKey = CatalogKey("soundcloud", "445")
        val ytNova = CatalogArtist(ytKey, "Nova", verified = true)
        val scHomonymNova = CatalogArtist(scHomonymKey, "Nova", verified = false)
        val realTrack = recordingHit("t1", "Solar Flare", "Nova", source = "youtube")

        val youtube = FakeArtistSource("youtube", probeHandler = {
            ArtistCatalogProbeResult.ConfirmedEmpty(ytKey, ytNova)
        })
        val soundcloud = FakeArtistSource(
            name = "soundcloud",
            probeHandler = {
                ArtistCatalogProbeResult.Available(
                    key = scHomonymKey,
                    artist = scHomonymNova,
                    trackCount = 9,
                    sampleTracks = listOf(ArtistTrackSignature("Completely Unrelated Beat", artist = "Nova")),
                )
            },
            searchHandler = { listOf(scHomonymNova) },
        )

        val resolver = ArtistBestResultResolver(listOf(youtube, soundcloud))
        val hits = listOf(MusicSearchHit.Catalog(ytNova), realTrack)
        val outcome = resolver.resolve("Nova", hits, online = true)

        assertEquals(ArtistCatalogVerdict.CONFIRMED_EMPTY, outcome.verdicts[ytKey])
        assertEquals(ArtistCatalogVerdict.IDENTITY_MISMATCH, outcome.verdicts[scHomonymKey])
        assertTrue("Fallback homonym must not be added to hits", outcome.addedHits.isEmpty())
        assertEquals(realTrack, SmartSearchRanker("Nova").bestResult(hits, outcome.verdicts))
    }

    @Test fun emptyArtistWithNoOtherResultsNeverBecomesBestResult() = runTest {
        val ytKey = CatalogKey("youtube", "UConlyEmpty000000000001")
        val ytArtist = CatalogArtist(ytKey, "Ghost Band", verified = true)

        val youtube = FakeArtistSource("youtube", probeHandler = {
            ArtistCatalogProbeResult.ConfirmedEmpty(ytKey, ytArtist)
        })
        val soundcloud = FakeArtistSource("soundcloud", probeHandler = {
            ArtistCatalogProbeResult.ConfirmedEmpty(it)
        })

        val resolver = ArtistBestResultResolver(listOf(youtube, soundcloud))
        val hits = listOf(MusicSearchHit.Catalog(ytArtist))
        val outcome = resolver.resolve("Ghost Band", hits, online = true)

        assertEquals(ArtistCatalogVerdict.CONFIRMED_EMPTY, outcome.verdicts[ytKey])
        assertNull(SmartSearchRanker("Ghost Band").bestResult(hits, outcome.verdicts))
    }

    @Test fun crossPlatformIdInBioAndReleaseOverlapConfirmSameArtistWithoutRecordings() = runTest {
        val ytKey = CatalogKey("youtube", "UCnAcxgRZ065f_eXK1o85c1w")
        val scKey = CatalogKey("soundcloud", "8822")
        val ytArtist = CatalogArtist(ytKey, "Night Echo", verified = true)
        val scArtist = CatalogArtist(scKey, "Night Echo", verified = false)

        val youtube = FakeArtistSource("youtube", probeHandler = {
            ArtistCatalogProbeResult.ConfirmedEmpty(
                key = ytKey,
                artist = ytArtist,
                sampleReleases = listOf("Afterglow"),
            )
        })
        val soundcloud = FakeArtistSource(
            name = "soundcloud",
            probeHandler = {
                ArtistCatalogProbeResult.Available(
                    key = scKey,
                    artist = scArtist,
                    trackCount = 5,
                    sampleTracks = listOf(ArtistTrackSignature("Afterglow (Official Audio)", artist = "Night Echo")),
                    description = "Official page. YouTube: https://music.youtube.com/channel/UCnAcxgRZ065f_eXK1o85c1w",
                )
            },
            searchHandler = { listOf(scArtist) },
        )

        val resolver = ArtistBestResultResolver(listOf(youtube, soundcloud))
        val hits = listOf(MusicSearchHit.Catalog(ytArtist))
        val outcome = resolver.resolve("Night Echo", hits, online = true)

        assertEquals(ArtistCatalogVerdict.AVAILABLE, outcome.verdicts[scKey])
        assertEquals(MusicSearchHit.Catalog(scArtist), SmartSearchRanker("Night Echo").bestResult(hits + outcome.addedHits, outcome.verdicts))
    }

    @Test fun networkErrorAndTemporaryUnavailabilityAreNotTreatedAsEmptyCatalog() = runTest {
        val ytKey = CatalogKey("youtube", "UCnetErr0000000000000001")
        val ytArtist = CatalogArtist(ytKey, "Aurora Vale", verified = true)

        assertTrue(classifyArtistProbeFailure(ytKey, SourceFailure("HTTP 404", 404)) is ArtistCatalogProbeResult.InvalidPage)
        assertTrue(classifyArtistProbeFailure(ytKey, SourceFailure("HTTP 429", 429)) is ArtistCatalogProbeResult.TemporarilyUnavailable)
        assertTrue(classifyArtistProbeFailure(ytKey, SourceFailure("HTTP 503", 503)) is ArtistCatalogProbeResult.TemporarilyUnavailable)
        assertTrue(classifyArtistProbeFailure(ytKey, SocketTimeoutException("timeout")) is ArtistCatalogProbeResult.NetworkError)
        assertTrue(classifyArtistProbeFailure(ytKey, IOException("offline")) is ArtistCatalogProbeResult.NetworkError)

        val youtube = FakeArtistSource("youtube", probeHandler = {
            ArtistCatalogProbeResult.NetworkError(ytKey, "offline")
        })
        val soundcloud = FakeArtistSource("soundcloud", probeHandler = {
            error("Must not probe SoundCloud on pure network error")
        })

        val resolver = ArtistBestResultResolver(listOf(youtube, soundcloud))
        val hits = listOf(MusicSearchHit.Catalog(ytArtist))
        val outcome = resolver.resolve("Aurora Vale", hits, online = true)

        assertEquals(ArtistCatalogVerdict.UNCERTAIN, outcome.verdicts[ytKey])
        assertEquals(0, soundcloud.probeCalls.get())
        assertEquals(0, soundcloud.searchCalls.get())
        assertEquals(MusicSearchHit.Catalog(ytArtist), SmartSearchRanker("Aurora Vale").bestResult(hits, outcome.verdicts))
    }

    @Test fun nonArtistBestResultSkipsAllArtistProbes() = runTest {
        val ytKey = CatalogKey("youtube", "UCweeknd0000000000000001")
        val exactTrack = recordingHit("bl", "Blinding Lights", "The Weeknd", source = "youtube")
        val artist = artistHit(ytKey.id, "The Weeknd", source = "youtube", verified = true)

        val youtube = FakeArtistSource("youtube", probeHandler = {
            error("Should not probe artist when exact track is Best Result")
        })

        val resolver = ArtistBestResultResolver(listOf(youtube))
        val outcome = resolver.resolve("Blinding Lights", listOf(exactTrack, artist), online = true)

        assertTrue(outcome.isEmpty)
        assertEquals(0, youtube.probeCalls.get())
    }

    @Test fun probeCacheDeduplicatesConcurrentAndRepeatedProbes() = runTest {
        val ytKey = CatalogKey("youtube", "UCcacheTest0000000000001")
        val ytArtist = CatalogArtist(ytKey, "Cached Artist", verified = true)
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)
        val cache = ArtistCatalogProbeCache()

        val jobs = List(5) {
            async {
                cache.getOrProbe(ytKey) {
                    calls.incrementAndGet()
                    gate.await()
                    ArtistCatalogProbeResult.Available(
                        key = ytKey,
                        artist = ytArtist,
                        trackCount = 4,
                        sampleTracks = listOf(ArtistTrackSignature("Hit One", artist = "Cached Artist")),
                    )
                }
            }
        }
        runCurrent()
        gate.complete(Unit)
        val results = jobs.awaitAll()
        assertEquals(1, calls.get())
        assertTrue(results.all { it is ArtistCatalogProbeResult.Available })

        // Repeated call hits TTL cache with zero extra probes.
        val cached = cache.getOrProbe(ytKey) { error("Must hit cache") }
        assertTrue(cached is ArtistCatalogProbeResult.Available)
        assertEquals(1, calls.get())
    }

    @Test fun probeConcurrencyIsBoundedAndSearchControllerReRanksAtomically() = runTest {
        val ytKey = CatalogKey("youtube", "UCemptyBound000000000001")
        val ytArtist = CatalogArtist(ytKey, "Bound Artist", verified = true)
        val scCandidates = (1..6).map { idx ->
            CatalogArtist(CatalogKey("soundcloud", "${100 + idx}"), "Bound Artist")
        }
        val track = recordingHit("t1", "Signature Song", "Bound Artist", source = "youtube")

        val youtube = FakeArtistSource("youtube", probeHandler = {
            ArtistCatalogProbeResult.ConfirmedEmpty(ytKey, ytArtist)
        })
        val soundcloud = FakeArtistSource("soundcloud", probeHandler = { key ->
            delay(50)
            if (key.id == "102") {
                ArtistCatalogProbeResult.Available(
                    key = key,
                    artist = scCandidates[1],
                    trackCount = 8,
                    sampleTracks = listOf(ArtistTrackSignature("Signature Song", artist = "Bound Artist")),
                )
            } else {
                ArtistCatalogProbeResult.ConfirmedEmpty(key)
            }
        })

        val resolver = ArtistBestResultResolver(
            sources = listOf(youtube, soundcloud),
            concurrencyLimit = 2,
        )
        val hits = listOf(MusicSearchHit.Catalog(ytArtist), track) + scCandidates.map { MusicSearchHit.Catalog(it) }
        val outcome = resolver.resolve("Bound Artist", hits, online = true)

        assertTrue("Max concurrent probes must respect semaphore limit 2", soundcloud.maxConcurrentProbes.get() <= 2)
        assertTrue("Must only probe top candidates, not all 6", soundcloud.probeCalls.get() <= 3)
        assertEquals(ArtistCatalogVerdict.AVAILABLE, outcome.verdicts[CatalogKey("soundcloud", "102")])

        // Verify SearchRequestController applies verdicts and keeps excludedBestArtistKeys on cache reuse.
        val controller = SearchRequestController(
            scope = backgroundScope,
            savedState = SavedStateHandle(),
            fetch = { _, _, _ ->
                flow {
                    emit(SearchBatch.Results(listOf(track)))
                    emit(
                        SearchBatch.Results(
                            hits = listOf(MusicSearchHit.Catalog(ytArtist), MusicSearchHit.Catalog(scCandidates[1])),
                            artistVerdicts = outcome.verdicts,
                        ),
                    )
                }
            },
            debounceMs = 0,
            rankingDispatcher = StandardTestDispatcher(testScheduler),
        )
        controller.onActive(true)
        controller.submit("Bound Artist")
        runCurrent()

        assertEquals(MusicSearchHit.Catalog(scCandidates[1]), controller.state.value.hits.first())
        assertTrue(ytKey in controller.state.value.excludedBestArtistKeys)
        assertFalse(controller.state.value.busy)
    }

    @Test fun lateArrivingTracksUpgradeUnconfirmedCandidateWithoutExtraNetworkCalls() = runTest {
        val ytKey = CatalogKey("youtube", "UCemptyEarly000000000001")
        val scKey = CatalogKey("soundcloud", "9988")
        val ytArtist = CatalogArtist(ytKey, "Midnight Echo", verified = true)
        val scArtist = CatalogArtist(scKey, "Midnight Echo", verified = false)
        val track1 = recordingHit("t1", "velvet moon", "Midnight Echo", source = "youtube")
        val track2 = recordingHit("t2", "silver road", "Midnight Echo", source = "soundcloud")

        val youtube = FakeArtistSource("youtube", probeHandler = {
            ArtistCatalogProbeResult.ConfirmedEmpty(ytKey, ytArtist)
        })
        val soundcloud = FakeArtistSource("soundcloud", probeHandler = {
            ArtistCatalogProbeResult.Available(
                key = scKey,
                artist = scArtist,
                trackCount = 10,
                sampleTracks = listOf(
                    ArtistTrackSignature("Velvet Moon", artist = "Midnight Echo"),
                    ArtistTrackSignature("Silver Road", artist = "Midnight Echo"),
                ),
            )
        })

        val resolver = ArtistBestResultResolver(listOf(youtube, soundcloud))
        // Batch 1: only artist hits arrived before tracks -> scArtist cannot be verified yet.
        val initialHits = listOf(MusicSearchHit.Catalog(ytArtist), MusicSearchHit.Catalog(scArtist))
        val firstOutcome = resolver.resolve("Midnight Echo", initialHits, online = true)
        assertEquals(ArtistCatalogVerdict.CONFIRMED_EMPTY, firstOutcome.verdicts[ytKey])
        assertEquals(ArtistCatalogVerdict.UNCONFIRMED_IDENTITY, firstOutcome.verdicts[scKey])
        assertEquals(1, soundcloud.probeCalls.get())

        // Batch 2: tracks arrive -> resolver upgrades UNCONFIRMED_IDENTITY -> AVAILABLE using cache (0 extra probes).
        val allHits = initialHits + listOf(track1, track2)
        val secondOutcome = resolver.resolve(
            query = "Midnight Echo",
            hits = allHits,
            online = true,
            knownVerdicts = firstOutcome.verdicts,
        )
        assertEquals(ArtistCatalogVerdict.AVAILABLE, secondOutcome.verdicts[scKey])
        assertEquals("Upgrade must reuse cached probe without extra network call", 1, soundcloud.probeCalls.get())

        val mergedVerdicts = firstOutcome.verdicts + secondOutcome.verdicts
        assertEquals(MusicSearchHit.Catalog(scArtist), SmartSearchRanker("Midnight Echo").bestResult(allHits, mergedVerdicts))
    }
}
