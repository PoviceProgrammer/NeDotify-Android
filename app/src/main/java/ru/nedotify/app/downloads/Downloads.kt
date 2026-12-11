package ru.nedotify.app.downloads

import android.content.Context
import androidx.core.content.edit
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

@UnstableApi
internal interface DownloadWorkerHost {
    val downloads: Downloads
    val repository: LibraryRepository
}

/**
 * Independent tracks never wait behind another track's cancellation or disk cleanup.
 * Reference-counted entries are removed as soon as no coroutine holds or waits on a track.
 */
internal class DownloadCommandLocks {
    private class Entry {
        val mutex = Mutex()
        var refs = 0
    }

    private val guard = Any()
    private val entries = HashMap<String, Entry>()
    private val compatibility = ConcurrentHashMap<String, Mutex>()

    fun forTrack(id: String): Mutex = compatibility.getOrPut(id) { Mutex() }

    suspend fun <T> withLock(id: String, block: suspend () -> T): T {
        val entry = synchronized(guard) {
            entries.getOrPut(id) { Entry() }.also { it.refs++ }
        }
        return try {
            entry.mutex.withLock { block() }
        } finally {
            release(id, entry)
        }
    }

    suspend fun <T> tryWithLock(id: String, block: suspend () -> T): T? {
        val entry = synchronized(guard) {
            entries.getOrPut(id) { Entry() }.also { it.refs++ }
        }
        return try {
            if (!entry.mutex.tryLock()) return null
            try {
                block()
            } finally {
                entry.mutex.unlock()
            }
        } finally {
            release(id, entry)
        }
    }

    private fun release(id: String, entry: Entry) {
        synchronized(guard) {
            if (--entry.refs <= 0 && entries[id] === entry) {
                entries.remove(id)
            }
        }
    }
}

/**
 * Tracks 401/403 auth refresh retries and transient retries separately from Room's
 * 429/503 [OfflineDownload.retryAttempts] budget.
 */
internal class DownloadRetryLedger(context: Context) {
    private val prefs = context.getSharedPreferences("nedotify-download-retries", Context.MODE_PRIVATE)

    private fun key(kind: String, trackId: String) = "$kind:${downloadPrefix(trackId)}"

    fun authAttempts(trackId: String): Int = prefs.getInt(key("auth", trackId), 0)
    fun progressedAuthAttempts(trackId: String): Int = prefs.getInt(key("prog_auth", trackId), 0)
    fun lastProgressedBytes(trackId: String): Long = prefs.getLong(key("prog_bytes", trackId), 0L)
    fun ioAttempts(trackId: String): Int = prefs.getInt(key("io", trackId), 0)

    fun incrementAuth(trackId: String) {
        val k = key("auth", trackId)
        prefs.edit(commit = true) { putInt(k, prefs.getInt(k, 0) + 1) }
    }

    fun recordProgressedAuth(trackId: String, bytes: Long) {
        val authKey = key("prog_auth", trackId)
        val bytesKey = key("prog_bytes", trackId)
        prefs.edit(commit = true) {
            putInt(authKey, prefs.getInt(authKey, 0) + 1)
            putLong(bytesKey, maxOf(bytes, prefs.getLong(bytesKey, 0L)))
        }
    }

    fun incrementIo(trackId: String) {
        val k = key("io", trackId)
        prefs.edit(commit = true) { putInt(k, prefs.getInt(k, 0) + 1) }
    }

    fun clear(trackId: String) {
        prefs.edit(commit = true) {
            remove(key("auth", trackId))
            remove(key("prog_auth", trackId))
            remove(key("prog_bytes", trackId))
            remove(key("io", trackId))
        }
    }
}

/** Records tracks inserted solely to satisfy the offline_downloads foreign key before completion. */
internal class TransientDownloadRegistry(context: Context) {
    private val prefs = context.getSharedPreferences("nedotify-transient-downloads", Context.MODE_PRIVATE)

    fun mark(trackId: String) {
        prefs.edit(commit = true) { putBoolean(downloadPrefix(trackId), true) }
    }

    fun markAll(trackIds: Collection<String>) {
        if (trackIds.isEmpty()) return
        prefs.edit(commit = true) {
            trackIds.forEach { putBoolean(downloadPrefix(it), true) }
        }
    }

    fun isTransient(trackId: String): Boolean = prefs.getBoolean(downloadPrefix(trackId), false)

    fun clear(trackId: String) {
        if (!isTransient(trackId)) return
        prefs.edit(commit = true) { remove(downloadPrefix(trackId)) }
    }
}

