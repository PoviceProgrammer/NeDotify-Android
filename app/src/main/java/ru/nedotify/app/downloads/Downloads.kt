package ru.nedotify.app.downloads

import android.content.Context
import android.os.Environment
import android.os.StatFs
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

internal fun slotEnqueuePolicy(states: Collection<WorkInfo.State>): ExistingWorkPolicy? = when {
    states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED } -> null
    states.any { it == WorkInfo.State.RUNNING } -> ExistingWorkPolicy.APPEND_OR_REPLACE
    else -> ExistingWorkPolicy.REPLACE
}

internal enum class SlotConstraintRescheduleAction {
    NONE,
    REPLACE_UNIQUE,
    UPDATE_QUEUED_WORKERS,
}

internal fun slotConstraintRescheduleAction(
    hasActiveSlotWorker: Boolean,
    states: Collection<WorkInfo.State>,
): SlotConstraintRescheduleAction {
    val hasPending = states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }
    if (!hasPending) return SlotConstraintRescheduleAction.NONE
    val hasRunning = hasActiveSlotWorker || states.any { it == WorkInfo.State.RUNNING }
    return if (hasRunning) SlotConstraintRescheduleAction.UPDATE_QUEUED_WORKERS
    else SlotConstraintRescheduleAction.REPLACE_UNIQUE
}

internal fun validateAudioExportPreconditions(
    saved: OfflineDownload,
    isPackageIntact: () -> Boolean,
    internalFreeBytes: () -> Long?,
    externalFreeBytes: () -> Long? = { null },
) {
    if (!isPackageIntact()) {
        throw SourceFailure(Downloads.MISSING_OFFLINE_PACKAGE_MESSAGE)
    }
    val requiredBytes = maxOf(MIN_FREE_BYTES, saved.bytes * 2)
    val internalFree = internalFreeBytes() ?: throw FreeSpaceUnknownException()
    if (!freeSpaceSufficient(internalFree, requiredBytes)) throw diskFullFailure()
    val externalFree = externalFreeBytes()
    if (externalFree != null && !freeSpaceSufficient(externalFree, requiredBytes)) {
        throw diskFullFailure()
    }
}

