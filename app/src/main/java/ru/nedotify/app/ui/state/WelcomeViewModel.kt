package ru.nedotify.app.ui.state

import android.app.Application
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ru.nedotify.app.data.*

internal val WELCOME_STARTER_MINI_PLAYER = MiniPlayerConfig(
    style = MiniPlayerStyle.CAPSULE,
    background = MiniPlayerBackground.DEFAULT,
    coverShape = MiniPlayerCoverShape.ROUNDED,
    cornerRadius = MiniPlayerCornerRadius.PILL,
    progressIndicator = MiniPlayerProgressIndicator.BACKGROUND_FILL,
)

internal data class WelcomeDraft(
    val step: Int = 0,
    val maxVisitedStep: Int = 0,
    val name: String = "",
    val appearance: Appearance = Appearance(),
    val miniPlayer: MiniPlayerConfig = WELCOME_STARTER_MINI_PLAYER,
    val artists: List<String> = emptyList(),
    val scan: Boolean = false,
    val platform: PlaylistPlatform? = null,
    val link: String = "",
    val preview: ParsedPlaylistPreview? = null,
    val linkError: String? = null,
    val checkingLink: Boolean = false,
    val submitting: Boolean = false,
    val submitError: String? = null,
    val extracted: Int = 0,
    val vkTitle: String = "",
    val fileName: String? = null,
) {
    val canFinish: Boolean get() = step == LAST_WELCOME_STEP && artists.size >= MIN_FAVORITE_ARTISTS &&
        !submitting && !checkingLink && ((link.isBlank() && fileName == null) || preview != null)

    fun canJumpToStep(target: Int): Boolean {
        if (submitting) return false
        if (target !in 0..LAST_WELCOME_STEP || target == step) return false
        if (target > maxVisitedStep) return false
        if (target > ARTIST_WELCOME_STEP && artists.size < MIN_FAVORITE_ARTISTS) return false
        return true
    }
}

internal fun welcomeStepTransition(current: WelcomeDraft, delta: Int): WelcomeDraft {
    if (current.submitting) return current
    if (current.step == ARTIST_WELCOME_STEP && delta > 0 && current.artists.size < MIN_FAVORITE_ARTISTS) return current
    val next = (current.step + delta).coerceIn(0, LAST_WELCOME_STEP)
    return current.copy(step = next, maxVisitedStep = maxOf(current.maxVisitedStep, next))
}

internal fun welcomeJumpToStep(current: WelcomeDraft, target: Int): WelcomeDraft =
    if (current.canJumpToStep(target)) current.copy(step = target) else current

