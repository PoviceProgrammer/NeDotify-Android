package ru.nedotify.app.ui

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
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

    @Test fun fastSourcesPublishBeforeSlowSourcesAndTheirResultsSurviveFailure() = runTest {
        val slow = CompletableDeferred<Unit>()
        val track = recording("first")
        val album = MusicSearchHit.Catalog(CatalogAlbum(CatalogKey("soundcloud", "3"), "First Album"))
        val artist = MusicSearchHit.Catalog(CatalogArtist(CatalogKey("soundcloud", "1"), "First Artist"))
        val controller = SearchRequestController(backgroundScope, SavedStateHandle(), { _, _ ->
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

    @Test fun typingDebouncesAndLateResultsCannotReplaceTheNewQuery() = runTest {
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val controller = SearchRequestController(backgroundScope, SavedStateHandle(), { query, _ ->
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
        val controller = SearchRequestController(backgroundScope, saved, { query, _ ->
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

    @Test fun offlineCancelsRemoteWorkAndComingOnlineUsesTheSameQuery() = runTest {
        val offline = MutableStateFlow(false)
        val calls = mutableListOf<Pair<String, Boolean>>()
        val controller = SearchRequestController(backgroundScope, SavedStateHandle(), { query, local ->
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

    @Test fun failedAndEmptySearchesRemainDistinctAndRetryKeepsTheQuery() = runTest {
        var fail = true
        val controller = SearchRequestController(backgroundScope, SavedStateHandle(), { _, _ ->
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
        val controller = SearchRequestController(backgroundScope, SavedStateHandle(), { query, _ ->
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
}
