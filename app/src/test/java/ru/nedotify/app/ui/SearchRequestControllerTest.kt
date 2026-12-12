package ru.nedotify.app.ui

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.state.SearchRequestController

@OptIn(ExperimentalCoroutinesApi::class)
class SearchRequestControllerTest {
    private fun recording(id: String, title: String = id) =
        MusicSearchHit.Recording(Track(id, title, source = "local", addedAt = 0))

    private fun TestScope.controller(
        savedState: SavedStateHandle,
        fetch: (String, Boolean, Boolean) -> Flow<SearchBatch>,
        offline: Flow<Boolean> = flowOf(false),
        debounceMs: Long = 350,
        libraryChanges: Flow<Unit> = emptyFlow(),
        fetchLocal: (suspend (String, Boolean, Boolean) -> List<MusicSearchHit>)? = null,
        fetchMore: ((String, Boolean, Boolean, List<SearchCursor>) -> Flow<SearchBatch>)? = null,
        fetchLyrics: ((String, Boolean) -> Flow<SearchBatch>)? = null,
        libraryDebounceMs: Long = 0,
    ) = SearchRequestController(backgroundScope, savedState, fetch, offline, debounceMs, libraryChanges,
        rankingDispatcher = StandardTestDispatcher(testScheduler), fetchLocal = fetchLocal, fetchMore = fetchMore,
        fetchLyrics = fetchLyrics, libraryDebounceMs = libraryDebounceMs)

    @Test fun lyricsCategoryCancelsOldQueriesAndKeepsItsOwnCache() = runTest {
        val savedState = SavedStateHandle()
        val late = CompletableDeferred<Unit>()
        val queries = mutableListOf<String>()
        val controller = controller(savedState, { query, _, _ ->
            flowOf(SearchBatch.Results(listOf(recording("metadata", query))))
        }, fetchLyrics = { query, _ ->
            flow {
                queries += query
                if (query == "first line") late.await()
                emit(SearchBatch.Results(listOf(recording("lyrics", query).copy(lyricsMatch = true, lyricsConfidence = 100))))
            }
        })
        controller.onActive(true)
        controller.submit("first line")
        runCurrent()
        controller.setLyricsOnly(true)
        runCurrent()
        controller.submit("second line")
        runCurrent()
        late.complete(Unit)
        runCurrent()
        assertEquals(listOf("first line", "second line"), queries)
        assertEquals("second line", (controller.state.value.hits.single() as MusicSearchHit.Recording).track.title)
        controller.setLyricsOnly(false)
        runCurrent()
        assertFalse((controller.state.value.hits.single() as MusicSearchHit.Recording).lyricsMatch)
        controller.setLyricsOnly(true)
        runCurrent()
        assertEquals(2, queries.size)
        assertTrue(savedState.get<Boolean>("lyricsOnly") == true)
        assertTrue((controller.state.value.hits.single() as MusicSearchHit.Recording).lyricsMatch)
    }

    @Test fun fastSourcesPublishBeforeSlowSourcesAndTheirResultsSurviveFailure() = runTest {
        val slow = CompletableDeferred<Unit>()
        val track = recording("first")
        val album = MusicSearchHit.Catalog(CatalogAlbum(CatalogKey("soundcloud", "3"), "First Album"))
        val artist = MusicSearchHit.Catalog(CatalogArtist(CatalogKey("soundcloud", "1"), "First Artist"))
        val controller = controller(SavedStateHandle(), { _, _, _ ->
            flow {
                emit(SearchBatch.Results(listOf(track)))
                slow.await()
                emit(SearchBatch.Results(listOf(album, artist, track)))
                emit(SearchBatch.Unavailable)
            }
        }, debounceMs = 0)
        controller.onActive(true)
        controller.submit("first")
        runCurrent()
        assertEquals(listOf(track), controller.state.value.hits)
        assertTrue(controller.state.value.busy)
        slow.complete(Unit)
        runCurrent()
        assertEquals(setOf(track, album, artist), controller.state.value.hits.toSet())
        assertEquals(3, controller.state.value.hits.size)
        assertFalse(controller.state.value.busy)
        assertNotNull(controller.state.value.warning)
        assertNull(controller.state.value.error)
    }

