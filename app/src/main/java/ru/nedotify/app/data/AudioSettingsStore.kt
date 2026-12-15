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
import kotlinx.coroutines.flow.combine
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

    private class BandPreview(val index: Int, val gain: Float)
    private val equalizerPreview = MutableStateFlow<BandPreview?>(null)

    internal val playbackSettings: Flow<AudioSettings> = combine(settings, equalizerPreview) { saved, preview ->
        if (preview != null && saved.eqEnabled) saved.withEqualizerBand(preview.index, preview.gain) else saved
    }.distinctUntilChanged()

    internal fun previewEqualizerBand(index: Int, gain: Float) {
        if (index in AudioSettings.frequenciesHz.indices && gain.isFinite()) {
            val current = equalizerPreview.value
            if (current?.index != index || current.gain != gain) {
                equalizerPreview.value = BandPreview(index, gain.coerceIn(-12f, 12f))
            }
        }
    }

    internal fun cancelEqualizerPreview() { equalizerPreview.value = null }

    internal suspend fun saveEqualizerBand(index: Int, gain: Float) {
        val preview = equalizerPreview.value?.takeIf { it.index == index && it.gain == gain }
        try { update { it.withEqualizerBand(index, gain) } }
        finally { if (preview != null) equalizerPreview.compareAndSet(preview, null) }
    }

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
                    value.equalizerPreset?.let { preset -> it[EQ_PRESET] = preset.name } ?: it.remove(EQ_PRESET)
                    it[BASS] = value.bassEnabled; it[BASS_STRENGTH] = value.bassStrength
                    it[VIRTUALIZER] = value.virtualizerEnabled; it[VIRTUALIZER_STRENGTH] = value.virtualizerStrength
                    it[CROSSFADE] = value.crossfadeSeconds; it[AUTOPLAY] = value.autoplay
                    it[QUALITY] = value.quality; it[CACHE_LIMIT] = value.cacheLimitMb
                    it[WIFI_ONLY_DOWNLOADS] = value.wifiOnlyDownloads
                    val tools = value.tools
                    val sliders = listOf(tools.speed, tools.linkedSpeed, tools.gain, tools.reverb, tools.echo,
                        tools.distortion, tools.vocal, tools.air, tools.depth, tools.low, tools.mid, tools.high) + tools.equalizer
                    TOOL_SLIDERS.forEachIndexed { index, key -> it[key] = sliders[index] }
                    it[TOOL_PITCH] = tools.semitones
                    it[TOOL_ENHANCER] = tools.enhancer.name
                    it[TOOL_ENHANCER_ENABLED] = tools.enhancerEnabled
                    it[TOOL_NORMALIZE] = tools.normalizeLoudness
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

    private fun read(values: Preferences, onMismatch: (Preferences.Key<*>) -> Unit = {}): AudioSettings {
        val sliders = TOOL_SLIDERS.map { values.setting(it, onMismatch) }
        fun slider(index: Int, default: Float = 0f) = sliders[index] ?: default
        val tools = AudioToolsSettings(
            speed = slider(0, 1f), linkedSpeed = slider(1, 1f), gain = slider(2, 1f),
            reverb = slider(3), echo = slider(4), distortion = slider(5),
            vocal = slider(6), air = slider(7), depth = slider(8), low = slider(9), mid = slider(10), high = slider(11),
            equalizer = AudioToolsSettings.frequencies.indices.map { slider(it + 12) },
            semitones = values.setting(TOOL_PITCH, onMismatch) ?: 0,
            enhancer = values.setting(TOOL_ENHANCER, onMismatch).let { name ->
                AudioEnhancer.entries.firstOrNull { it.name == name } ?: AudioEnhancer.HARMONIC
            },
            enhancerEnabled = values.setting(TOOL_ENHANCER_ENABLED, onMismatch) ?: false,
            normalizeLoudness = values.setting(TOOL_NORMALIZE, onMismatch) ?: false,
        )
        return AudioSettings(
        eqEnabled = values.setting(EQ, onMismatch) ?: false,
        equalizerPreset = values.setting(EQ_PRESET, onMismatch)?.let { name -> EqualizerPreset.entries.firstOrNull { it.name == name } },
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
        tools = tools,
        ).normalized()
    }

    companion object {
        private val EQ = booleanPreferencesKey("eq_enabled")
        private val EQ_PRESET = stringPreferencesKey("eq_preset")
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
        private val TOOL_SLIDERS = (listOf("speed", "linked_speed", "gain", "reverb", "echo", "distortion",
            "vocal", "air", "depth", "low", "mid", "high") + AudioToolsSettings.frequencies.map { "eq_$it" })
            .map { floatPreferencesKey("tools_$it") }
        private val TOOL_PITCH = intPreferencesKey("tools_pitch")
        private val TOOL_ENHANCER = stringPreferencesKey("tools_enhancer")
        private val TOOL_ENHANCER_ENABLED = booleanPreferencesKey("tools_enhancer_enabled")
        private val TOOL_NORMALIZE = booleanPreferencesKey("tools_normalize")
    }
}
