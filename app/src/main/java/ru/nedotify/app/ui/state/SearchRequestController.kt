package ru.nedotify.app.ui.state

import androidx.collection.LruCache
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import ru.nedotify.app.data.MusicSearchHit
import ru.nedotify.app.data.SearchBatch
import ru.nedotify.app.data.SmartSearchRanker
import ru.nedotify.app.ui.SearchState

/** Keeps the query and completed results across navigation within the search stack. */
internal class SearchRequestController(
    private val scope: CoroutineScope,
    private val savedState: SavedStateHandle,
    private val fetch: (String, Boolean, Boolean) -> Flow<SearchBatch>,
    offline: Flow<Boolean> = flowOf(false),
    private val debounceMs: Long = 350,
    libraryChanges: Flow<Unit> = emptyFlow(),
    private val rankingDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val query = savedState.getStateFlow("query", "")
    private val output = MutableStateFlow(SearchState())
    val state = output.asStateFlow()

    private data class Request(val query: String, val offline: Boolean, val originalOnly: Boolean)
    private data class Cached(val state: SearchState, val storedAt: Long = System.nanoTime())
    private val completed = LruCache<Request, Cached>(6)
    private var active = false
    private var offlineNow = false
    private var generation = 0L
    private var pending: Job? = null
    private var inFlight: Request? = null
    private var waitingForDebounce = false
    private var originalOnly = false

    init {
        scope.launch {
            offline.distinctUntilChanged().collect { value ->
                if (offlineNow != value) {
                    offlineNow = value
                    request()
                }
            }
        }
        scope.launch {
            libraryChanges.collect {
                completed.evictAll()
                request(retry = true)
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
        updateQuery(clean)
        request()
    }

    fun submit(value: String) {
        updateQuery(value.take(200))
        request(immediate = true)
    }

    fun searchOriginal() {
        if (output.value.suggestedQuery == null) return
        originalOnly = true
        request(immediate = true)
    }

    fun retry() = request(immediate = true, retry = true)

    private fun updateQuery(clean: String) {
        if (clean.trim() != query.value.trim()) originalOnly = false
        savedState["query"] = clean
    }

    private fun cancel() {
        generation++
        pending?.cancel()
        pending = null
        inFlight = null
        waitingForDebounce = false
    }

    private fun request(immediate: Boolean = false, retry: Boolean = false) {
        if (!active) return
        val key = Request(query.value.trim(), offlineNow, originalOnly)
        if (key == inFlight && !retry && !(immediate && waitingForDebounce)) return
        cancel()
        if (key.query.isEmpty()) {
            output.value = SearchState()
            return
        }
        if (retry) completed.remove(key)
        completed[key]?.takeIf { System.nanoTime() - it.storedAt < 120_000_000_000 }
            ?.let { output.value = it.state; return }

        val token = generation
        inFlight = key
        waitingForDebounce = !immediate
        output.value = SearchState(busy = true)
        pending = scope.launch {
            if (!immediate) delay(debounceMs)
            waitingForDebounce = false
            val hits = mutableListOf<MusicSearchHit>()
            val ranker by lazy { SmartSearchRanker(key.query) }
            var unavailable = false
            try {
                fetch(key.query, key.offline, key.originalOnly).collect { batch ->
                    ensureActive()
                    if (token != generation) return@collect
                    when (batch) {
                        is SearchBatch.Results -> {
                            hits += batch.hits
                            val rows = if (batch.hits.isEmpty()) output.value.hits
                                else withContext(rankingDispatcher) { ranker.rank(hits) }
                            if (token == generation) {
                                val suggestion = if (key.originalOnly) null else batch.suggestedQuery
                                    ?: output.value.suggestedQuery
                                output.value = SearchState(busy = true, hits = rows, suggestedQuery = suggestion)
                            }
                        }
                        SearchBatch.Unavailable -> unavailable = true
                    }
                }
                ensureActive()
                if (token == generation) {
                    val current = output.value.copy(busy = false)
                    val result = when {
                        unavailable && current.hits.isEmpty() -> current.copy(error = "Некоторые источники не ответили или не подтвердили доступность треков. Повторите поиск.")
                        unavailable -> current.copy(warning = "Некоторые источники не ответили или не подтвердили доступность треков.")
                        else -> current
                    }
                    if (!unavailable) completed.put(key, Cached(result))
                    output.value = result
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                if (token == generation) {
                    val message = error.message ?: "Ошибка поиска"
                    val current = output.value.copy(busy = false)
                    output.value = if (current.hits.isEmpty()) current.copy(error = message)
                        else current.copy(warning = message)
                }
            } finally {
                if (token == generation) inFlight = null
            }
        }
    }
}
