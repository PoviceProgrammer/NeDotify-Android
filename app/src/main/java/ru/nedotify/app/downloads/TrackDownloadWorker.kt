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
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import ru.nedotify.app.MainActivity
import ru.nedotify.app.NeDotifyApp
import ru.nedotify.app.R
import ru.nedotify.app.data.MediaUrlPolicy
import ru.nedotify.app.data.DOWNLOAD_AUDIO_UNAVAILABLE
import ru.nedotify.app.data.ResolvedStream
import ru.nedotify.app.data.SourceFailure
import ru.nedotify.app.data.SourceConnectionFailure
import ru.nedotify.app.data.YouTubeGuestAudioUnavailable
import ru.nedotify.app.data.mediaStatusMessage
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

@UnstableApi
class TrackDownloadWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    private val app get()=applicationContext as NeDotifyApp
    private val downloads get()=app.downloads
    private val dao get()=app.repository.dao
    override suspend fun doWork():Result {
        val trackId=inputData.getString("trackId")?:return Result.failure()
        val generation=id.toString()
        return downloads.trackLock(trackId).withLock {
            val record=dao.download(trackId)
            if(record?.generation!=generation || record.state !in setOf("queued","preparing","downloading"))return@withLock Result.success()
            val track=dao.track(trackId)?:return@withLock Result.failure()
            try {
                if(app.repository.preferences.appearance.first().offline) {
                    dao.downloadState(trackId,generation,"paused");return@withLock Result.success()
                }
                // The permit comes before the foreground. WorkManager runs up to
                // twenty workers at once: entering the foreground first would
                // let all of them hold a foreground-service quota while they
                // wait for one of the two permits.
                var foreground=false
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
                    // A package that was cached under the old key format is
                    // unreachable: the signature is part of the old key and
                    // it changes with every resolution.
                    if (hlsManifest != null) withContext(Dispatchers.IO) { storage.prepareHls(trackId, hlsManifest) }
                    val observed=DownloadStorage.observedKeys()
                    val downloader=withContext(Dispatchers.IO){storage.downloader(trackId,url,mime,observed)}
                    var declared=-1L
                    val stopped=AtomicReference<Exception?>()
                    val progressClock=DownloadProgressClock(SystemClock.elapsedRealtime())
                    coroutineScope {
                        val updates=Channel<Triple<Long,Long,Float>>(Channel.CONFLATED)
                        val writer=launch {
                            var lastNotification=0L
                            for((bytes,total,percent) in updates) {
                                dao.downloadProgress(trackId,generation,bytes,total,percent)
                                if(foreground && SystemClock.elapsedRealtime()-lastNotification>2000) {
                                    foreground=tryDownloadForeground {setForeground(notification(track.title,percent))};lastNotification=SystemClock.elapsedRealtime()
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
                        var lastUpdate=0L
                        try {
                            awaitDownload(downloader,Downloader.ProgressListener {total,bytes,percent->
                                val now=SystemClock.elapsedRealtime()
                                progressClock.onProgress(bytes,now)
                                declared=maxOf(declared,total)
                                val freeNow = storage.freeBytes()
                                val failure=when {
                                    exceedsDownloadCeiling(maxOf(bytes,declared))->
                                        SourceFailure("Файл слишком большой для офлайн-загрузки")
                                    freeNow == null -> FreeSpaceUnknownException()
                                    !canContinueDownload(freeNow, declared, bytes) -> diskFullFailure()
                                    else->null
                                }
                                if(failure!=null) {
                                    if(stopped.compareAndSet(null,failure))downloader.cancel()
                                } else if(now-lastUpdate>=750) {
                                    lastUpdate=now
                                    val reported=if(declared>0)(bytes.toDouble()/declared*100).coerceIn(0.0,99.0).toFloat()
                                        else percent.coerceAtMost(99f)
                                    updates.trySend(Triple(bytes,declared,reported))
                                }
                            })
                            stopped.get()?.let {throw it}
                        } catch(error:Exception) {
                            currentCoroutineContext().ensureActive()
                            throw (stopped.get()?:error)
                        } finally {
                            watchdog.cancel()
                            updates.close()
                        }
                        writer.join()
                    }
                    currentCoroutineContext().ensureActive()
                    val keep = HashSet(observed.keys)
                    if (hlsManifest != null) {
                        keep += downloadCacheKey(trackId, url)
                        keep.addAll(hlsManifest.resources.map { downloadCacheKey(trackId, it.url) })
                    }
                    val size=withContext(Dispatchers.IO){storage.prune(trackId,keep);storage.bytes(trackId)}
                    val verdict=if(hlsManifest!=null) {
                        if (withContext(Dispatchers.IO) { storage.completeHls(trackId, hlsManifest) })
                            DownloadCompletion.Complete
                        else DownloadCompletion.Incomplete("HLS загружен не полностью")
                    } else downloadCompletion(expectedTotal(declared),
                        withContext(Dispatchers.IO){storage.cachedBytes(downloadCacheKey(trackId,url))})
                    when(verdict) {
                        is DownloadCompletion.Incomplete->{
                            withContext(Dispatchers.IO) { if (hls) storage.remove(trackId) else storage.removeProgressive(trackId, url) }
                            throw InvalidDownloadedAudio(verdict.reason)
                        }
                        DownloadCompletion.Complete->Unit
                    }
                    try {
                        storage.verifyAudio(trackId, url, mime, track.durationMs, hlsManifest)
                    } catch (invalid: SourceFailure) {
                        // The bytes passed the transfer check but failed audio validation.
                        // A retry has to fetch them again instead of reusing the same package.
                        withContext(Dispatchers.IO) { storage.remove(trackId) }
                        throw InvalidDownloadedAudio(invalid.message.orEmpty()).also { it.initCause(invalid) }
                    }
                    if(dao.completeDownload(trackId,generation,size,maxOf(size,declared))==0)
                        throw CancellationException("Replaced")
                }
                var soundCloudTransfer = false
                suspend fun transfer(stream: ResolvedStream) {
                    soundCloudTransfer = MediaUrlPolicy.accepts("soundcloud", stream.url)
                    val mime = stream.mimeType.orEmpty()
                    if (!MediaUrlPolicy.acceptsAnySource(stream.url))
                        throw SourceFailure("Источник вернул неподдерживаемый адрес аудио")
                    if (!mime.equals("application/x-mpegURL", true)) {
                        transferAsset(stream.url, mime, null)
                        return
                    }
                    val storage = withContext(Dispatchers.IO) { downloads.storage }
                    val quality = app.repository.audioSettings.settings.first().quality
                    val rejected = mutableSetOf<String>()
                    var rejectedTransfer: Exception? = null
                    while (true) {
                        val pack = try {
                            storage.verifyVod(stream.url, quality, rejected)
                        } catch (error: SourceFailure) {
                            if (error.httpCode == 429 || error.httpCode == 503 &&
                                (!soundCloudTransfer || error.retryAfter != null)) throw error
                            rejectedTransfer?.let { throw it }
                            if (error.httpCode != null || error is SourceConnectionFailure) throw error
                            throw InvalidDownloadedAudio(error.message.orEmpty()).also { it.initCause(error) }
                        }
                        try {
                            transferAsset(pack.url, mime, pack)
                            return
                        } catch (error: Exception) {
                            if (pack.variant == null || !canTryAnotherDownloadCandidate(error, soundCloudTransfer)) throw error
                            rejected += pack.variant
                            rejectedTransfer = error
                            if (dao.downloadState(trackId,generation,"preparing")==0)throw CancellationException("Replaced")
                        }
                    }
                }
                downloadGate(downloads.slots,{foreground=tryDownloadForeground {setForeground(notification(track.title))}}) {
                    if(dao.downloadState(trackId,generation,"preparing")==0)throw CancellationException("Replaced")
                    app.repository.downloadWithCandidates(track, { canTryAnotherDownloadCandidate(it, soundCloudTransfer) }) { stream ->
                        if(dao.downloadState(trackId,generation,"preparing")==0)throw CancellationException("Replaced")
                        transfer(stream)
                    }
                }
                Result.success()
            } catch(cancelled:CancellationException) {
                withContext(NonCancellable){dao.downloadInterrupted(trackId,generation)}
                throw cancelled
            } catch(error:Exception) {
                val status=mediaResponseStatus(error)
                val attempts = record.retryAttempts + runAttemptCount
                val retry=downloadRetry(error,attempts,status)
                val message = failureText(error, status)
                val notBefore = if (retry) downloadRetryNotBefore(error, status, System.currentTimeMillis()) else null
                if (notBefore != null) {
                    if (downloads.deferRetry(record, notBefore, attempts + 1, message)) Result.success() else Result.failure()
                } else {
                    dao.downloadState(trackId,generation,if(retry)"queued" else "failed",message)
                    if(retry)Result.retry() else Result.failure()
                }
            }
        }
    }
    private fun notification(title:String,percent:Float=-1f):ForegroundInfo {
        val channel="music-downloads"
        val open=PendingIntent.getActivity(applicationContext,0,Intent(applicationContext,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification=NotificationCompat.Builder(applicationContext,channel).setSmallIcon(R.drawable.ic_nedotify)
            .setContentTitle("Скачивание музыки").setContentText(title).setContentIntent(open)
            .setProgress(100,percent.coerceIn(0f,100f).toInt(),percent<0).setOngoing(true).setOnlyAlertOnce(true).build()
        return ForegroundInfo((id.hashCode() and 0x3fffffff)+100,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
    companion object {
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
    }
}

internal fun canTryAnotherDownloadCandidate(error: Exception, soundCloudTransfer: Boolean): Boolean {
    if (error is CancellationException || error is FreeSpaceUnknownException || isDiskFull(error)) return false
    val status = mediaResponseStatus(error)
    if (status in setOf(401, 403, 404, 410) || error is InvalidDownloadedAudio) return true
    if (!soundCloudTransfer || status == 429 ||
        downloadRetryNotBefore(error, status, System.currentTimeMillis()) != null) return false
    if (status != null) return status in 500..599
    return generateSequence<Throwable>(error) { it.cause }.take(12).any {
        it is SourceConnectionFailure || it is IOException && it !is SourceFailure && it !is java.io.FileNotFoundException
    }
}

/** A normal WorkManager JobService retains its execution budget when Android refuses FGS. */
internal suspend fun tryDownloadForeground(start:suspend ()->Unit):Boolean = try {start();true}
catch(cancelled:CancellationException) {throw cancelled}
catch(error:Exception) {if(foregroundStartRestricted(error))false else throw error}

@UnstableApi
class RemoveDownloadWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result {
        val app=applicationContext as NeDotifyApp
        val trackId=inputData.getString("trackId")?:return Result.failure()
        return app.downloads.trackLock(trackId).withLock {
            val record = app.repository.dao.download(trackId)
            if(record?.generation!=id.toString() || record.state != "removing")return@withLock Result.success()
            try {
                app.downloads.offlineReads.withRemoval(trackId) {withContext(Dispatchers.IO){app.downloads.storage.remove(trackId)}}
                app.repository.dao.deleteDownload(trackId,id.toString());Result.success()
            } catch(cancelled:CancellationException) {
                throw cancelled
            } catch(error:Exception){
                if(error is IOException && runAttemptCount<3)Result.retry() else {
                    app.repository.dao.downloadState(trackId,id.toString(),"remove_failed","Не удалось удалить файлы. Повторите удаление")
                    Result.failure()
                }
            }
        }
    }
}

fun failureText(error:Exception,status:Int?):String=when {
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
    error is IOException->"Соединение прервано. Загрузку можно продолжить"
    else->"Не удалось скачать трек. Повторите попытку"
}

internal fun foregroundStartRestricted(error:Throwable):Boolean =
    generateSequence(error) {it.cause}.take(12).any {
        it.javaClass.simpleName in setOf("ForegroundServiceStartNotAllowedException",
            "ForegroundServiceTypeNotAllowedException", "StartForegroundCalledOnStoppedServiceException") ||
            (it is IllegalStateException && it.message.orEmpty().contains("foreground",ignoreCase=true))
    }
