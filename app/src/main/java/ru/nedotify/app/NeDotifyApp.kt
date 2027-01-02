package ru.nedotify.app

import android.app.Application
import androidx.room.Room
import ru.nedotify.app.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import androidx.media3.datasource.cache.*
import androidx.media3.database.StandaloneDatabaseProvider
import java.io.File
import android.util.Log
import ru.nedotify.app.downloads.Downloads
import kotlinx.coroutines.flow.collect

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NeDotifyApp:Application(),coil3.SingletonImageLoader.Factory {
    val ioScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    val uiEvents by lazy {ru.nedotify.app.ui.state.UiEvents()}
    /** One controller connection survives Activity and feature ViewModel recreation. */
    val playbackConnection by lazy {ru.nedotify.app.ui.state.PlaybackConnection(this)}
    internal val playbackStartIntent = ru.nedotify.app.player.PlaybackStartIntent()
    /**
     * One database provider for both media caches.
     *
     * The streaming cache and the download cache are two `SimpleCache`
     * instances over one Media3 database file. Two providers would be two
     * connections to that file, and the second one could find it locked.
     */
    val mediaDatabase by lazy {StandaloneDatabaseProvider(this)}
    val downloads by lazy {Downloads(this,repository,ioScope,mediaDatabase)}
    private val bootstrap by lazy {
        ioScope.async {
            WaveMetadataCache.installDiskCache(File(cacheDir, "wave-metadata-cache.json"), ioScope)
            repository; downloads; Unit
        }
    }
    /** UI/service callers suspend instead of contending for synchronized lazy locks on Main. */
    suspend fun awaitUiBootstrap() {bootstrap.await()}
    override fun onCreate() {
        super.onCreate()
        // Temporary debug-only crash reporter: shows the stack on screen (adb is unreliable here).
        CrashReport.install(this)
        // Debug-only playback trace: the tester copies it from the diagnostics screen.
        ru.nedotify.app.player.PlaybackDiagnostics.install(this)
        // Coil's own network fetcher would use a stock client without any
        // timeout and without a bound on the size of the response.
        coil3.SingletonImageLoader.setSafe(this)
        // The download state is recovered in the background. Forcing it here
        // would open the Media3 database, the Room database and the reconcile
        // query before the first frame: the recovery is worth doing, but not
        // on the thread that draws the window.
        bootstrap.start()
        ioScope.launch {
            try {
                awaitUiBootstrap()
                enqueueWelcomeWork(repository)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e("NeDotify", "Could not schedule setup work", error)
            }
        }
    }
    override fun newImageLoader(context:android.content.Context):coil3.ImageLoader=ImageHttp.loader(context)
    val audioCache by lazy {
        val evictor=ru.nedotify.app.player.StreamingCacheEvictor(256L*1024*1024)
        SimpleCache(File(cacheDir,"audio"),evictor,mediaDatabase).also {cache->
            ioScope.launch {
                // The limit is applied only when the file has confirmed it: a
                // limit the user never chose must not pass for the user's one.
                try {repository.audioSettings.cacheLimit.collect {limit->
                    if(limit.confirmed)evictor.setLimit(cache,limit.megabytes.toLong()*1024*1024)
                }} catch(cancelled:CancellationException){throw cancelled}
                catch(error:Exception){Log.e("NeDotify","Streaming cache quota could not be applied",error)}
            }
        }
    }
    private val queueWrites=Channel<String>(Channel.CONFLATED)
    init {
        ioScope.launch {for(snapshot in queueWrites) {
            try {repository.preferences.saveQueue(snapshot)}
            catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){Log.e("NeDotify","Queue checkpoint could not be saved",error)}
        }}
    }
    fun saveQueue(snapshot:String) {queueWrites.trySend(snapshot)}
    val repository:LibraryRepository by lazy {
        val database=Room.databaseBuilder(this,LibraryDatabase::class.java,"nedotify-android.db")
            .addMigrations(LibraryDatabase.MIGRATION_1_2,LibraryDatabase.MIGRATION_2_3,LibraryDatabase.MIGRATION_3_4,
                LibraryDatabase.MIGRATION_4_5,LibraryDatabase.MIGRATION_5_6,LibraryDatabase.MIGRATION_6_7,
                LibraryDatabase.MIGRATION_7_8, LibraryDatabase.MIGRATION_8_9, LibraryDatabase.MIGRATION_9_10,
                LibraryDatabase.MIGRATION_10_11).build()
        LibraryRepository(
            this,
            database.library(),
            Preferences(this),
            MusicNetwork(),
            isDownloadPackageIntact = { record -> downloads.storage.isCompletePackageIntact(record) },
        )
    }
}
