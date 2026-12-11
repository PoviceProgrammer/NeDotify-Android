package ru.nedotify.app.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.nedotify.app.NeDotifyApp
import ru.nedotify.app.R

private const val SCAN_WORK = "nedotify-local-scan"
private const val PLAYLIST_WORK = "nedotify-link-import"
private const val REQUEST_ID = "request_id"
private const val ORPHANED_PLAYLIST_AGE_MS = 24 * 60 * 60_000L
private val enqueueLock = Mutex()

internal suspend fun stagePlaylist(context: Context, preview: ParsedPlaylistPreview,
    options: PlaylistTransferOptions? = null,
): String = withContext(Dispatchers.IO) {
    val id = UUID.randomUUID()
    stagedPlaylist(context, id).write(CatalogImportCheckpoint(id.toString(), preview.provider, preview.title, preview.tracks,
        options = options))
    id.toString()
}

private fun stagedPlaylist(context: Context, id: UUID) =
    FileCatalogImportJournal(File(context.filesDir, "setup-playlist-$id.json"))

/** The preferences retain the request until WorkManager has durably accepted it. */
internal suspend fun enqueueWelcomeWork(repository: LibraryRepository): Boolean = withContext(Dispatchers.IO) {
    enqueueLock.withLock {
        val (scan, playlist) = repository.preferences.pendingWelcomeWork()
        val work = WorkManager.getInstance(repository.context)
        var scanError: Exception? = null
        if (scan != null) {
            try {
                val request = OneTimeWorkRequestBuilder<LocalScanWorker>().setId(UUID.fromString(scan)).build()
                work.enqueueSetup(SCAN_WORK, request)
                repository.preferences.acknowledgeWelcomeWork(scan, null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                scanError = error
            }
        }
        var playlistQueued = true
        if (playlist != null) {
            val id = UUID.fromString(playlist)
            val request = OneTimeWorkRequestBuilder<PlaylistLinkImportWorker>().setId(id)
                .setInputData(workDataOf(REQUEST_ID to playlist)).build()
            playlistQueued = work.enqueueSetup(PLAYLIST_WORK, request)
            if (!playlistQueued) stagedPlaylist(repository.context, id).clear()
            repository.preferences.acknowledgeWelcomeWork(null, playlist)
        }
        repository.context.filesDir.listFiles()?.forEach { file ->
            val name = file.name
            if (!name.startsWith("setup-playlist-") || !name.endsWith(".json")) return@forEach
            val id = runCatching { UUID.fromString(name.removePrefix("setup-playlist-").removeSuffix(".json")) }
                .getOrNull() ?: return@forEach
            val info = work.getWorkInfoByIdFlow(id).first()
            val orphaned = info == null && id.toString() != playlist &&
                System.currentTimeMillis() - file.lastModified() >= ORPHANED_PLAYLIST_AGE_MS
            if (info?.state?.isFinished == true || orphaned)
                clearStagedPlaylist(stagedPlaylist(repository.context, id))
        }
        scanError?.let { throw it }
        playlistQueued
    }
}

private suspend fun WorkManager.enqueueSetup(name: String, request: OneTimeWorkRequest): Boolean {
    if (getWorkInfoByIdFlow(request.id).first() != null) return true
    enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).await()
    return getWorkInfoByIdFlow(request.id).first() != null
}

class LocalScanWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as NeDotifyApp
        return try {
            app.awaitUiBootstrap()
            val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
                else Manifest.permission.READ_EXTERNAL_STORAGE
            if (ContextCompat.checkSelfPermission(app, permission) != PackageManager.PERMISSION_GRANTED)
                throw SecurityException("Audio permission was revoked")
            app.repository.scanLocal()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            app.uiEvents.postMessage("Не удалось просканировать музыку. Проверьте доступ к аудиофайлам.")
            Result.failure()
        }
    }
}

class PlaylistLinkImportWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as NeDotifyApp
        val id = inputData.getString(REQUEST_ID)?.let(UUID::fromString) ?: return@withContext Result.failure()
        val staged = stagedPlaylist(applicationContext, id)
        var terminal = true
        try {
            app.awaitUiBootstrap()
            val request = staged.read() ?: return@withContext Result.success()
            val controller = app.repository.catalogImport
            val job = controller.startLink(request)
            if (job != null) {
                try {
                    coroutineScope {
                        val progress = launch {
                            controller.state.collect { state ->
                                if (state.importing && state.playlistId == id.toString()) {
                                    setProgress(workDataOf("processed" to state.processed, "total" to state.total,
                                        "completed" to state.completed, "unavailable" to state.unavailable,
                                        "duplicates" to state.duplicates))
                                    notifyProgress(state)
                                    delay(1_500)
                                }
                            }
                        }
                        try { job.join() } finally { progress.cancel() }
                    }
                }
                catch (cancelled: CancellationException) {
                    withContext(NonCancellable) { job.cancelAndJoin() }
                    throw cancelled
                }
            }
            if (job == null) Result.failure() else Result.success()
        } catch (cancelled: CancellationException) {
            // A system stop can restart this worker with the same durable request.
            terminal = stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP
            throw cancelled
        } catch (_: Exception) {
            app.uiEvents.postMessage("Не удалось начать импорт плейлиста")
            Result.failure()
        } finally {
            if (terminal) clearStagedPlaylist(staged)
            applicationContext.getSystemService(NotificationManager::class.java).cancel(PLAYLIST_WORK, 1)
        }
    }

    private fun notifyProgress(state: CatalogImportState) {
        val context = applicationContext
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return
        val notifications = context.getSystemService(NotificationManager::class.java)
        if (!notifications.areNotificationsEnabled()) return
        try {
            notifications.createNotificationChannel(NotificationChannel(PLAYLIST_WORK, "Импорт плейлистов",
                NotificationManager.IMPORTANCE_LOW))
            val notification = NotificationCompat.Builder(context, PLAYLIST_WORK)
                .setSmallIcon(R.drawable.ic_nedotify)
                .setContentTitle("Импорт плейлиста")
                .setContentText(state.title)
                .setProgress(state.total, state.processed, false)
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(30_000)
                .build()
            notifications.notify(PLAYLIST_WORK, 1, notification)
        } catch (_: SecurityException) {
            // Android can revoke notification access while the import is running.
        }
    }
}

private fun clearStagedPlaylist(staged: CatalogImportJournal) {
    try { staged.clear() }
    catch (error: Exception) { android.util.Log.w("NeDotify", "Could not remove staged playlist import", error) }
}
