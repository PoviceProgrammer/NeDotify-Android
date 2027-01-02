package ru.nedotify.app.downloads

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import ru.nedotify.app.MainActivity
import ru.nedotify.app.NeDotifyApp
import ru.nedotify.app.R
import ru.nedotify.app.data.SourceFailure
import java.io.IOException

internal const val MAX_EXPORT_RETRIES = 3

internal fun shouldRetryAudioExport(
    error: Throwable,
    runAttemptCount: Int,
    maxRetries: Int = MAX_EXPORT_RETRIES,
): Boolean {
    if (runAttemptCount >= maxRetries) return false
    if (error is CancellationException) return false
    if (isDiskFull(error)) return false
    val chain = generateSequence(error) { it.cause }.take(12).toList()
    if (chain.any {
            it is FreeSpaceUnknownException ||
                it is DeterministicAudioDefect ||
                it is SourceFailure ||
                it is SecurityException
        }
    ) return false
    return chain.any { it is IOException }
}

@UnstableApi
class ExportAudioWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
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

    private val progressNotificationId: Int
        get() = (id.hashCode() and 0x3fffffff) + 50_000

    override suspend fun doWork(): Result {
        val trackId = inputData.getString("trackId") ?: return Result.failure()
        val dao = app.repository.dao
        val exporter = AudioFileExporter(applicationContext)
        val waiting = setOf("queued", "preparing", "downloading")
        var download = dao.download(trackId)
        val title = dao.track(trackId)?.title ?: "Сохранение аудиофайла"
        if (download?.state in waiting) {
            withContext(Dispatchers.IO) {
                exporter.markPendingExport(trackId)
                app.downloads.syncPendingExports()
            }
            download = dao.download(trackId)
            if (download?.state in waiting) return Result.success()
        }
        suspend fun finish(message: String, success: Boolean): Result {
            currentCoroutineContext().ensureActive()
            if (dao.download(trackId)?.state.let { it == null || it == "removing" || it == "remove_failed" })
                return Result.success()
            currentCoroutineContext().ensureActive()
            app.downloads.reportAudioExport(id, title, message)
            val output = workDataOf("message" to message.take(1_000))
            return if (success) Result.success(output) else Result.failure(output)
        }
        return when (download?.state) {
            null, "removing", "remove_failed" -> {
                withContext(Dispatchers.IO) {
                    exporter.clearPendingExport(trackId)
                    app.downloads.syncPendingExports()
                }
                Result.success()
            }
            "complete" -> {
                withContext(Dispatchers.IO) {
                    exporter.clearPendingExport(trackId)
                    app.downloads.syncPendingExports()
                }
                app.downloads.exportSlot.withPermit {
                    val foregroundSession = DownloadForegroundSession(
                        startForeground = { label, _ -> setForeground(notification(label)) },
                        notifyProgress = { _, _ -> Unit },
                        cancelNotification = ::cancelProgressNotification,
                    )
                    try {
                        foregroundSession.ensureStarted(title)
                        setProgress(workDataOf("exporting" to true))
                        app.downloads.exportAudioFile(trackId, id)
                        finish("Аудиофайл сохранён в Music/NeDotify", success = true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (shouldRetryAudioExport(error, runAttemptCount)) {
                            Result.retry()
                        } else {
                            val userMessage = when {
                                isDiskFull(error) -> DISK_FULL_MESSAGE
                                error is FreeSpaceUnknownException -> error.message?.takeIf(String::isNotBlank)?.take(240)
                                error is SourceFailure -> error.message?.takeIf(String::isNotBlank)?.take(240)
                                else -> null
                            }
                            finish(userMessage ?: "Не удалось сохранить аудиофайл", success = false)
                        }
                    } finally {
                        foregroundSession.clear()
                    }
                }
            }
            else -> {
                withContext(Dispatchers.IO) {
                    exporter.clearPendingExport(trackId)
                    app.downloads.syncPendingExports()
                }
                finish(
                    download.error.takeIf(String::isNotBlank)
                        ?: "Загрузка не завершена. Продолжите скачивание в разделе загрузок",
                    success = false,
                )
            }
        }
    }

    private fun cancelProgressNotification() {
        runCatching {
            applicationContext.getSystemService(NotificationManager::class.java)?.cancel(progressNotificationId)
        }
    }

    private fun buildProgressNotification(title: String): Notification {
        val open = PendingIntent.getActivity(
            applicationContext,
            0,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(applicationContext, "music-audio-exports")
            .setSmallIcon(R.drawable.ic_nedotify)
            .setContentTitle("Сохранение аудиофайла")
            .setContentText(title)
            .setContentIntent(open)
            .setProgress(100, 0, true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun notification(title: String): ForegroundInfo =
        ForegroundInfo(progressNotificationId, buildProgressNotification(title), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
}
