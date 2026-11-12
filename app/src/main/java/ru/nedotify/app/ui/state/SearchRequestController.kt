package ru.nedotify.app.ui.state

import androidx.collection.LruCache
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import ru.nedotify.app.data.MusicSearchHit
import ru.nedotify.app.data.SearchBatch
import ru.nedotify.app.data.rankMusicSearch
import ru.nedotify.app.ui.SearchState

/** Keeps the query and completed results across navigation within the search stack. */
internal class SearchRequestController(
    private val scope: CoroutineScope,
    private val savedState: SavedStateHandle,
    private val fetch: (String, Boolean) -> Flow<SearchBatch>,
    offline: Flow<Boolean> = flowOf(false),
    private val debounceMs: Long = 350,
) {
    val query = savedState.getStateFlow("query", "")
    private val output = MutableStateFlow(SearchState())
    val state = output.asStateFlow()

    private data class Request(val query: String, val offline: Boolean)
    private val completed = LruCache<Request, SearchState>(6)
    private var active = false
    private var offlineNow = false
    private var generation = 0L
    private var pending: Job? = null
    private var inFlight: Request? = null

    init {
        scope.launch {
            offline.distinctUntilChanged().collect { value ->
                if (offlineNow != value) {
                    offlineNow = value
                    request()
                }
            }
        }
    }

    fun onActive(value: Boolean) {
        if (active == value) return
        active = value
        if (value) request() else {
            cancel()
            output.value = output.value.copy(busy = false)
        }
    }

    fun setQuery(value: String) {
        val clean = value.take(200)
        if (query.value == clean) return
        savedState["query"] = clean
        request()
    }

    fun submit(value: String) {
        savedState["query"] = value.take(200)
        request(immediate = true)
    }

    fun retry() = request(immediate = true, retry = true)

    private fun cancel() {
        generation++
        pending?.cancel()
        pending = null
        inFlight = null
    }

    private fun request(immediate: Boolean = false, retry: Boolean = false) {
        if (!active) return
        val key = Request(query.value.trim(), offlineNow)
        if (key == inFlight && !retry) return
        cancel()
        if (key.query.isEmpty()) {
            output.value = SearchState()
            return
        }
        if (retry) completed.remove(key)
        completed[key]?.let { output.value = it; return }

        val token = generation
        inFlight = key
        output.value = SearchState(busy = true)
        pending = scope.launch {
            if (!immediate) delay(debounceMs)
            val hits = mutableListOf<MusicSearchHit>()
            var unavailable = false
            try {
                fetch(key.query, key.offline).collect { batch ->
                    ensureActive()
                    if (token == generation) when (batch) {
                        is SearchBatch.Results -> if (batch.hits.isNotEmpty()) {
                            hits += batch.hits
                            output.value = SearchState(busy = true, hits = rankMusicSearch(key.query, hits))
                        }
                        SearchBatch.Unavailable -> unavailable = true
                    }
                }
                ensureActive()
                if (token == generation) {
                    val rows = output.value.hits
                    val result = when {
                        unavailable && rows.isEmpty() -> SearchState(error = "Источники ответили не полностью. Проверьте подключение и повторите поиск.")
                        unavailable -> SearchState(hits = rows, warning = "Показаны доступные результаты. Некоторые источники не ответили.")
                        else -> SearchState(hits = rows)
                    }
                    if (result.error == null) completed.put(key, result)
                    output.value = result
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                if (token == generation) output.value = SearchState(error = error.message ?: "Ошибка поиска")
            } finally {
                if (token == generation) inFlight = null
            }
        }
    }
}
