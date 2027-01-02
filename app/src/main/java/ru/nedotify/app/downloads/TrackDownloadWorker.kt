package ru.nedotify.app.downloads

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Downloader
import androidx.work.*
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Scale
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.nedotify.app.MainActivity
import ru.nedotify.app.NeDotifyApp
import ru.nedotify.app.R
import ru.nedotify.app.data.MediaUrlPolicy
import ru.nedotify.app.data.DOWNLOAD_AUDIO_UNAVAILABLE
import ru.nedotify.app.data.OfflineDownload
import ru.nedotify.app.data.ResolvedStream
import ru.nedotify.app.data.SourceFailure
import ru.nedotify.app.data.SourceConnectionFailure
import ru.nedotify.app.data.TrackAvailability
import ru.nedotify.app.data.YouTubeGuestAudioUnavailable
import ru.nedotify.app.data.artworkModel
import ru.nedotify.app.data.classifyAvailabilityFailure
import ru.nedotify.app.data.mediaStatusMessage
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@UnstableApi
class TrackDownloadWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    internal var testHost: DownloadWorkerHost? = null
    private val app: DownloadWorkerHost
        get() = testHost
            ?: (applicationContext as? DownloadWorkerHost)
            ?: (applicationContext as NeDotifyApp).let { real ->
                object : DownloadWorkerHost {
                    override val downloads get() = real.downloads
                    override val repository get() = real.repository
                }
            }
    private val downloads get()=app.downloads
    private val dao get()=app.repository.dao
    private val isSlotWorker get() = inputData.getBoolean(KEY_SLOT_WORKER, false)
    private val slotIndex get() = inputData.getInt(KEY_SLOT_INDEX, 0)

    private data class TrackExecutionOutcome(
        val result: Result,
        val postAction: (suspend () -> Unit)? = null,
    )

    override suspend fun doWork(): Result {
        if (isSlotWorker) return runSlotWorker()
        val trackId = inputData.getString("trackId") ?: return Result.failure()
        val generation = id.toString()
        val foregroundSession = createForegroundSession()
        val outcome = try {
            downloads.trackLocks.withLock(trackId) {
                val job = currentCoroutineContext().job
                downloads.registerActiveTrackJob(trackId, generation, job)
                try {
                    executeTrack(trackId, generation, slotMode = false, foregroundSession = foregroundSession)
                } finally {
                    downloads.clearActiveTrackJob(trackId, generation, job)
                }
            }
        } finally {
            foregroundSession.clear()
        }
        outcome.postAction?.invoke()
        return outcome.result
    }

    private suspend fun runSlotWorker(): Result {
        val foregroundSession = createForegroundSession()
        downloads.registerSlotWorker(slotIndex, id)
        try {
            while (currentCoroutineContext().isActive) {
                if (app.repository.preferences.appearance.first().offline) break
                if (shouldDeferForMeteredNetwork(downloads.currentWifiOnly(), downloads.isActiveNetworkMetered())) {
                    downloads.unregisterSlotWorker(slotIndex, id)
                    downloads.rescheduleSlotForUnmetered(slotIndex)
                    break
                }
                val claimed: OfflineDownload? = downloads.slotDispatchLock.withLock {
                    val next = dao.nextQueuedDownload(System.currentTimeMillis())
                    if (next == null) {
                        downloads.unregisterSlotWorker(slotIndex, id)
                        null
                    } else {
                        val workerGen = UUID.randomUUID().toString()
                        if (dao.claimQueuedDownload(next.trackId, next.generation, workerGen) > 0) {
                            next.copy(generation = workerGen, state = "preparing")
                        } else {
                            next.copy(generation = "")
                        }
                    }
                }
                if (claimed == null) break
                if (claimed.generation.isEmpty()) continue
                val trackId = claimed.trackId
                val claimGen = claimed.generation
                supervisorScope {
                    val trackJob = launch {
                        val outcome = downloads.trackLocks.withLock(trackId) {
                            val job = currentCoroutineContext().job
                            downloads.registerActiveTrackJob(trackId, claimGen, job)
                            try {
                                executeTrack(
                                    trackId = trackId,
                                    generation = claimGen,
                                    slotMode = true,
                                    foregroundSession = foregroundSession,
                                )
                            } finally {
                                downloads.clearActiveTrackJob(trackId, claimGen, job)
                            }
                        }
                        outcome.postAction?.invoke()
                    }
                    trackJob.join()
                }
                currentCoroutineContext().ensureActive()
            }
        } finally {
            withContext(NonCancellable) {
                foregroundSession.clear()
                downloads.unregisterSlotWorker(slotIndex, id)
            }
        }
        return Result.success()
    }

    private suspend fun executeTrack(
        trackId: String,
        generation: String,
        slotMode: Boolean,
        foregroundSession: DownloadForegroundSession,
    ): TrackExecutionOutcome {
        val record = dao.download(trackId)
        if (record?.generation != generation || record.state !in setOf("queued", "preparing", "downloading")) {
            return TrackExecutionOutcome(Result.success())
        }
        val track = dao.track(trackId) ?: return TrackExecutionOutcome(Result.failure())
        var startBytes = 0L
        try {
            if (app.repository.preferences.appearance.first().offline) {
                dao.downloadState(trackId, generation, "paused")
                return TrackExecutionOutcome(Result.success())
            }
            suspend fun checkUnmeteredOrThrow() {
                if (downloads.isMeteredNetworkBlocked()) throw MeteredNetworkDeferredException()
            }
            fun checkUnmeteredSync() {
                if (downloads.isMeteredNetworkBlockedNow()) throw MeteredNetworkDeferredException()
            }
            checkUnmeteredOrThrow()
            startBytes = withContext(Dispatchers.IO) { downloads.storage.bytes(trackId) }
            val quality = app.repository.audioSettings.settings.first().quality
            suspend fun transferAsset(url: String, mime: String, hlsManifest: HlsPackage?) {
                val storage=withContext(Dispatchers.IO){downloads.storage}
                val hls = hlsManifest != null
                if(dao.downloadSource(trackId,generation,url,mime)==0)throw CancellationException("Replaced")
                currentCoroutineContext().ensureActive()
                if(dao.downloadState(trackId,generation,"downloading")==0)throw CancellationException("Replaced")
                // The disk must have room. A full disk fails in exactly the
                // same way on every attempt, so it is not a transient error.
                val free=withContext(Dispatchers.IO){storage.freeBytes()}
                if(free==null)throw FreeSpaceUnknownException()
                if(!freeSpaceSufficient(free,MIN_FREE_BYTES))throw diskFullFailure()
                // Refresh signed manifest URLs before resuming the package.
                checkUnmeteredOrThrow()
                if (hlsManifest != null) withContext(Dispatchers.IO) { storage.prepareHls(trackId, hlsManifest) }
                val observed=DownloadStorage.observedKeys()
                val downloader=withContext(Dispatchers.IO){storage.downloader(trackId,url,mime,observed,networkGuard=::checkUnmeteredSync)}
                var declared=-1L
                val stopped=AtomicReference<Exception?>()
                val progressClock=DownloadProgressClock(SystemClock.elapsedRealtime())
                coroutineScope {
                    val updates=Channel<Triple<Long,Long,Float>>(Channel.CONFLATED)
                    val writer=launch {
                        var lastNotification=0L
                        for((bytes,total,percent) in updates) {
                            dao.downloadProgress(trackId,generation,bytes,total,percent)
                            if (foregroundSession.active && SystemClock.elapsedRealtime() - lastNotification > 2000) {
                                foregroundSession.updateProgress(track.title, percent)
                                lastNotification = SystemClock.elapsedRealtime()
                            }
                        }
                    }
                    // The media client has no total budget, so a transfer
                    // that stops making progress is bounded here instead:
                    // the attempt is cancelled and retried, and the retry
                    // resumes the bytes that were already committed.
                    val watchdog=launch {
                        var remaining=STALL_TIMEOUT_MS
                        while(isActive) {
                            delay(remaining)
                            remaining=STALL_TIMEOUT_MS-progressClock.idleFor(SystemClock.elapsedRealtime())
                            if(remaining<=0)throw IOException("Загрузка остановилась")
                        }
                    }
                    val policyWatcher = launch {
                        app.repository.audioSettings.settings
                            .map { it.wifiOnlyDownloads }
                            .distinctUntilChanged()
                            .collect { wifiOnly ->
                                if (shouldDeferForMeteredNetwork(wifiOnly, downloads.isActiveNetworkMetered())) {
                                    if (stopped.compareAndSet(null, MeteredNetworkDeferredException())) {
                                        downloader.cancel()
                                    }
                                }
                            }
                    }
                    var lastUpdate=0L
                    var lastSpaceCheckAt = 0L
                    var lastSpaceCheckBytes = 0L
                    var lastSpaceDeclared = -1L
                    var lastFreeBytes: Long? = free
                    try {
                        checkUnmeteredOrThrow()
                        awaitDownload(downloader,Downloader.ProgressListener {total,bytes,percent->
                            val now=SystemClock.elapsedRealtime()
                            progressClock.onProgress(bytes,now)
                            declared=maxOf(declared,total)
                            if (now - lastSpaceCheckAt >= 500L ||
                                bytes - lastSpaceCheckBytes >= 262_144L ||
                                declared > lastSpaceDeclared
                            ) {
                                lastSpaceCheckAt = now
                                lastSpaceCheckBytes = bytes
                                lastSpaceDeclared = declared
                                lastFreeBytes = storage.freeBytes()
                            }
                            val freeNow = lastFreeBytes
                            val failure=when {
                                exceedsDownloadCeiling(maxOf(bytes,declared))->
                                    SourceFailure("Файл слишком большой для офлайн-загрузки")
                                freeNow == null -> FreeSpaceUnknownException()
                                !canContinueDownload(freeNow, declared, bytes) -> diskFullFailure()
                                else->null
                            }
                            if(failure!=null) {
                                if(stopped.compareAndSet(null,failure))downloader.cancel()
                            } else if(lastUpdate == 0L || now-lastUpdate>=1_500) {
                                lastUpdate=now
                                val reported=if(declared>0)(bytes.toDouble()/declared*100).coerceIn(0.0,98.0).toFloat()
                                    else percent.coerceAtMost(98f)
                                updates.trySend(Triple(bytes,declared,reported))
                            }
                        })
                        stopped.get()?.let {throw it}
                    } catch(error:Exception) {
                        currentCoroutineContext().ensureActive()
                        throw (stopped.get()?:error)
                    } finally {
                        policyWatcher.cancel()
                        watchdog.cancel()
                        updates.close()
                    }
                    writer.join()
                }
                currentCoroutineContext().ensureActive()
                val keep = canonicalPackageKeys(trackId, url, hlsManifest)
                val size=withContext(Dispatchers.IO){storage.prune(trackId,keep);storage.bytes(trackId)}
                dao.downloadProgress(trackId, generation, size, maxOf(size, declared), 99f)
                val verdict=if(hlsManifest!=null) {
                    if (withContext(Dispatchers.IO) { storage.completeHls(trackId, hlsManifest) })
                        DownloadCompletion.Complete
                    else DownloadCompletion.Incomplete("HLS загружен не полностью")
                } else downloadCompletion(expectedTotal(declared),
                    withContext(Dispatchers.IO){storage.cachedBytes(downloadCacheKey(trackId,url))})
                when(verdict) {
                    is DownloadCompletion.Incomplete->{
                        withContext(Dispatchers.IO) { if (hls) storage.remove(trackId) else storage.removeProgressive(trackId, url) }
                        dao.resetDownloadProgress(trackId, generation)
                        throw InvalidDownloadedAudio(verdict.reason)
                    }
                    DownloadCompletion.Complete->Unit
                }
                try {
                    storage.verifyAudio(trackId, url, mime, track.durationMs, hlsManifest)
                } catch (defect: DeterministicAudioDefect) {
                    withContext(Dispatchers.IO) { storage.remove(trackId) }
                    dao.resetDownloadProgress(trackId, generation)
                    throw defect
                } catch (invalid: SourceFailure) {
                    // The bytes passed the transfer check but failed audio validation.
                    // A retry has to fetch them again instead of reusing the same package.
                    withContext(Dispatchers.IO) { storage.remove(trackId) }
                    dao.resetDownloadProgress(trackId, generation)
                    throw InvalidDownloadedAudio(invalid.message.orEmpty()).also { it.initCause(invalid) }
                }
                if(dao.completeDownload(trackId,generation,size,maxOf(size,declared))==0)
                    throw CancellationException("Replaced")
            }
            var transferMadeProgress = false
            val lastHlsPackages = mutableMapOf<String, HlsPackage>()
            suspend fun transfer(stream: ResolvedStream) {
                transferMadeProgress = false
                val originSource = stream.url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor)
                    ?: throw SourceFailure("Источник вернул неподдерживаемый адрес аудио")
                val mime = stream.mimeType.orEmpty()
                if (!mime.equals("application/x-mpegURL", true)) {
                    val key = downloadCacheKey(trackId, stream.url)
                    var bytesBefore = withContext(Dispatchers.IO) { downloads.storage.cachedBytes(key) }
                    try {
                        runWithSingleProgressiveRestart(
                            prepareRestart = {
                                withContext(Dispatchers.IO) { downloads.storage.removeProgressive(trackId, stream.url) }
                                bytesBefore = 0L
                                dao.resetDownloadProgress(trackId, generation)
                                if (dao.downloadState(trackId, generation, "preparing") == 0) {
                                    throw CancellationException("Replaced")
                                }
                                checkUnmeteredOrThrow()
                            },
                            attempt = {
                                transferAsset(stream.url, mime, null)
                            },
                        )
                    } catch (error: Exception) {
                        transferMadeProgress = withContext(Dispatchers.IO) {
                            downloads.storage.cachedBytes(key) > bytesBefore
                        }
                        throw error
                    }
                    return
                }
                val storage = withContext(Dispatchers.IO) { downloads.storage }
                val rejected = mutableSetOf<String>()
                var rejectedTransfer: Exception? = null
                var hlsIoVariantSwitches = 0
                while (true) {
                    checkUnmeteredOrThrow()
                    val pack = try {
                        storage.verifyVod(stream.url, quality, rejected, originSource, networkGuard = ::checkUnmeteredSync)
                    } catch (metered: MeteredNetworkDeferredException) {
                        throw metered
                    } catch (error: SourceFailure) {
                        if (isMeteredDeferredError(error)) throw error
                        if (mediaOriginRequestsDelay(error) || downloadRetry(error, 0, mediaResponseStatus(error))) throw error
                        rejectedTransfer?.let { throw it }
                        if (error is DeterministicAudioDefect || error.httpCode != null || error is SourceConnectionFailure) throw error
                        throw InvalidDownloadedAudio(error.message.orEmpty()).also { it.initCause(error) }
                    }
                    lastHlsPackages[stream.url] = pack
                    val mediaBytesBefore = withContext(Dispatchers.IO) { storage.mediaBytes(trackId, pack) }
                    try {
                        audioDurationDefect(track.durationMs, pack.durationUs / 1_000L)?.let { defect ->
                            throw DeterministicAudioDefect(defect)
                        }
                        transferAsset(pack.url, mime, pack)
                        return
                    } catch (error: Exception) {
                        // The manifest, init block, and keys are not audio progress. Only newly cached media segment ranges count.
                        val mediaBytesAfter = withContext(Dispatchers.IO) { storage.mediaBytes(trackId, pack) }
                        transferMadeProgress = mediaBytesAfter > mediaBytesBefore
                        if (mediaBytesAfter == 0L) {
                            withContext(Dispatchers.IO) { storage.removeHlsPackageResources(trackId, pack) }
                        }
                        val status = mediaResponseStatus(error)
                        val canSwitchVariant = pack.variant != null && (
                            canTryAnotherDownloadCandidate(error, transferMadeProgress) ||
                                (status == null && hlsIoVariantSwitches < MAX_HLS_IO_VARIANT_SWITCHES &&
                                    canTrySameRecordingFormat(error, transferMadeProgress, downloads.isNetworkConnected()))
                        )
                        if (!canSwitchVariant) throw error
                        if (mediaBytesAfter > 0L) {
                            withContext(Dispatchers.IO) { storage.removeHlsPackageResources(trackId, pack) }
                            dao.resetDownloadProgress(trackId, generation)
                        }
                        if (status == null && !canTryAnotherDownloadCandidate(error, transferMadeProgress)) {
                            hlsIoVariantSwitches++
                        }
                        rejected += pack.variant
                        rejectedTransfer = error
                        if (dao.downloadState(trackId,generation,"preparing")==0)throw CancellationException("Replaced")
                    }
                }
            }
            downloadGate(downloads.slots, {
                foregroundSession.ensureStarted(track.title)
            }) {
                if(dao.downloadState(trackId,generation,"preparing")==0)throw CancellationException("Replaced")
                app.repository.downloadWithCandidates(
                    track = track,
                    canTryNext = { canTryAnotherDownloadCandidate(it, transferMadeProgress) },
                    quality = quality,
                    hasTransferProgress = { transferMadeProgress },
                    beforeTransfer = {
                        transferMadeProgress = false
                        checkUnmeteredOrThrow()
                    },
                    cleanupFailedFormat = { failed ->
                        if (failed.mimeType.equals("application/x-mpegURL", true)) {
                            val pack = lastHlsPackages.remove(failed.url)
                            withContext(Dispatchers.IO) {
                                if (pack != null) downloads.storage.removeHlsPackageResources(trackId, pack)
                                else downloads.storage.remove(trackId)
                            }
                        } else {
                            withContext(Dispatchers.IO) { downloads.storage.removeProgressive(trackId, failed.url) }
                        }
                        dao.resetDownloadProgress(trackId, generation)
                    },
                ) { stream ->
                    checkUnmeteredOrThrow()
                    if(dao.downloadState(trackId,generation,"preparing")==0)throw CancellationException("Replaced")
                    transfer(stream)
                }
            }
            withContext(Dispatchers.IO) {
                downloads.retryLedger.clear(trackId)
                downloads.transientDownloads.clear(trackId)
            }
            app.repository.availability.recordPlaybackOutcome(trackId, TrackAvailability.AVAILABLE)
            val asyncScope = (applicationContext as? NeDotifyApp)?.ioScope
            if (asyncScope != null) {
                val coverUrl = track.coverUrl
                asyncScope.launch {
                    cacheTrackArtwork(coverUrl, { app.repository.preferences.appearance.first().offline })
                }
            } else {
                cacheTrackArtwork(track.coverUrl, { app.repository.preferences.appearance.first().offline })
            }
            return TrackExecutionOutcome(
                result = Result.success(),
                postAction = { downloads.triggerPendingAudioExport(trackId) },
            )
        } catch (metered: MeteredNetworkCancellationException) {
            val needsSlots = downloads.rescheduleTrackForUnmetered(trackId, generation)
            return TrackExecutionOutcome(
                result = Result.success(),
                postAction = if (!slotMode && needsSlots) ({
                    withContext(NonCancellable) { downloads.ensureSlotWorkers() }
                }) else null,
            )
        } catch(cancelled:CancellationException) {
            if (downloads.isMeteredNetworkBlockedNow()) {
                val needsSlots = downloads.rescheduleTrackForUnmetered(trackId, generation)
                return TrackExecutionOutcome(
                    result = Result.success(),
                    postAction = if (!slotMode && needsSlots) ({
                        withContext(NonCancellable) { downloads.ensureSlotWorkers() }
                    }) else null,
                )
            }
            withContext(NonCancellable){dao.downloadInterrupted(trackId,generation)}
            throw cancelled
        } catch(error:Exception) {
            if (isMeteredDeferredError(error)) {
                val needsSlots = downloads.rescheduleTrackForUnmetered(trackId, generation)
                return TrackExecutionOutcome(
                    result = Result.success(),
                    postAction = if (!slotMode && needsSlots) ({
                        withContext(NonCancellable) { downloads.ensureSlotWorkers() }
                    }) else null,
                )
            }
            val status=mediaResponseStatus(error)
            val isMediaAccess = isMediaAccessFailure(error)
            val (currentBytes, authProgressed, attempts) = withContext(Dispatchers.IO) {
                val bytes = runCatching { downloads.storage.bytes(trackId) }.getOrDefault(startBytes)
                val progressed = (status == 401 || status == 403) &&
                    isMediaAccess &&
                    bytes > maxOf(startBytes, downloads.retryLedger.lastProgressedBytes(trackId)) &&
                    downloads.retryLedger.progressedAuthAttempts(trackId) < MAX_PROGRESSED_AUTH_RETRIES
                val retryAttempts = when {
                    progressed -> 0
                    status == 401 || status == 403 -> downloads.retryLedger.authAttempts(trackId)
                    status == 429 || status == 503 -> record.retryAttempts + downloads.retryLedger.ioAttempts(trackId) + runAttemptCount
                    else -> downloads.retryLedger.ioAttempts(trackId) + runAttemptCount
                }
                Triple(bytes, progressed, retryAttempts)
            }
            val retry=downloadRetry(error,attempts,status)
            val message = failureText(error, status)
            val notBefore = if (retry) downloadRetryNotBefore(error, status, System.currentTimeMillis()) else null
            if (notBefore != null) {
                return if (downloads.deferRetry(record.copy(generation = generation), notBefore, record.retryAttempts + 1, message, fromSlotWorker = slotMode)) {
                    TrackExecutionOutcome(Result.success())
                } else {
                    withContext(Dispatchers.IO) { downloads.retryLedger.clear(trackId) }
                    notifyDownloadFailed(trackId, track.title, message)
                    TrackExecutionOutcome(
                        result = Result.failure(),
                        postAction = { downloads.clearPendingAudioExportOnFailure(trackId, track.title, message) },
                    )
                }
            } else if (retry) {
                withContext(Dispatchers.IO) {
                    when {
                        authProgressed -> downloads.retryLedger.recordProgressedAuth(trackId, currentBytes)
                        status == 401 || status == 403 -> downloads.retryLedger.incrementAuth(trackId)
                        else -> downloads.retryLedger.incrementIo(trackId)
                    }
                }
                val delayMs = if (status == 401 || status == 403) 2_000L
                else minOf(30_000L shl attempts.coerceAtMost(3), 5 * 60_000L)
                if (downloads.deferTransientRetry(
                        record.copy(generation = generation),
                        System.currentTimeMillis() + delayMs,
                        message,
                        fromSlotWorker = slotMode,
                    )
                ) {
                    return TrackExecutionOutcome(Result.success())
                }
                withContext(Dispatchers.IO) { downloads.retryLedger.clear(trackId) }
                notifyDownloadFailed(trackId, track.title, message)
                return TrackExecutionOutcome(
                    result = Result.failure(),
                    postAction = { downloads.clearPendingAudioExportOnFailure(trackId, track.title, message) },
                )
            } else {
                if (isDiskFull(error)) {
                    withContext(Dispatchers.IO) { runCatching { downloads.storage.remove(trackId) } }
                    dao.resetDownloadProgress(trackId, generation)
                }
                val finalMessage = message
                withContext(Dispatchers.IO) { downloads.retryLedger.clear(trackId) }
                dao.downloadState(trackId, generation, "failed", finalMessage)
                notifyDownloadFailed(trackId, track.title, finalMessage)
                return TrackExecutionOutcome(
                    result = Result.failure(),
                    postAction = { downloads.clearPendingAudioExportOnFailure(trackId, track.title, finalMessage) },
                )
            }
        }
    }
    private suspend fun cacheTrackArtwork(coverUrl: String, isOffline: suspend () -> Boolean) {
        warmTrackArtworkCache(
            coverUrl = coverUrl,
            isOffline = isOffline,
            filesDir = applicationContext.filesDir,
        ) { model ->
            withTimeoutOrNull(ARTWORK_WARM_TIMEOUT_MS) {
                val request = ImageRequest.Builder(applicationContext)
                    .data(model)
                    .size(ARTWORK_WARM_MAX_PX, ARTWORK_WARM_MAX_PX)
                    .scale(Scale.FIT)
                    .allowHardware(false)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .networkCachePolicy(CachePolicy.ENABLED)
                    .build()
                applicationContext.imageLoader.execute(request)
            }
        }
    }
    private fun notifyDownloadFailed(trackId: String, title: String, message: String) {
        val manager = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        try {
            val open = PendingIntent.getActivity(
                applicationContext, 0,
                Intent(applicationContext, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = NotificationCompat.Builder(applicationContext, DOWNLOAD_CHANNEL)
                .setSmallIcon(R.drawable.ic_nedotify)
                .setContentTitle("Не удалось скачать: $title")
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setOngoing(false)
                .build()
            manager.notify((trackId.hashCode() and 0x3fffffff) + 10_000, notification)
        } catch (_: SecurityException) {
            // Permission can be revoked at runtime.
        }
    }
    private val progressNotificationId: Int
        get() = if (isSlotWorker) 200 + slotIndex else (id.hashCode() and 0x3fffffff) + 100

    private fun createForegroundSession(): DownloadForegroundSession = DownloadForegroundSession(
        startForeground = { title, percent -> setForeground(notification(title, percent)) },
        notifyProgress = ::updateProgressNotification,
        cancelNotification = ::cancelProgressNotification,
    )

    private fun updateProgressNotification(title: String, percent: Float) {
        val manager = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        try {
            manager.notify(progressNotificationId, buildProgressNotification(title, percent))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!foregroundStartRestricted(error)) {
                android.util.Log.w("NeDotify", "Could not update download progress notification", error)
            }
        }
    }

    private fun cancelProgressNotification() {
        runCatching {
            applicationContext.getSystemService(NotificationManager::class.java)?.cancel(progressNotificationId)
        }
    }

    private fun buildProgressNotification(title: String, percent: Float = -1f): Notification {
        val open = PendingIntent.getActivity(
            applicationContext,
            0,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(applicationContext, DOWNLOAD_CHANNEL)
            .setSmallIcon(R.drawable.ic_nedotify)
            .setContentTitle("Скачивание музыки")
            .setContentText(title)
            .setContentIntent(open)
            .setProgress(100, percent.coerceIn(0f, 100f).toInt(), percent < 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun notification(title: String, percent: Float = -1f): ForegroundInfo =
        ForegroundInfo(progressNotificationId, buildProgressNotification(title, percent), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    companion object {
        internal const val KEY_SLOT_WORKER = "slotWorker"
        internal const val KEY_SLOT_INDEX = "slotIndex"
        private const val DOWNLOAD_CHANNEL = "music-downloads"
        private const val MAX_PROGRESSED_AUTH_RETRIES = 3
        /**
         * A transfer that makes no progress for this long is a dead transfer.
         *
         * The watchdog bounds a transfer that **stops**: the media client has
         * no total budget, so nothing else would end it. It does **not** bound
         * a connection that keeps trickling bytes — such a transfer looks
         * like progress, and neither the read timeout nor the watchdog can
         * tell it apart from a slow but healthy one. That residual is
         * recorded, not claimed away.
         */
        const val STALL_TIMEOUT_MS=60_000L
        private const val MAX_HLS_IO_VARIANT_SWITCHES = 2
        private const val ARTWORK_WARM_TIMEOUT_MS = 15_000L
        private const val ARTWORK_WARM_MAX_PX = 512
    }
}

/**
 * Best-effort disk-cache warming for remote track covers upon offline download completion.
 * Failures are swallowed so artwork network issues can never fail or retry an audio download.
 */
internal suspend fun warmTrackArtworkCache(
    coverUrl: String,
    isOffline: suspend () -> Boolean,
    filesDir: File?,
    fetch: suspend (String) -> Unit,
) {
    if (coverUrl.isBlank()) return
    val model = artworkModel(coverUrl, offline = false, filesDir = filesDir) ?: return
    if (!model.startsWith("https://", ignoreCase = true)) return
    if (isOffline()) return
    try {
        fetch(model)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Artwork warming is strictly best-effort and non-fatal.
    }
}

internal fun canTryAnotherDownloadCandidate(
    error: Exception,
    madeProgress: Boolean = false,
): Boolean {
    if (error is CancellationException || error is MeteredNetworkCancellationException ||
        error is FreeSpaceUnknownException || isDiskFull(error)
    ) return false
    val chain = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
    if (chain.any { it is MeteredNetworkDeferredException }) return false
    if (chain.any { it is DeterministicAudioDefect }) return true
    if (error is InvalidDownloadedAudio) return true
    val status = mediaResponseStatus(error)
    if (status in setOf(401, 403)) {
        val isMediaAccess = isMediaAccessFailure(error)
        return !madeProgress || !isMediaAccess
    }
    if (status in setOf(404, 410)) return true
    if (madeProgress || mediaOriginRequestsDelay(error, status)) return false
    return status != null && status in 500..599
}

internal fun canTrySameRecordingFormat(
    error: Exception,
    madeProgress: Boolean = false,
    networkConnected: Boolean = true,
): Boolean {
    if (error is CancellationException || error is MeteredNetworkCancellationException ||
        isDiskFull(error)
    ) return false
    val chain = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
    if (chain.any {
            it is MeteredNetworkDeferredException || it is MeteredNetworkCancellationException ||
                it is FreeSpaceUnknownException || it is java.io.FileNotFoundException ||
                it is OfflineReadLeaseTimeoutException
        }
    ) return false
    if (canTryAnotherDownloadCandidate(error, madeProgress)) return true
    if (madeProgress || !networkConnected) return false
    val status = mediaResponseStatus(error)
    if (status != null || mediaOriginRequestsDelay(error, status)) return false
    if (chain.any { it is SourceFailure && it !is SourceConnectionFailure }) return false
    return chain.any { it is IOException || it is SourceConnectionFailure }
}

internal fun shouldDeferForMeteredNetwork(wifiOnly: Boolean, isMetered: Boolean): Boolean =
    wifiOnly && isMetered

/**
 * Coordinates a single `setForeground()` promotion per worker slot and routes subsequent
 * progress refreshes through `NotificationManager.notify()`, clearing the progress
 * notification when the worker exits.
 */
internal class DownloadForegroundSession(
    private val startForeground: suspend (title: String, percent: Float) -> Unit,
    private val notifyProgress: (title: String, percent: Float) -> Unit,
    private val cancelNotification: () -> Unit,
) {
    var attempted: Boolean = false
        private set
    var active: Boolean = false
        private set

    suspend fun ensureStarted(title: String, percent: Float = -1f): Boolean {
        if (!attempted) {
            attempted = true
            active = tryDownloadForeground { startForeground(title, percent) }
            return active
        }
        if (active) {
            notifyProgress(title, percent)
        }
        return active
    }

    fun updateProgress(title: String, percent: Float) {
        if (active) {
            notifyProgress(title, percent)
        }
    }

    fun clear() {
        if (attempted || active) {
            active = false
            cancelNotification()
        }
    }
}

/**
 * Executes a progressive transfer and performs at most one immediate clean restart from byte 0
 * when the origin triggers [ProgressiveRestartRequiredException] (e.g. `200 OK` or `416` on a
 * `Range` resume, changed validator, or changed content length), without burning `ioAttempts`.
 */
internal suspend fun runWithSingleProgressiveRestart(
    prepareRestart: suspend () -> Unit,
    attempt: suspend () -> Unit,
) {
    var restarted = false
    while (true) {
        try {
            attempt()
            return
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!restarted && isProgressiveRestartRequired(error)) {
                restarted = true
                prepareRestart()
                continue
            }
            throw error
        }
    }
}

/** A normal WorkManager JobService retains its execution budget when Android refuses FGS. */
internal suspend fun tryDownloadForeground(start:suspend ()->Unit):Boolean = try {start();true}
catch(cancelled:CancellationException) {throw cancelled}
catch(error:Exception) {if(foregroundStartRestricted(error))false else throw error}

@UnstableApi
class RemoveDownloadWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    internal var testHost: DownloadWorkerHost? = null
    private val app: DownloadWorkerHost
        get() = testHost
            ?: (applicationContext as? DownloadWorkerHost)
            ?: (applicationContext as NeDotifyApp).let { real ->
                object : DownloadWorkerHost {
                    override val downloads get() = real.downloads
                    override val repository get() = real.repository
                }
            }

    override suspend fun doWork():Result {
        val trackId=inputData.getString("trackId")?:return Result.failure()
        return app.downloads.trackLocks.withLock(trackId) {
            val record = app.repository.dao.download(trackId)
            if(record?.generation!=id.toString() || record.state != "removing")return@withLock Result.success()
            try {
                app.downloads.offlineReads.withRemoval(trackId) {withContext(Dispatchers.IO){app.downloads.storage.remove(trackId)}}
                app.repository.dao.deleteDownload(trackId,id.toString())
                withContext(Dispatchers.IO) {
                    app.downloads.retryLedger.clear(trackId)
                    if (app.downloads.transientDownloads.isTransient(trackId)) {
                        app.repository.dao.deleteTransientTrackIfUnused(trackId)
                        app.downloads.transientDownloads.clear(trackId)
                    }
                }
                Result.success()
            } catch(cancelled:CancellationException) {
                throw cancelled
            } catch(error:Exception){
                if(error is IOException && error !is OfflineReadLeaseTimeoutException && runAttemptCount<3)Result.retry() else {
                    app.repository.dao.downloadState(trackId,id.toString(),"remove_failed","Не удалось удалить файлы. Повторите удаление")
                    Result.failure()
                }
            }
        }
    }
}

fun failureText(error:Exception,status:Int?):String {
    val deterministic = generateSequence<Throwable>(error) { it.cause }.take(12)
        .filterIsInstance<DeterministicAudioDefect>().firstOrNull()
    if (deterministic != null) return deterministic.message.orEmpty().take(240)
    return when {
        foregroundStartRestricted(error)->"Android ограничил фоновую загрузку. Откройте приложение и повторите загрузку позже"
        isDiskFull(error)->DISK_FULL_MESSAGE
        error is FreeSpaceUnknownException->error.message.orEmpty()
        error is YouTubeGuestAudioUnavailable -> DOWNLOAD_AUDIO_UNAVAILABLE
        error is InvalidDownloadedAudio->error.message.orEmpty()
        error is SourceFailure->error.message.orEmpty().take(240)
        status==401 || status==403->mediaStatusMessage(status)?:"Ссылка истекла или источник ограничил доступ. Повторите загрузку"
        status==429->"Источник ограничил частоту запросов. Повторите позже"
        status!=null && status in 500..599->"Источник временно недоступен. Повторите позже"
        error is java.io.FileNotFoundException->"Не удалось сохранить музыку. Проверьте свободное место"
        isProgressiveRestartRequired(error)->"Источник изменил файл. Повторите загрузку"
        error is IOException->"Соединение прервано. Загрузку можно продолжить"
        else->"Не удалось скачать трек. Повторите попытку"
    }
}

internal fun foregroundStartRestricted(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(12).any { cause ->
        cause is SecurityException ||
            generateSequence<Class<*>>(cause.javaClass) { it.superclass }.any { cls ->
                cls.simpleName in setOf(
                    "ForegroundServiceStartNotAllowedException",
                    "ForegroundServiceTypeNotAllowedException",
                    "StartForegroundCalledOnStoppedServiceException",
                    "ForegroundServiceDidNotStartInTimeException",
                    "RemoteServiceException",
                )
            } ||
            (cause is IllegalStateException && cause.message.orEmpty().contains("foreground", ignoreCase = true))
    }
