package ru.nedotify.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The default limit of the streaming cache, in megabytes. */
const val DEFAULT_CACHE_LIMIT_MB = 256

/**
 * The message the app shows when the audio settings could not be saved.
 *
 * The message of the system exception is not for the user: it names a path
 * and a class, and it tells the user nothing they can act on. The technical
 * detail goes to the log.
 */
const val AUDIO_WRITE_FAILED_MESSAGE = "Не удалось сохранить настройки звука"

/**
 * A failed write.
 *
 * The id counts the failures, so a repeated message is still a new failure:
 * the UI shows it and rolls the optimistic value back.
 */
data class AudioWriteFailure(val id: Long, val message: String)

/**
 * The limit of the streaming cache.
 *
 * `confirmed` is false while the file has not answered yet, and it stays
 * false when the file could not be read. A caller that cannot wait uses the
 * value and can see that the user's choice is not confirmed: the limit is
 * never replaced by a silent default.
 */
data class CacheLimit(val megabytes: Int, val confirmed: Boolean)

/**
 * The audio settings of the app.
 *
 * The class is the only writer of its file, so the shared snapshot below is
 * exact: a read that follows a write never sees the value from before it.
 * The writes are serialised by one mutex, so two of them cannot publish
 * their results in the wrong order.
 */
