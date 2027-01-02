package ru.nedotify.app.ui.state

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import ru.nedotify.app.data.*
import ru.nedotify.app.downloads.Downloads
import ru.nedotify.app.ui.*

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DownloadsViewModel(application:Application,savedState:SavedStateHandle):FeatureViewModel(application,savedState) {
    private val downloadsManager get()=app.downloads
    val exportMessages = downloadsManager.exportMessages
    val downloads=repository.dao.downloads().stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
    val downloadStates=downloads.map {rows->rows.associate {it.download.trackId to it.download.state}}.distinctUntilChanged()
        .stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyMap())
    val downloadProgress = downloads.map { rows -> rows.associate { it.download.trackId to it.download.percent } }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    private val runningExports = downloadsManager.exportWork.map { work ->
        work.filterNot { it.state.isFinished }.mapNotNull { info ->
            info.tags.firstOrNull { it.startsWith(Downloads.EXPORT_TRACK_PREFIX) }
                ?.removePrefix(Downloads.EXPORT_TRACK_PREFIX)?.let { it to info }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private fun isExporting(work: WorkInfo) =
        work.state == WorkInfo.State.RUNNING && work.progress.getBoolean("exporting", false)
    val exporting = runningExports.map { work -> work.firstOrNull { isExporting(it.second) }?.first }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val activeExportIds: StateFlow<Set<String>> = runningExports.map { work -> work.map { it.first }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    val waitingForExport: StateFlow<Set<String>> = downloadsManager.pendingExports

    init {viewModelScope.launch {downloadsManager.errors.collect(events::postMessage)}}
    fun download(track:Track)=task {events.requestNotifications.tryEmit(Unit);downloadsManager.enqueue(track)}
    fun downloadAll(tracks: List<Track>) = task {
        if (tracks.isEmpty()) return@task
        events.requestNotifications.tryEmit(Unit)
        downloadsManager.enqueueAll(tracks)
    }
    fun pauseDownload(id:String)=task {downloadsManager.pause(id)}
    fun resumeDownload(id:String)=task {events.requestNotifications.tryEmit(Unit);downloadsManager.resume(id)}
    fun exportDownload(id: String) = task {
        events.requestNotifications.tryEmit(Unit)
        downloadsManager.requestAudioExport(id)
    }

    fun downloadAudioFile(track: Track) = task {
        events.requestNotifications.tryEmit(Unit)
        executeDownloadAudioFile(
            track = track,
            isAlreadyComplete = { repository.dao.download(track.id)?.state == "complete" },
            enqueueDownload = { downloadsManager.enqueue(it) },
            requestExport = { downloadsManager.requestAudioExport(it) },
            postMessage = { events.postMessage(it) },
        )
    }

    fun cancelExportWait(id: String) = task { downloadsManager.cancelAudioExport(id) }

    fun removeDownload(id: String) = task {
        executeRemoveDownload(
            id = id,
            prepareForOfflineRemoval = { app.playbackConnection.prepareForOfflineRemoval(it) },
            startRemoval = { downloadsManager.remove(it) },
            awaitRemoval = { generation ->
                (withTimeoutOrNull(30_000) {
                    // A missing Room row is the successful result of removing a download.
                    val row = repository.dao.observeDownload(id)
                        .first { it == null || it.generation != generation || it.state != "removing" }
                    Result.success(row)
                } ?: throw SourceFailure("Удаление занимает больше времени. Проверьте состояние в разделе «Загрузки»")).getOrThrow()
            },
            replaceTrackOnline = {
                repository.dao.track(id)?.let { app.playbackConnection.replaceTrack(it, null) }
            },
            onRemoved = { events.postMessage("Скачанный файл удалён") },
        )
    }
}

internal suspend fun executeDownloadAudioFile(
    track: Track,
    isAlreadyComplete: suspend () -> Boolean,
    enqueueDownload: suspend (Track) -> Unit,
    requestExport: suspend (String) -> Unit,
    postMessage: (String) -> Unit,
) {
    val alreadySaved = isAlreadyComplete()
    if (!alreadySaved) {
        enqueueDownload(track)
    }
    requestExport(track.id)
    if (!alreadySaved) {
        postMessage("Аудиофайл будет сохранён после загрузки. Ожидание можно отменить в разделе «Загрузки».")
    }
}

/**
 * Detaches any active offline playback unconditionally before and right after transitioning
 * the track to `"removing"`, eliminating the 99%->100% completion window that previously
 * skipped `prepareForOfflineRemoval` and triggered a 12-second `OfflineReadLeaseTimeoutException`.
 */
internal suspend fun executeRemoveDownload(
    id: String,
    prepareForOfflineRemoval: suspend (String) -> Unit,
    startRemoval: suspend (String) -> String?,
    awaitRemoval: suspend (generation: String) -> OfflineDownload?,
    replaceTrackOnline: suspend (String) -> Unit,
    onRemoved: () -> Unit,
) {
    prepareForOfflineRemoval(id)
    val generation = startRemoval(id) ?: return
    try {
        prepareForOfflineRemoval(id)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Removal is already scheduled in Room; RemoveDownloadWorker will enforce the lease.
    }
    val result = awaitRemoval(generation)
    if (result == null) {
        replaceTrackOnline(id)
        onRemoved()
    } else if (result.generation == generation) {
        throw SourceFailure(result.error.ifBlank { "Не удалось удалить файл. Повторите удаление" })
    }
}
