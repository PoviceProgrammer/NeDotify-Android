package ru.nedotify.app

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.room.Room
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import ru.nedotify.app.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import androidx.media3.datasource.cache.*
import androidx.media3.database.StandaloneDatabaseProvider
import java.io.File
import java.util.concurrent.TimeUnit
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
    val sharedHttp: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 12
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .cache(Cache(File(cacheDir, "http_meta"), 16L * 1024 * 1024))
            .build()
    }
    val mediaDatabase by lazy {StandaloneDatabaseProvider(this)}
    val downloads by lazy {Downloads(this,repository,ioScope,mediaDatabase)}
    private val uiBootstrap by lazy {
        ioScope.async {
            repository
            Unit
        }
    }
    private val backgroundBootstrap by lazy {
        ioScope.async {
            WaveMetadataCache.installDiskCache(File(cacheDir, "wave-metadata-cache.json"), ioScope)
            downloads
            Unit
        }
    }
    /** UI/service callers suspend instead of contending for synchronized lazy locks on Main. */
    suspend fun awaitUiBootstrap() {uiBootstrap.await()}
    override fun onCreate() {
        super.onCreate()
        // Temporary debug-only crash reporter: shows the stack on screen (adb is unreliable here).
        CrashReport.install(this)
        // Debug-only playback trace: the tester copies it from the diagnostics screen.
        ru.nedotify.app.player.PlaybackDiagnostics.install(this)
        // Coil's own network fetcher would use a stock client without any
        // timeout and without a bound on the size of the response.
        coil3.SingletonImageLoader.setSafe(this)
        // Keep Room/Preferences bootstrap fast for the first frame; warm Media3 download cache
        // and Wave metadata cache concurrently without blocking initial UI rendering.
        uiBootstrap.start()
        backgroundBootstrap.start()
        ioScope.launch {
            try {
                awaitUiBootstrap()
                backgroundBootstrap.await()
                enqueueWelcomeWork(repository)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e("NeDotify", "Could not schedule setup work", error)
            }
        }
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            runCatching { coil3.SingletonImageLoader.get(this).memoryCache?.clear() }
            runCatching { ru.nedotify.app.ui.CoverAtmospheres.trimMemory() }
            if (uiBootstrap.isCompleted) {
                runCatching { repository.onTrimMemory(level) }
            }
            ioScope.launch {
                runCatching { sharedHttp.connectionPool.evictAll() }
            }
        }
    }
    override fun newImageLoader(context:android.content.Context):coil3.ImageLoader=ImageHttp.loader(context, sharedHttp)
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
            MusicNetwork(http = sharedHttp),
            isDownloadPackageIntact = { record -> downloads.storage.isCompletePackageIntact(record) },
        )
    }
}