class AudioSettingsStore internal constructor(
    private val store: DataStore<Preferences>,
    private val resets: PreferenceResets,
    private val scope: CoroutineScope = PreferencesLayer.scope,
) {
    constructor(context: Context) : this(PreferencesLayer.audio(context), PreferencesLayer.resets(context))

    /** The one shared snapshot of the file. */
    private val values = MutableStateFlow<AudioSettings?>(null)

    /**
     * The single writer of the file.
     *
     * Two writes inside one class can publish their results in the wrong
     * order: the shared snapshot would go backwards and a reader would see a
     * value the file no longer holds.
     */
    private val writeLock = Mutex()

    private val failures = AtomicLong(0)

    private val _writeFailure = MutableStateFlow<AudioWriteFailure?>(null)

    /** The last failed write, if any. */
    val writeFailure: StateFlow<AudioWriteFailure?> = _writeFailure.asStateFlow()

    private val _cacheLimit = MutableStateFlow(CacheLimit(DEFAULT_CACHE_LIMIT_MB, false))

    /** The limit of the streaming cache and whether the file confirmed it. */
    val cacheLimit: StateFlow<CacheLimit> = _cacheLimit.asStateFlow()

    /** The reset that is not shown yet: the file was corrupt and was replaced. */
    val pendingReset: StateFlow<PreferenceReset?> = resets.pending

    init {
        // The file is read in the background: the caller that cannot wait
        // (the streaming cache) must not block on the disk, and the value it
        // uses must say whether the file has confirmed it.
        scope.launch {
            try {
                writeLock.withLock { loadIfEmpty() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { reportDiagnostic("The audio settings could not be read", error) }
        }
    }

    val settings: Flow<AudioSettings> = flow {
        if (values.value == null) writeLock.withLock { loadIfEmpty() }
        emitAll(values.filterNotNull())
    }.distinctUntilChanged()

    /**
     * The limit of the streaming cache, read from the file.
     *
     * The read is awaited: the caller's choice is never replaced by a silent
     * default. A caller that cannot wait reads [cacheLimit] and sees whether
     * the value is confirmed.
     */
    suspend fun cacheLimitMb(): Int = settings.first().cacheLimitMb

    suspend fun update(transform: (AudioSettings) -> AudioSettings) {
        try {
            writeLock.withLock {
                loadIfEmpty()
                val updated = store.edit {
                    // Every control patches the latest persisted model, never the stale UI snapshot.
                    val value = transform(read(it)).normalized()
                    it[EQ] = value.eqEnabled; BANDS.forEachIndexed { index, key -> it[key] = value.bandGainsDb[index] }
                    it[BASS] = value.bassEnabled; it[BASS_STRENGTH] = value.bassStrength
                    it[VIRTUALIZER] = value.virtualizerEnabled; it[VIRTUALIZER_STRENGTH] = value.virtualizerStrength
                    it[CROSSFADE] = value.crossfadeSeconds; it[AUTOPLAY] = value.autoplay
                    it[QUALITY] = value.quality; it[CACHE_LIMIT] = value.cacheLimitMb
                    it[WIFI_ONLY_DOWNLOADS] = value.wifiOnlyDownloads
                }
                publish(read(updated), confirmed = true)
            }
            _writeFailure.value = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // The failure is observable: the UI rolls the optimistic value back
            // instead of showing a value that was never saved. The message is
            // the app's own: the message of the system is not for the user.
            reportDiagnostic("The audio settings could not be saved", error)
            _writeFailure.value = AudioWriteFailure(failures.incrementAndGet(), AUDIO_WRITE_FAILED_MESSAGE)
            throw error
        }
    }

    private fun publish(settings: AudioSettings, confirmed: Boolean) {
        _cacheLimit.value = CacheLimit(settings.cacheLimitMb, confirmed)
        values.value = settings
    }

    /**
     * Load, report and repair under the write mutex before exposing the first snapshot.
     * A reader cannot observe defaults while another coroutine is recording the notice.
     */
    private suspend fun loadIfEmpty() {
        if (values.value != null) return
        var confirmed = true
        val file = store.data.catch { error ->
            if (error !is IOException) throw error
            reportDiagnostic("The audio settings could not be read", error)
            confirmed = false
            emit(emptyPreferences())
        }.first()
        var mismatched = false
        val initial = read(file) { mismatched = true }
        val settings = if (mismatched) repairMismatches(initial) else initial
        publish(settings, confirmed)
    }

    private suspend fun repairMismatches(fallback: AudioSettings): AudioSettings {
        resets.announce(PreferenceFile.AUDIO, ResetCause.INCOMPATIBLE_VALUE)
        return try {
            val updated = store.edit { current ->
                val invalidKeys = mutableListOf<Preferences.Key<*>>()
                read(current, invalidKeys::add)
                invalidKeys.forEach { key -> current.remove(key) }
            }
            read(updated)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            reportDiagnostic("A value of another type could not be removed", error)
            fallback
        }
    }

    private inline fun <reified T> Preferences.setting(
        key: Preferences.Key<T>,
        crossinline onMismatch: (Preferences.Key<*>) -> Unit,
    ): T? = valueOrNull(key) { onMismatch(key) }

    private fun read(values: Preferences, onMismatch: (Preferences.Key<*>) -> Unit = {}) = AudioSettings(
        eqEnabled = values.setting(EQ, onMismatch) ?: false,
        bandGainsDb = BANDS.map { key -> values.setting(key, onMismatch) ?: 0f },
        bassEnabled = values.setting(BASS, onMismatch) ?: false,
        bassStrength = values.setting(BASS_STRENGTH, onMismatch) ?: .3f,
        virtualizerEnabled = values.setting(VIRTUALIZER, onMismatch) ?: false,
        virtualizerStrength = values.setting(VIRTUALIZER_STRENGTH, onMismatch) ?: .3f,
        crossfadeSeconds = values.setting(CROSSFADE, onMismatch) ?: 0,
        autoplay = values.setting(AUTOPLAY, onMismatch) ?: false,
        quality = values.setting(QUALITY, onMismatch) ?: "high",
        cacheLimitMb = values.setting(CACHE_LIMIT, onMismatch) ?: DEFAULT_CACHE_LIMIT_MB,
        wifiOnlyDownloads = values.setting(WIFI_ONLY_DOWNLOADS, onMismatch) ?: false,
    ).normalized()

    companion object {
        private val EQ = booleanPreferencesKey("eq_enabled")
        private val BANDS = List(5) { floatPreferencesKey("eq_band_$it") }
        private val BASS = booleanPreferencesKey("bass_enabled")
        private val BASS_STRENGTH = floatPreferencesKey("bass_strength")
        private val VIRTUALIZER = booleanPreferencesKey("virtualizer_enabled")
        private val VIRTUALIZER_STRENGTH = floatPreferencesKey("virtualizer_strength")
        private val CROSSFADE = intPreferencesKey("crossfade_seconds")
        private val AUTOPLAY = booleanPreferencesKey("autoplay")
        private val QUALITY = stringPreferencesKey("stream_quality")
        private val CACHE_LIMIT = intPreferencesKey("stream_cache_mb")
        private val WIFI_ONLY_DOWNLOADS = booleanPreferencesKey("wifi_only_downloads")
    }
}
