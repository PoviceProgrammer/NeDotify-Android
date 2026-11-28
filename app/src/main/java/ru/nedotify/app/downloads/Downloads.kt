package ru.nedotify.app.downloads

import android.content.Context
import kotlinx.coroutines.channels.Channel
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.DatabaseProvider
import androidx.work.*
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.*
import ru.nedotify.app.data.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun canScheduleDownload(state: String?): Boolean =
    state !in setOf("complete", "queued", "preparing", "downloading", "removing", "remove_failed")

internal fun canScheduleDownload(track: Track, state: String?): Boolean =
    canDownloadTrack(track) && canScheduleDownload(state)

/** Independent tracks never wait behind another track's cancellation or disk cleanup. */
internal class DownloadCommandLocks {
    private val locks=ConcurrentHashMap<String,Mutex>()
    fun forTrack(id:String)=locks.getOrPut(id){Mutex()}
}

@UnstableApi
class Downloads(private val context:Context,val repository:LibraryRepository,private val scope:CoroutineScope,
    database:DatabaseProvider) {
    val storage by lazy {DownloadStorage(context,repository.network,database)}
    private val work get()=WorkManager.getInstance(context)
    private val commandLocks=DownloadCommandLocks()
    private fun commandLock(id:String)=commandLocks.forTrack(id)
    private val trackLocks=ConcurrentHashMap<String,Mutex>()
    private val packageIndexLock = Mutex()
    internal val exportSlot = Semaphore(1)
    internal val exportWork get() = work.getWorkInfosByTagFlow(EXPORT_TAG)
    private val exportMessageQueue = Channel<String>(Channel.UNLIMITED)
    internal val exportMessages = exportMessageQueue.receiveAsFlow()
    val slots=Semaphore(2)
    val offlineReads=OfflineReadLeases()
    fun trackLock(id:String)=trackLocks.getOrPut(id){Mutex()}
    private val dao get()=repository.dao
    val errors=MutableSharedFlow<String>(extraBufferCapacity=1)
    init {
        context.getSystemService(android.app.NotificationManager::class.java).createNotificationChannel(
            android.app.NotificationChannel("music-downloads","Загрузка музыки",android.app.NotificationManager.IMPORTANCE_LOW))
        context.getSystemService(android.app.NotificationManager::class.java).createNotificationChannel(
            android.app.NotificationChannel(EXPORT_CHANNEL,"Сохранение аудиофайлов",android.app.NotificationManager.IMPORTANCE_DEFAULT))
        scope.launch {
            guard { reconcile() }
            guard { removeOrphanPackages() }
        }
        scope.launch {repository.preferences.appearance.map {it.offline}.distinctUntilChanged().collect {if(it)guard {pauseAll()}}}
        scope.launch {
            val finished = exportWork.map { rows -> rows.filter { it.state.isFinished }.map { it.id }.toSet() }
            finished.distinctUntilChanged().collect {
                guard {
                    exportSlot.withPermit {
                        withContext(Dispatchers.IO) {
                            AudioFileExporter(context).reapPublications { id ->
                                work.getWorkInfoById(id).awaitResult()?.state?.isFinished != false
                            }
                        }
                    }
                }
            }
        }
    }
    private suspend fun guard(action:suspend ()->Unit) {
        try {action()}
        catch(cancelled:CancellationException){throw cancelled}
        catch(error:Exception){android.util.Log.e("NeDotify","Download state recovery failed",error);errors.emit("Не удалось восстановить загрузки. Откройте библиотеку и повторите действие")}
    }
    private fun request(record:OfflineDownload):OneTimeWorkRequest {
        val builder=if(record.state=="removing")OneTimeWorkRequestBuilder<RemoveDownloadWorker>() else OneTimeWorkRequestBuilder<TrackDownloadWorker>()
        builder.setId(UUID.fromString(record.generation)).setInputData(workDataOf("trackId" to record.trackId))
            .addTag(TAG).addTag(name(record.trackId)).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS)
        if(record.state!="removing")builder.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresStorageNotLow(true).build())
        if (record.state != "removing" && record.retryNotBefore > 0) {
            val delay = (record.retryNotBefore - System.currentTimeMillis()).coerceAtLeast(0)
            builder.setInitialDelay(delay, TimeUnit.MILLISECONDS)
        }
        return builder.build()
    }
    private suspend fun putAndSchedule(record: OfflineDownload) {
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            packageIndexLock.withLock { dao.putDownload(record) }
            try {
                work.enqueueUniqueWork(name(record.trackId), ExistingWorkPolicy.REPLACE, request(record)).result.awaitResult()
            } catch (error: Exception) {
                val removing = record.state == "removing"
                val failed = if (removing) "remove_failed" else "failed"
                val message = if (removing) "Не удалось запланировать удаление. Повторите удаление"
                    else "Не удалось запланировать загрузку. Нажмите «Повторить»"
                dao.downloadState(record.trackId, record.generation, failed, message)
                throw SourceFailure(message).also { it.initCause(error) }
            }
        }
    }

    internal suspend fun deferRetry(record: OfflineDownload, notBefore: Long, attempts: Int, message: String): Boolean {
        val next = record.copy(generation = UUID.randomUUID().toString(), state = "queued",
            retryNotBefore = notBefore, retryAttempts = attempts)
        return withContext(NonCancellable) {
            if (dao.deferDownload(next.trackId, record.generation, next.generation, notBefore, attempts, message) == 0) {
                val current = dao.download(next.trackId)
                if (current == null || current.generation != record.generation ||
                    current.state in setOf("paused", "removing", "remove_failed", "complete")) {
                    return@withContext true
                }
                android.util.Log.w("NeDotify", "Could not defer download retry for ${next.trackId} in state ${current.state}")
                if (current.state != "failed") {
                    dao.downloadState(next.trackId, record.generation, "failed", message)
                }
                return@withContext false
            }
            try {
                work.enqueueUniqueWork(name(next.trackId), ExistingWorkPolicy.APPEND_OR_REPLACE, request(next)).result.awaitResult()
                true
            } catch (error: Exception) {
                android.util.Log.w("NeDotify", "Could not schedule a delayed download retry", error)
                dao.downloadState(next.trackId, next.generation, "failed",
                    "Не удалось запланировать повторную загрузку")
                false
            }
        }
    }

    internal suspend fun requestAudioExport(id: String) = commandLock(id).withLock {
        val download = dao.download(id)
        if (download?.state !in setOf("complete", "queued", "preparing", "downloading"))
            throw SourceFailure(download?.error?.takeIf(String::isNotBlank) ?: "Сначала скачайте трек для офлайн-прослушивания")
        val request = OneTimeWorkRequestBuilder<ExportAudioWorker>()
            .setInputData(workDataOf("trackId" to id))
            .addTag(EXPORT_TAG).addTag(EXPORT_TRACK_PREFIX + id)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .build()
        work.enqueueUniqueWork(exportName(id), ExistingWorkPolicy.KEEP, request).result.awaitResult()
    }

    internal suspend fun cancelAudioExport(id: String) = commandLock(id).withLock {
        cancelAudioExportLocked(id)
    }

    private suspend fun cancelAudioExportLocked(id: String) {
        work.cancelUniqueWork(exportName(id)).result.awaitResult()
    }

    internal fun reportAudioExport(operationId: UUID, title: String, message: String) {
        exportMessageQueue.trySend(message)
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        try {
            val open = android.app.PendingIntent.getActivity(context, 0,
                android.content.Intent(context, ru.nedotify.app.MainActivity::class.java),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = androidx.core.app.NotificationCompat.Builder(context, EXPORT_CHANNEL)
                .setSmallIcon(ru.nedotify.app.R.drawable.ic_nedotify)
                .setContentTitle(title).setContentText(message)
                .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(message))
                .setContentIntent(open).setAutoCancel(true).build()
            manager.notify(operationId.toString(), 1, notification)
        } catch (_: SecurityException) {
            // Android can revoke notification permission while an export is running.
        }
    }

    suspend fun enqueue(track:Track)=commandLock(track.id).withLock {
        if(repository.preferences.appearance.first().offline)throw SourceFailure("Отключите офлайн-режим, чтобы скачать трек")
        if(track.localUri.isNotBlank())throw SourceFailure("Этот файл уже находится на устройстве")
        if(!canDownloadTrack(track))throw SourceFailure("Для этого трека загрузка недоступна")
        reconcileTrack(track.id)
        val old=dao.download(track.id)
        if (!canScheduleDownload(old?.state)) return@withLock
        repository.prepareDownload(track)
        val record=OfflineDownload(track.id,UUID.randomUUID().toString(),bytes=old?.bytes?:0)
        try {putAndSchedule(record)}
        catch(error:android.database.sqlite.SQLiteConstraintException) {
            // The track was deleted while the download was queued: the row of the download
            // would have no track to belong to. A raw constraint error is not a user message.
            throw SourceFailure("Трек удалён из библиотеки").also { it.initCause(error) }
        }
    }
    suspend fun pause(id:String)=commandLock(id).withLock {pauseLocked(id)}
    private suspend fun pauseLocked(id:String) {
        val old=dao.download(id)?:return
        // A worker can finish between reading this row and changing its state.
        if(dao.pauseDownload(id,old.generation,UUID.randomUUID().toString())==0)return
        work.cancelUniqueWork(name(id)).result.awaitResult()
    }
    suspend fun pauseAll() {dao.allDownloads().forEach {pause(it.trackId)}}
    internal suspend fun exportAudioFile(id: String, operationId: UUID) = trackLock(id).withLock {
        val saved = dao.download(id)?.takeIf { it.state == "complete" && it.uri.isNotBlank() }
            ?: throw SourceFailure("Сначала скачайте трек для офлайн-прослушивания")
        val track = dao.track(id) ?: throw SourceFailure("Трек отсутствует")
        val offline = repository.preferences.appearance.first().offline
        val disk = withContext(Dispatchers.IO) { storage }
        val free = withContext(Dispatchers.IO) { disk.freeBytes() } ?: throw FreeSpaceUnknownException()
        if (!freeSpaceSufficient(free, maxOf(MIN_FREE_BYTES, saved.bytes * 2))) throw diskFullFailure()
        AudioFileExporter(context).export(track, OfflineAsset(id, saved.uri, saved.mimeType, saved.generation), disk, offline, operationId)
    }
    suspend fun resume(id:String) {val track=dao.track(id)?:throw SourceFailure("Трек отсутствует");enqueue(track)}
    suspend fun remove(id:String):String?=commandLock(id).withLock {
        cancelAudioExportLocked(id)
        reconcileTrack(id)
        val old=dao.download(id)?:return@withLock null
        if (old.state == "removing") return@withLock old.generation
        val record=old.copy(generation=UUID.randomUUID().toString(),state="removing",error="",updatedAt=System.currentTimeMillis())
        putAndSchedule(record)
        record.generation
    }
    /** Keep the command lock through deletion so a new worker cannot recreate the package. */
    suspend fun deleteTrack(id:String)=commandLock(id).withLock {
        withContext(NonCancellable) {
            cancelAudioExportLocked(id)
            val old = dao.download(id)
            val removal = old?.copy(generation=UUID.randomUUID().toString(),state="removing")
            if (removal != null) dao.putDownload(removal)
            try {
                if (removal != null) work.cancelUniqueWork(name(id)).result.awaitResult()
                trackLock(id).withLock {
                    offlineReads.withRemoval(id) {
                        withContext(Dispatchers.IO) {
                            if (java.io.File(context.filesDir, "offline-media").isDirectory) storage.remove(id)
                        }
                    }
                    repository.deleteTrack(id)
                }
            } catch(error:Exception) {
                if (removal != null)
                    dao.downloadState(id,removal.generation,"remove_failed","Не удалось удалить файлы. Повторите удаление")
                throw SourceFailure("Не удалось удалить файлы трека. Повторите удаление").also {it.initCause(error)}
            }
        }
    }
    /** Recover even the crash window between the Room transaction and WorkManager enqueue. */
    suspend fun reconcile() {
        for(snapshot in dao.allDownloads()) commandLock(snapshot.trackId).withLock {
            guard { reconcileTrack(snapshot.trackId) }
        }
    }

    /** Called with the command lock held. A running worker owns the track lock. */
    private suspend fun reconcileTrack(id: String) {
        val lock = trackLock(id)
        if (!lock.tryLock()) return
        try {
            val record = dao.download(id) ?: return
            if (record.state !in setOf("queued", "preparing", "downloading", "removing")) return
            val info = try { work.getWorkInfoById(UUID.fromString(record.generation)).awaitResult() }
                catch (_: IllegalArgumentException) { null }
            if (info == null) {
                val state = if (record.state == "removing") "removing" else "queued"
                putAndSchedule(record.copy(generation = UUID.randomUUID().toString(), state = state))
            } else if (info.state.isFinished) {
                if (record.state == "removing")
                    dao.downloadState(id, record.generation, "remove_failed", "Удаление прервано. Повторите удаление")
                else dao.downloadState(id, record.generation, "failed", "Загрузка прервана. Нажмите «Повторить»")
            } else if (info.state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED)) {
                dao.downloadInterrupted(id, record.generation)
            }
        } finally {
            lock.unlock()
        }
    }

    private suspend fun removeOrphanPackages() = withContext(Dispatchers.IO) {
        if (java.io.File(context.filesDir, "offline-media").isDirectory) {
            packageIndexLock.withLock {
                val retained = dao.allDownloads().mapTo(HashSet()) { downloadPrefix(it.trackId) }
                storage.removeOrphanPackages(retained)
            }
        }
    }
    companion object {
        const val TAG="nedotify-downloads"
        internal const val EXPORT_TAG = "nedotify-audio-exports"
        private const val EXPORT_CHANNEL = "music-audio-exports"
        internal const val EXPORT_TRACK_PREFIX = "export-track:"
        private fun exportName(id: String) = "export-" + name(id)
        fun name(id:String)="download-"+downloadPrefix(id).removeSuffix("|")
    }
}

suspend fun <T> ListenableFuture<T>.awaitResult():T=suspendCancellableCoroutine {continuation->
    addListener({try {if(continuation.isActive)continuation.resume(get())}
        catch(error:ExecutionException){if(continuation.isActive)continuation.resumeWithException(error.cause?:error)}
        catch(error:Exception){if(continuation.isActive)continuation.resumeWithException(error)}},Runnable::run)
    continuation.invokeOnCancellation {cancel(false)}
}
