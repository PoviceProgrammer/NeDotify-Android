package ru.nedotify.app.ui.state

import android.app.Application
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.*
import java.time.YearMonth

data class YourSoundUiState(
    val loading: Boolean = true,
    val profile: YourSoundProfile = YourSoundProfile(),
    val error: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileViewModel(application:Application,savedState:SavedStateHandle):FeatureViewModel(application,savedState) {
    val profile=repository.preferences.profile.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),UserProfile())
    private val _profileSave=MutableStateFlow(ProfileSaveState())
    val profileSave=_profileSave.asStateFlow()
    private val _reportPeriod=MutableStateFlow(runCatching {ReportPeriod.valueOf(savedState.get<String>("report_period")?:"WEEK")}.getOrDefault(ReportPeriod.WEEK))
    val reportPeriod=_reportPeriod.asStateFlow()
    private val reportRetry=MutableStateFlow(0)
    private val annualYear = savedState.getStateFlow<Int?>("annual_report_year", null)
    private val annualRetry = MutableStateFlow(0)
    private val recapMonth = savedState.getStateFlow<String?>("recap_month", null)
    private val recapRetry = MutableStateFlow(0)
    private val summaryRetry = MutableStateFlow(0)
    private val yourSoundRefresh = MutableStateFlow(0)
    private val _artistAvatars = MutableStateFlow<Map<String, ResolvedArtistAvatar>>(emptyMap())
    val artistAvatars: StateFlow<Map<String, ResolvedArtistAvatar>> = _artistAvatars.asStateFlow()
    private val inFlightAvatars = mutableSetOf<String>()
    private val avatarSemaphore = Semaphore(3)

    val dislikedTracks: StateFlow<List<DislikedTrackRow>> = repository.dao.observeDislikedTracks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val yourSound: StateFlow<YourSoundUiState> = combine(
        repository.dao.observeYourSoundChanges(SimpleSQLiteQuery("SELECT 1")).conflate(),
        repository.preferences.tasteArtistFrequencies,
        yourSoundRefresh,
    ) { _, frequencies, _ -> frequencies }
        .mapLatest { frequencies ->
            val now = System.currentTimeMillis()
            val config = WaveRankingConfig()
            val waveLibrary = repository.dao.waveLibrary(now, config)
            val candidates = repository.dao.allDiscoveryCandidates(now)
            val profile = YourSoundCalculator.compute(waveLibrary, candidates, frequencies, now, config)
            YourSoundUiState(loading = false, profile = profile)
        }
        .catch { error ->
            emit(YourSoundUiState(loading = false, error = error.message ?: "Не удалось загрузить профиль вкуса"))
        }
        .flowOn(Dispatchers.IO)
        .onEach { state ->
            if (!state.loading && state.profile.shades.isNotEmpty()) {
                warmArtistAvatars(state.profile.shades, forceRefresh = false)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), YourSoundUiState())
    val listeningSummary = summaryRetry.flatMapLatest {
        ListeningReports(repository.dao).observeSummary()
            .map { Result.success(it) }
            .catch { emit(Result.failure(it)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    private val reportClock=flow {
        while(currentCoroutineContext().isActive) {
            val zone=java.time.ZoneId.systemDefault()
            emit(java.time.LocalDate.now(zone) to zone);delay(60_000)
        }
    }.distinctUntilChanged()
    @OptIn(ExperimentalCoroutinesApi::class)
    val report=reportPeriod.flatMapLatest {period->
        combine(reportRetry,reportClock) {_,time->time}
            .flatMapLatest {time->ListeningReports(repository.dao).observe(period,System.currentTimeMillis(),time.second,evaluationNow=System::currentTimeMillis)
                .map {ReportState(busy=false,report=it)}
                .catch {error->emit(ReportState(busy=false,error=error.message?:"Не удалось загрузить отчёт"))}}
            .onStart {emit(ReportState())}
    }
        .flowOn(Dispatchers.IO).stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),ReportState())
    internal val annualReport = combine(annualYear, annualRetry) { year, _ -> year }
        .flatMapLatest { year ->
            reportClock.flatMapLatest { (_, zone) ->
                ListeningReports(repository.dao).observeYear(year, zone, System::currentTimeMillis)
                    .map { AnnualReportState(year, report = it) }
                    .catch { emit(AnnualReportState(year, failed = true)) }
            }.onStart { emit(AnnualReportState(year)) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), AnnualReportState())
    internal val monthlyReport = combine(recapMonth, recapRetry) { saved, _ ->
        saved?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
    }.flatMapLatest { month ->
        reportClock.flatMapLatest { (_, zone) ->
            ListeningReports(repository.dao).observeMonth(month, zone, System::currentTimeMillis)
                .map { MonthlyReportState(month, report = it) }
                .catch { emit(MonthlyReportState(month, failed = true)) }
        }.onStart { emit(MonthlyReportState(month)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), MonthlyReportState())

    fun updateProfile(name:String,bio:String) {
        if(_profileSave.value.busy)return
        val revision=_profileSave.value.revision
        val draft=ProfileDraft.of(name,bio)
        if(!draft.valid) {_profileSave.value=ProfileSaveState(error=draft.error,revision=revision);return}
        _profileSave.value=ProfileSaveState(busy=true,revision=revision)
        viewModelScope.launch {
            try {repository.preferences.profile(draft.name,draft.bio);_profileSave.value=ProfileSaveState(revision=revision+1)}
            catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){_profileSave.value=ProfileSaveState(error=error.message?:"Не удалось сохранить профиль",revision=revision)}
        }
    }
    fun selectAvatar() {events.requestAvatar.tryEmit(Unit)}
    fun removeAvatar()=task {
        val previous=repository.preferences.profile.first().avatarUri
        repository.preferences.removeAvatar();releaseDocumentIfUnused(previous)
    }
    fun attachAvatar(uri:Uri)=task {
        val previous=repository.preferences.profile.first().avatarUri
        try {withContext(Dispatchers.IO) {
            if(uri.scheme!="content")throw SourceFailure("Выберите изображение через системное окно")
            val resolver=repository.context.contentResolver
            if(resolver.getType(uri)?.startsWith("image/")!=true)throw SourceFailure("Выберите изображение")
            resolver.openAssetFileDescriptor(uri,"r")?.use {}?:throw SourceFailure("Не удалось открыть изображение")
            repository.preferences.avatar(uri.toString())
        }} finally {withContext(NonCancellable) {releaseDocumentIfUnused(previous);releaseDocumentIfUnused(uri.toString())}}
    }
    fun selectReportPeriod(period:ReportPeriod) {savedState["report_period"]=period.name;_reportPeriod.value=period}
    fun retryReport() {reportRetry.value++}
    fun retryListeningSummary() { summaryRetry.value++ }
    internal fun selectAnnualYear(year: Int) { savedState["annual_report_year"] = year }
    internal fun retryAnnualReport() { annualRetry.value++ }
    internal fun selectRecapMonth(month: YearMonth) { savedState["recap_month"] = month.toString() }
    internal fun retryMonthlyReport() { recapRetry.value++ }

    fun setArtistFrequency(artistKey: String, frequency: ArtistTasteFrequency) = task {
        repository.preferences.setArtistTasteFrequency(artistKey, frequency)
    }

    fun removeDislikedTrack(recordingId: Long) = task {
        repository.dao.undoWaveDislike(recordingId, System.currentTimeMillis())
    }

    fun restoreDislikedTrack(recordingId: Long) = task {
        repository.dao.reblockWaveRecording(recordingId, System.currentTimeMillis())
    }

    fun resetTastePreferences() = task {
        repository.preferences.clearArtistTasteFrequencies()
        events.postMessage("Настройки вкуса сброшены")
    }

    fun refreshYourSound() {
        viewModelScope.launch {
            repository.musicCatalog.clearArtistAvatarCache()
            inFlightAvatars.clear()
            _artistAvatars.value = emptyMap()
            yourSoundRefresh.value++
            val currentArtists = yourSound.value.profile.shades
            if (currentArtists.isNotEmpty()) warmArtistAvatars(currentArtists, forceRefresh = true)
            events.postMessage("Данные профиля обновлены")
        }
    }

    suspend fun resolveArtistDestination(artist: YourSoundArtist): CatalogKey? {
        _artistAvatars.value[artist.artistKey]?.catalogKey?.let { return it }
        repository.musicCatalog.cachedArtistAvatar(artist.name)?.catalogKey?.let { return it }
        val resolved = repository.musicCatalog.resolveArtistAvatar(artist.name)
        if (resolved.avatarUrl.isNotBlank() || resolved.catalogKey != null) {
            _artistAvatars.update { it + (artist.artistKey to resolved) }
        }
        if (resolved.catalogKey != null) return resolved.catalogKey
        val trackId = artist.sampleTrackId ?: return null
        return repository.musicCatalog.artistKeyForTrack(trackId, artist.name)
    }

    suspend fun artistTracksForFallbackPlayback(artistKey: String): List<Track> = withContext(Dispatchers.IO) {
        repository.dao.allTracks().filter { HomeRecordingIdentity.artistKey(it) == artistKey }
    }

    private fun warmArtistAvatars(artists: List<YourSoundArtist>, forceRefresh: Boolean) {
        viewModelScope.launch {
            val (seed, missing) = withContext(Dispatchers.IO) {
                val seedMap = mutableMapOf<String, ResolvedArtistAvatar>()
                val toFetch = mutableListOf<YourSoundArtist>()
                for (artist in artists) {
                    val cached = if (forceRefresh) null else repository.musicCatalog.cachedArtistAvatar(artist.name)
                    if (cached != null) {
                        seedMap[artist.artistKey] = cached
                    } else {
                        toFetch += artist
                    }
                }
                seedMap to toFetch
            }
            if (seed.isNotEmpty()) _artistAvatars.update { seed + it }
            for (artist in missing) {
                if (!forceRefresh && (artist.artistKey in _artistAvatars.value || artist.artistKey in inFlightAvatars)) {
                    continue
                }
                inFlightAvatars += artist.artistKey
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        avatarSemaphore.withPermit {
                            val resolved = repository.musicCatalog.resolveArtistAvatar(artist.name, forceRefresh = forceRefresh)
                            _artistAvatars.update { it + (artist.artistKey to resolved) }
                        }
                    } finally {
                        withContext(Dispatchers.Main.immediate) { inFlightAvatars -= artist.artistKey }
                    }
                }
            }
        }
    }
}
