package ru.nedotify.app.downloads

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withPermit
import ru.nedotify.app.NeDotifyApp
import ru.nedotify.app.data.SourceFailure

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

    override suspend fun doWork(): Result {
        val trackId = inputData.getString("trackId") ?: return Result.failure()
        val dao = app.repository.dao
        val waiting = setOf("queued", "preparing", "downloading")
        // Stay subscribed through the queue and its delayed retries. Release the job before
        // WorkManager's execution deadline if the download is still waiting.
        val finishedWaiting = withTimeoutOrNull(8 * 60_000L) {
            dao.observeDownload(trackId).first { it?.state !in waiting }
            true
        } ?: false
        val download = dao.download(trackId)
        val title = dao.track(trackId)?.title ?: "Сохранение аудиофайла"
        suspend fun finish(message: String, success: Boolean): Result {
            currentCoroutineContext().ensureActive()
            if (dao.download(trackId)?.state.let { it == null || it == "removing" || it == "remove_failed" })
                return Result.success()
            currentCoroutineContext().ensureActive()
            app.downloads.reportAudioExport(id, title, message)
            val output = workDataOf("message" to message.take(1_000))
            return if (success) Result.success(output) else Result.failure(output)
        }
        if (!finishedWaiting || download?.state in waiting) {
            return if (runAttemptCount < MAX_WAIT_ATTEMPTS) Result.retry()
            else finish("Загрузка не завершилась вовремя. Повторите сохранение в разделе «Загрузки»", success = false)
        }
        return when (download?.state) {
            null, "removing", "remove_failed" -> Result.success()
            "complete" -> app.downloads.exportSlot.withPermit {
                try {
                    setProgress(workDataOf("exporting" to true))
                    app.downloads.exportAudioFile(trackId, id)
                    finish("Аудиофайл сохранён в Music/NeDotify", success = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val userMessage = when {
                        isDiskFull(error) -> DISK_FULL_MESSAGE
                        error is SourceFailure -> error.message?.takeIf(String::isNotBlank)?.take(240)
                        else -> null
                    }
                    finish(userMessage ?: "Не удалось сохранить аудиофайл", success = false)
                }
            }
            else -> finish(download.error.takeIf(String::isNotBlank)
                ?: "Загрузка не завершена. Продолжите скачивание в разделе загрузок", success = false)
        }
    }

    companion object {
        private const val MAX_WAIT_ATTEMPTS = 6
    }
}