internal suspend fun enqueueTracksBatch(
    candidates: List<Track>,
    isOffline: suspend () -> Boolean,
    withTrackCommandLock: suspend (String, suspend () -> Unit) -> Unit,
    scheduleLockedTrack: suspend (Track) -> OfflineDownload?,
    ensureSlots: suspend () -> Unit,
    pauseScheduledTrack: suspend (String) -> Unit,
    failScheduledTracks: suspend (List<OfflineDownload>, Exception) -> Unit,
) {
    val scheduled = mutableListOf<OfflineDownload>()
    var slotsHandled = false
    var stoppedByOffline = false
    try {
        for (track in candidates) {
            withTrackCommandLock(track.id) {
                if (isOffline()) {
                    stoppedByOffline = true
                    return@withTrackCommandLock
                }
                val record = scheduleLockedTrack(track)
                if (record != null) scheduled += record
            }
            if (stoppedByOffline) break
        }
        if (stoppedByOffline || isOffline()) {
            slotsHandled = true
            withContext(NonCancellable) {
                for (record in scheduled) {
                    pauseScheduledTrack(record.trackId)
                }
            }
            return
        }
        if (scheduled.isNotEmpty()) {
            slotsHandled = true
            try {
                withContext(NonCancellable) { ensureSlots() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(NonCancellable) { failScheduledTracks(scheduled, error) }
                throw SourceFailure("Не удалось запланировать загрузку. Нажмите «Повторить»").also { it.initCause(error) }
            }
        }
    } finally {
        if (!slotsHandled && scheduled.isNotEmpty()) {
            withContext(NonCancellable) {
                val offlineNow = runCatching { isOffline() }.getOrDefault(false)
                if (offlineNow) {
                    for (record in scheduled) {
                        runCatching { pauseScheduledTrack(record.trackId) }
                    }
                } else {
                    try {
                        ensureSlots()
                    } catch (error: Exception) {
                        failScheduledTracks(scheduled, error)
                    }
                }
            }
        }
    }
}

internal fun buildQueuedRecord(trackId: String, old: OfflineDownload?, diskBytes: Long): OfflineDownload {
    val preservedBytes = minOf(old?.bytes ?: 0L, diskBytes).coerceAtLeast(0L)
    val preservedTotal = if (preservedBytes > 0L) (old?.total ?: -1L) else -1L
    val preservedPercent = if (preservedBytes > 0L) (old?.percent ?: -1f).coerceAtMost(98f) else -1f
    return OfflineDownload(
        trackId = trackId,
        generation = UUID.randomUUID().toString(),
        bytes = preservedBytes,
        total = preservedTotal,
        percent = preservedPercent,
    )
}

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

    fun clearAll(trackIds: Collection<String>) {
        if (trackIds.isEmpty()) return
        prefs.edit(commit = true) {
            trackIds.forEach { trackId ->
                remove(key("auth", trackId))
                remove(key("prog_auth", trackId))
                remove(key("prog_bytes", trackId))
                remove(key("io", trackId))
            }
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
    private val workScheduleLocks = DownloadCommandLocks()
    private val packageIndexLock = Mutex()
    internal val slotDispatchLock = Mutex()
    private val activeSlotWorkers = ConcurrentHashMap<Int, UUID>()
    private val activeTrackJobs = ConcurrentHashMap<String, Pair<String, Job>>()
    internal val retryLedger = DownloadRetryLedger(context)
    internal val transientDownloads = TransientDownloadRegistry(context)
    @Volatile private var wifiOnlyDownloads = false
    internal val exportSlot = Semaphore(1)
    internal val exportWork get() = work.getWorkInfosByTagFlow(EXPORT_TAG)
    private val pendingExportState = MutableStateFlow<Set<String>>(emptySet())
    internal val pendingExports: StateFlow<Set<String>> = pendingExportState.asStateFlow()
    private val exportMessageQueue = Channel<String>(Channel.UNLIMITED)
    internal val exportMessages = exportMessageQueue.receiveAsFlow()
    val slots=Semaphore(2)
    val offlineReads=OfflineReadLeases()
    private val dao get()=repository.dao
    private val errorChannel = Channel<String>(Channel.BUFFERED)
    val errors: Flow<String> = errorChannel.receiveAsFlow()
    init {
        context.getSystemService(android.app.NotificationManager::class.java).createNotificationChannel(
            android.app.NotificationChannel("music-downloads","Загрузка музыки",android.app.NotificationManager.IMPORTANCE_LOW))
        context.getSystemService(android.app.NotificationManager::class.java).createNotificationChannel(
            android.app.NotificationChannel(EXPORT_CHANNEL,"Сохранение аудиофайлов",android.app.NotificationManager.IMPORTANCE_DEFAULT))
        scope.launch(Dispatchers.IO) {
            guard { syncPendingExports() }
            guard { reconcile() }
            guard { removeOrphanPackages() }
        }
        scope.launch {repository.preferences.appearance.map {it.offline}.distinctUntilChanged().collect {if(it)guard {pauseAll()}}}
        scope.launch {
            var lastAppliedWifiOnly: Boolean? = null
            repository.audioSettings.settings.map { it.wifiOnlyDownloads }.distinctUntilChanged().collect { wifiOnly ->
                val shouldReschedule = if (lastAppliedWifiOnly == null) wifiOnly else lastAppliedWifiOnly != wifiOnly
                wifiOnlyDownloads = wifiOnly
                lastAppliedWifiOnly = wifiOnly
                if (wifiOnly) deferActiveTracksForMeteredNetwork()
                if (shouldReschedule) guard { rescheduleQueuedConstraints(wifiOnly) }
            }
        }
        runCatching {
            val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
            val callback = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: android.net.Network,
                    capabilities: android.net.NetworkCapabilities,
                ) {
                    if (wifiOnlyDownloads && isActiveNetworkMetered()) {
                        deferActiveTracksForMeteredNetwork()
                    }
                }
                override fun onAvailable(network: android.net.Network) {
                    if (wifiOnlyDownloads && isActiveNetworkMetered()) {
                        deferActiveTracksForMeteredNetwork()
                    }
                }
                override fun onLost(network: android.net.Network) {
                    if (wifiOnlyDownloads && isActiveNetworkMetered()) {
                        deferActiveTracksForMeteredNetwork()
                    }
                }
            }
            if (connectivity != null) {
                connectivity.registerDefaultNetworkCallback(callback)
                scope.coroutineContext.job.invokeOnCompletion {
                    runCatching { connectivity.unregisterNetworkCallback(callback) }
                }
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
        catch(error:Exception){android.util.Log.e("NeDotify","Download state recovery failed",error);errorChannel.trySend("Не удалось восстановить загрузки. Откройте библиотеку и повторите действие")}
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
        workScheduleLocks.withLock(trackId) {
            activeTrackJobs[trackId]?.second?.cancel(CancellationException("Track stopped"))
            work.cancelUniqueWork(name(trackId)).result.awaitResult()
        }
    }

    internal suspend fun currentWifiOnly(): Boolean = try {
        repository.audioSettings.settings.first().wifiOnlyDownloads.also { wifiOnlyDownloads = it }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        wifiOnlyDownloads
    }

    internal fun isActiveNetworkMetered(): Boolean = try {
        context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered == true
    } catch (_: Exception) {
        false
    }

    internal fun isNetworkConnected(): Boolean = try {
        val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
        val active = manager?.activeNetwork
        val caps = active?.let(manager::getNetworkCapabilities)
        active != null && caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (_: Exception) {
        true
    }

    internal fun isMeteredNetworkBlockedNow(): Boolean =
        shouldDeferForMeteredNetwork(wifiOnlyDownloads, isActiveNetworkMetered())

    internal suspend fun isMeteredNetworkBlocked(): Boolean =
        shouldDeferForMeteredNetwork(currentWifiOnly(), isActiveNetworkMetered())

    internal fun deferActiveTracksForMeteredNetwork() {
        if (!isMeteredNetworkBlockedNow()) return
        for ((_, entry) in activeTrackJobs) {
            entry.second.cancel(MeteredNetworkCancellationException())
        }
    }

    internal suspend fun invalidateCorruptedOfflineCopy(id: String, generation: String, reason: String) =
        withContext(Dispatchers.IO) {
            var invalidated = false
            commandLocks.withLock(id) {
                trackLocks.withLock(id) {
                    if (dao.failAndResetDownload(id, generation, reason) > 0) {
                        invalidated = true
                        runCatching {
                            offlineReads.withRemoval(id, timeoutMs = 3_000L) {
                                storage.remove(id)
                            }
                        }
                    }
                }
            }
            if (invalidated) {
                repository.availability.clearTrackAvailability(id)
            }
        }

    internal suspend fun rescheduleSlotForUnmetered(slot: Int) = withContext(Dispatchers.IO) {
        slotDispatchLock.withLock {
            work.enqueueUniqueWork(slotName(slot), ExistingWorkPolicy.APPEND_OR_REPLACE, slotRequest(slot, wifiOnly = true))
                .result.awaitResult()
        }
    }

    internal suspend fun rescheduleTrackForUnmetered(trackId: String, generation: String): Boolean =
        withContext(Dispatchers.IO + NonCancellable) {
            val current = dao.download(trackId) ?: return@withContext false
            if (current.generation != generation || current.state !in setOf("queued", "preparing", "downloading")) {
                return@withContext false
            }
            val now = System.currentTimeMillis()
            val remainingDelay = current.retryNotBefore > now
            val notBefore = if (remainingDelay) current.retryNotBefore else 0L
            val nextGen = UUID.randomUUID().toString()
            val statusMessage = current.error.ifBlank { UNMETERED_WAITING_MESSAGE }
            if (dao.deferTransientRetry(trackId, generation, nextGen, notBefore, statusMessage) == 0) {
                return@withContext false
            }
            if (!remainingDelay) {
                return@withContext true
            }
            val next = current.copy(generation = nextGen, state = "queued", retryNotBefore = notBefore)
            try {
                workScheduleLocks.withLock(trackId) {
                    if (dao.download(trackId)?.generation != nextGen) return@withLock
                    work.enqueueUniqueWork(
                        name(trackId),
                        ExistingWorkPolicy.APPEND_OR_REPLACE,
                        request(next, wifiOnly = true),
                    ).result.awaitResult()
                }
            } catch (error: Exception) {
                android.util.Log.w("NeDotify", "Could not reschedule track for unmetered network", error)
                dao.downloadState(trackId, nextGen, "failed", "Не удалось запланировать загрузку")
            }
            false
        }

    private fun downloadConstraints(wifiOnly: Boolean = wifiOnlyDownloads): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true)
            .build()

    private fun slotRequest(slot: Int, wifiOnly: Boolean, id: UUID? = null): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<TrackDownloadWorker>()
            .apply { if (id != null) setId(id) }
            .setInputData(workDataOf(TrackDownloadWorker.KEY_SLOT_WORKER to true, TrackDownloadWorker.KEY_SLOT_INDEX to slot))
            .addTag(TAG)
            .addTag(SLOT_TAG)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setConstraints(downloadConstraints(wifiOnly))
            .build()

    internal suspend fun ensureSlotWorkers() = withContext(Dispatchers.IO) {
        val wifiOnly = currentWifiOnly()
        slotDispatchLock.withLock {
            val now = System.currentTimeMillis()
            val readyCount = dao.incompleteDownloads().count { it.state == "queued" && it.retryNotBefore <= now }
            if (readyCount <= 0) return@withLock
            val targetSlots = minOf(SLOT_COUNT, activeSlotWorkers.size + readyCount)
            for (slot in 0 until targetSlots) {
                if (activeSlotWorkers.containsKey(slot)) continue
                val unique = slotName(slot)
                val infos = work.getWorkInfosForUniqueWork(unique).awaitResult()
                val policy = slotEnqueuePolicy(infos.map { it.state }) ?: continue
                work.enqueueUniqueWork(unique, policy, slotRequest(slot, wifiOnly)).result.awaitResult()
            }
        }
    }

    private suspend fun rescheduleQueuedConstraints(wifiOnly: Boolean = wifiOnlyDownloads) = withContext(Dispatchers.IO) {
        if (wifiOnly) deferActiveTracksForMeteredNetwork()
        slotDispatchLock.withLock {
            for (slot in 0 until SLOT_COUNT) {
                val unique = slotName(slot)
                val infos = work.getWorkInfosForUniqueWork(unique).awaitResult()
                when (slotConstraintRescheduleAction(activeSlotWorkers.containsKey(slot), infos.map { it.state })) {
                    SlotConstraintRescheduleAction.NONE -> Unit
                    SlotConstraintRescheduleAction.REPLACE_UNIQUE -> {
                        work.enqueueUniqueWork(unique, ExistingWorkPolicy.REPLACE, slotRequest(slot, wifiOnly))
                            .result.awaitResult()
                    }
                    SlotConstraintRescheduleAction.UPDATE_QUEUED_WORKERS -> {
                        for (info in infos) {
                            if (info.state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED)) {
                                work.updateWork(slotRequest(slot, wifiOnly, id = info.id)).awaitResult()
                            }
                        }
                    }
                }
            }
        }
        if (!wifiOnly) ensureSlotWorkers()
        val now = System.currentTimeMillis()
        for (record in dao.incompleteDownloads()) {
            if (record.state == "queued" && record.retryNotBefore > now) {
                commandLocks.withLock(record.trackId) {
                    val current = dao.download(record.trackId) ?: return@withLock
                    if (current.state == "queued" && current.generation == record.generation && current.retryNotBefore > now) {
                        workScheduleLocks.withLock(current.trackId) {
                            if (dao.download(current.trackId)?.generation != current.generation) return@withLock
                            work.enqueueUniqueWork(name(current.trackId), ExistingWorkPolicy.REPLACE, request(current, wifiOnly))
                                .result.awaitResult()
                        }
                    }
                }
            }
        }
    }

    private fun request(record: OfflineDownload, wifiOnly: Boolean = wifiOnlyDownloads): OneTimeWorkRequest {
        val builder=if(record.state=="removing")OneTimeWorkRequestBuilder<RemoveDownloadWorker>() else OneTimeWorkRequestBuilder<TrackDownloadWorker>()
        builder.setId(UUID.fromString(record.generation)).setInputData(workDataOf("trackId" to record.trackId))
            .addTag(TAG).addTag(name(record.trackId)).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS)
        if(record.state!="removing")builder.setConstraints(downloadConstraints(wifiOnly))
        if (record.state != "removing" && record.retryNotBefore > 0) {
            val delay = (record.retryNotBefore - System.currentTimeMillis()).coerceAtLeast(0)
            builder.setInitialDelay(delay, TimeUnit.MILLISECONDS)
        }
        return builder.build()
    }
    private suspend fun putAndSchedule(record: OfflineDownload) {
        currentCoroutineContext().ensureActive()
        val wifiOnly = if (record.state == "removing") wifiOnlyDownloads else currentWifiOnly()
        withContext(NonCancellable) {
            packageIndexLock.withLock { dao.putDownload(record) }
            try {
                workScheduleLocks.withLock(record.trackId) {
                    if (dao.download(record.trackId)?.generation != record.generation) return@withLock
                    work.enqueueUniqueWork(name(record.trackId), ExistingWorkPolicy.REPLACE, request(record, wifiOnly)).result.awaitResult()
                }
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

    internal suspend fun deferRetry(
        record: OfflineDownload,
        notBefore: Long,
        attempts: Int,
        message: String,
        fromSlotWorker: Boolean = false,
    ): Boolean {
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
                val wifiOnly = currentWifiOnly()
                val policy = if (fromSlotWorker) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
                workScheduleLocks.withLock(next.trackId) {
                    if (dao.download(next.trackId)?.generation != next.generation) return@withLock
                    work.enqueueUniqueWork(name(next.trackId), policy, request(next, wifiOnly)).result.awaitResult()
                }
                true
            } catch (error: Exception) {
                android.util.Log.w("NeDotify", "Could not schedule a delayed download retry", error)
                dao.downloadState(next.trackId, next.generation, "failed",
                    "Не удалось запланировать повторную загрузку")
                false
            }
        }
    }

    internal suspend fun deferTransientRetry(
        record: OfflineDownload,
        notBefore: Long,
        message: String,
        fromSlotWorker: Boolean = false,
    ): Boolean {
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
                val wifiOnly = currentWifiOnly()
                val policy = if (fromSlotWorker) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
                workScheduleLocks.withLock(next.trackId) {
                    if (dao.download(next.trackId)?.generation != next.generation) return@withLock
                    work.enqueueUniqueWork(name(next.trackId), policy, request(next, wifiOnly)).result.awaitResult()
                }
                true
            } catch (error: Exception) {
                android.util.Log.w("NeDotify", "Could not schedule a transient download retry", error)
                dao.downloadState(next.trackId, next.generation, "failed", "Не удалось запланировать повторную загрузку")
                false
            }
        }
    }

    private suspend fun enqueueExportWorkerLocked(id: String) {
        val request = OneTimeWorkRequestBuilder<ExportAudioWorker>()
            .setInputData(workDataOf("trackId" to id))
            .addTag(EXPORT_TAG).addTag(EXPORT_TRACK_PREFIX + id)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .build()
        work.enqueueUniqueWork(exportName(id), ExistingWorkPolicy.KEEP, request).result.awaitResult()
    }

    internal suspend fun syncPendingExports() = withContext(Dispatchers.IO) {
        pendingExportState.value = AudioFileExporter(context).pendingExportTrackIds()
    }

    internal suspend fun requestAudioExport(id: String) = withContext(Dispatchers.IO) {
        commandLocks.withLock(id) {
            reconcileTrackLocked(id)
            val download = dao.download(id)
            val exporter = AudioFileExporter(context)
            when (download?.state) {
                "complete" -> {
                    enqueueExportWorkerLocked(id)
                    exporter.clearPendingExport(id)
                    pendingExportState.update { it - id }
                }
                "queued", "preparing", "downloading" -> {
                    exporter.markPendingExport(id)
                    pendingExportState.update { it + id }
                    if (dao.download(id)?.state == "complete") {
                        enqueueExportWorkerLocked(id)
                        exporter.clearPendingExport(id)
                        pendingExportState.update { it - id }
                    }
                }
                else -> throw SourceFailure(download?.error?.takeIf(String::isNotBlank) ?: "Сначала скачайте трек для офлайн-прослушивания")
            }
        }
    }

    internal suspend fun triggerPendingAudioExport(id: String) = withContext(Dispatchers.IO) {
        commandLocks.withLock(id) {
            val exporter = AudioFileExporter(context)
            if (exporter.isPendingExport(id) && dao.download(id)?.state == "complete") {
                enqueueExportWorkerLocked(id)
                exporter.clearPendingExport(id)
                pendingExportState.update { it - id }
            }
        }
    }

    internal suspend fun clearPendingAudioExportOnFailure(id: String, title: String, message: String) = withContext(Dispatchers.IO) {
        commandLocks.withLock(id) {
            if (dao.download(id)?.state != "failed") return@withLock
            if (AudioFileExporter(context).clearPendingExport(id)) {
                pendingExportState.update { it - id }
                reportAudioExport(UUID.randomUUID(), title, message)
            }
        }
    }

    internal suspend fun cancelAudioExport(id: String) = withContext(Dispatchers.IO) {
        commandLocks.withLock(id) {
            cancelAudioExportLocked(id)
        }
    }

    private suspend fun cancelAudioExportLocked(id: String) {
        AudioFileExporter(context).clearPendingExport(id)
        pendingExportState.update { it - id }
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

    private suspend fun cleanupTransientTrack(trackId: String, requireNoDownload: Boolean) {
        withContext(NonCancellable) {
            if (requireNoDownload && dao.download(trackId) != null) return@withContext
            try {
                dao.deleteTransientTrackIfUnused(trackId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
            transientDownloads.clear(trackId)
        }
    }

    suspend fun enqueue(track: Track) = withContext(Dispatchers.IO) {
        commandLocks.withLock(track.id) {
            if (repository.preferences.appearance.first().offline) throw SourceFailure("Отключите офлайн-режим, чтобы скачать трек")
            if (track.localUri.isNotBlank()) throw SourceFailure("Этот файл уже находится на устройстве")
            if (!canDownloadTrack(track)) throw SourceFailure("Для этого трека загрузка недоступна")
            reconcileTrackLocked(track.id)
            val old = dao.download(track.id)
            if (!canScheduleDownload(old?.state)) {
                if (old?.state == "queued" && old.retryNotBefore <= System.currentTimeMillis()) ensureSlotWorkers()
                return@withLock
            }
            retryLedger.clear(track.id)
            if (old != null && old.retryNotBefore > 0L) {
                workScheduleLocks.withLock(track.id) {
                    work.cancelUniqueWork(name(track.id)).result.awaitResult()
                }
            }
            val createdTransient = dao.track(track.id) == null
            if (createdTransient) transientDownloads.mark(track.id)
            var persisted: OfflineDownload? = null
            try {
                repository.prepareDownload(track)
                val record = buildQueuedRecord(track.id, old, storage.bytes(track.id))
                withContext(NonCancellable) {
                    packageIndexLock.withLock { dao.putDownload(record) }
                }
                persisted = record
                try {
                    withContext(NonCancellable) { ensureSlotWorkers() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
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
            } catch (cancelled: CancellationException) {
                if (createdTransient && persisted == null) {
                    cleanupTransientTrack(track.id, requireNoDownload = true)
                }
                throw cancelled
            } catch (error: android.database.sqlite.SQLiteConstraintException) {
                if (createdTransient) {
                    cleanupTransientTrack(track.id, requireNoDownload = false)
                }
                // The track was deleted while the download was queued: the row of the download
                // would have no track to belong to. A raw constraint error is not a user message.
                throw SourceFailure("Трек удалён из библиотеки").also { it.initCause(error) }
            } catch (error: Exception) {
                if (createdTransient && persisted == null) {
                    cleanupTransientTrack(track.id, requireNoDownload = true)
                }
                throw error
            }
        }
    }

    suspend fun enqueueAll(tracks: List<Track>) = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext
        if (repository.preferences.appearance.first().offline) {
            throw SourceFailure("Отключите офлайн-режим, чтобы скачать треки")
        }
        val eligible = tracks.distinctBy(Track::id).filter { canDownloadTrack(it) && !DeletedTracks.isDeleted(it.id) }
        if (eligible.isEmpty()) return@withContext
        val ids = eligible.map(Track::id)
        val existingDownloads = ids.chunked(900).flatMap { dao.downloadsByTrackIds(it) }.associateBy(OfflineDownload::trackId)
        val candidates = eligible.filter { track ->
            val row = existingDownloads[track.id]
            canScheduleDownload(row?.state) || (row?.state == "complete" && !storage.isCompletePackageIntact(row))
        }
        if (candidates.isEmpty()) {
            if (!repository.preferences.appearance.first().offline) ensureSlotWorkers()
            return@withContext
        }
        enqueueTracksBatch(
            candidates = candidates,
            isOffline = { repository.preferences.appearance.first().offline },
            withTrackCommandLock = { id, block -> commandLocks.withLock(id) { block() } },
            scheduleLockedTrack = { track ->
                reconcileTrackLocked(track.id)
                val old = dao.download(track.id)
                if (!canScheduleDownload(old?.state)) return@enqueueTracksBatch null
                retryLedger.clear(track.id)
                if (old != null && old.retryNotBefore > 0L) {
                    workScheduleLocks.withLock(track.id) {
                        work.cancelUniqueWork(name(track.id)).result.awaitResult()
                    }
                }
                val isNewTrack = dao.track(track.id) == null
                if (isNewTrack) transientDownloads.mark(track.id)
                var persisted = false
                try {
                    repository.prepareDownload(track)
                    val record = buildQueuedRecord(track.id, old, storage.bytes(track.id))
                    withContext(NonCancellable) {
                        packageIndexLock.withLock { dao.putDownload(record) }
                    }
                    persisted = true
                    record
                } catch (cancelled: CancellationException) {
                    if (isNewTrack && !persisted) {
                        cleanupTransientTrack(track.id, requireNoDownload = true)
                    }
                    throw cancelled
                } catch (_: android.database.sqlite.SQLiteConstraintException) {
                    if (isNewTrack) {
                        cleanupTransientTrack(track.id, requireNoDownload = false)
                    }
                    null
                } catch (_: SourceFailure) {
                    if (isNewTrack && !persisted) {
                        cleanupTransientTrack(track.id, requireNoDownload = true)
                    }
                    null
                } catch (error: Exception) {
                    if (isNewTrack && !persisted) {
                        cleanupTransientTrack(track.id, requireNoDownload = true)
                    }
                    throw error
                }
            },
            ensureSlots = { ensureSlotWorkers() },
            pauseScheduledTrack = { id -> pause(id) },
            failScheduledTracks = { failedRecords, _ ->
                for (record in failedRecords) {
                    dao.downloadState(
                        record.trackId,
                        record.generation,
                        "failed",
                        "Не удалось запланировать загрузку. Нажмите «Повторить»",
                    )
                }
            },
        )
    }

    suspend fun pause(id: String) = withContext(Dispatchers.IO) { commandLocks.withLock(id) { pauseLocked(id) } }
    private suspend fun pauseLocked(id:String) {
        val old=dao.download(id)?:return
        // A worker can finish between reading this row and changing its state.
        if(dao.pauseDownload(id,old.generation,UUID.randomUUID().toString())==0)return
        cancelActiveTrackWorkLocked(id)
    }
    suspend fun pauseAll() = withContext(Dispatchers.IO) {
        dao.incompleteDownloads()
            .filter { it.state in setOf("queued", "preparing", "downloading") }
            .forEach { pause(it.trackId) }
    }
    private fun externalPrimaryFreeBytes(): Long? {
        val dir = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                ?.takeIf { it.exists() || it.parentFile?.exists() == true }
                ?: Environment.getExternalStorageDirectory()
        }.getOrNull() ?: return null
        val target = if (dir.exists()) dir else dir.parentFile ?: return null
        return runCatching { StatFs(target.absolutePath).availableBytes }.getOrNull()
    }

    internal suspend fun exportAudioFile(id: String, operationId: UUID) = trackLocks.withLock(id) {
        val saved = dao.download(id)?.takeIf { it.state == "complete" && it.uri.isNotBlank() }
            ?: throw SourceFailure("Сначала скачайте трек для офлайн-прослушивания")
        val track = dao.track(id) ?: throw SourceFailure("Трек отсутствует")
        val offline = repository.preferences.appearance.first().offline
        val disk = withContext(Dispatchers.IO) { storage }
        withContext(Dispatchers.IO) {
            validateAudioExportPreconditions(
                saved = saved,
                isPackageIntact = { disk.isCompletePackageIntact(saved) },
                internalFreeBytes = { disk.freeBytes() },
                externalFreeBytes = ::externalPrimaryFreeBytes,
            )
        }
        AudioFileExporter(context).export(track, OfflineAsset(id, saved.uri, saved.mimeType, saved.generation), disk, offline, operationId)
    }
    suspend fun resume(id:String) {val track=dao.track(id)?:throw SourceFailure("Трек отсутствует");enqueue(track)}
    suspend fun remove(id: String): String? = withContext(Dispatchers.IO) {
        commandLocks.withLock(id) {
            cancelAudioExportLocked(id)
            reconcileTrackLocked(id)
            val old = dao.download(id) ?: run {
                if (transientDownloads.isTransient(id)) {
                    try {
                        dao.deleteTransientTrackIfUnused(id)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                    }
                    transientDownloads.clear(id)
                }
                retryLedger.clear(id)
                return@withLock null
            }
            if (old.state == "removing") return@withLock old.generation
            val record = old.copy(generation = UUID.randomUUID().toString(), state = "removing", error = "", updatedAt = System.currentTimeMillis())
            cancelActiveTrackWorkLocked(id)
            retryLedger.clear(id)
            putAndSchedule(record)
            record.generation
        }
    }
    /** Keep the command lock through deletion so a new worker cannot recreate the package. */
    suspend fun deleteTrack(id: String) = withContext(Dispatchers.IO) {
        commandLocks.withLock(id) {
            withContext(NonCancellable) {
                cancelAudioExportLocked(id)
                val old = dao.download(id)
                val removal = old?.copy(generation = UUID.randomUUID().toString(), state = "removing")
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
                } catch (error: Exception) {
                    if (removal != null)
                        dao.downloadState(id, removal.generation, "remove_failed", "Не удалось удалить файлы. Повторите удаление")
                    throw SourceFailure("Не удалось удалить файлы трека. Повторите удаление").also { it.initCause(error) }
                }
            }
        }
    }
    /** Recover even the crash window between the Room transaction and WorkManager enqueue. */
    suspend fun reconcile() = withContext(Dispatchers.IO) {
        var needsSlots = false
        for (snapshot in dao.incompleteDownloads()) {
            commandLocks.withLock(snapshot.trackId) {
                guard {
                    if (reconcileTrackLocked(snapshot.trackId)) needsSlots = true
                }
            }
        }
        for (snapshot in dao.allCompleteDownloads()) {
            commandLocks.withLock(snapshot.trackId) {
                guard {
                    reconcileTrackLocked(snapshot.trackId)
                }
            }
        }
        if (needsSlots) ensureSlotWorkers()
        val exporter = AudioFileExporter(context)
        for (id in exporter.pendingExportTrackIds()) {
            commandLocks.withLock(id) {
                guard {
                    when (dao.download(id)?.state) {
                        "complete" -> {
                            enqueueExportWorkerLocked(id)
                            exporter.clearPendingExport(id)
                            pendingExportState.update { it - id }
                        }
                        "queued", "preparing", "downloading", "paused" -> Unit
                        else -> {
                            exporter.clearPendingExport(id)
                            pendingExportState.update { it - id }
                        }
                    }
                }
            }
        }
    }

    /** Called with the command lock held. A running worker owns the track lock. */
    private suspend fun reconcileTrackLocked(id: String): Boolean {
        return trackLocks.tryWithLock(id) {
            val record = dao.download(id) ?: return@tryWithLock false
            if (record.state == "complete") {
                if (!storage.isCompletePackageIntact(record)) {
                    val nextGen = UUID.randomUUID().toString()
                    if (dao.markCompleteMissing(id, record.generation, nextGen, MISSING_OFFLINE_PACKAGE_MESSAGE) > 0) {
                        runCatching {
                            offlineReads.withRemoval(id, timeoutMs = 2_000L) {
                                storage.remove(id)
                            }
                        }
                    }
                }
                return@tryWithLock false
            }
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
        internal const val UNMETERED_WAITING_MESSAGE = "Ожидание безлимитной сети (Wi-Fi)"
        internal const val MISSING_OFFLINE_PACKAGE_MESSAGE = "Скачанный файл не найден или повреждён. Нажмите «Повторить»"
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
