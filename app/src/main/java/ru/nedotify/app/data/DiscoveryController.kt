package ru.nedotify.app.data

import androidx.sqlite.db.SimpleSQLiteQuery
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class RecommendationBasis(val title: String) {
    LISTENING("Для тебя"), CHOSEN_ARTISTS("Для тебя"), CHART("Популярное"), LIBRARY("Из вашей коллекции")
}

data class DiscoveryState(
    val tracks: List<Track> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val description: String = "",
    val dailyMixes: List<DailyMix> = emptyList(),
    val basis: RecommendationBasis = RecommendationBasis.LISTENING,
    val forYouCollections: List<HomeCollection> = emptyList(),
    val discoveries: List<HomeDiscoveryItem> = emptyList(),
    val newReleases: List<HomeReleaseItem> = emptyList(),
    val isColdStart: Boolean = false,
    val hasPersonalizationData: Boolean = false,
    val backgroundRefreshing: Boolean = false,
) {
    val title: String get() = basis.title
}

data class SmartTrackState(
    val playlistId: String? = null,
    val tracks: List<Track> = emptyList(),
    val loading: Boolean = false,
)

internal data class TimedDiscoveryCandidates(val tracks: List<DiscoveryCandidate>, val evaluatedAt: Long)

/** Conflate invalidations before the expensive Room aggregation, retaining an immediate first result. */
internal fun <T> limitedDiscoveryRefresh(changes: Flow<Int>, intervalMs: Long = 30_000, fetch: suspend () -> T): Flow<T> = flow {
    changes.conflate().collect {
        emit(fetch())
        delay(intervalMs)
    }
}