@UnstableApi
class Downloads(private val context:Context,val repository:LibraryRepository,private val scope:CoroutineScope,
    database:DatabaseProvider) {
    val storage by lazy {DownloadStorage(context,repository.network,database)}
    private val work get()=WorkManager.getInstance(context)
    private val commandLocks=DownloadCommandLocks()
    internal val trackLocks = DownloadCommandLocks()
    private val packageIndexLock = Mutex()
    internal val slotDispatchLock = Mutex()
    private val activeSlotWorkers = ConcurrentHashMap<Int, UUID>()
    private val activeTrackJobs = ConcurrentHashMap<String, Pair<String, Job>>()
    internal val retryLedger = DownloadRetryLedger(context)
    internal val transientDownloads = TransientDownloadRegistry(context)
    @Volatile private var wifiOnlyDownloads = false
    internal val exportSlot = Semaphore(1)
    internal val exportWork get() = work.getWorkInfosByTagFlow(EXPORT_TAG)
    private val exportMessageQueue = Channel<String>(Channel.UNLIMITED)
    internal val exportMessages = exportMessageQueue.receiveAsFlow()
    val slots=Semaphore(2)
    val offlineReads=OfflineReadLeases()
    fun trackLock(id: String) = trackLocks.forTrack(id)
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
            var initialized = false
            repository.audioSettings.settings.map { it.wifiOnlyDownloads }.distinctUntilChanged().collect { wifiOnly ->
                val changed = initialized && wifiOnlyDownloads != wifiOnly
                wifiOnlyDownloads = wifiOnly
                initialized = true
                if (changed) guard { rescheduleQueuedConstraints() }
            }
        }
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

    internal fun registerSlotWorker(slot: Int, workerId: UUID) {
        activeSlotWorkers[slot] = workerId
    }

    internal fun unregisterSlotWorker(slot: Int, workerId: UUID) {
        activeSlotWorkers.remove(slot, workerId)
    }

    internal fun registerActiveTrackJob(trackId: String, generation: String, job: Job) {
        activeTrackJobs[trackId] = generation to job
    }

    internal fun clearActiveTrackJob(trackId: String, generation: String, job: Job) {
        activeTrackJobs.remove(trackId, generation to job)
    }

    private suspend fun cancelActiveTrackWorkLocked(trackId: String) {
        activeTrackJobs[trackId]?.second?.cancel(CancellationException("Track stopped"))
        work.cancelUniqueWork(name(trackId)).result.awaitResult()
    }

    private fun downloadConstraints(wifiOnly: Boolean = wifiOnlyDownloads): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true)
            .build()

    private fun slotRequest(slot: Int, wifiOnly: Boolean): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<TrackDownloadWorker>()
            .setInputData(workDataOf(TrackDownloadWorker.KEY_SLOT_WORKER to true, TrackDownloadWorker.KEY_SLOT_INDEX to slot))
            .addTag(TAG)
            .addTag(SLOT_TAG)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setConstraints(downloadConstraints(wifiOnly))
            .build()

    internal suspend fun ensureSlotWorkers() {
        val wifiOnly = runCatching { repository.audioSettings.settings.first().wifiOnlyDownloads }
            .getOrDefault(wifiOnlyDownloads)
        wifiOnlyDownloads = wifiOnly
        slotDispatchLock.withLock {
            val now = System.currentTimeMillis()
            val readyCount = dao.incompleteDownloads().count { it.state == "queued" && it.retryNotBefore <= now }
            if (readyCount <= 0) return@withLock
            val targetSlots = minOf(SLOT_COUNT, activeSlotWorkers.size + readyCount)
            for (slot in 0 until targetSlots) {
                if (activeSlotWorkers.containsKey(slot)) continue
                val unique = slotName(slot)
                val infos = work.getWorkInfosForUniqueWork(unique).awaitResult()
                val policy = when {
                    infos.none { !it.state.isFinished } -> ExistingWorkPolicy.REPLACE
                    infos.any { it.state == WorkInfo.State.RUNNING } -> ExistingWorkPolicy.APPEND_OR_REPLACE
                    else -> continue
                }
                work.enqueueUniqueWork(unique, policy, slotRequest(slot, wifiOnly)).result.awaitResult()
            }
        }
    }

    private suspend fun rescheduleQueuedConstraints() {
        val wifiOnly = wifiOnlyDownloads
        slotDispatchLock.withLock {
            for (slot in 0 until SLOT_COUNT) {
                if (activeSlotWorkers.containsKey(slot)) continue
                val unique = slotName(slot)
                val infos = work.getWorkInfosForUniqueWork(unique).awaitResult()
                if (infos.any { it.state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED) }) {
                    work.enqueueUniqueWork(unique, ExistingWorkPolicy.REPLACE, slotRequest(slot, wifiOnly))
                        .result.awaitResult()
                }
            }
        }
        val now = System.currentTimeMillis()
        for (record in dao.incompleteDownloads()) {
            if (record.state == "queued" && record.retryNotBefore > now) {
                commandLocks.withLock(record.trackId) {
                    val current = dao.download(record.trackId) ?: return@withLock
                    if (current.state == "queued" && current.generation == record.generation && current.retryNotBefore > now) {
                        work.enqueueUniqueWork(name(current.trackId), ExistingWorkPolicy.REPLACE, request(current))
                            .result.awaitResult()
                    }
                }
            }
        }
    }

    private fun request(record:OfflineDownload):OneTimeWorkRequest {
        val builder=if(record.state=="removing")OneTimeWorkRequestBuilder<RemoveDownloadWorker>() else OneTimeWorkRequestBuilder<TrackDownloadWorker>()
        builder.setId(UUID.fromString(record.generation)).setInputData(workDataOf("trackId" to record.trackId))
            .addTag(TAG).addTag(name(record.trackId)).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS)
        if(record.state!="removing")builder.setConstraints(downloadConstraints(wifiOnlyDownloads))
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

    internal suspend fun deferTransientRetry(record: OfflineDownload, notBefore: Long, message: String): Boolean {
        val next = record.copy(
            generation = UUID.randomUUID().toString(),
            state = "queued",
            retryNotBefore = notBefore,
        )
        return withContext(NonCancellable) {
            if (dao.deferTransientRetry(next.trackId, record.generation, next.generation, notBefore, message) == 0) {
                val current = dao.download(next.trackId)
                if (current == null || current.generation != record.generation ||
                    current.state in setOf("paused", "removing", "remove_failed", "complete")) {
                    return@withContext true
                }
                if (current.state != "failed") {
                    dao.downloadState(next.trackId, record.generation, "failed", message)
                }
                return@withContext false
            }
            try {
                work.enqueueUniqueWork(name(next.trackId), ExistingWorkPolicy.APPEND_OR_REPLACE, request(next)).result.awaitResult()
                true
            } catch (error: Exception) {
                android.util.Log.w("NeDotify", "Could not schedule a transient download retry", error)
                dao.downloadState(next.trackId, next.generation, "failed", "Не удалось запланировать повторную загрузку")
                false
            }
        }
    }

    internal suspend fun requestAudioExport(id: String) = commandLocks.withLock(id) {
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

    internal suspend fun cancelAudioExport(id: String) = commandLocks.withLock(id) {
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

    private fun buildQueuedRecord(trackId: String, old: OfflineDownload?): OfflineDownload {
        val preservedBytes = old?.bytes ?: 0L
        val preservedTotal = if (preservedBytes > 0L) (old?.total ?: -1L) else -1L
        val preservedPercent = if (preservedBytes > 0L) (old?.percent ?: -1f) else -1f
        return OfflineDownload(
            trackId = trackId,
            generation = UUID.randomUUID().toString(),
            bytes = preservedBytes,
            total = preservedTotal,
            percent = preservedPercent,
        )
    }

    suspend fun enqueue(track:Track)=commandLocks.withLock(track.id) {
        if(repository.preferences.appearance.first().offline)throw SourceFailure("Отключите офлайн-режим, чтобы скачать трек")
        if(track.localUri.isNotBlank())throw SourceFailure("Этот файл уже находится на устройстве")
        if(!canDownloadTrack(track))throw SourceFailure("Для этого трека загрузка недоступна")
        reconcileTrackLocked(track.id)
        val old=dao.download(track.id)
        if (!canScheduleDownload(old?.state)) {
            if (old?.state == "queued" && old.retryNotBefore <= System.currentTimeMillis()) ensureSlotWorkers()
            return@withLock
        }
        retryLedger.clear(track.id)
        if (old != null && old.retryNotBefore > 0L) {
            work.cancelUniqueWork(name(track.id)).result.awaitResult()
        }
        val createdTransient = dao.track(track.id) == null
        if (createdTransient) transientDownloads.mark(track.id)
        try {
            repository.prepareDownload(track)
            val record = buildQueuedRecord(track.id, old)
            withContext(NonCancellable) {
                packageIndexLock.withLock { dao.putDownload(record) }
            }
            try {
                ensureSlotWorkers()
            } catch (error: Exception) {
                withContext(NonCancellable) {
                    dao.downloadState(
                        track.id,
                        record.generation,
                        "failed",
                        "Не удалось запланировать загрузку. Нажмите «Повторить»",
                    )
                }
                throw SourceFailure("Не удалось запланировать загрузку. Нажмите «Повторить»").also { it.initCause(error) }
            }
        } catch(error:android.database.sqlite.SQLiteConstraintException) {
            if (createdTransient) {
                runCatching { dao.deleteTransientTrackIfUnused(track.id) }
                transientDownloads.clear(track.id)
            }
            // The track was deleted while the download was queued: the row of the download
            // would have no track to belong to. A raw constraint error is not a user message.
            throw SourceFailure("Трек удалён из библиотеки").also { it.initCause(error) }
        } catch (error: Exception) {
            if (createdTransient && dao.download(track.id) == null) {
                runCatching { dao.deleteTransientTrackIfUnused(track.id) }
                transientDownloads.clear(track.id)
            }
            throw error
        }
    }

    suspend fun enqueueAll(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        if (repository.preferences.appearance.first().offline) {
            throw SourceFailure("Отключите офлайн-режим, чтобы скачать треки")
        }
        val eligible = tracks.distinctBy(Track::id).filter { canDownloadTrack(it) && !DeletedTracks.isDeleted(it.id) }
        if (eligible.isEmpty()) return
        val ids = eligible.map(Track::id)
        val existingTrackIds = ids.chunked(900).flatMap { dao.existingTrackIds(it) }.toHashSet()
        val existingDownloads = ids.chunked(900).flatMap { dao.downloadsByTrackIds(it) }.associateBy(OfflineDownload::trackId)
        val candidates = eligible.filter { canScheduleDownload(existingDownloads[it.id]?.state) }
        if (candidates.isEmpty()) {
            ensureSlotWorkers()
            return
        }
        transientDownloads.markAll(candidates.mapNotNull { track -> track.id.takeIf { it !in existingTrackIds } })
        val scheduled = mutableListOf<OfflineDownload>()
        for (track in candidates) {
            commandLocks.withLock(track.id) {
                reconcileTrackLocked(track.id)
                val old = dao.download(track.id)
                if (!canScheduleDownload(old?.state)) return@withLock
                retryLedger.clear(track.id)
                if (old != null && old.retryNotBefore > 0L) {
                    work.cancelUniqueWork(name(track.id)).result.awaitResult()
                }
                val isNewTrack = dao.track(track.id) == null
                if (isNewTrack) transientDownloads.mark(track.id)
                try {
                    repository.prepareDownload(track)
                    val record = buildQueuedRecord(track.id, old)
                    withContext(NonCancellable) {
                        packageIndexLock.withLock { dao.putDownload(record) }
                    }
                    scheduled += record
                } catch (_: android.database.sqlite.SQLiteConstraintException) {
                    if (isNewTrack) {
                        runCatching { dao.deleteTransientTrackIfUnused(track.id) }
                        transientDownloads.clear(track.id)
                    }
                } catch (_: SourceFailure) {
                    if (isNewTrack && dao.download(track.id) == null) {
                        runCatching { dao.deleteTransientTrackIfUnused(track.id) }
                        transientDownloads.clear(track.id)
                    }
                }
            }
        }
        if (scheduled.isNotEmpty()) {
            try {
                ensureSlotWorkers()
            } catch (error: Exception) {
                withContext(NonCancellable) {
                    for (record in scheduled) {
                        dao.downloadState(
                            record.trackId,
                            record.generation,
                            "failed",
                            "Не удалось запланировать загрузку. Нажмите «Повторить»",
                        )
                    }
                }
                throw SourceFailure("Не удалось запланировать загрузку. Нажмите «Повторить»").also { it.initCause(error) }
            }
        }
    }

    suspend fun pause(id:String)=commandLocks.withLock(id) {pauseLocked(id)}
    private suspend fun pauseLocked(id:String) {
        val old=dao.download(id)?:return
        // A worker can finish between reading this row and changing its state.
        if(dao.pauseDownload(id,old.generation,UUID.randomUUID().toString())==0)return
        cancelActiveTrackWorkLocked(id)
    }
    suspend fun pauseAll() {
        dao.incompleteDownloads()
            .filter { it.state in setOf("queued", "preparing", "downloading") }
            .forEach { pause(it.trackId) }
    }
    internal suspend fun exportAudioFile(id: String, operationId: UUID) = trackLocks.withLock(id) {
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
    suspend fun remove(id:String):String?=commandLocks.withLock(id) {
        cancelAudioExportLocked(id)
        reconcileTrackLocked(id)
        val old=dao.download(id) ?: run {
            if (transientDownloads.isTransient(id)) {
                runCatching { dao.deleteTransientTrackIfUnused(id) }
                transientDownloads.clear(id)
            }
            retryLedger.clear(id)
            return@withLock null
        }
        if (old.state == "removing") return@withLock old.generation
        val record=old.copy(generation=UUID.randomUUID().toString(),state="removing",error="",updatedAt=System.currentTimeMillis())
        cancelActiveTrackWorkLocked(id)
        retryLedger.clear(id)
        putAndSchedule(record)
        record.generation
    }
    /** Keep the command lock through deletion so a new worker cannot recreate the package. */
    suspend fun deleteTrack(id:String)=commandLocks.withLock(id) {
        withContext(NonCancellable) {
            cancelAudioExportLocked(id)
            val old = dao.download(id)
            val removal = old?.copy(generation=UUID.randomUUID().toString(),state="removing")
            if (removal != null) dao.putDownload(removal)
            try {
                if (removal != null) cancelActiveTrackWorkLocked(id)
                trackLocks.withLock(id) {
                    offlineReads.withRemoval(id) {
                        withContext(Dispatchers.IO) {
                            if (java.io.File(context.filesDir, "offline-media").isDirectory) storage.remove(id)
                        }
                    }
                    repository.deleteTrack(id)
                }
                retryLedger.clear(id)
                transientDownloads.clear(id)
            } catch(error:Exception) {
                if (removal != null)
                    dao.downloadState(id,removal.generation,"remove_failed","Не удалось удалить файлы. Повторите удаление")
                throw SourceFailure("Не удалось удалить файлы трека. Повторите удаление").also {it.initCause(error)}
            }
        }
    }
    /** Recover even the crash window between the Room transaction and WorkManager enqueue. */
    suspend fun reconcile() {
        var needsSlots = false
        for (snapshot in dao.incompleteDownloads()) {
            commandLocks.withLock(snapshot.trackId) {
                guard {
                    if (reconcileTrackLocked(snapshot.trackId)) needsSlots = true
                }
            }
        }
        if (needsSlots) ensureSlotWorkers()
    }

    /** Called with the command lock held. A running worker owns the track lock. */
    private suspend fun reconcileTrackLocked(id: String): Boolean {
        return trackLocks.tryWithLock(id) {
            val record = dao.download(id) ?: return@tryWithLock false
            if (record.state !in setOf("queued", "preparing", "downloading", "removing")) return@tryWithLock false
            val info = try {
                work.getWorkInfoById(UUID.fromString(record.generation)).awaitResult()
            } catch (_: IllegalArgumentException) {
                null
            }
            if (record.state == "removing") {
                if (info == null) {
                    putAndSchedule(record.copy(generation = UUID.randomUUID().toString(), state = "removing"))
                } else if (info.state.isFinished) {
                    dao.downloadState(id, record.generation, "remove_failed", "Удаление прервано. Повторите удаление")
                }
                return@tryWithLock false
            }
            if (info == null) {
                val now = System.currentTimeMillis()
                if (record.state in setOf("preparing", "downloading")) {
                    dao.downloadInterrupted(id, record.generation)
                }
                if (record.retryNotBefore > now) {
                    putAndSchedule(record.copy(generation = UUID.randomUUID().toString(), state = "queued"))
                    return@tryWithLock false
                }
                return@tryWithLock true
            } else if (info.state.isFinished) {
                dao.downloadState(id, record.generation, "failed", "Загрузка прервана. Нажмите «Повторить»")
            } else if (info.state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED)) {
                dao.downloadInterrupted(id, record.generation)
            }
            false
        } ?: false
    }

    private suspend fun removeOrphanPackages() = withContext(Dispatchers.IO) {
        if (java.io.File(context.filesDir, "offline-media").isDirectory) {
            packageIndexLock.withLock {
                val retained = dao.allDownloadTrackIds().mapTo(HashSet()) { downloadPrefix(it) }
                storage.removeOrphanPackages(retained)
            }
        }
    }
    companion object {
        const val TAG="nedotify-downloads"
        internal const val SLOT_COUNT = 2
        internal const val SLOT_TAG = "nedotify-download-slots"
        internal fun slotName(slot: Int) = "nedotify-download-slot-$slot"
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
