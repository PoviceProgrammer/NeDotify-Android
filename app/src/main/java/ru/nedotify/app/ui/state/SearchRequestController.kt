package ru.nedotify.app.ui.state

import androidx.collection.LruCache
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.time.Duration.Companion.milliseconds
import ru.nedotify.app.data.ArtistCatalogVerdict
import ru.nedotify.app.data.CatalogKey
import ru.nedotify.app.data.MusicSearchHit
import ru.nedotify.app.data.SearchBatch
import ru.nedotify.app.data.SearchCursor
import ru.nedotify.app.data.SearchSection
import ru.nedotify.app.data.SmartSearchRanker
import ru.nedotify.app.data.mergeArtistVerdicts
import ru.nedotify.app.data.searchSection
import ru.nedotify.app.data.searchIdentity
import ru.nedotify.app.data.mergeSearchHit
import ru.nedotify.app.data.SearchAvailability
import ru.nedotify.app.data.SearchSourcePolicy
import ru.nedotify.app.ui.SearchState

/** Keeps the query and completed results across navigation within the search stack. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
internal class SearchRequestController(
    private val scope: CoroutineScope,
    private val savedState: SavedStateHandle,
    private val fetch: (String, Boolean, Boolean) -> Flow<SearchBatch>,
    offline: Flow<Boolean> = flowOf(false),
    private val debounceMs: Long = 350,
    libraryChanges: Flow<Unit> = emptyFlow(),
    private val rankingDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val fetchMore: ((String, Boolean, Boolean, List<SearchCursor>) -> Flow<SearchBatch>)? = null,
    private val fetchLocal: (suspend (String, Boolean, Boolean) -> List<MusicSearchHit>)? = null,
    private val fetchLyrics: ((String, Boolean) -> Flow<SearchBatch>)? = null,
    private val libraryDebounceMs: Long = 400,
    private val providerChanges: Flow<Unit> = emptyFlow(),
) {
    val query = savedState.getStateFlow("query", "")
    val lyricsOnly = if (fetchLyrics == null) MutableStateFlow(false).asStateFlow()
        else savedState.getStateFlow("lyricsOnly", false)
    private val output = MutableStateFlow(SearchState())
    val state = output.asStateFlow()

    private data class Request(val query: String, val offline: Boolean, val originalOnly: Boolean, val lyricsOnly: Boolean)
    private data class Cached(val session: Session, val storedAt: Long = System.nanoTime())
    private class Session(val request: Request) {
        val ranker by lazy { SmartSearchRanker(request.query) }
        val remote = mutableListOf<MusicSearchHit>()
        var local = emptyList<MusicSearchHit>()
        val artistVerdicts = mutableMapOf<CatalogKey, ArtistCatalogVerdict>()
        var state = SearchState()
        val cursors = linkedSetOf<SearchCursor>()
        val consumed = mutableSetOf<SearchCursor>()
        var localVersion = 0L
        var remoteFailed = false
        var ranked = emptyList<MusicSearchHit>()
    }
    private val completed = LruCache<Request, Cached>(12)
    private var active = false
    private var offlineNow = false
    private var generation = 0L
    private var pending: Job? = null
    private var inFlight: Request? = null
    private var waitingForDebounce = false
    private var originalOnly = false
    private var session: Session? = null
    private var localRefresh: Job? = null

    init {
        scope.launch {
            providerChanges.collect {
                completed.evictAll()
                if (active) request(immediate = true, retry = true)
            }
        }
        scope.launch {
            offline.distinctUntilChanged().collect { value ->
                if (offlineNow != value) {
                    offlineNow = value
                    request()
                }
            }
        }
        scope.launch {
            // Listening-history and library writes can burst; coalesce them so a
            // burst triggers one local refresh instead of a full search per write.
            libraryChanges.debounce(libraryDebounceMs.milliseconds).collect {
                completed.evictAll()
                val current = session ?: return@collect
                if (!active) return@collect
                if (current.request.lyricsOnly) {
                    if (current.request.offline) request(immediate = true, retry = true)
                    return@collect
                }
                val reload = fetchLocal ?: return@collect
                localRefresh?.cancel()
                localRefresh = scope.launch {
                    try {
                        val hits = reload(current.request.query, current.request.originalOnly, current.request.offline)
                        ensureActive()
                        if (session !== current) return@launch
                        current.localVersion++
                        current.local = hits
                        current.cursors.removeAll { it.provider == "local" }
                        current.consumed.removeAll { it.provider == "local" }
                        if (hits.filterIsInstance<MusicSearchHit.Recording>().size >= 24)
                            current.cursors.add(SearchCursor("local", current.request.query, null, "24"))
                        publishRows(current)
                        if (!current.state.busy) cache(current)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (session === current) update(current, current.state.copy(warning = "Не удалось обновить результаты библиотеки."))
                    }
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
        updateQuery(clean)
        request()
    }

    fun submit(value: String) {
        updateQuery(value.take(200))
        request(immediate = true)
    }

    fun setLyricsOnly(value: Boolean) {
        if (value == lyricsOnly.value || fetchLyrics == null) return
        originalOnly = false
        savedState["lyricsOnly"] = value
        request(immediate = true)
    }

    fun searchOriginal() {
        if (output.value.suggestedQuery == null) return
        originalOnly = true
        request(immediate = true)
    }

    fun retry() = request(immediate = true, retry = true)

    fun loadMore(section: SearchSection) {
        val current = session ?: return
        val loader = fetchMore ?: return
        if (!active || current.state.busy) return
        val cursors = current.cursors.filter { it.kind.searchSection() == section }
        if (cursors.isEmpty()) return
        val key = current.request
        update(current, current.state.copy(busy = true, error = null))
        pending = scope.launch { collect(current, loader(key.query, key.offline, key.originalOnly, cursors), append = true) }
    }

    private fun updateQuery(clean: String) {
        if (clean.trim() != query.value.trim()) originalOnly = false
        savedState["query"] = clean
    }

    private fun cancel() {
        generation++
        pending?.cancel()
        localRefresh?.cancel()
        pending = null
        inFlight = null
        waitingForDebounce = false
    }

    private fun request(immediate: Boolean = false, retry: Boolean = false) {
        if (!active) return
        val key = Request(query.value.trim(), offlineNow, originalOnly, lyricsOnly.value && fetchLyrics != null)
        if (key == inFlight && !retry && !(immediate && waitingForDebounce)) return
        cancel()
        if (key.query.isEmpty()) {
            session = null
            output.value = SearchState()
            return
        }
        if (retry) completed.remove(key)
        completed[key]?.takeIf { System.nanoTime() - it.storedAt < 120_000_000_000 }
            ?.let { session = it.session; update(it.session, it.session.state.copy(busy = false)); return }

        inFlight = key
        waitingForDebounce = !immediate
        val current = Session(key)
        session = current
        // Do not publish an empty busy state before the debounce elapses (or, for an
        // immediate request, before the fetch starts): the previous session's rows
        // stay on screen until this session's first batch replaces them. The busy
        // state published after the debounce carries those rows along.
        current.state = SearchState(busy = true, hits = output.value.hits)
        pending = scope.launch {
            if (!immediate) delay(debounceMs)
            waitingForDebounce = false
            if (session === current) update(current, current.state)
            val batches = if (key.lyricsOnly) checkNotNull(fetchLyrics)(key.query, key.offline)
                else fetch(key.query, key.offline, key.originalOnly)
            collect(current, batches)
        }
    }

    private suspend fun collect(current: Session, batches: Flow<SearchBatch>, append: Boolean = false) {
        val token = generation
        val localVersion = current.localVersion
        var unavailable = false
        try {
            batches.collect { batch ->
                currentCoroutineContext().ensureActive()
                if (token != generation) return@collect
                when (batch) {
                    is SearchBatch.Results -> {
                        val verdictsChanged = if (batch.artistVerdicts.isNotEmpty()) {
                            mergeArtistVerdicts(current.artistVerdicts, batch.artistVerdicts)
                        } else false
                        val hitsChanged = if (batch.local) {
                            if (localVersion == current.localVersion) {
                                val hadLocal = current.local.isNotEmpty()
                                current.local = if (append || batch.localAppend || current.local.isNotEmpty())
                                    (current.local + batch.hits).groupBy { it.searchIdentity() }.values.map { same ->
                                        same.reduce { prior, fresh -> mergeSearchHit(prior, fresh) }
                                    }
                                else batch.hits
                                batch.hits.isNotEmpty() || hadLocal
                            } else false
                        } else {
                            current.remote.removeAll { it.searchIdentity() in batch.removed }
                            for (hit in batch.hits) {
                                val index = current.remote.indexOfFirst { it.searchIdentity() == hit.searchIdentity() }
                                if (index >= 0) current.remote[index] = mergeSearchHit(current.remote[index], hit) else current.remote.add(hit)
                            }
                            batch.hits.isNotEmpty() || batch.removed.isNotEmpty()
                        }
                        if (!current.request.originalOnly && batch.suggestedQuery != null) {
                            update(current, current.state.copy(suggestedQuery = batch.suggestedQuery))
                        }
                        if (hitsChanged || verdictsChanged) publishRows(current)
                    }
                    is SearchBatch.Continuation -> {
                        batch.previous?.let { current.cursors.remove(it); current.consumed.add(it) }
                        batch.next?.takeIf { it !in current.consumed }?.let(current.cursors::add)
                        update(current, current.state)
                    }
                    SearchBatch.Unavailable -> unavailable = true
                }
            }
            currentCoroutineContext().ensureActive()
            if (token == generation) {
                val settled = current.state.copy(busy = false,
                    hits = if (current.local.isEmpty() && current.remote.isEmpty()) emptyList() else current.ranked)
                val result = when {
                    unavailable && settled.hits.isEmpty() && !append -> settled.copy(error = "Некоторые источники не ответили. Повторите поиск.")
                    unavailable && append -> settled.copy(warning = "Не все источники загрузили следующую страницу.")
                    unavailable -> settled.copy(warning = "Некоторые источники не ответили.")
                    append && !current.remoteFailed -> settled.copy(warning = null)
                    else -> settled
                }
                if (!append) current.remoteFailed = unavailable
                update(current, result)
                cache(current)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (token == generation) {
                val message = error.message ?: "Ошибка поиска"
                // Carried-over rows from the previous query are not this session's
                // results: a failure before its first batch clears them as an error.
                val settled = current.state.copy(busy = false,
                    hits = if (!append && current.local.isEmpty() && current.remote.isEmpty()) emptyList()
                        else current.state.hits)
                current.remoteFailed = true
                update(current, if (settled.hits.isEmpty() && !append) settled.copy(error = message)
                    else settled.copy(warning = message))
            }
        } finally {
            if (token == generation) inFlight = null
        }
    }

    private var rankingVersion = 0L

    private suspend fun publishRows(current: Session) {
        val version = ++rankingVersion
        val source = current.remote + current.local
        val verdicts = current.artistVerdicts.toMap()
        val excludedArtists = verdicts.filterValues { it.excludesBestResult }.keys
        val rows = withContext(rankingDispatcher) {
            current.ranker.rank(source, lyricsOnly = current.request.lyricsOnly, artistVerdicts = verdicts)
        }
        currentCoroutineContext().ensureActive()
        if (session === current && version == rankingVersion) {
            val previous = current.ranked
            current.ranked = rows
            val stable = if (current.state.busy && !current.request.lyricsOnly && previous.isNotEmpty()) {
                stabilizeSearchRows(current.ranker, current.state.hits, rows)
            } else rows
            update(
                current,
                current.state.copy(
                    hits = stable,
                    error = current.state.error.takeIf { rows.isEmpty() },
                    excludedBestArtistKeys = excludedArtists,
                    artistVerdicts = verdicts,
                ),
            )
        }
    }

    private fun update(current: Session, state: SearchState) {
        current.state = state.copy(moreSections = current.cursors.mapTo(linkedSetOf()) { it.kind.searchSection() })
        output.value = current.state
    }

    private fun cache(current: Session) {
        if (!current.remoteFailed && current.state.error == null && current.state.warning == null &&
            current.state.hits.none { (it as? MusicSearchHit.Recording)?.let { row -> row.temporaryUnverified || row.availability in setOf(SearchAvailability.LOCAL_VERIFIED, SearchAvailability.STREAM_VERIFIED) || SearchSourcePolicy.localOnly(row.track.source) } == true }) {
            completed.put(current.request, Cached(current))
        } else completed.remove(current.request)
    }
}

private fun stabilizeSearchRows(
    ranker: SmartSearchRanker, previous: List<MusicSearchHit>, ranked: List<MusicSearchHit>,
): List<MusicSearchHit> {
    val result = ranked.toMutableList()
    for (index in 0 until minOf(3, previous.size, result.size)) {
        val old = previous[index]
        val position = result.indexOfFirst { it.searchIdentity() == old.searchIdentity() }
        if (position <= index) continue
        val candidate = result[position]
        val leader = result[index]
        val candidateTrack = candidate as? MusicSearchHit.Recording
        val leaderTrack = leader as? MusicSearchHit.Recording
        if (candidateTrack?.availability == SearchAvailability.UNAVAILABLE) continue
        if (leaderTrack?.availability == SearchAvailability.STREAM_VERIFIED &&
            candidateTrack?.availability != SearchAvailability.STREAM_VERIFIED) continue
        val difference = ranker.score(leader) - ranker.score(candidate)
        if (difference in 0..24 && (ranker.score(leader) < 1000 || difference == 0) && leader.section == candidate.section) {
            result.removeAt(position)
            result.add(index, candidate)
        }
    }
    return result
}