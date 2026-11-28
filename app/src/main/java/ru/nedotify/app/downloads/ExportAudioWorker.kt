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

@UnstableApi
class ExportAudioWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val trackId = inputData.getString("trackId") ?: return Result.failure()
        val app = applicationContext as NeDotifyApp
        val dao = app.repository.dao
        val waiting = setOf("queued", "preparing", "downloading")
        // Stay subscribed through the queue and its delayed retries. Release the job before
        // WorkManager's execution deadline if the download is still waiting.
        withTimeoutOrNull(8 * 60_000L) {
            dao.observeDownload(trackId).first { it?.state !in waiting }
            Unit
        } ?: return Result.retry()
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
        return when (download?.state) {
            "queued", "preparing", "downloading" -> Result.retry()
            null, "removing", "remove_failed" -> Result.success()
            "complete" -> app.downloads.exportSlot.withPermit {
                try {
                    setProgress(workDataOf("exporting" to true))
                    app.downloads.exportAudioFile(trackId, id)
                    finish("Аудиофайл сохранён в Music/NeDotify", success = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    finish(error.message ?: "Не удалось сохранить аудиофайл", success = false)
                }
            }
            else -> finish(download.error.takeIf(String::isNotBlank)
                ?: "Загрузка не завершена. Продолжите скачивание в разделе загрузок", success = false)
        }
    }
}
