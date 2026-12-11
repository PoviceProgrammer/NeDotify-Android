package ru.nedotify.app.ui.state

import android.app.Application
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.*
import java.time.YearMonth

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
}
