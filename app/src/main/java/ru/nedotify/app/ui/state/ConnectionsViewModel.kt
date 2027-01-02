package ru.nedotify.app.ui.state

import android.app.Application
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import androidx.work.await
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.*

internal data class PlaylistLinkState(
    val link: String = "",
    val preview: ParsedPlaylistPreview? = null,
    val error: String? = null,
    val checking: Boolean = false,
    val submitting: Boolean = false,
    val submitted: Boolean = false,
    val platform: PlaylistPlatform? = null,
    val extracted: Int = 0,
    val requestId: String? = null,
    val playlistTitle: String = "",
    val fileName: String? = null,
    val previewAvailability: Map<String, TrackAvailability> = emptyMap(),
)

internal data class PlaylistReplacementState(
    val item: CatalogTrack,
    val query: String,
    val candidates: List<Track> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
)

class ConnectionsViewModel(application:Application,savedState:SavedStateHandle):FeatureViewModel(application,savedState) {
    val credentialDraft=CredentialDraft()
    val connections=repository.providers.status
    private val _catalog=MutableStateFlow(CatalogBrowserState(
        provider=savedState.get<String>("catalog_provider")?.takeIf { PlaylistPlatform.collectionImportEnabled(it) }.orEmpty(),
        query=savedState.get<String>("catalog_query").orEmpty(),
    ))
    val catalog=_catalog.asStateFlow()
    private var catalogJob:Job?=null
    val catalogImports=CatalogImportController.forRepository(repository)
    private var catalogGeneration=0L
    private var catalogPlayback=false
    init {
        task {repository.providers.initialize()}
        viewModelScope.launch {catalogImports.state.collect {state->
            applyCatalogImportState(state)
            state.message?.let {message.value=it;catalogImports.clearMessage(it)}
        }}
        viewModelScope.launch {repository.preferences.appearance.map {it.offline}.distinctUntilChanged().collect {offline->
            if(offline){app.playbackConnection.cancelCatalog(this@ConnectionsViewModel);catalogJob?.cancel();catalogImports.pause()
                if(_catalog.value.provider.isNotBlank())_catalog.value=_catalog.value.copy(busy=false,error="Включён офлайн-режим")}
        }}
        if(_catalog.value.provider.isNotBlank())catalogPlaylists()
    }
    fun configureSpotify(clientId:String)=task {repository.providers.configureSpotify(clientId)}
    fun configureLastFm(key:String)=task {repository.providers.configureLastFm(key)}
    private suspend fun requireOnline() {if(repository.preferences.appearance.first().offline)throw SourceFailure("Выключите офлайн-режим для подключения к сервису")}
    private val restoredPlaylistPlatform = PlaylistPlatform.entries.firstOrNull { it.name == savedState.get<String>("playlist_platform") }
    private val _playlistLink = MutableStateFlow(PlaylistLinkState(
        link = savedState.get<String>("playlist_link")?.takeUnless { restoredPlaylistPlatform?.importEnabled == false }.orEmpty(),
        platform = restoredPlaylistPlatform?.takeIf { it.importEnabled },
        requestId = savedState.get<String>("playlist_request"),
        submitted = savedState.get<String>("playlist_request") != null,
    ))
    internal val playlistLink = _playlistLink.asStateFlow()
    private var playlistLinkCheck: Job? = null
    private var playlistLinkCheckGeneration = 0L
    internal val transferPlaylists = repository.dao.playlists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val completedDownloadIds: StateFlow<Set<String>> = repository.dao.downloads()
        .map { rows ->
            rows.mapNotNullTo(HashSet()) { row ->
                row.download.trackId.takeIf { row.download.state == "complete" }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    private val _transferOptions = MutableStateFlow(PlaylistTransferOptions(
        target = PlaylistTransferTarget.entries.firstOrNull { it.name == savedState.get<String>("transfer_target") }
            ?: PlaylistTransferTarget.NewPlaylist,
        playlistId = savedState["transfer_destination"],
        skipDuplicates = savedState["transfer_skip_duplicates"] ?: true,
        preserveOrder = savedState["transfer_preserve_order"] ?: true,
    ))
    internal val transferOptions = _transferOptions.asStateFlow()
    private val _transferResult = MutableStateFlow<CatalogImportState?>(null)
    internal val transferResult = _transferResult.asStateFlow()
    private val _playlistReplacement = MutableStateFlow<PlaylistReplacementState?>(null)
    internal val playlistReplacement = _playlistReplacement.asStateFlow()
    private var replacementJob: Job? = null
    private var stoppingTransfer = false

    init {
        if (_playlistLink.value.submitted) restorePlaylistTransferResult()
        else if (savedState.get<Boolean>("playlist_preview_requested") == true) checkPlaylistLink()
        viewModelScope.launch {
            catalogImports.state.collect { transfer ->
                val draft = _playlistLink.value
                if (transfer.linkTransfer && (transfer.importing || transfer.paused) && draft.platform == null &&
                    !draft.submitting && !draft.submitted) {
                    savedState["playlist_request"] = transfer.playlistId
                    _playlistLink.value = draft.copy(submitted = true, requestId = transfer.playlistId)
                }
            }
        }
    }

    internal fun setTransferOptions(value: PlaylistTransferOptions) {
        if (_playlistLink.value.submitting || _playlistLink.value.submitted) return
        _transferOptions.value = value
        savedState["transfer_target"] = value.target.name
        savedState["transfer_destination"] = value.playlistId
        savedState["transfer_skip_duplicates"] = value.skipDuplicates
        savedState["transfer_preserve_order"] = value.preserveOrder
    }

    internal fun backToPlaylistLink() {
        val current = _playlistLink.value
        if (current.submitted || current.submitting) return
        playlistLinkCheck?.cancel()
        savedState["playlist_preview_requested"] = false
        _playlistLink.value = current.copy(preview = null, checking = false, extracted = 0, error = null, previewAvailability = emptyMap())
    }

    internal fun selectPlaylistPlatform(platform: PlaylistPlatform) {
        if (!platform.importEnabled) return
        if (_playlistLink.value.submitting || _playlistLink.value.submitted) return
        editPlaylistLink("")
        savedState["playlist_platform"] = platform.name
        _playlistLink.value = PlaylistLinkState(platform = platform)
    }

    internal fun previewSearchPlaylist(source: String, url: String) {
        if (_playlistLink.value.submitting || _playlistLink.value.submitted) return
        val platform = when (source) {
            "youtube" -> PlaylistPlatform.YOUTUBE
            "soundcloud" -> PlaylistPlatform.SOUNDCLOUD
            "deezer" -> PlaylistPlatform.DEEZER
            else -> return
        }
        selectPlaylistPlatform(platform)
        editPlaylistLink(url)
        checkPlaylistLink()
    }

    internal fun editPlaylistLink(link: String) {
        if (_playlistLink.value.submitting) return
        playlistLinkCheck?.cancel()
        val clean = link.take(1_000)
        savedState["playlist_link"] = clean
        savedState["playlist_preview_requested"] = false
        _playlistLink.value = PlaylistLinkState(link = clean, platform = _playlistLink.value.platform)
    }

    internal fun dismissPlaylistLink() {
        if (_playlistLink.value.submitting) return
        closePlaylistReplacement()
        editPlaylistLink("")
        savedState.remove<String>("playlist_platform")
        savedState.remove<String>("playlist_request")
        _playlistLink.value = PlaylistLinkState()
        _transferResult.value = null
    }

    internal fun leavePlaylistLink() {
        closePlaylistReplacement()
        if (!_playlistLink.value.submitted) dismissPlaylistLink()
    }

    internal fun editVkPlaylistTitle(title: String) {
        val current = _playlistLink.value
        if (current.submitting || current.submitted) return
        val clean = title.take(120)
        val updatedPreview = current.preview?.let { preview ->
            if (preview.provider == "vk" && (current.fileName != null || preview.tracks.firstOrNull()?.id?.startsWith("list_") == true)) {
                preview.copy(title = CatalogParsers.text(clean, 120).ifBlank { preview.title })
            } else preview
        }
        _playlistLink.value = current.copy(playlistTitle = clean, preview = updatedPreview)
    }

    internal fun requestPlaylistFilePicker() {
        val current = _playlistLink.value
        if (current.submitting || current.submitted || current.checking) return
        events.requestPlaylistFile.tryEmit("connections")
    }

    internal fun importPlaylistFile(uri: Uri) {
        val current = _playlistLink.value
        if (current.submitting || current.submitted || current.checking) return
        val reading = current.copy(checking = true, preview = null, error = null, extracted = 0)
        _playlistLink.value = reading
        playlistLinkCheck?.cancel()
        val generation = ++playlistLinkCheckGeneration
        playlistLinkCheck = viewModelScope.launch {
            try {
                val (fileName, preview) = withContext(Dispatchers.IO) {
                    PlaylistTextAndFileParser.readDocument(app, uri, current.playlistTitle)
                }
                ensureActive()
                val completed = completedDownloadIdsFor(preview.tracks)
                _playlistLink.value = current.copy(
                    platform = PlaylistPlatform.VK,
                    preview = preview,
                    error = null,
                    extracted = preview.tracks.size,
                    playlistTitle = current.playlistTitle.ifBlank { preview.title },
                    fileName = fileName,
                    previewAvailability = catalogAvailabilityFor(preview.tracks, preview.trackAvailability, completed),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                _playlistLink.value = current.copy(
                    preview = null,
                    error = (failure as? SourceFailure)?.message ?: "Не удалось прочитать файл плейлиста",
                )
            } finally {
                if (playlistLinkCheckGeneration == generation) {
                    _playlistLink.update { if (it.checking) it.copy(checking = false) else it }
                }
            }
        }
    }

    internal fun checkVkTrackList(text: String, title: String? = null) {
        val current = _playlistLink.value
        if (current.platform != PlaylistPlatform.VK || current.submitting || current.submitted || current.checking) return
        val effectiveTitle = title ?: current.playlistTitle
        try {
            val preview = parseVkTrackList(text.take(65_536), customTitle = effectiveTitle)
            _playlistLink.value = current.copy(
                preview = preview,
                extracted = preview.tracks.size,
                error = null,
                playlistTitle = effectiveTitle,
                fileName = null,
                previewAvailability = catalogAvailabilityFor(preview.tracks, preview.trackAvailability),
            )
        } catch (error: SourceFailure) {
            _playlistLink.value = current.copy(error = error.message)
        }
    }

    internal fun checkPlaylistLink() {
        val current = _playlistLink.value
        if (current.platform?.importEnabled != true || current.link.isBlank() || current.checking || current.submitting || current.submitted) return
        val checking = current.copy(checking = true, preview = null, error = null, extracted = 0)
        _playlistLink.value = checking
        playlistLinkCheck?.cancel()
        val generation = ++playlistLinkCheckGeneration
        playlistLinkCheck = viewModelScope.launch {
            try {
                val preview = withTimeoutOrNull(45_000) {
                    val job = currentCoroutineContext()[Job]
                    repository.playlistLinks.preview(current.link, current.platform) { count ->
                        if (job?.isActive == true) _playlistLink.update {
                            if (it.checking && it.link == checking.link && it.platform == checking.platform) it.copy(extracted = count) else it
                        }
                    }
                } ?: throw SourceFailure("Источник не успел ответить. Повторите проверку.")
                ensureActive()
                val completed = completedDownloadIdsFor(preview.tracks)
                savedState["playlist_preview_requested"] = true
                _playlistLink.value = current.copy(
                    preview = preview,
                    error = null,
                    extracted = preview.tracks.size,
                    previewAvailability = catalogAvailabilityFor(preview.tracks, preview.trackAvailability, completed),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                _playlistLink.value = current.copy(preview = null, error = (failure as? SourceFailure)?.message ?: "Не удалось проверить ссылку")
            } finally {
                if (playlistLinkCheckGeneration == generation) {
                    _playlistLink.update { if (it.checking) it.copy(checking = false) else it }
                }
            }
        }
    }

    internal fun submitPlaylistLink() {
        val current = _playlistLink.value
        val preview = current.preview ?: return
        if (current.checking || current.submitting || current.submitted) return
        val options = _transferOptions.value
        if (options.target == PlaylistTransferTarget.ExistingPlaylist && options.playlistId.isNullOrBlank()) return
        enqueuePlaylistTransfer(current, preview, options)
    }

    private fun enqueuePlaylistTransfer(current: PlaylistLinkState, preview: ParsedPlaylistPreview, options: PlaylistTransferOptions) {
        _playlistLink.value = current.copy(submitting = true, error = null)
        viewModelScope.launch {
            try {
                if (options.target == PlaylistTransferTarget.ExistingPlaylist &&
                    !repository.dao.hasPlaylist(checkNotNull(options.playlistId))) throw SourceFailure("Плейлист назначения удалён")
                val id = stagePlaylist(app, preview, options)
                repository.preferences.queuePlaylistImport(id)
                if (!enqueueWelcomeWork(repository)) throw SourceFailure("Другой плейлист уже импортируется")
                _transferResult.value = null
                savedState["playlist_link"] = ""
                savedState["playlist_preview_requested"] = false
                savedState["playlist_request"] = id
                _playlistLink.value = current.copy(submitted = true, requestId = id, error = null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _playlistLink.value = current.copy(error = (failure as? SourceFailure)?.message
                    ?: "Не удалось поставить импорт в очередь. Повторите попытку.")
            }
        }
    }

    internal fun restorePlaylistTransferResult() {
        val id = _playlistLink.value.requestId ?: return
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { readTransferResult(id) }
            if (_playlistLink.value.requestId == id && result != null) {
                _transferResult.value = result.state().copy(paused = false)
            }
        }
    }

    internal fun cancelPlaylistTransfer() {
        val id = _playlistLink.value.requestId ?: return
        if (stoppingTransfer) return
        stoppingTransfer = true
        viewModelScope.launch {
            try {
                WorkManager.getInstance(app).cancelWorkById(UUID.fromString(id)).await()
                catalogImports.cancelLink(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _playlistLink.update { it.copy(error = "Не удалось отменить перенос. Повторите попытку.") }
            } finally {
                stoppingTransfer = false
            }
        }
    }

    internal fun retryPlaylistTransfer() {
        val current = _playlistLink.value
        val id = current.requestId ?: return
        if (current.submitting || _playlistReplacement.value?.busy == true) return
        _playlistLink.value = current.copy(submitting = true, error = null)
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { readTransferResult(id) }
            if (result == null || result.missing.isEmpty()) {
                _playlistLink.value = current.copy(error = "Нет треков для повторного поиска")
                return@launch
            }
            val previous = result.options ?: PlaylistTransferOptions()
            val options = if (previous.target == PlaylistTransferTarget.NewPlaylist && result.accepted.isNotEmpty())
                previous.copy(target = PlaylistTransferTarget.ExistingPlaylist, playlistId = result.destinationPlaylistId)
            else previous
            val preview = ParsedPlaylistPreview(result.provider, result.title, result.missing.sorted().map(result.items::get))
            enqueuePlaylistTransfer(current, preview, options)
        }
    }

    internal fun openPlaylistReplacement(item: CatalogTrack) {
        val query = "${item.artist} ${item.title}".trim().take(200)
        _playlistReplacement.value = PlaylistReplacementState(item, query)
        searchPlaylistReplacement()
    }

    internal fun editPlaylistReplacement(query: String) {
        val state = _playlistReplacement.value ?: return
        replacementJob?.cancel()
        _playlistReplacement.value = state.copy(query = query.take(200), candidates = emptyList(), busy = false, error = null)
    }

    internal fun closePlaylistReplacement() {
        replacementJob?.cancel()
        _playlistReplacement.value = null
    }

    internal fun searchPlaylistReplacement() {
        val current = _playlistReplacement.value ?: return
        if (current.query.isBlank() || current.busy) return
        _playlistReplacement.value = current.copy(busy = true, error = null)
        replacementJob = viewModelScope.launch {
            try {
                val tracks = repository.searchPlaylistReplacement(current.query)
                ensureActive()
                _playlistReplacement.value = current.copy(candidates = tracks,
                    error = "Подходящих записей нет".takeIf { tracks.isEmpty() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _playlistReplacement.value = current.copy(error = failure.message ?: "Не удалось найти запись")
            }
        }
    }

    internal fun acceptPlaylistReplacement(track: Track) {
        val current = _playlistReplacement.value ?: return
        val id = _playlistLink.value.requestId ?: return
        if (current.busy || track !in current.candidates) return
        _playlistReplacement.value = current.copy(busy = true, error = null)
        replacementJob = viewModelScope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    val result = readTransferResult(id) ?: throw SourceFailure("Результат переноса недоступен")
                    val index = result.missing.firstOrNull { result.items[it] == current.item }
                        ?: throw SourceFailure("Песня уже обработана")
                    repository.probePlaylistTrack(track)
                    val duplicate = repository.dao.isTransferDuplicate(result, track)
                    withContext(NonCancellable) {
                        if (!duplicate) repository.dao.commitTransferredTrack(result, track)
                        result.copy(missing = result.missing - index, unavailable = (result.unavailable - 1).coerceAtLeast(0),
                            duplicates = result.duplicates + if (duplicate) 1 else 0,
                            accepted = if (duplicate) result.accepted else result.accepted + track.id)
                            .also { playlistTransferResultJournal(app).write(it) }
                    }
                }
                _transferResult.value = updated.state().copy(paused = false)
                _playlistReplacement.value = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _playlistReplacement.value = current.copy(error = failure.message ?: "Не удалось добавить запись")
            }
        }
    }

    private fun readTransferResult(id: String): CatalogImportCheckpoint? =
        runCatching { playlistTransferResultJournal(app).read() }.getOrNull()?.takeIf { it.playlistId == id }

    internal fun resumePlaylistTransfer() {
        val id = _playlistLink.value.requestId ?: return
        if (catalogImports.state.value.playlistId == id && catalogImports.state.value.paused) catalogImports.resume()
    }

    internal fun reopenPlaylistPreview() {
        val current = _playlistLink.value
        if (current.preview == null || current.submitting) return
        savedState.remove<String>("playlist_request")
        _playlistLink.value = current.copy(submitted = false, requestId = null, error = null)
    }
    fun beginSpotifyLogin()=task {requireOnline();events.openExternalUrl.emit(repository.providers.beginSpotifyLogin())}
    fun handleSpotifyRedirect(uri:String) {
        events.requestedRoute.value="settings"
        task {requireOnline();repository.providers.handleSpotifyRedirect(uri);message.value="Spotify подключён"}
    }
    fun saveYandexToken(token:String)=task {requireOnline();repository.saveYandexToken(token);message.value="Яндекс Музыка подключена"}
    fun logoutProvider(provider:String)=task {
        if(catalogImports.state.value.provider==provider)catalogImports.pause()
        if(_catalog.value.provider==provider)dismissCatalog()
        repository.logoutProvider(provider)
    }
    fun openCatalog(provider:String) {
        if(!PlaylistPlatform.collectionImportEnabled(provider))return
        savedState["catalog_provider"]=provider
        if(catalogPlayback)app.playbackConnection.cancelCatalog(this)
        catalogGeneration++
        catalogJob?.cancel()
        val label = CommonSourceUtils.sourceLabel(provider)
        _catalog.value=CatalogBrowserState(provider=provider,title=label)
        applyCatalogImportState(catalogImports.state.value)
        if(provider!="vk" && !_catalog.value.let {it.importing || it.importPaused})catalogPlaylists()
    }
    internal fun openVkCatalogFromPreview() {
        val current = _playlistLink.value
        val preview = current.preview ?: return
        if (preview.provider != "vk") return
        if (catalogPlayback) app.playbackConnection.cancelCatalog(this)
        catalogGeneration++
        catalogJob?.cancel()
        savedState["catalog_provider"] = "vk"
        savedState["catalog_query"] = current.link
        _catalog.value = CatalogBrowserState(
            provider = "vk",
            title = preview.title,
            query = current.link,
            tracks = preview.tracks,
            hasSearched = true,
            trackAvailability = catalogAvailabilityFor(preview.tracks, preview.trackAvailability),
        )
        applyCatalogImportState(catalogImports.state.value)
    }
    fun dismissCatalog() {savedState["catalog_provider"]="";if(catalogPlayback)app.playbackConnection.cancelCatalog(this);catalogGeneration++;catalogJob?.cancel();_catalog.value=CatalogBrowserState()}
    fun catalogQuery(query:String) {savedState["catalog_query"]=query.take(200);_catalog.value=_catalog.value.copy(query=query.take(200))}
    fun catalogSearch() {
        val provider = _catalog.value.provider
        if (provider == "vk") {
            val raw = _catalog.value.query.trim()
            if (raw.isBlank()) {
                _catalog.value = _catalog.value.copy(error = "Вставьте публичную ссылку на плейлист или профиль VK")
                return
            }
            if (_catalog.value.importing) return
            catalogJob?.cancel()
            _catalog.value = _catalog.value.copy(busy = true, error = null, tracks = emptyList(), playlists = emptyList(), hasSearched = true)
            catalogJob = viewModelScope.launch {
                try {
                    requireOnline()
                    val parsed = PlaylistLink.parse(raw) as? PlaylistLink.Vk
                        ?: throw SourceFailure("Укажите публичную ссылку VK Музыки (например, vk.com/music/playlist/...)")
                    when (val result = repository.vk.loadCollection(parsed.target, preferTracks = false)) {
                        is VkCollectionResult.Playlists -> {
                            ensureActive()
                            if (_catalog.value.provider == "vk") {
                                _catalog.value = _catalog.value.copy(busy = false, title = result.title, playlists = result.items)
                            }
                        }
                        is VkCollectionResult.Tracks -> {
                            ensureActive()
                            val completed = completedDownloadIdsFor(result.preview.tracks)
                            ensureActive()
                            if (_catalog.value.provider == "vk") {
                                _catalog.value = _catalog.value.copy(
                                    busy = false,
                                    title = result.preview.title,
                                    tracks = result.preview.tracks,
                                    error = result.preview.warning,
                                    trackAvailability = catalogAvailabilityFor(result.preview.tracks, result.preview.trackAvailability, completed),
                                )
                            }
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    ensureActive()
                    if (_catalog.value.provider == "vk") {
                        _catalog.value = _catalog.value.copy(busy = false, error = error.message ?: "Не удалось открыть ссылку VK")
                    }
                }
            }
            return
        }
        loadCatalogCollection("Результаты поиска") { selected ->
            val query=_catalog.value.query.trim()
            if(query.isBlank())throw SourceFailure("Введите название трека или исполнителя")
            val items = if(selected=="spotify")repository.providers.spotify.search(query) else repository.providers.yandex.search(query)
            CatalogCollection(items)
        }
    }
    fun catalogLiked()=loadCatalogCollection("Любимые треки") {provider->
        when (provider) {
            "spotify" -> repository.providers.spotify.likedTracksCollection(allowPartial = true)
            "yandex" -> repository.providers.yandex.likedTracksCollection(allowPartial = true)
            else -> throw SourceFailure("Личное избранное VK недоступно без входа. Вставьте публичную ссылку.")
        }
    }
    fun catalogPlaylists() {
        val provider=_catalog.value.provider
        if(provider.isBlank() || _catalog.value.importing)return
        if(provider=="vk"){catalogSearch();return}
        catalogJob?.cancel();_catalog.value=_catalog.value.copy(busy=true,error=null,tracks=emptyList(),playlists=emptyList(),title="Мои плейлисты",hasSearched=false,progress="")
        catalogJob=viewModelScope.launch {
            try {
                requireOnline()
                val result=if(provider=="spotify")repository.providers.spotify.playlistsCollection(allowPartial = true)
                else repository.providers.yandex.playlistsCollection(allowPartial = true)
                ensureActive()
                if(_catalog.value.provider==provider)_catalog.value=_catalog.value.copy(
                    busy=false,
                    playlists=result.items,
                    progress=if(result.truncated)"Показаны первые ${result.items.size} плейлистов" else "",
                )
            } catch(error:CancellationException){throw error}
            catch(error:Exception){ensureActive();if(_catalog.value.provider==provider)_catalog.value=_catalog.value.copy(busy=false,error=error.message?:"Не удалось открыть каталог")}
        }
    }
    fun catalogPlaylist(playlist:CatalogPlaylist)=loadCatalogCollection(playlist.title) {provider->
        if(playlist.provider!=provider)throw SourceFailure("Источник плейлиста изменился")
        when (provider) {
            "spotify" -> repository.providers.spotify.playlistTracksCollection(playlist.id, allowPartial = true)
            "yandex" -> repository.providers.yandex.playlistTracksCollection(playlist.id, allowPartial = true)
            "vk" -> {
                val parsed = PlaylistLink.parse(playlist.pageUrl) as? PlaylistLink.Vk
                    ?: throw SourceFailure("Неверная ссылка плейлиста VK")
                CatalogCollection(repository.vk.playlistPreview(parsed.target).tracks)
            }
            else -> throw SourceFailure("Неизвестный источник")
        }
    }
    private fun loadCatalogCollection(title:String,fetch:suspend(String)->CatalogCollection<CatalogTrack>) {
        val provider=_catalog.value.provider
        if(provider.isBlank() || _catalog.value.importing)return
        catalogJob?.cancel();_catalog.value=_catalog.value.copy(busy=true,error=null,tracks=emptyList(),playlists=emptyList(),title=title,hasSearched=true,progress="")
        catalogJob=viewModelScope.launch {
            try {
                requireOnline()
                val result=fetch(provider)
                ensureActive()
                val completed = completedDownloadIdsFor(result.items)
                ensureActive()
                if(_catalog.value.provider==provider) {
                    val notices = buildList {
                        if (result.truncated) add("Показаны первые ${result.items.size} треков")
                        if (result.omittedCount > 0) add("Пропущено недоступных или удалённых треков: ${result.omittedCount}")
                    }
                    _catalog.value=_catalog.value.copy(
                        busy=false,
                        tracks=result.items,
                        progress=notices.joinToString(" · "),
                        trackAvailability = catalogAvailabilityFor(result.items, completedIds = completed),
                    )
                }
            }
            catch(error:CancellationException){throw error}
            catch(error:Exception){ensureActive();if(_catalog.value.provider==provider)_catalog.value=_catalog.value.copy(busy=false,error=error.message?:"Не удалось открыть треки")}
        }
    }
    private suspend fun playableCatalogTrack(item:CatalogTrack):Track {
        requireOnline()
        val route = DownloadAndPlaybackPolicy.route(item.provider, DownloadAndPlaybackPolicy.Scenario.CONNECTIONS)
        if (route.directSource == "yandex") return repository.prepareYandexCatalogTrack(item)
        if (route.directSource == "vk") {
            repository.vk.playableOrNull(item)?.let { return it }
        }
        return CatalogMatcher.resolve(
            item,
            DownloadAndPlaybackPolicy.searchers(
                route.fallbackSources,
                youtube = repository.youtube::search,
                soundCloud = repository.soundCloud::search,
                lmusic = { q -> repository.searchExtra("lmusic", q) },
            ),
        ) { repository.resolve(it); Unit }
    }
    fun playCatalogTrack(item:CatalogTrack) {
        if(_catalog.value.busy || _catalog.value.importing || _catalog.value.provider!=item.provider)return
        val generation=catalogGeneration
        _catalog.value=_catalog.value.copy(busy=true,progress="Подбираем доступное аудио…",error=null)
        catalogPlayback=true
        app.playbackConnection.selectCatalog(this,
            load={sourceDeadline(20_000,"Источник не ответил. Повторите поиск"){playableCatalogTrack(item)}},
            onFailure={error->
                val knownKey = if (item.provider == "yandex-public") "yandex:${item.id}" else item.key
                val hasCompletedDownload = item.key in completedDownloadIds.value || knownKey in completedDownloadIds.value
                val isUnavailable = !hasCompletedDownload &&
                    classifyAvailabilityFailure(error, offline = false) == TrackAvailability.UNAVAILABLE
                if (isUnavailable) {
                    repository.availability.recordPlaybackOutcome(
                        item.key,
                        TrackAvailability.UNAVAILABLE,
                        error.message.orEmpty().ifBlank { "Недоступен в источнике" },
                    )
                }
                updateCatalog(generation){
                    it.copy(
                        error = error.message ?: "Аудио для этой записи не найдено",
                        trackAvailability = if (isUnavailable) it.trackAvailability + (item.key to TrackAvailability.UNAVAILABLE) else it.trackAvailability,
                    )
                }
            },
            onComplete={catalogPlayback=false;updateCatalog(generation){it.copy(busy=false,progress="")}})
    }
    fun importCatalog() {
        val state=_catalog.value
        if(!PlaylistPlatform.collectionImportEnabled(state.provider) || state.importing || state.busy || state.tracks.isEmpty())return
        val importable = importableCatalogTracks(state)
        if(importable.isEmpty())return
        if(catalogImports.state.value.let {it.importing || it.paused}) {
            _catalog.value=state.copy(error="Сначала продолжите или завершите текущий импорт в настройках")
            return
        }
        catalogImports.start(state.provider,state.title,importable)
    }
    fun pauseCatalogImport() {catalogImports.pause()}
    fun resumeCatalogImport() {catalogImports.resume()}
    fun discardCatalogImport() {catalogImports.discard()}
    private fun applyCatalogImportState(state:CatalogImportState) {
        if(state.provider.isBlank() || state.provider!=_catalog.value.provider)return
        _catalog.value=_catalog.value.copy(importing=state.importing,importPaused=state.paused,
            progress=if(state.importing || state.paused)"${state.title}: добавлено ${state.completed}; недоступно ${state.unavailable}; всего ${state.total}" else "",
            error=state.error)
    }
    private suspend fun completedDownloadIdsFor(items: List<CatalogTrack>): Set<String> {
        if (items.isEmpty()) return emptySet()
        val ids = buildList(items.size * 2) {
            for (item in items) {
                add(item.key)
                if (item.provider == "yandex-public") add("yandex:${item.id}")
            }
        }.distinct()
        return withContext(Dispatchers.IO) {
            ids.chunked(900).flatMap { repository.dao.completedDownloads(it) }
                .mapTo(HashSet()) { it.trackId }
        }
    }
    private fun catalogAvailabilityFor(
        items: List<CatalogTrack>,
        providerMap: Map<String, TrackAvailability> = emptyMap(),
        completedIds: Set<String> = completedDownloadIds.value,
    ): Map<String, TrackAvailability> = resolveCatalogAvailability(
        items = items,
        providerMap = providerMap,
        known = repository.availability.statuses.value,
        completedDownloadIds = completedIds,
    )
    private fun updateCatalog(generation:Long,change:(CatalogBrowserState)->CatalogBrowserState) {
        if(generation==catalogGeneration)_catalog.value=change(_catalog.value)
    }
    override fun onCleared() {credentialDraft.value="";app.playbackConnection.cancelCatalog(this);super.onCleared()}
}

internal fun resolveCatalogAvailability(
    items: List<CatalogTrack>,
    providerMap: Map<String, TrackAvailability> = emptyMap(),
    known: Map<String, TrackAvailabilityRecord> = emptyMap(),
    completedDownloadIds: Set<String> = emptySet(),
    now: Long = System.currentTimeMillis(),
): Map<String, TrackAvailability> {
    val result = LinkedHashMap<String, TrackAvailability>(items.size)
    for (item in items) {
        val knownKey = if (item.provider == "yandex-public") "yandex:${item.id}" else item.key
        if (item.key in completedDownloadIds || knownKey in completedDownloadIds) {
            result[item.key] = TrackAvailability.AVAILABLE
            continue
        }
        val hasFallback = DownloadAndPlaybackPolicy.fallbackSources(
            item.provider,
            DownloadAndPlaybackPolicy.Scenario.CONNECTIONS,
            item.id,
        ).isNotEmpty()
        val metadataStatus = item.availability?.takeUnless { hasFallback && it == TrackAvailability.UNAVAILABLE }
        val knownRecord = known[item.key] ?: known[knownKey]
        val knownStatus = knownRecord
            ?.takeIf { isAvailabilityRecordFresh(it, now) }
            ?.status
            ?.takeIf { it == TrackAvailability.AVAILABLE || it == TrackAvailability.UNAVAILABLE }
        val resolved = providerMap[item.key] ?: metadataStatus ?: knownStatus
        if (resolved != null) result[item.key] = resolved
    }
    return result
}