internal data class WelcomeArtistSearch(
    val query: String = "",
    val artists: List<CatalogArtist> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

internal class WelcomeViewModel(application: Application, savedState: SavedStateHandle) : FeatureViewModel(application, savedState) {
    private val _gate = MutableStateFlow(WelcomeGateState.LOADING)
    val gate = _gate.asStateFlow()
    private val _startupError = MutableStateFlow<String?>(null)
    val startupError = _startupError.asStateFlow()
    private val _draft = MutableStateFlow<WelcomeDraft?>(null)
    val draft = _draft.asStateFlow()
    private val _artistSearch = MutableStateFlow(WelcomeArtistSearch())
    val artistSearch = _artistSearch.asStateFlow()
    private var bootstrap: Job? = null
    private var search: Job? = null
    private var linkCheck: Job? = null
    private var linkCheckGeneration = 0L
    private var warmup: Job? = null

    fun load() {
        if (_gate.value != WelcomeGateState.LOADING || bootstrap?.isActive == true) return
        _startupError.value = null
        bootstrap = viewModelScope.launch {
            try {
                app.awaitUiBootstrap()
                val result = repository.preferences.resolveWelcomeGate(repository.dao::hasUserData)
                if (result == WelcomeGateState.SHOW_WIZARD || savedState.get<Boolean>("welcome_reopened") == true)
                    openDraft(reopened = result == WelcomeGateState.SHOW_APP)
                else savedState.remove<Bundle>("welcome_draft")
                _gate.value = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _startupError.value = "Не удалось открыть настройки приложения"
            }
        }
    }

    fun reopen() {
        if (_gate.value != WelcomeGateState.SHOW_APP || _draft.value != null) return
        task { if (_draft.value == null) openDraft(reopened = true) }
    }

    private suspend fun openDraft(reopened: Boolean) {
        val preferences = repository.preferences
        val initial = WelcomeDraft(
            name = if (reopened) preferences.profile.first().name else "",
            appearance = preferences.appearance.first(),
            miniPlayer = if (reopened) preferences.miniPlayerConfig.first() else WELCOME_STARTER_MINI_PLAYER,
            artists = preferences.favoriteArtists.first(),
        )
        val saved = savedState.get<Bundle>("welcome_draft")
        val restored = saved?.let {
            val restoredStep = it.getInt("step").coerceIn(0, LAST_WELCOME_STEP)
            val restoredMaxVisited = it.getInt("max_visited_step", restoredStep)
                .coerceIn(restoredStep, LAST_WELCOME_STEP)
            val restoredPlatform = it.getString("platform")
                ?.let { name -> PlaylistPlatform.entries.firstOrNull { entry -> entry.name == name } }
            initial.copy(
                step = restoredStep,
                maxVisitedStep = restoredMaxVisited,
                name = it.getString("name").orEmpty(),
                artists = it.getStringArrayList("artists").orEmpty(),
                scan = it.getBoolean("scan"),
                platform = restoredPlatform?.takeIf { entry -> entry.importEnabled },
                link = it.getString("link")?.takeUnless { restoredPlatform?.importEnabled == false }.orEmpty(),
                vkTitle = it.getString("vk_title").orEmpty(),
                appearance = initial.appearance.copy(
                    mode = it.getString("mode")?.takeIf { m -> m in PreferenceValues.modes } ?: initial.appearance.mode,
                    accent = it.getString("accent")?.takeIf { a -> a in PreferenceValues.accents } ?: initial.appearance.accent,
                    tabStyle = it.getString("tab_style")?.takeIf { t -> t in PreferenceValues.tabStyles } ?: initial.appearance.tabStyle,
                    glass = it.getBoolean("glass", initial.appearance.glass),
                    background = it.getBoolean("background", initial.appearance.background),
                    lyricsAutoScroll = it.getBoolean("lyrics", initial.appearance.lyricsAutoScroll),
                    reduceMotion = it.getBoolean("motion", initial.appearance.reduceMotion),
                    dockPlacement = it.getString("dock_placement")?.takeIf { d -> d in PreferenceValues.dockPlacements } ?: initial.appearance.dockPlacement,
                    dockOnInnerScreen = it.getBoolean("dock_inner", initial.appearance.dockOnInnerScreen),
                ),
                miniPlayer = MiniPlayerConfig(
                    style = it.getString("mp_style")?.let(MiniPlayerStyle::fromKey) ?: initial.miniPlayer.style,
                    background = it.getString("mp_bg")?.let(MiniPlayerBackground::fromKey) ?: initial.miniPlayer.background,
                    coverShape = it.getString("mp_cover")?.let(MiniPlayerCoverShape::fromKey) ?: initial.miniPlayer.coverShape,
                    cornerRadius = it.getString("mp_radius")?.let(MiniPlayerCornerRadius::fromKey) ?: initial.miniPlayer.cornerRadius,
                    progressIndicator = it.getString("mp_progress")?.let(MiniPlayerProgressIndicator::fromKey) ?: initial.miniPlayer.progressIndicator,
                ),
            )
        } ?: initial
        savedState["welcome_reopened"] = reopened
        store(restored)
        if (restored.artists.size >= MIN_FAVORITE_ARTISTS) warm(restored.artists)
        if (saved?.getBoolean("recheck_link") == true && restored.link.isNotBlank()) checkLink()
    }

    private fun store(draft: WelcomeDraft) {
        _draft.value = draft
        savedState["welcome_draft"] = Bundle().apply {
            putInt("step", draft.step)
            putInt("max_visited_step", draft.maxVisitedStep)
            putString("name", draft.name)
            putString("mode", draft.appearance.mode)
            putString("accent", draft.appearance.accent)
            putString("tab_style", draft.appearance.tabStyle)
            putBoolean("glass", draft.appearance.glass)
            putBoolean("background", draft.appearance.background)
            putBoolean("lyrics", draft.appearance.lyricsAutoScroll)
            putBoolean("motion", draft.appearance.reduceMotion)
            putString("dock_placement", draft.appearance.dockPlacement)
            putBoolean("dock_inner", draft.appearance.dockOnInnerScreen)
            putString("mp_style", draft.miniPlayer.style.storageKey)
            putString("mp_bg", draft.miniPlayer.background.storageKey)
            putString("mp_cover", draft.miniPlayer.coverShape.storageKey)
            putString("mp_radius", draft.miniPlayer.cornerRadius.storageKey)
            putString("mp_progress", draft.miniPlayer.progressIndicator.storageKey)
            putStringArrayList("artists", ArrayList(draft.artists))
            putBoolean("scan", draft.scan)
            draft.platform?.let { putString("platform", it.name) }
            putString("link", draft.link)
            putString("vk_title", draft.vkTitle)
            putBoolean("recheck_link", (draft.checkingLink || draft.preview != null) && draft.link.isNotBlank())
        }
    }

    private fun edit(transform: (WelcomeDraft) -> WelcomeDraft) {
        _draft.value?.takeUnless { it.submitting }?.let { store(transform(it).copy(submitError = null)) }
    }

    fun changeStep(delta: Int) = edit { welcomeStepTransition(it, delta) }
    fun goToStep(target: Int) = edit { welcomeJumpToStep(it, target) }
    fun name(value: String) = edit { it.copy(name = PreferenceValues.profileField(value, PreferenceValues.MAX_NAME)) }
    fun appearance(transform: (Appearance) -> Appearance) = edit { it.copy(appearance = transform(it.appearance)) }
    fun miniPlayer(transform: (MiniPlayerConfig) -> MiniPlayerConfig) = edit { it.copy(miniPlayer = transform(it.miniPlayer)) }
    fun scan(value: Boolean) = edit { it.copy(scan = value) }

    fun selectPlatform(platform: PlaylistPlatform?) {
        if (platform?.importEnabled == false) return
        val current = _draft.value?.takeUnless { it.submitting } ?: return
        if (current.platform == platform) return
        linkCheck?.cancel()
        edit {
            it.copy(
                platform = platform,
                link = "",
                preview = null,
                linkError = null,
                checkingLink = false,
                extracted = 0,
                fileName = null,
            )
        }
    }

    fun cancelLinkCheck() {
        val current = _draft.value?.takeIf { it.checkingLink && !it.submitting } ?: return
        linkCheck?.cancel()
        store(current.copy(checkingLink = false, extracted = 0, fileName = null))
    }

    fun toggleArtist(name: String) {
        val current = _draft.value?.takeUnless { it.submitting } ?: return
        val names = current.artists
        val existing = names.firstOrNull { artistKey(it) == artistKey(name) }
        val updated = normalizeFavoriteArtists(if (existing == null) names + name else names - existing)
        if (updated == names) return
        store(current.copy(artists = updated))
        warm(updated)
    }

    private fun warm(artists: List<String>) {
        warmup?.cancel()
        if (artists.size < MIN_FAVORITE_ARTISTS) return
        warmup = viewModelScope.launch {
            delay(350)
            try {
                repository.discoveryEngine.warmStarterRecommendations(artists)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("NeDotify", "Could not prefetch starter recommendations", failure)
            }
        }
    }

    fun searchArtists(value: String) {
        if (_draft.value?.submitting != false) return
        val query = PreferenceValues.profileField(value, 200)
        search?.cancel()
        _artistSearch.value = WelcomeArtistSearch(query, loading = query.trim().length >= 2)
        if (!_artistSearch.value.loading) return
        search = viewModelScope.launch {
            delay(320)
            try {
                var warning: String? = null
                val matches = repository.musicCatalog.search(query, "all", CatalogKind.ARTIST) { warning = it }
                    .filterIsInstance<CatalogArtist>().distinctBy { artistKey(it.title) }.take(24)
                _artistSearch.value = WelcomeArtistSearch(query, matches, error = warning.takeIf { matches.isEmpty() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _artistSearch.value = WelcomeArtistSearch(query, error = "Поиск артистов недоступен. Попробуйте снова.")
            }
        }
    }

    fun link(value: String) {
        linkCheck?.cancel()
        edit { it.copy(link = value.take(1_000), preview = null, linkError = null, checkingLink = false, extracted = 0, fileName = null) }
    }

    fun vkTitle(value: String) {
        val clean = value.take(120)
        edit { draft ->
            val updatedPreview = draft.preview?.let { preview ->
                if (preview.provider == "vk") preview.copy(title = CatalogParsers.text(clean, 120).ifBlank { preview.title }) else preview
            }
            draft.copy(vkTitle = clean, preview = updatedPreview)
        }
    }

    fun clearPlaylistImport() {
        linkCheck?.cancel()
        edit {
            it.copy(
                platform = null,
                link = "",
                preview = null,
                linkError = null,
                checkingLink = false,
                extracted = 0,
                vkTitle = "",
                fileName = null,
            )
        }
    }

    fun requestPlaylistFilePicker() {
        val current = _draft.value ?: return
        if (current.submitting || current.checkingLink) return
        events.requestPlaylistFile.tryEmit("welcome")
    }

    fun importPlaylistFile(uri: Uri) {
        val current = _draft.value?.takeIf { !it.submitting && !it.checkingLink } ?: return
        linkCheck?.cancel()
        val generation = ++linkCheckGeneration
        store(current.copy(checkingLink = true, preview = null, linkError = null, extracted = 0))
        linkCheck = viewModelScope.launch {
            try {
                val (name, preview) = withContext(Dispatchers.IO) {
                    PlaylistTextAndFileParser.readDocument(app, uri, current.vkTitle)
                }
                currentCoroutineContext().ensureActive()
                edit {
                    it.copy(
                        preview = preview,
                        checkingLink = false,
                        linkError = null,
                        extracted = preview.tracks.size,
                        vkTitle = it.vkTitle.ifBlank { preview.title },
                        fileName = name,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                edit {
                    it.copy(
                        linkError = (error as? SourceFailure)?.message ?: "Не удалось прочитать файл плейлиста",
                        checkingLink = false,
                    )
                }
            } finally {
                if (linkCheckGeneration == generation) {
                    val live = _draft.value
                    if (live != null && live.checkingLink) {
                        if (live.submitting) _draft.value = live.copy(checkingLink = false)
                        else store(live.copy(checkingLink = false))
                    }
                }
            }
        }
    }

    fun checkVkTrackList(text: String, title: String) {
        val current = _draft.value?.takeIf { !it.submitting && !it.checkingLink } ?: return
        try {
            val preview = parseVkTrackList(text.take(65_536), customTitle = title)
            edit {
                it.copy(
                    preview = preview,
                    linkError = null,
                    extracted = preview.tracks.size,
                    vkTitle = title,
                    fileName = null,
                )
            }
        } catch (error: SourceFailure) {
            edit { it.copy(linkError = error.message) }
        }
    }

    fun checkLink() {
        val current = _draft.value?.takeIf { !it.submitting && !it.checkingLink && it.link.isNotBlank() } ?: return
        if (current.platform?.importEnabled == false) return
        linkCheck?.cancel()
        val generation = ++linkCheckGeneration
        store(current.copy(checkingLink = true, preview = null, linkError = null, extracted = 0, fileName = null))
        linkCheck = viewModelScope.launch {
            try {
                val preview = withTimeoutOrNull(45_000) {
                    repository.playlistLinks.preview(current.link, current.platform) { count ->
                        _draft.value?.let { live ->
                            if (live.checkingLink && live.link == current.link) {
                                _draft.value = live.copy(extracted = count)
                            }
                        }
                    }
                } ?: throw SourceFailure("Источник не успел ответить. Повторите проверку.")
                currentCoroutineContext().ensureActive()
                edit { it.copy(preview = preview, checkingLink = false, extracted = preview.tracks.size) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                edit { it.copy(linkError = (error as? SourceFailure)?.message ?: "Не удалось проверить ссылку", checkingLink = false) }
            } finally {
                if (linkCheckGeneration == generation) {
                    val live = _draft.value
                    if (live != null && live.checkingLink) {
                        if (live.submitting) _draft.value = live.copy(checkingLink = false)
                        else store(live.copy(checkingLink = false))
                    }
                }
            }
        }
    }

    fun finish(audioGranted: Boolean) = submit(skip = false, audioGranted = audioGranted)
    fun skip() = submit(skip = true, audioGranted = false)

    private fun submit(skip: Boolean, audioGranted: Boolean) {
        val current = _draft.value?.takeUnless { it.submitting } ?: return
        if (!skip && !current.canFinish) return
        // Set synchronously on Main, before launching any suspend work.
        _draft.value = current.copy(submitting = true, submitError = null)
        linkCheck?.cancel()
        viewModelScope.launch {
            try {
                if (skip) {
                    if (_gate.value == WelcomeGateState.SHOW_WIZARD) repository.preferences.markWelcomeSkipped()
                    warmup?.cancel()
                } else {
                    val request = current.preview?.let { stagePlaylist(app, it) }
                    repository.preferences.applyWelcomeSetup(
                        appearance = current.appearance,
                        name = current.name,
                        artists = current.artists,
                        scan = current.scan && audioGranted,
                        playlistRequest = request,
                        miniPlayer = current.miniPlayer,
                    )
                    app.ioScope.launch {
                        try {
                            if (!enqueueWelcomeWork(repository)) events.postMessage("Другой плейлист уже импортируется")
                        }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { events.postMessage("Фоновая задача будет поставлена в очередь при следующем запуске") }
                    }
                }
                close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                store(current.copy(checkingLink = false, submitting = false, submitError = "Не удалось сохранить настройки. Повторите попытку."))
            }
        }
    }

    private fun close() {
        savedState.remove<Bundle>("welcome_draft")
        savedState["welcome_reopened"] = false
        search?.cancel()
        _artistSearch.value = WelcomeArtistSearch()
        _draft.value = null
        _gate.value = WelcomeGateState.SHOW_APP
    }
}

internal const val ARTIST_WELCOME_STEP = 4
internal const val LAST_WELCOME_STEP = 5
