package ru.nedotify.app.ui.state

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.*

class LyricsViewModel(application: Application, savedState: SavedStateHandle) : FeatureViewModel(application, savedState) {
    private val playback get() = app.playbackConnection.playback
    private val _lyricsState = MutableStateFlow(LyricsState())
    val lyricsState = _lyricsState.asStateFlow()

    private val _manualSearchState = MutableStateFlow(ManualLyricsSearchState())
    internal val manualSearchState = _manualSearchState.asStateFlow()

    private var lyricsJob: Job? = null
    private var networkRequest: Job? = null
    private var translationJob: Job? = null
    private var manualSearchJob: Job? = null
    private var previewJob: Job? = null
    private var applyJob: Job? = null

    init {
        // Prefetch original lyrics as soon as a track starts or changes (never auto-translating).
        viewModelScope.launch {
            playback
                .map { Triple(it.id, it.title, it.artist) }
                .distinctUntilChanged()
                .collect { (id, title, _) ->
                    if (_lyricsState.value.trackId != id) {
                        lyricsJob?.cancel()
                        translationJob?.cancel()
                        manualSearchJob?.cancel()
                        previewJob?.cancel()
                        applyJob?.cancel()
                        _lyricsState.value = LyricsState(trackId = id)
                        _manualSearchState.value = ManualLyricsSearchState(trackId = id)
                    }
                    val current = _lyricsState.value
                    val needsMetadataRetry = current.trackId == id && !current.hasContent && !current.loading && current.error == null && title.isNotBlank()
                    if (id.isNotBlank() && (!current.hasContent && !current.loading && current.error == null || needsMetadataRetry || current.trackId != id)) {
                        prefetchLyrics(id)
                    }
                }
        }
        viewModelScope.launch {
            repository.preferences.appearance.map { it.offline }.distinctUntilChanged().collect { offline ->
                if (offline && networkRequest?.isActive == true) {
                    networkRequest?.cancel()
                    showFailure(_lyricsState.value.trackId, lyricsOfflineMessage)
                }
                if (offline && translationJob?.isActive == true) {
                    translationJob?.cancel()
                    updateCurrentTrack(_lyricsState.value.trackId) {
                        it.copy(translationLoading = false, translationError = translationOfflineMessage)
                    }
                }
            }
        }
        // If user updates translation languages in settings while translation is turned on, refresh it cleanly.
        viewModelScope.launch {
            repository.preferences.lyricsTranslationSettings.distinctUntilChanged().drop(1).collect { settings ->
                val current = _lyricsState.value
                if (current.trackId.isNotBlank() && current.translationEnabled && current.hasTranslatableText) {
                    runTranslation(current.trackId, current.plain, current.lines, settings)
                }
            }
        }
    }

    fun loadLyrics() = loadLyricsInternal(forceRefresh = false, prefetch = false)

    fun retryLyrics() = loadLyricsInternal(forceRefresh = true, prefetch = false)

    private fun prefetchLyrics(expectedId: String) {
        loadLyricsInternal(forceRefresh = false, prefetch = true, expectedTrackId = expectedId)
    }

    private suspend fun resolveTrack(id: String): Track? {
        val now = playback.value
        val stored = repository.track(id)
        if (stored != null) {
            return stored.copy(durationMs = stored.durationMs.takeIf { it > 0 } ?: now.duration)
        }
        if (now.id == id && now.title.isNotBlank()) {
            return Track(
                id = id,
                title = now.title,
                artist = now.artist,
                album = "",
                durationMs = now.duration.coerceAtLeast(0L),
                source = id.substringBefore(':', "stream"),
                addedAt = 0L,
            )
        }
        return null
    }