/** Owned by the controller, so a network request is cancelled even while Home is not composed. */
internal class RecommendationLoader(
    private val scope: CoroutineScope,
    offline: Flow<*>,
    private val fetch: suspend () -> DiscoveryState,
    private val output: MutableStateFlow<DiscoveryState>,
    private val cached: suspend () -> DiscoveryState? = { null },
    private val today: () -> java.time.LocalDate = java.time.LocalDate::now,
) {
    private var requested = false
    private var load: Job? = null
    private var requestedDay: java.time.LocalDate? = null

    init {
        scope.launch {
            offline.distinctUntilChanged().drop(1).collect { if (requested) request(force = true) }
        }
    }

    fun request(force: Boolean = false) {
        val day = today()
        if (requested && !force && requestedDay == day && (load?.isActive == true || output.value.error == null)) return
        requested = true
        requestedDay = day
        load?.cancel()
        load = scope.launch {
            val alreadyLoaded = output.value.tracks.isNotEmpty() || output.value.forYouCollections.isNotEmpty()
            output.value = output.value.copy(
                loading = true,
                error = null,
                backgroundRefreshing = alreadyLoaded,
            )
            try {
                if (!alreadyLoaded) {
                    cached()?.let {
                        output.value = it.copy(loading = true, backgroundRefreshing = true)
                    }
                }
                val next = fetch()
                currentCoroutineContext().ensureActive()
                output.value = next.copy(loading = false, backgroundRefreshing = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                output.value = output.value.copy(
                    loading = false,
                    backgroundRefreshing = false,
                    error = error.message ?: "Не удалось составить подборку",
                )
            }
        }
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun observeSmartPlaylistTracks(
    playlists: Flow<SmartPlaylist?>,
    candidates: (Long) -> Flow<TimedDiscoveryCandidates>,
    clock: Flow<Long>,
    onError: (String) -> Unit,
): Flow<List<Track>> =
    playlists.distinctUntilChanged().flatMapLatest { playlist ->
        if (playlist == null) flowOf(emptyList()) else {
            // Keep observing this row after a damaged rule: a later edit repairs it in place.
            val rules = try { SmartRules.decode(playlist.rulesJson) }
            catch (error: SourceFailure) { onError(error.message ?: "Повреждены правила плейлиста"); null }
            if (rules == null) flowOf(emptyList()) else {
                val times = if (rules.addedWithinDays != null || rules.notPlayedDays != null) clock else clock.take(1)
                times.flatMapLatest { now ->
                    candidates(now).map { snapshot -> SmartPlaylistEngine.select(snapshot.tracks, rules, snapshot.evaluatedAt) }
                }.onStart { emit(emptyList()) }
            }
        }
    }

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun observeSmartPlaylistState(
    id: String,
    playlists: Flow<SmartPlaylist?>,
    clock: Flow<Long>,
    offline: Flow<Boolean>,
    refreshNonce: Flow<Int>,
    changes: () -> Flow<Int>,
    evaluate: suspend (SmartRules, Long, Int) -> List<Track>,
    onError: (String) -> Unit,
    cachedState: (String) -> SmartTrackState? = { null },
): Flow<SmartTrackState> =
    combine(
        playlists.distinctUntilChanged(),
        offline.distinctUntilChanged(),
        refreshNonce,
    ) { playlist, isOffline, nonce -> Triple(playlist, isOffline, nonce) }
        .flatMapLatest { (playlist, _, nonce) ->
            if (playlist == null) {
                flowOf(SmartTrackState(id, emptyList(), loading = false))
            } else {
                val rules = try { SmartRules.decode(playlist.rulesJson) }
                catch (error: SourceFailure) {
                    onError(error.message ?: "Повреждены правила плейлиста")
                    null
                }
                if (rules == null) {
                    flowOf(SmartTrackState(id, emptyList(), loading = false))
                } else {
                    val times = if (rules.addedWithinDays != null || rules.notPlayedDays != null) clock else clock.take(1)
                    times.flatMapLatest { now ->
                        limitedDiscoveryRefresh(changes(), intervalMs = 350) {
                            val evaluatedAt = maxOf(now, System.currentTimeMillis())
                            evaluate(rules, evaluatedAt, nonce)
                        }
                    }
                        .map { tracks -> SmartTrackState(id, tracks, loading = false) }
                        .onStart {
                            val previous = cachedState(id)
                            if (previous != null) emit(previous.copy(loading = false))
                            else emit(SmartTrackState(id, emptyList(), loading = true))
                        }
                }
            }
        }

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DiscoveryController(private val repository: LibraryRepository, private val scope: CoroutineScope) {
    val recommendation = MutableStateFlow(DiscoveryState())
    val message = MutableStateFlow<String?>(null)
    val selectedSmartId = MutableStateFlow<String?>(null)
    private val smartRefreshNonce = MutableStateFlow(0)
    private val smartStateCache = ConcurrentHashMap<String, SmartTrackState>()
    private val engine = repository.discoveryEngine
    private val smartWriteLock = Mutex()
    private val forceNextHomeRefresh = AtomicBoolean(false)
    private val offlineFlow = repository.preferences.appearance.map { it.offline }.distinctUntilChanged()
    private val recommendationsLoader = RecommendationLoader(
        scope,
        combine(offlineFlow, repository.preferences.favoriteArtists, repository.dao.observeHomeTasteAvailable()) {
            offline, artists, hasTaste -> Triple(offline, artists, hasTaste)
        },
        { engine.recommendations(forceRefresh = forceNextHomeRefresh.getAndSet(false)) },
        recommendation,
        cached = engine::cachedRecommendations,
    )
    val smartPlaylists: StateFlow<List<SmartPlaylist>> = repository.dao.smartPlaylists().catch {
        message.value = "Не удалось открыть умные плейлисты"
        emit(emptyList())
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val smartTrackState: StateFlow<SmartTrackState> = selectedSmartId.flatMapLatest { id ->
        if (id == null) flowOf(SmartTrackState())
        else observeSmartPlaylistState(
            id = id,
            playlists = repository.dao.observeSmartPlaylist(id),
            clock = clock(),
            offline = offlineFlow,
            refreshNonce = smartRefreshNonce,
            changes = { repository.dao.observeDiscoveryChanges(SimpleSQLiteQuery("SELECT 1")) },
            evaluate = { rules, evaluatedAt, nonce ->
                // Filter the whole library before applying SmartRules.limit, and expand online
                // when rules allow discovering new tracks instead of only recycling listened rows.
                val local = repository.dao.allDiscoveryCandidates(evaluatedAt)
                val expanded = engine.smartCandidates(rules, local, evaluatedAt, nonce)
                val statuses = repository.availability.statuses.value.mapValues { it.value.status }
                val offline = offlineFlow.first()
                SmartPlaylistEngine.select(expanded, rules, evaluatedAt, statuses, offline)
            },
            onError = { message.value = it },
            cachedState = { smartId -> smartStateCache[smartId] },
        ).onEach { state ->
            if (state.playlistId == id && !state.loading) {
                smartStateCache[id] = state
            }
        }.catch { error ->
            message.value = error.message ?: "Не удалось обновить умный плейлист"
            emit(smartStateCache[id]?.copy(loading = false) ?: SmartTrackState(id, emptyList(), loading = false))
        }
    }.flowOn(Dispatchers.IO).stateIn(scope, SharingStarted.WhileSubscribed(5_000), SmartTrackState())

    val smartTracks: StateFlow<List<Track>> = smartTrackState.map { it.tracks }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun loadRecommendations() = recommendationsLoader.request()
    fun refreshRecommendations() {
        forceNextHomeRefresh.set(true)
        recommendationsLoader.request(force = true)
    }

    fun refreshSmart() {
        smartRefreshNonce.value += 1
    }

    suspend fun selectFlow(excluding: Set<String>, limit: Int): List<Track> = engine.selectFlow(excluding, limit)
    fun openSmart(id: String) { selectedSmartId.value = id }
    fun closeSmart() { selectedSmartId.value = null }
    fun clearMessage() { message.value = null }

    fun createSmart(name: String, rules: SmartRules) = task {
        val playlist = SmartPlaylist(UUID.randomUUID().toString(), checkedName(name), rules.requireFilter().encode())
        smartWriteLock.withLock {
            if (repository.dao.allSmartPlaylists().size >= 100) throw SourceFailure("Поддерживается до 100 умных плейлистов")
            repository.dao.putSmartPlaylist(playlist)
        }
        selectedSmartId.value = playlist.id
        message.value = "Умный плейлист создан"
    }

    fun editSmart(id: String, name: String, rules: SmartRules) = task {
        if (repository.dao.editSmartPlaylist(id, checkedName(name), rules.requireFilter().encode()) != 1)
            throw SourceFailure("Умный плейлист уже удалён")
        smartStateCache.remove(id)
        message.value = "Правила сохранены"
    }

    fun deleteSmart(id: String) = task {
        repository.dao.deleteSmartPlaylist(id)
        smartStateCache.remove(id)
        if (selectedSmartId.value == id) selectedSmartId.value = null
        message.value = "Умный плейлист удалён. Треки остались в библиотеке."
    }

    private fun checkedName(name: String): String = name.trim().also {
        if (it.isBlank() || it.length > 120 || it.any { character -> character < ' ' })
            throw SourceFailure("Введите название до 120 символов")
    }

    private fun task(block: suspend () -> Unit) {
        scope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                message.value = error.message ?: "Не удалось изменить умный плейлист"
            }
        }
    }

    private fun clock(): Flow<Long> = flow {
        while (currentCoroutineContext().isActive) {
            emit(System.currentTimeMillis())
            delay(60_000)
        }
    }
}