    @Test fun anExceptionAfterAResultKeepsRowsAndOffersRetry() = runTest {
        val track = recording("track")
        val controller = controller(SavedStateHandle(), { _, _, _ ->
            flow {
                emit(SearchBatch.Results(listOf(track)))
                throw IllegalStateException("Источник недоступен")
            }
        }, debounceMs = 0)
        controller.onActive(true)
        controller.submit("track")
        runCurrent()
        assertEquals(listOf(track), controller.state.value.hits)
        assertEquals("Источник недоступен", controller.state.value.warning)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.busy)
    }

    @Test fun typingDebouncesAndLateResultsCannotReplaceTheNewQuery() = runTest {
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val controller = controller(SavedStateHandle(), { query, _, _ ->
            flow {
                calls += query
                if (query == "old") withContext(NonCancellable) { release.await() }
                emit(SearchBatch.Results(listOf(recording(query))))
            }
        })
        try {
            controller.onActive(true)
            controller.submit("old")
            runCurrent()
            controller.setQuery("intermediate")
            advanceTimeBy(200)
            controller.setQuery("  new  ")
            advanceTimeBy(349)
            runCurrent()
            assertEquals(listOf("old"), calls)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(listOf("old", "new"), calls)
            release.complete(Unit)
            runCurrent()
            assertEquals(listOf(recording("new")), controller.state.value.hits)
            assertFalse(controller.state.value.busy)
        } finally {
            release.complete(Unit)
        }
    }

    @Test fun completedResultsAreReusedOnBackAndOnlyTheQueryIsPersisted() = runTest {
        val saved = SavedStateHandle(mapOf("query" to " ocean "))
        var calls = 0
        val controller = controller(saved, { query, _, _ ->
            calls++
            flowOf(SearchBatch.Results(listOf(recording(query))))
        }, debounceMs = 0)
        runCurrent()
        assertEquals(0, calls)
        controller.onActive(true)
        runCurrent()
        controller.onActive(false)
        controller.onActive(true)
        runCurrent()
        assertEquals(1, calls)
        assertEquals(listOf(recording("ocean")), controller.state.value.hits)
        assertEquals(setOf("query"), saved.keys())
    }

    @Test fun partialResultsRemainVisibleButAreNotReusedWhenReturningToSearch() = runTest {
        val track = recording("track")
        var first = true
        val controller = controller(SavedStateHandle(), { _, _, _ ->
            flow {
                emit(SearchBatch.Results(listOf(track)))
                if (first) emit(SearchBatch.Unavailable)
            }
        }, debounceMs = 0)
        controller.onActive(true)
        controller.submit("track")
        runCurrent()
        assertEquals(listOf(track), controller.state.value.hits)
        assertNotNull(controller.state.value.warning)
        controller.onActive(false)
        first = false
        controller.onActive(true)
        runCurrent()
        assertEquals(listOf(track), controller.state.value.hits)
        assertNull(controller.state.value.warning)
    }

    @Test fun unverifiedTopRecordingIsNotCachedAsACompletedSearch() = runTest {
        val track = recording("toxic")
        var requests = 0
        val controller = controller(SavedStateHandle(), { _, _, _ ->
            val result = track.copy(temporaryUnverified = ++requests == 1)
            flowOf(SearchBatch.Results(listOf(result)))
        }, debounceMs = 0)
        controller.onActive(true)
        controller.submit("toxic")
        runCurrent()
        assertNull(controller.state.value.warning)
        controller.onActive(false)
        controller.onActive(true)
        runCurrent()
        assertEquals(2, requests)
        assertEquals(listOf(track), controller.state.value.hits)
    }

    @Test fun offlineCancelsRemoteWorkAndComingOnlineUsesTheSameQuery() = runTest {
        val offline = MutableStateFlow(false)
        val calls = mutableListOf<Pair<String, Boolean>>()
        val controller = controller(SavedStateHandle(), { query, local, _ ->
            calls += query to local
            flowOf(SearchBatch.Results(listOf(recording(if (local) "device" else "catalog"))))
        }, offline, debounceMs = 0)
        controller.onActive(true)
        controller.submit("ocean")
        runCurrent()
        offline.value = true
        runCurrent()
        assertEquals(listOf(recording("device")), controller.state.value.hits)
        offline.value = false
        runCurrent()
        assertEquals(listOf(recording("catalog")), controller.state.value.hits)
        assertEquals(listOf("ocean" to false, "ocean" to true), calls)
    }

    @Test fun libraryChangesReplaceAnEmptyCacheAndRemoveDeletedRowsFromActiveResults() = runTest {
        val changes = MutableSharedFlow<Unit>()
        val imported = recording("A")
        var results = emptyList<MusicSearchHit>()
        val remote = recording("R", "Трек").let { it.copy(track = it.track.copy(source = "soundcloud")) }
        var fetches = 0
        val controller = controller(SavedStateHandle(), { _, _, _ ->
            fetches++
            flowOf(SearchBatch.Results(listOf(remote)), SearchBatch.Results(results, local = true))
        }, debounceMs = 0, libraryChanges = changes, fetchLocal = { _, _, _ -> results })
        controller.onActive(true)
        controller.submit("track")
        runCurrent()
        assertEquals(listOf(remote), controller.state.value.hits)

        controller.onActive(false)
        results = listOf(imported)
        changes.emit(Unit)
        controller.onActive(true)
        runCurrent()
        assertEquals(setOf(imported, remote), controller.state.value.hits.toSet())

        results = emptyList()
        changes.emit(Unit)
        runCurrent()
        assertEquals(listOf(remote), controller.state.value.hits)
        assertFalse(controller.state.value.busy)
        assertEquals(2, fetches)
    }

    @Test fun libraryChangesBurstIsDebouncedIntoOneLocalRefresh() = runTest {
        val changes = MutableSharedFlow<Unit>()
        val imported = recording("imported")
        var fetches = 0
        var results = emptyList<MusicSearchHit>()
        val controller = controller(SavedStateHandle(), { _, _, _ ->
            flowOf(SearchBatch.Results(listOf(recording("remote"))))
        }, debounceMs = 0, libraryChanges = changes, libraryDebounceMs = 400,
            fetchLocal = { _, _, _ -> fetches++; results })
        controller.onActive(true)
        controller.submit("track")
        runCurrent()
        assertEquals(0, fetches)

        results = listOf(imported)
        changes.emit(Unit)
        advanceTimeBy(100)
        changes.emit(Unit)
        advanceTimeBy(100)
        changes.emit(Unit)
        advanceTimeBy(399)
        runCurrent()
        assertEquals("burst must not refresh before the quiet window ends", 0, fetches)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, fetches)
        assertTrue(controller.state.value.hits.contains(imported))
    }

    @Test fun sectionPaginationKeepsOtherResultsAndConsumesProviderCursors() = runTest {
        val first = recording("one")
        val next = recording("two")
        val cursor = SearchCursor("youtube", "track", null, "continue")
        val requests = mutableListOf<List<SearchCursor>>()
        val controller = controller(SavedStateHandle(), { _, _, _ ->
            flowOf(SearchBatch.Results(listOf(first)), SearchBatch.Continuation(null, cursor))
        }, debounceMs = 0, fetchMore = { _, _, _, cursors ->
            requests += cursors
            flowOf(SearchBatch.Results(listOf(next)), SearchBatch.Continuation(cursor, null))
        })
        controller.onActive(true)
        controller.submit("track")
        runCurrent()
        assertEquals(setOf(SearchSection.TRACKS), controller.state.value.moreSections)
        controller.loadMore(SearchSection.ARTISTS)
        controller.loadMore(SearchSection.TRACKS)
        runCurrent()
        assertEquals(listOf(listOf(cursor)), requests)
        assertEquals(setOf(first, next), controller.state.value.hits.toSet())
        assertTrue(controller.state.value.moreSections.isEmpty())
    }

    @Test fun refiningAQueryKeepsPreviousHitsUntilTheFirstBatchOfTheNewSession() = runTest {
        val releaseSecond = CompletableDeferred<Unit>()
        val controller = controller(SavedStateHandle(), { query, _, _ ->
            flow {
                if (query != "ocean") releaseSecond.await()
                emit(SearchBatch.Results(listOf(recording(query))))
            }
        })
        controller.onActive(true)
        controller.submit("ocean")
        runCurrent()
        assertEquals(listOf(recording("ocean")), controller.state.value.hits)
        assertFalse(controller.state.value.busy)

        controller.setQuery("ocean waves")
        runCurrent()
        // Before the debounce elapses no empty busy state is published.
        assertEquals(listOf(recording("ocean")), controller.state.value.hits)
        assertFalse(controller.state.value.busy)

        advanceTimeBy(350)
        runCurrent()
        // Debounce elapsed and the fetch is in flight, but its first batch has not
        // arrived yet: the previous rows are still shown (now as busy).
        assertEquals(listOf(recording("ocean")), controller.state.value.hits)
        assertTrue(controller.state.value.busy)

        releaseSecond.complete(Unit)
        runCurrent()
        assertEquals(listOf(recording("ocean waves")), controller.state.value.hits)
        assertFalse(controller.state.value.busy)
    }

    @Test fun failedAndEmptySearchesRemainDistinctAndRetryKeepsTheQuery() = runTest {
        var fail = true
        val controller = controller(SavedStateHandle(), { _, _, _ ->
            flowOf(if (fail) SearchBatch.Unavailable else SearchBatch.Results(emptyList()))
        }, debounceMs = 0)
        controller.onActive(true)
        controller.submit("unknown")
        runCurrent()
        assertNotNull(controller.state.value.error)
        fail = false
        controller.retry()
        runCurrent()
        assertNull(controller.state.value.error)
        assertTrue(controller.state.value.hits.isEmpty())
        assertFalse(controller.state.value.busy)
        assertEquals("unknown", controller.query.value)
    }

    @Test fun clearingTheQueryClearsResultsWithoutSendingAnEmptyRequest() = runTest {
        var calls = 0
        val controller = controller(SavedStateHandle(), { query, _, _ ->
            calls++
            flowOf(SearchBatch.Results(listOf(recording(query))))
        }, debounceMs = 0)
        controller.onActive(true)
        controller.submit("Ocean")
        runCurrent()
        controller.setQuery("")
        runCurrent()
        assertEquals(1, calls)
        assertEquals(SearchState(), controller.state.value)
    }

    @Test fun submittingTheSameQuerySkipsTheRemainingDebounceWithoutDuplicatingTheRequest() = runTest {
        val calls = mutableListOf<String>()
        val controller = controller(SavedStateHandle(), { query, _, _ ->
            calls += query
            flowOf(SearchBatch.Results(listOf(recording(query))))
        })
        controller.onActive(true)
        controller.setQuery("Miyagi")
        advanceTimeBy(100)
        assertTrue(calls.isEmpty())

        controller.submit("Miyagi")
        runCurrent()
        assertEquals(listOf("Miyagi"), calls)
        assertFalse(controller.state.value.busy)
        advanceTimeBy(350)
        runCurrent()
        assertEquals(listOf("Miyagi"), calls)
    }

    @Test fun originalSearchPreservesInputAndUsesASeparateCacheKey() = runTest {
        val raw = "  may the daylight\nfind us again  "
        val matched = recording("song", "Daylight").copy(lyricsMatch = true)
        val rawRows = listOf(recording("other"))
        val calls = mutableListOf<Pair<String, Boolean>>()
        val controller = controller(SavedStateHandle(), { query, _, originalOnly ->
            calls += query to originalOnly
            if (originalOnly) flowOf(SearchBatch.Results(rawRows))
            else flowOf(SearchBatch.Results(listOf(matched), suggestedQuery = "Daylight"))
        }, debounceMs = 0)
        controller.onActive(true)
        controller.submit(raw)
        runCurrent()
        assertEquals("Daylight", controller.state.value.suggestedQuery)
        assertEquals(listOf(matched), controller.state.value.hits)
        assertEquals(raw, controller.query.value)

        controller.searchOriginal()
        runCurrent()
        assertEquals(rawRows, controller.state.value.hits)
        assertNull(controller.state.value.suggestedQuery)
        assertEquals(raw, controller.query.value)
        controller.onActive(false)
        controller.onActive(true)
        runCurrent()
        assertEquals(listOf(raw.trim() to false, raw.trim() to true), calls)

        controller.submit("another")
        runCurrent()
        assertEquals("another" to false, calls.last())
    }
}