    private fun loadLyricsInternal(
        forceRefresh: Boolean,
        prefetch: Boolean,
        expectedTrackId: String? = null,
    ) {
        val id = expectedTrackId ?: playback.value.id
        val current = _lyricsState.value
        // A debounced prefetch for this track is already the load; don't cancel and restart it.
        if (!forceRefresh && current.trackId == id && (current.loading || current.hasContent || lyricsJob?.isActive == true)) return
        lyricsJob?.cancel()
        if (id.isBlank()) {
            _lyricsState.value = LyricsState()
            return
        }
        if (!prefetch) {
            _lyricsState.value = current.takeIf { it.trackId == id && it.hasContent }?.copy(loading = true)
                ?: LyricsState(id, loading = true)
        } else if (current.trackId != id) {
            _lyricsState.value = LyricsState(id, loading = true)
        }
        lyricsJob = viewModelScope.launch {
            val request = currentCoroutineContext().job
            try {
                // Fast local cache & manual override check runs immediately without delaying audio.
                val track = resolveTrack(id)
                if (track == null) {
                    if (!prefetch) showFailure(id, "Трек отсутствует в библиотеке")
                    return@launch
                }
                val cached = repository.lyrics.cached(track)
                if (cached != null && (!forceRefresh || cached.manual)) {
                    showResult(id, cached)
                    return@launch
                }
                if (cached?.hasContent() == true && _lyricsState.value.trackId == id && !_lyricsState.value.hasContent) {
                    showResult(id, cached, loading = true)
                }
                if (repository.preferences.appearance.first().offline) {
                    if (!prefetch) showFailure(id, lyricsOfflineMessage)
                    else updateCurrentTrack(id) { it.copy(loading = false) }
                    return@launch
                }
                // Let audio stream preparation take first priority & debounce rapid track skipping during prefetch.
                if (prefetch) {
                    delay(PREFETCH_DEBOUNCE_MS)
                    if (playback.value.id != id) return@launch
                    updateCurrentTrack(id) { if (it.hasContent) it else it.copy(loading = true) }
                }
                networkRequest = request
                val result = withTimeout(12_000) { repository.lyrics.lyrics(track, forceRefresh) }
                showResult(id, result)
            } catch (_: TimeoutCancellationException) {
                if (!prefetch) showFailure(id, "Источник текста не ответил. Повторите попытку")
                else updateCurrentTrack(id) { it.copy(loading = false) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (!prefetch) showFailure(id, "Не удалось получить текст. Повторите попытку")
                else updateCurrentTrack(id) { it.copy(loading = false) }
            } finally {
                if (networkRequest === request) networkRequest = null
            }
        }
    }

    internal fun toggleTranslation(enable: Boolean) {
        val current = _lyricsState.value
        val id = playback.value.id
        if (id.isBlank() || current.trackId != id) return
        if (!enable) {
            translationJob?.cancel()
            updateCurrentTrack(id) {
                it.copy(
                    translationEnabled = false,
                    translationLoading = false,
                    translationError = null,
                    translationNotice = null,
                )
            }
            return
        }
        if (!current.hasTranslatableText) {
            updateCurrentTrack(id) {
                it.copy(
                    translationEnabled = false,
                    translationNotice = "Нет текста для перевода",
                )
            }
            return
        }
        viewModelScope.launch {
            val settings = repository.preferences.lyricsTranslationSettings.first()
            val fingerprint = lyricsContentFingerprint(current.plain, current.lines)
            val latest = _lyricsState.value
            if (latest.trackId != id) return@launch
            if (latest.translationFingerprint == fingerprint &&
                latest.translationTargetCode == settings.targetLanguage.code &&
                latest.translatedLines.isNotEmpty()
            ) {
                updateCurrentTrack(id) {
                    it.copy(
                        translationEnabled = true,
                        translationLoading = false,
                        translationError = null,
                        translationNotice = null,
                    )
                }
                return@launch
            }
            runTranslation(id, latest.plain, latest.lines, settings)
        }
    }

    private fun runTranslation(
        trackId: String,
        plain: String,
        lines: List<LrcLine>,
        settings: LyricsTranslationSettings,
    ) {
        translationJob?.cancel()
        val fingerprint = lyricsContentFingerprint(plain, lines)
        updateCurrentTrack(trackId) {
            it.copy(
                translationEnabled = true,
                translationLoading = true,
                translationError = null,
                translationNotice = null,
            )
        }
        translationJob = viewModelScope.launch {
            try {
                // Check disk/memory cache first (works offline too).
                val cached = repository.lyricsTranslator.cached(plain, lines, settings)
                if (cached != null) {
                    publishTranslation(trackId, fingerprint, cached)
                    return@launch
                }
                // Check offline mode before any network request; local language detection still runs offline.
                val originalLines = extractTranslatableLines(plain, lines)
                val fullText = originalLines.filter { it.isNotBlank() }.joinToString("\n")
                val localDetected = LyricsLanguageDetector.detect(fullText)
                val sameLang = (settings.autoDetectSource && localDetected == settings.targetLanguage) ||
                    (!settings.autoDetectSource && settings.sourceLanguage == settings.targetLanguage)
                if (!sameLang && repository.preferences.appearance.first().offline) {
                    updateCurrentTrack(trackId) {
                        it.copy(
                            translationEnabled = false,
                            translationLoading = false,
                            translationError = translationOfflineMessage,
                        )
                    }
                    return@launch
                }
                val result = repository.lyricsTranslator.translate(plain, lines, settings)
                publishTranslation(trackId, fingerprint, result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = error.message?.takeIf { it.isNotBlank() } ?: "Не удалось перевести текст. Повторите попытку"
                updateCurrentTrack(trackId) {
                    it.copy(
                        translationEnabled = false,
                        translationLoading = false,
                        translationError = message,
                    )
                }
            }
        }
    }

    private fun publishTranslation(trackId: String, fingerprint: String, result: LyricsTranslationResult) {
        updateCurrentTrack(trackId) { current ->
            val activeFingerprint = lyricsContentFingerprint(current.plain, current.lines)
            if (activeFingerprint != fingerprint) return@updateCurrentTrack current
            if (result.alreadyInTarget) {
                current.copy(
                    translationEnabled = false,
                    translationLoading = false,
                    translatedLines = emptyList(),
                    translationError = null,
                    translationNotice = "Текст уже на выбранном языке (${result.targetLanguage.label.lowercase()})",
                    detectedLanguage = result.detectedSource?.label.orEmpty(),
                    translationTargetCode = result.targetLanguage.code,
                    translationFingerprint = fingerprint,
                )
            } else {
                current.copy(
                    translationEnabled = true,
                    translationLoading = false,
                    translatedLines = result.lines,
                    translationError = null,
                    translationNotice = null,
                    detectedLanguage = result.detectedSource?.label.orEmpty(),
                    translationTargetCode = result.targetLanguage.code,
                    translationFingerprint = fingerprint,
                )
            }
        }
    }

    internal fun openManualSearch() {
        val now = playback.value
        val id = now.id
        if (id.isBlank()) return
        val defaultQuery = buildDefaultManualQuery(now.artist, now.title)
        val existing = _manualSearchState.value
        if (existing.trackId == id && existing.query == defaultQuery && (existing.candidates.isNotEmpty() || existing.loading)) {
            if (existing.previewCandidate != null || existing.previewLoading || existing.previewResult != null || existing.previewError != null) {
                previewJob?.cancel()
                _manualSearchState.update {
                    if (it.trackId == id) it.copy(previewCandidate = null, previewLoading = false, previewResult = null, previewError = null)
                    else it
                }
            }
            return
        }
        _manualSearchState.value = ManualLyricsSearchState(trackId = id, query = defaultQuery)
        if (defaultQuery.isNotBlank()) searchManualLyrics(defaultQuery)
    }

    internal fun updateManualSearchQuery(query: String) {
        val clean = query.take(200)
        _manualSearchState.update { it.copy(query = clean) }
    }

    internal fun searchManualLyrics(query: String) {
        val now = playback.value
        val id = now.id
        val trimmed = query.trim().take(200)
        if (id.isBlank()) return
        if (trimmed.isBlank()) {
            _manualSearchState.update { it.copy(query = query, error = "Введите запрос для поиска") }
            return
        }
        manualSearchJob?.cancel()
        previewJob?.cancel()
        _manualSearchState.value = ManualLyricsSearchState(
            trackId = id,
            query = trimmed,
            loading = true,
        )
        manualSearchJob = viewModelScope.launch {
            try {
                if (repository.preferences.appearance.first().offline) {
                    _manualSearchState.update {
                        if (it.trackId == id) it.copy(loading = false, error = lyricsOfflineMessage) else it
                    }
                    return@launch
                }
                val defaultQ = buildDefaultManualQuery(now.artist, now.title)
                val useHints = trimmed.equals(defaultQ, ignoreCase = true)
                val candidates = repository.manualLyricsClient.search(
                    query = trimmed,
                    hintTitle = if (useHints) now.title else "",
                    hintArtist = if (useHints) now.artist else "",
                    hintDurationMs = if (useHints) now.duration else 0L,
                )
                if (playback.value.id != id) return@launch
                _manualSearchState.update {
                    if (it.trackId == id) it.copy(loading = false, candidates = candidates, error = null) else it
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = error.message?.takeIf { it.isNotBlank() } ?: "Не удалось выполнить поиск текста"
                _manualSearchState.update {
                    if (it.trackId == id) it.copy(loading = false, error = message) else it
                }
            }
        }
    }

    internal fun previewManualCandidate(candidate: ManualLyricsCandidate) {
        val id = playback.value.id
        if (id.isBlank()) return
        previewJob?.cancel()
        val ready = candidate.resolved
        if (ready != null) {
            _manualSearchState.update {
                if (it.trackId == id) it.copy(previewCandidate = candidate, previewLoading = false, previewResult = ready, previewError = null)
                else it
            }
            return
        }
        _manualSearchState.update {
            if (it.trackId == id) it.copy(previewCandidate = candidate, previewLoading = true, previewResult = null, previewError = null)
            else it
        }
        previewJob = viewModelScope.launch {
            try {
                if (repository.preferences.appearance.first().offline) {
                    _manualSearchState.update {
                        if (it.trackId == id) it.copy(previewLoading = false, previewError = lyricsOfflineMessage) else it
                    }
                    return@launch
                }
                val resolved = repository.manualLyricsClient.resolve(candidate)
                if (playback.value.id != id) return@launch
                val updatedSync = when {
                    resolved.instrumental -> LyricsSyncStatus.INSTRUMENTAL
                    resolved.lines.isNotEmpty() -> LyricsSyncStatus.SYNCED
                    else -> LyricsSyncStatus.PLAIN
                }
                val updatedCandidate = candidate.copy(syncStatus = updatedSync, resolved = resolved)
                _manualSearchState.update { state ->
                    if (state.trackId != id) return@update state
                    state.copy(
                        candidates = state.candidates.map { if (it.id == candidate.id) updatedCandidate else it },
                        previewCandidate = updatedCandidate,
                        previewLoading = false,
                        previewResult = resolved,
                        previewError = null,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = error.message?.takeIf { it.isNotBlank() } ?: "Не удалось загрузить предпросмотр"
                _manualSearchState.update {
                    if (it.trackId == id) it.copy(previewLoading = false, previewError = message) else it
                }
            }
        }
    }

    internal fun closeManualPreview() {
        previewJob?.cancel()
        _manualSearchState.update { it.copy(previewCandidate = null, previewLoading = false, previewResult = null, previewError = null) }
    }

    internal fun applyManualCandidate(candidate: ManualLyricsCandidate, onApplied: () -> Unit = {}) {
        val id = playback.value.id
        if (id.isBlank() || _manualSearchState.value.applying) return
        applyJob?.cancel()
        _manualSearchState.update { if (it.trackId == id) it.copy(applying = true, error = null, previewError = null) else it }
        applyJob = viewModelScope.launch {
            try {
                val track = resolveTrack(id) ?: throw SourceFailure("Трек больше не воспроизводится")
                val resolved = candidate.resolved ?: run {
                    if (repository.preferences.appearance.first().offline) throw SourceFailure(lyricsOfflineMessage)
                    repository.manualLyricsClient.resolve(candidate)
                }
                if (playback.value.id != id) return@launch
                lyricsJob?.cancel()
                translationJob?.cancel()
                val saved = repository.lyrics.selectManual(track, resolved)
                val wasTranslating = _lyricsState.value.let { it.trackId == id && it.translationEnabled }
                showResult(id, saved)
                _manualSearchState.update {
                    if (it.trackId == id) it.copy(applying = false, previewCandidate = null, previewResult = null) else it
                }
                if (wasTranslating && saved.hasContent() && !saved.instrumental) {
                    val settings = repository.preferences.lyricsTranslationSettings.first()
                    runTranslation(id, saved.plain, saved.lines, settings)
                }
                onApplied()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = error.message?.takeIf { it.isNotBlank() } ?: "Не удалось применить выбранный текст"
                _manualSearchState.update {
                    if (it.trackId == id) it.copy(applying = false, error = message, previewError = message) else it
                }
            }
        }
    }

    internal fun dismissTranslationStatus() {
        val id = playback.value.id
        if (id.isBlank()) return
        updateCurrentTrack(id) { it.copy(translationError = null, translationNotice = null) }
    }

    internal fun resetToAutoLyrics() {
        val id = playback.value.id
        if (id.isBlank()) return
        lyricsJob?.cancel()
        translationJob?.cancel()
        applyJob?.cancel()
        lyricsJob = viewModelScope.launch {
            val track = resolveTrack(id) ?: return@launch
            repository.lyrics.clearManual(track)
            if (playback.value.id != id) return@launch
            _lyricsState.value = LyricsState(trackId = id, loading = true)
            loadLyricsInternal(forceRefresh = true, prefetch = false, expectedTrackId = id)
        }
    }

    private fun showResult(id: String, result: LyricsResult, loading: Boolean = false) {
        if (playback.value.id != id) return
        val newFingerprint = lyricsContentFingerprint(result.plain, result.lines)
        val current = _lyricsState.value
        val keepTranslation = current.trackId == id && current.translationFingerprint == newFingerprint && newFingerprint.isNotBlank()
        _lyricsState.value = LyricsState(
            trackId = id,
            loading = loading,
            plain = result.plain,
            lines = result.lines,
            instrumental = result.instrumental,
            source = result.source,
            isManual = result.manual,
            translationEnabled = if (keepTranslation) current.translationEnabled else false,
            translationLoading = false,
            translatedLines = if (keepTranslation) current.translatedLines else emptyList(),
            translationError = null,
            translationNotice = if (keepTranslation) current.translationNotice else null,
            detectedLanguage = if (keepTranslation) current.detectedLanguage else "",
            translationTargetCode = if (keepTranslation) current.translationTargetCode else "",
            translationFingerprint = if (keepTranslation) current.translationFingerprint else "",
        )
    }

    private fun showFailure(id: String, message: String) {
        if (playback.value.id != id) return
        val current = _lyricsState.value
        _lyricsState.value = lyricsAfterRequestFailure(current, id, message)
        if (current.trackId == id && current.hasContent) events.postMessage(message)
    }

    private inline fun updateCurrentTrack(trackId: String, transform: (LyricsState) -> LyricsState) {
        if (playback.value.id != trackId) return
        _lyricsState.update { current -> if (current.trackId == trackId) transform(current) else current }
    }

    private companion object {
        const val PREFETCH_DEBOUNCE_MS = 160L
    }
}

private const val lyricsOfflineMessage = "Для поиска текста нужно подключение к сети"
private const val translationOfflineMessage = "Для перевода текста нужно подключение к сети"

internal fun buildDefaultManualQuery(artist: String, title: String): String = when {
    artist.isNotBlank() && title.isNotBlank() -> "$artist - $title"
    title.isNotBlank() -> title
    else -> artist
}.trim()

internal fun lyricsAfterRequestFailure(state: LyricsState, id: String, message: String): LyricsState =
    if (state.trackId == id && state.hasContent) state.copy(loading = false) else LyricsState(id, error = message)
