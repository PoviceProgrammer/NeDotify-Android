package ru.nedotify.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The saved queue: the current key wins, the legacy key an older install wrote
 * is the fallback. The legacy key is read, never written.
 */
internal fun savedQueue(current: String?, legacy: String?): String =
    current?.takeIf { it.isNotBlank() } ?: legacy ?: ""

data class Appearance(
    val mode: String = "dark",
    val glass: Boolean = true,
    val offline: Boolean = false,
    val accent: String = "cyan",
    val background: Boolean = true,
    val lyricsAutoScroll: Boolean = true,
    val reduceMotion: Boolean = false,
    val tabStyle: String = "floating",
    val showPlatforms: Boolean = true,
    val fontFamily: String = "default",
    val fontSizeSp: Int = 16,
    val glassTier: String = "balanced",
    val glassOpacity: Int = 49,
    val glassBlurPx: Int = 20,
    val backgroundBlurPx: Int = 0,
    val navLabels: Boolean = true,
    val dockPlacement: String = "bottom",
    val dockOnInnerScreen: Boolean = true,
    val miniPlayerScrub: Boolean = true,
    val swapDockBars: Boolean = false,
)

internal enum class WelcomeGateState { LOADING, SHOW_WIZARD, SHOW_APP }

/**
 * The settings of the app.
 *
 * The class owns three files:
 *  * the settings (`nedotify`),
 *  * the queue (`nedotify_queue`),
 *  * the identity of the library (a plain file of its own).
 *
 * **The queue has its own file on purpose.** It is the app's only durable
 * session state, and a corrupt settings file must not take it with it: the
 * settings file is replaced with an empty one when it cannot be parsed, the
 * queue file is not.
 *
 * **The identity has its own file on purpose.** The settings file is replaced
 * when it is damaged, and a new identity would turn the device's own backup
 * into another device's copy: the restore would no longer know that the copy
 * comes from this device.
 *
 * The class is the only writer of its files, so the shared snapshot below is
 * exact: a read that follows a write never sees the value from before it, and
 * the readers do not each open their own subscription of the file. The writes
 * themselves are serialised by one mutex, so two writers inside the class
 * cannot publish their results in the wrong order.
 */
class Preferences internal constructor(
    private val store: DataStore<Preferences>,
    private val queueStore: DataStore<Preferences>,
    private val identityFile: File,
    private val resets: PreferenceResets,
    private val scope: CoroutineScope = PreferencesLayer.scope,
) {
    constructor(context: Context) : this(PreferencesLayer.settings(context), PreferencesLayer.queue(context),
        PreferencesLayer.identityFile(context), PreferencesLayer.resets(context))

    fun acknowledgeReset(expected:PreferenceReset?=null) = resets.acknowledge(expected)

    private val lock = Any()

    /** The one shared snapshot of the settings file. */
    private val settingsValues = MutableStateFlow<Preferences?>(null)

    /** The one shared snapshot of the queue file. */
    private val queueValues = MutableStateFlow<Preferences?>(null)

    /**
     * The single writer of the files of this class.
     *
     * Two writers inside one class can publish their results in the wrong
     * order: the shared snapshot would go backwards and a reader would see a
     * value the file no longer holds. The mutex serialises the writes, so
     * the snapshot is published in the order the file was changed.
     */
    private val writeLock = Mutex()

    /**
     * The keys whose value in a file had another type than the key.
     *
     * The set is guarded by [lock]: it belongs to the same snapshot the
     * values themselves belong to.
     */
    private val mismatched = mutableMapOf<PreferenceFile, MutableSet<Preferences.Key<*>>>()

    /**
     * The settings file, with the read side fallback of a transient error.
     *
     * A corrupt file is repaired by the corruption handler of the layer, so
     * the fallback only covers the errors that are not a corruption.
     */
    private val settingsData = store.data.catch { error ->
        if (error is IOException) {
            reportDiagnostic("The settings file could not be read", error)
            emit(emptyPreferences())
        } else throw error
    }

    private val queueData = queueStore.data.catch { error ->
        if (error is IOException) {
            reportDiagnostic("The queue file could not be read", error)
            emit(emptyPreferences())
        } else throw error
    }

    /**
     * The one-time migration of the queue out of the settings file.
     *
     * The queue of an older install is copied into the queue file and the old
     * keys are removed, so a downgrade cannot restore the queue of an older
     * install. The migration runs before the first read of the queue, so the
     * queue is never served from the wrong file.
     */
    private val queueMigration: Deferred<Unit> = scope.async { migrateQueue() }

    /**
     * The identity leaves the settings file as soon as the app starts.
     *
     * The identity of an older install is still in the settings file, and the
     * settings file is the one that a corruption replaces. The migration runs
     * after the queue migration, so the queue of the older install is moved
     * out first.
     */
    private val identityMigration: Deferred<Unit> = scope.async {
        queueMigration.await()
        try { ensureIdentity() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { reportDiagnostic("The library identity could not be moved to its own file", error) }
    }

    val appearance: Flow<Appearance> = shared(settingsData, settingsValues, PreferenceFile.SETTINGS) { values -> appearanceOf(values) }
    val playerCustomization: Flow<PlayerCustomizationState> =
        shared(settingsData, settingsValues, PreferenceFile.SETTINGS) { values -> playerCustomizationOf(values) }
    val miniPlayerConfig: Flow<MiniPlayerConfig> =
        shared(settingsData, settingsValues, PreferenceFile.SETTINGS) { values -> miniPlayerConfigOf(values) }
    internal val gestureSettings: Flow<GestureSettings> =
        shared(settingsData, settingsValues, PreferenceFile.SETTINGS) { values -> gestureSettingsOf(values) }

    internal suspend fun setGesture(slot: GestureSlot, action: GestureAction) {
        write { values -> values[GESTURE_BINDINGS] = gestureSettingsOf(values).withAction(slot, action).encode() }
    }

    internal suspend fun resetGestures() { write { values -> values.remove(GESTURE_BINDINGS) } }

    private fun gestureSettingsOf(values: Preferences): GestureSettings =
        GestureSettings.decode(values.stringOf(PreferenceFile.SETTINGS, GESTURE_BINDINGS))

    internal val lyricsTranslationSettings: Flow<LyricsTranslationSettings> =
        shared(settingsData, settingsValues, PreferenceFile.SETTINGS) { values -> lyricsTranslationSettingsOf(values) }

    internal suspend fun updateLyricsTranslationSettings(transform: (LyricsTranslationSettings) -> LyricsTranslationSettings) {
        write { values -> values[LYRICS_TRANSLATION] = transform(lyricsTranslationSettingsOf(values)).encode() }
    }

    private fun lyricsTranslationSettingsOf(values: Preferences): LyricsTranslationSettings =
        LyricsTranslationSettings.decode(values.stringOf(PreferenceFile.SETTINGS, LYRICS_TRANSLATION))
    val profile: Flow<UserProfile> = shared(settingsData, settingsValues, PreferenceFile.SETTINGS) { values -> profileOf(values) }
    val waveSettings: Flow<WaveSettings> = shared(settingsData, settingsValues, PreferenceFile.SETTINGS) { values -> waveSettingsOf(values) }
    val favoriteArtists: Flow<List<String>> = shared(settingsData, settingsValues, PreferenceFile.SETTINGS) { values ->
        normalizeFavoriteArtists(values.stringOf(PreferenceFile.SETTINGS, FAVORITE_ARTISTS).orEmpty().lines())
    }
    val tasteArtistFrequencies: Flow<Map<String, ArtistTasteFrequency>> = shared(settingsData, settingsValues, PreferenceFile.SETTINGS) { values ->
        decodeArtistTasteFrequencies(values.stringOf(PreferenceFile.SETTINGS, TASTE_ARTIST_FREQUENCY).orEmpty())
    }
    val searchHistory: Flow<List<String>> = shared(settingsData, settingsValues, PreferenceFile.SETTINGS) { values ->
        PreferenceValues.decodeSearchHistory(values.stringOf(PreferenceFile.SETTINGS, SEARCH_HISTORY).orEmpty())
    }

    /** The typed history (queries and opened entities) behind [searchHistory], newest first. */
    val searchEntries: Flow<List<SearchHistoryEntry>> = shared(settingsData, settingsValues, PreferenceFile.SETTINGS) { values ->
        PreferenceValues.decodeSearchHistoryEntries(values.stringOf(PreferenceFile.SETTINGS, SEARCH_HISTORY).orEmpty())
    }

    /**
     * The reset that is not shown yet: a file was corrupt and was replaced.
     */
    val pendingReset: StateFlow<PreferenceReset?> = resets.pending

    /**
     * Every reset that is not shown yet, oldest first.
     *
     * The channel is a queue: two damaged files are two losses, and the
     * second one must not replace the first.
     */
    val pendingResets: StateFlow<List<PreferenceReset>> = resets.pendingAll

    suspend fun mode(mode: String) {
        require(mode in PreferenceValues.modes)
        write { it[MODE] = mode }
    }

    suspend fun glass(value: Boolean) { write { it[GLASS] = value } }

    suspend fun offline(value: Boolean) { write { it[OFFLINE] = value } }

    /** MediaStore scans are discovery, not consent to re-add a deliberately removed file. */
    internal suspend fun excludedLocalTracks():Set<String> =
        currentSettings().stringOf(PreferenceFile.SETTINGS,LOCAL_EXCLUSIONS).orEmpty().lineSequence().filter {it.isNotBlank()}.toSet()

    internal suspend fun excludeLocalTrack(id:String,value:Boolean)=excludeLocalTracks(listOf(id),value)

    internal suspend fun excludeLocalTracks(trackIds:Collection<String>,value:Boolean) {
        val selected=trackIds.filter {it.matches(Regex("local:[0-9]+"))}.toSet()
        if(selected.isEmpty())return
        write {values->
            val ids=values.stringOf(PreferenceFile.SETTINGS,LOCAL_EXCLUSIONS).orEmpty().lineSequence().filter {it.isNotBlank()}.toMutableSet()
            if(value)ids.addAll(selected) else ids.removeAll(selected)
            values[LOCAL_EXCLUSIONS]=ids.sorted().joinToString("\n")
        }
    }

    /** An explicit selection in Settings keeps the current dark/light/system theme and updates its accent. */
    suspend fun accent(value: String, systemDark: Boolean? = null) {
        require(value in PreferenceValues.accents)
        write { values ->
            values[ACCENT] = value
            if (systemDark != null) {
                val mode = values.stringOf(PreferenceFile.SETTINGS, MODE)
                if (mode !in PreferenceValues.modes) {
                    values[MODE] = "dark"
                }
            }
        }
    }

    suspend fun background(value: Boolean) { write { it[BACKGROUND] = value } }

    suspend fun lyricsAutoScroll(value: Boolean) { write { it[LYRICS_FOLLOW] = value } }

    suspend fun reduceMotion(value: Boolean) { write { it[REDUCE_MOTION] = value } }

    suspend fun tabStyle(value: String) {
        require(value in PreferenceValues.tabStyles)
        write { it[TAB_STYLE] = value }
    }

    suspend fun showPlatforms(value: Boolean) { write { it[SHOW_PLATFORMS] = value } }

    suspend fun navLabels(value: Boolean) { write { it[NAV_LABELS] = value } }

    suspend fun dockPlacement(value: String) {
        if (value in PreferenceValues.dockPlacements) write { it[DOCK_PLACEMENT] = value }
    }

    suspend fun dockOnInnerScreen(value: Boolean) { write { it[DOCK_ON_INNER_SCREEN] = value } }

    suspend fun miniPlayerScrub(value: Boolean) { write { it[MINI_PLAYER_SCRUB] = value } }

    suspend fun swapDockBars(value: Boolean) { write { it[SWAP_DOCK_BARS] = value } }

    suspend fun fontFamily(value: String) {
        require(value in PreferenceValues.fontFamilies)
        write { it[FONT_FAMILY] = value }
    }

    suspend fun fontSizeSp(value: Int) {
        write { it[FONT_SIZE_SP] = value.coerceIn(PreferenceValues.MIN_FONT_SIZE_SP, PreferenceValues.MAX_FONT_SIZE_SP) }
    }

    suspend fun glassTier(value: String) {
        require(value in PreferenceValues.glassTiers)
        write { it[GLASS_TIER] = value }
    }

    suspend fun glassOpacity(value: Int) {
        write { it[GLASS_OPACITY] = value.coerceIn(PreferenceValues.MIN_GLASS_OPACITY, PreferenceValues.MAX_GLASS_OPACITY) }
    }

    suspend fun glassBlurPx(value: Int) {
        write { it[GLASS_BLUR_PX] = value.coerceIn(PreferenceValues.MIN_BLUR_PX, PreferenceValues.MAX_BLUR_PX) }
    }

    suspend fun backgroundBlurPx(value: Int) {
        write { it[BACKGROUND_BLUR_PX] = value.coerceIn(PreferenceValues.MIN_BLUR_PX, PreferenceValues.MAX_BLUR_PX) }
    }

    suspend fun resetAppearance() {
        write { values ->
            values.remove(MODE)
            values.remove(ACCENT)
            values.remove(TAB_STYLE)
            values.remove(SHOW_PLATFORMS)
            values.remove(NAV_LABELS)
            values.remove(FONT_FAMILY)
            values.remove(FONT_SIZE_SP)
            values.remove(GLASS)
            values.remove(GLASS_TIER)
            values.remove(GLASS_OPACITY)
            values.remove(GLASS_BLUR_PX)
            values.remove(BACKGROUND_BLUR_PX)
            values.remove(BACKGROUND)
            values.remove(REDUCE_MOTION)
            values.remove(OFFLINE)
            values.remove(DOCK_PLACEMENT)
            values.remove(DOCK_ON_INNER_SCREEN)
            values.remove(SWAP_DOCK_BARS)
        }
    }

    suspend fun playerStyle(value: PlayerStyle) {
        write { it[PLAYER_STYLE] = value.storageKey }
    }

    suspend fun playerBackgroundStyle(value: PlayerBackgroundStyle) {
        write { it[PLAYER_BACKGROUND] = value.storageKey }
    }

    suspend fun playerQueueStyle(value: PlayerQueueStyle) {
        write { it[PLAYER_QUEUE_STYLE] = value.storageKey }
    }

    suspend fun playerTitleAlignment(value: PlayerTitleAlignment) {
        write { it[PLAYER_TITLE_ALIGN] = value.storageKey }
    }

    suspend fun playerSeekBarStyle(value: PlayerSeekBarStyle) {
        write { it[PLAYER_SEEK_BAR_STYLE] = value.storageKey }
    }

    suspend fun playerPlayButtonShape(value: PlayerPlayButtonShape) {
        write { it[PLAYER_PLAY_BUTTON_SHAPE] = value.storageKey }
    }

    suspend fun playerCoverInCover(value: Boolean) {
        write { it[PLAYER_COVER_IN_COVER] = value }
    }

    suspend fun updatePlayerCustomization(transform: (PlayerCustomizationState) -> PlayerCustomizationState) {
        write { values ->
            val updated = transform(playerCustomizationOf(values))
            values[PLAYER_STYLE] = updated.style.storageKey
            values[PLAYER_BACKGROUND] = updated.backgroundStyle.storageKey
            values[PLAYER_QUEUE_STYLE] = updated.queueStyle.storageKey
            values[PLAYER_TITLE_ALIGN] = updated.titleAlignment.storageKey
            values[PLAYER_SEEK_BAR_STYLE] = updated.seekBarStyle.storageKey
            values[PLAYER_PLAY_BUTTON_SHAPE] = updated.playButtonShape.storageKey
            values[PLAYER_COVER_IN_COVER] = updated.coverInCover
        }
    }

    suspend fun miniPlayerStyle(value: MiniPlayerStyle) {
        write { it[MINI_PLAYER_STYLE] = value.storageKey }
    }

    suspend fun miniPlayerBackground(value: MiniPlayerBackground) {
        write { it[MINI_PLAYER_BACKGROUND] = value.storageKey }
    }

    suspend fun miniPlayerCoverShape(value: MiniPlayerCoverShape) {
        write { it[MINI_PLAYER_COVER_SHAPE] = value.storageKey }
    }

    suspend fun miniPlayerCornerRadius(value: MiniPlayerCornerRadius) {
        write { it[MINI_PLAYER_CORNER_RADIUS] = value.storageKey }
    }

    suspend fun miniPlayerProgressIndicator(value: MiniPlayerProgressIndicator) {
        write { it[MINI_PLAYER_PROGRESS_INDICATOR] = value.storageKey }
    }

    suspend fun updateMiniPlayerConfig(transform: (MiniPlayerConfig) -> MiniPlayerConfig) {
        write { values ->
            val updated = transform(miniPlayerConfigOf(values))
            values[MINI_PLAYER_STYLE] = updated.style.storageKey
            values[MINI_PLAYER_BACKGROUND] = updated.background.storageKey
            values[MINI_PLAYER_COVER_SHAPE] = updated.coverShape.storageKey
            values[MINI_PLAYER_CORNER_RADIUS] = updated.cornerRadius.storageKey
            values[MINI_PLAYER_PROGRESS_INDICATOR] = updated.progressIndicator.storageKey
        }
    }

    /** The authored kit ("branded") keeps the stock look ("classic") opt-in and default. */

    internal suspend fun resolveWelcomeGate(hasUserData: suspend () -> Boolean): WelcomeGateState {
        queueMigration.await()
        val done = writeLock.withLock {
            val settings = store.data.first()
            settings.booleanOf(PreferenceFile.SETTINGS, WELCOME_DONE)?.let { return@withLock it }
            val existing = settings.asMap().keys.any { it in legacyWelcomeKeys } ||
                queueStore.data.first().asMap().isNotEmpty() || hasUserData()
            val updated = store.edit { it[WELCOME_DONE] = existing }
            synchronized(lock) { settingsValues.value = updated }
            existing
        }
        return if (done) WelcomeGateState.SHOW_APP else WelcomeGateState.SHOW_WIZARD
    }

    internal suspend fun applyWelcomeSetup(
        appearance: Appearance,
        name: String,
        artists: List<String>,
        scan: Boolean,
        playlistRequest: String?,
        miniPlayer: MiniPlayerConfig? = null,
    ) {
        write { values ->
            if (appearance.mode in PreferenceValues.modes) values[MODE] = appearance.mode
            if (appearance.accent in PreferenceValues.accents) values[ACCENT] = appearance.accent
            if (appearance.tabStyle in PreferenceValues.tabStyles) values[TAB_STYLE] = appearance.tabStyle
            values[GLASS] = appearance.glass
            values[BACKGROUND] = appearance.background
            values[LYRICS_FOLLOW] = appearance.lyricsAutoScroll
            values[REDUCE_MOTION] = appearance.reduceMotion
            if (appearance.dockPlacement in PreferenceValues.dockPlacements) values[DOCK_PLACEMENT] = appearance.dockPlacement
            values[DOCK_ON_INNER_SCREEN] = appearance.dockOnInnerScreen
            miniPlayer?.let { mp ->
                values[MINI_PLAYER_STYLE] = mp.style.storageKey
                values[MINI_PLAYER_BACKGROUND] = mp.background.storageKey
                values[MINI_PLAYER_COVER_SHAPE] = mp.coverShape.storageKey
                values[MINI_PLAYER_CORNER_RADIUS] = mp.cornerRadius.storageKey
                values[MINI_PLAYER_PROGRESS_INDICATOR] = mp.progressIndicator.storageKey
            }
            if (name.isNotBlank()) values[NAME] = PreferenceValues.profile(name, "").name
            values[FAVORITE_ARTISTS] = normalizeFavoriteArtists(artists).joinToString("\n")
            if (scan) values[PENDING_SCAN] = UUID.randomUUID().toString()
            if (playlistRequest != null) values[PENDING_PLAYLIST] = playlistRequest
            values[WELCOME_DONE] = true
        }
    }

    internal suspend fun markWelcomeSkipped() { write { it[WELCOME_DONE] = true } }
    internal suspend fun queuePlaylistImport(id: String) { write { it[PENDING_PLAYLIST] = id } }

    internal suspend fun pendingWelcomeWork(): Pair<String?, String?> {
        val values = currentSettings()
        return values[PENDING_SCAN] to values[PENDING_PLAYLIST]
    }

    internal suspend fun acknowledgeWelcomeWork(scan: String?, playlist: String?) {
        write { values ->
            if (scan != null && values[PENDING_SCAN] == scan) values.remove(PENDING_SCAN)
            if (playlist != null && values[PENDING_PLAYLIST] == playlist) values.remove(PENDING_PLAYLIST)
        }
    }

    suspend fun profile(name: String, bio: String) {
        val draft = PreferenceValues.profile(name, bio)
        write { it[NAME] = draft.name; it[BIO] = draft.bio }
    }

    suspend fun avatar(uri: String) {
        require(uri.isEmpty() || uri.startsWith("content://"))
        write { it[AVATAR] = uri }
    }

    /**
     * The avatar is removed by writing an empty URI.
     *
     * The store has always accepted it; nothing called it, so the branch was
     * unreachable.
     */
    suspend fun removeAvatar() { avatar("") }

    /**
     * Records a submitted query on top of the typed store: the QUERY entry
     * moves to the front and every entity entry is preserved. A query the
     * legacy history would have refused (blank, or with a control character)
     * writes nothing.
     */
    suspend fun rememberSearch(query: String) {
        val entry = SearchHistoryEntry.query(query) ?: return
        write {
            it[SEARCH_HISTORY] = PreferenceValues.encodeSearchHistoryEntries(
                PreferenceValues.rememberSearchEntry(
                    PreferenceValues.decodeSearchHistoryEntries(it.stringOf(PreferenceFile.SETTINGS, SEARCH_HISTORY).orEmpty()),
                    entry, entry.lastUsedAt))
        }
    }

    /** Upserts [entry] (a reopened or newly selected entity), refreshing its timestamp to now. */
    suspend fun rememberSearchEntry(entry: SearchHistoryEntry) {
        val now = System.currentTimeMillis()
        write {
            val current = PreferenceValues.decodeSearchHistoryEntries(
                it.stringOf(PreferenceFile.SETTINGS, SEARCH_HISTORY).orEmpty())
            val next = PreferenceValues.rememberSearchEntry(current, entry, now)
            if (next.isEmpty()) it.remove(SEARCH_HISTORY) else it[SEARCH_HISTORY] =
                PreferenceValues.encodeSearchHistoryEntries(next)
        }
    }

    /** Removes the entry with the same identity as [entry]. */
    suspend fun removeSearchEntry(entry: SearchHistoryEntry) {
        removeSearchEntry(entry.sanitizedEntry().dedupKey())
    }

    /** Removes the entry with [key] ([SearchHistoryEntry.dedupKey]); a blank key removes nothing. */
    suspend fun removeSearchEntry(key: String) {
        if (key.isBlank()) return
        write {
            val next = PreferenceValues.removeSearchEntry(
                PreferenceValues.decodeSearchHistoryEntries(it.stringOf(PreferenceFile.SETTINGS, SEARCH_HISTORY).orEmpty()),
                key)
            if (next.isEmpty()) it.remove(SEARCH_HISTORY) else it[SEARCH_HISTORY] =
                PreferenceValues.encodeSearchHistoryEntries(next)
        }
    }

    /** Removes only the QUERY entry with [query]'s text (Settings compatibility); entities stay. */
    suspend fun removeSearch(query: String) {
        write {
            val next = PreferenceValues.removeSearchQuery(
                PreferenceValues.decodeSearchHistoryEntries(it.stringOf(PreferenceFile.SETTINGS, SEARCH_HISTORY).orEmpty()),
                query)
            if (next.isEmpty()) it.remove(SEARCH_HISTORY) else it[SEARCH_HISTORY] =
                PreferenceValues.encodeSearchHistoryEntries(next)
        }
    }

    suspend fun clearSearchHistory() { write { it.remove(SEARCH_HISTORY) } }

    suspend fun setArtistTasteFrequency(artistKey: String, frequency: ArtistTasteFrequency) {
        val key = artistKey.trim()
        if (key.isEmpty()) return
        write { values ->
            val current = decodeArtistTasteFrequencies(
                values.stringOf(PreferenceFile.SETTINGS, TASTE_ARTIST_FREQUENCY).orEmpty(),
            ).toMutableMap()
            if (frequency == ArtistTasteFrequency.MEDIUM) current.remove(key) else current[key] = frequency
            if (current.isEmpty()) values.remove(TASTE_ARTIST_FREQUENCY)
            else values[TASTE_ARTIST_FREQUENCY] = encodeArtistTasteFrequencies(current)
        }
    }

    suspend fun setWaveMode(mode: WaveMode) {
        write { it[WAVE_MODE] = mode.storageKey }
    }

    suspend fun setWaveMood(mood: WaveMood) {
        write { it[WAVE_MOOD] = mood.storageKey }
    }

    suspend fun updateWaveSettings(transform: (WaveSettings) -> WaveSettings) {
        write { values ->
            val updated = transform(waveSettingsOf(values))
            values[WAVE_MODE] = updated.mode.storageKey
            values[WAVE_MOOD] = updated.mood.storageKey
        }
    }

    suspend fun clearArtistTasteFrequencies() { write { it.remove(TASTE_ARTIST_FREQUENCY) } }

    /**
     * The queue snapshot; the legacy key is still read, for an older install.
     *
     * The first write under the new key removes the legacy one: a downgrade must
     * not restore a queue that is many selections old.
     */
    suspend fun saveQueue(json: String) {
        queueMigration.await()
        writeQueue { it[QUEUE_V2] = json; it.remove(QUEUE) }
    }

    suspend fun queue(): String {
        queueMigration.await()
        val values = currentQueue()
        val saved = savedQueue(values.stringOf(PreferenceFile.QUEUE, QUEUE_V2), values.stringOf(PreferenceFile.QUEUE, QUEUE))
        if (saved.isNotBlank()) return saved
        // The migration did not reach the queue file: the settings file still
        // holds the queue of the older install.
        val legacy = currentSettings()
        return savedQueue(legacy.stringOf(PreferenceFile.SETTINGS, QUEUE_V2), legacy.stringOf(PreferenceFile.SETTINGS, QUEUE))
    }

    /** The raw queue values: the current key and the legacy one. */
    internal suspend fun queueValues(): Pair<String?, String?> {
        queueMigration.await()
        val values = currentQueue()
        val current = values.stringOf(PreferenceFile.QUEUE, QUEUE_V2)
        val legacy = values.stringOf(PreferenceFile.QUEUE, QUEUE)
        if (current != null || legacy != null) return current to legacy
        val settings = currentSettings()
        return settings.stringOf(PreferenceFile.SETTINGS, QUEUE_V2) to settings.stringOf(PreferenceFile.SETTINGS, QUEUE)
    }

    /**
     * The identity of the device's library.
     *
     * The identity is created once and is never replaced by an imported
     * backup. It lives in a file of its own, so a damaged settings file does
     * not destroy it: a new identity would turn the device's own backup into
     * another device's copy and would downgrade the restore.
     *
     * The file is read first and written only when it holds nothing: a read
     * must not depend on a successful write, and an export must not fail
     * because the device has no write permission it does not need.
     */
    suspend fun libraryId(): String = writeLock.withLock {
        val existing = readIdentity()
        if (existing != null) return@withLock existing
        val minted = adoptLegacyIdentity() ?: UUID.randomUUID().toString()
        writeIdentity(minted)
        minted
    }

    /**
     * The identity of an install that kept it in the settings file.
     *
     * The key is read once, when the identity file holds nothing: the
     * settings file is the one that a corruption replaces, and the identity
     * of the library must not be destroyed with it.
     */
    private suspend fun adoptLegacyIdentity(): String? =
        currentSettings().stringOf(PreferenceFile.SETTINGS, LEGACY_LIBRARY_ID)?.takeIf { it.isNotBlank() }

    /**
     * Moves the identity of an older install into the file of its own.
     *
     * The identity is created once, at the first launch of this version, so
     * the settings file does not hold it any more.
     */
    private suspend fun ensureIdentity() {
        writeLock.withLock {
            if (readIdentity() != null) return@withLock
            val identity = adoptLegacyIdentity() ?: UUID.randomUUID().toString()
            writeIdentity(identity)
        }
    }

    /** The identity in the file, or null when the file holds none. */
    private fun readIdentity(): String? {
        if (!identityFile.exists()) return null
        // A file that cannot be read is an error: minting a new identity here
        // would change the identity of the device behind the user's back.
        return identityFile.readText().trim().takeIf { it.isNotBlank() }
    }

    /** Writes the identity, atomically. */
    private fun writeIdentity(id: String) = writeFileAtomically(identityFile, id)

    /**
     * The write path of the settings file.
     *
     * The result of the write is published, so the shared snapshot is exact
     * and a reader never sees the value from before the write.
     */
    private suspend fun write(transform: (MutablePreferences) -> Unit): Preferences = writeLock.withLock {
        val updated = store.edit(transform)
        synchronized(lock) { settingsValues.value = updated }
        updated
    }

    /**
     * The write path of the queue file.
     *
     * The queue has its own file, but it is written by the same class and
     * under the same lock: one writer, one order of publications.
     */
    private suspend fun writeQueue(transform: (MutablePreferences) -> Unit): Preferences = writeLock.withLock {
        val updated = queueStore.edit(transform)
        synchronized(lock) { queueValues.value = updated }
        updated
    }

    /**
     * The value of the settings file.
     *
     * The file is read once; the read is published only when nothing newer is
     * known, so a read that races with a write cannot undo it.
     */
    private suspend fun currentSettings(): Preferences {
        synchronized(lock) { settingsValues.value?.let { return it } }
        val read = settingsData.first()
        synchronized(lock) {
            settingsValues.value?.let { return it }
            settingsValues.value = read
            return read
        }
    }

    /** The value of the queue file. */
    private suspend fun currentQueue(): Preferences {
        synchronized(lock) { queueValues.value?.let { return it } }
        val read = queueData.first()
        synchronized(lock) {
            queueValues.value?.let { return it }
            queueValues.value = read
            return read
        }
    }

    /**
     * The one-time migration of the queue out of the settings file.
     *
     * The migration is **idempotent**. It is two writes, and a process can
     * die between them: the second run must not stop at the queue file that
     * the first run has already filled, or the old keys would stay in the
     * settings file for good. The copy comes first, so the queue itself is
     * never lost.
     */
    private suspend fun migrateQueue() {
        try {
            val source = currentSettings()
            val current = source.stringOf(PreferenceFile.SETTINGS, QUEUE_V2)
            val legacy = source.stringOf(PreferenceFile.SETTINGS, QUEUE)
            if (current == null && legacy == null) {
                announceMismatches(PreferenceFile.SETTINGS)
                return
            }
            val target = currentQueue()
            if (target.stringOf(PreferenceFile.QUEUE, QUEUE_V2) == null && target.stringOf(PreferenceFile.QUEUE, QUEUE) == null) {
                // The copy comes first: the old keys are removed only after
                // the queue has reached the queue file.
                writeQueue { values ->
                    if (current != null) values[QUEUE_V2] = current
                    if (legacy != null) values[QUEUE] = legacy
                }
            }
            // The old keys are removed in every case: an interrupted
            // migration must not leave them in the settings file forever.
            write { values -> values.remove(QUEUE_V2); values.remove(QUEUE) }
            announceMismatches(PreferenceFile.SETTINGS)
            announceMismatches(PreferenceFile.QUEUE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // The queue stays in the settings file; the read falls back to it.
            reportDiagnostic("The queue could not be moved to its own file", error)
        }
    }

    /**
     * A flow over one shared snapshot.
     *
     * The value of the file is read once; every reader then follows the same
     * snapshot instead of opening a subscription of its own.
     */
    private fun <T> shared(
        data: Flow<Preferences>,
        values: MutableStateFlow<Preferences?>,
        file: PreferenceFile,
        read: (Preferences) -> T,
    ): Flow<T> = flow {
        val current = values.value ?: run {
            val read = data.first()
            publishIfEmpty(values, read)
            values.value ?: read
        }
        // The value is derived first and the mismatch is announced before the
        // value is handed out: a reader that stops at the first value (a
        // `first()`) must still see the notice.
        val value = read(current)
        announceMismatches(file)
        emit(value)
        emitAll(values.filterNotNull().map(read).onEach { announceMismatches(file) })
    }.distinctUntilChanged()

    /** Publishes a value that was read, unless a write has published a newer one. */
    private fun publishIfEmpty(
        values: MutableStateFlow<Preferences?>,
        read: Preferences,
    ) {
        synchronized(lock) { if (values.value == null) values.value = read }
    }

    /**
     * The value of a key, or null when the file holds a value of another type.
     *
     * The mismatch is remembered: the file is announced and the offending key
     * is removed, so the value cannot break the next read either.
     */
    private fun Preferences.stringOf(file: PreferenceFile, key: Preferences.Key<String>): String? =
        valueOrNull(key) { markMismatch(file, key) }

    private fun Preferences.booleanOf(file: PreferenceFile, key: Preferences.Key<Boolean>): Boolean? =
        valueOrNull(key) { markMismatch(file, key) }

    private fun Preferences.intOf(file: PreferenceFile, key: Preferences.Key<Int>): Int? =
        valueOrNull(key) { markMismatch(file, key) }

    /** Remembers that a key of a file holds a value of another type. */
    private fun markMismatch(file: PreferenceFile, key: Preferences.Key<*>) {
        synchronized(lock) { mismatched.getOrPut(file) { mutableSetOf() }.add(key) }
    }

    /**
     * Announces the values the file could not be read with, and removes them.
     *
     * The announcement is durable, and the key is removed from the file: a
     * value the app cannot read must not break the next read either, and the
     * user is told that the setting was dropped.
     */
    private suspend fun announceMismatches(file: PreferenceFile) {
        val keys = synchronized(lock) { mismatched.remove(file).orEmpty() }
        if (keys.isEmpty()) return
        resets.announce(file, ResetCause.INCOMPATIBLE_VALUE)
        try {
            when (file) {
                PreferenceFile.SETTINGS -> write { values -> keys.forEach { values.remove(it) } }
                PreferenceFile.QUEUE -> writeQueue { values -> keys.forEach { values.remove(it) } }
                // The audio file belongs to the audio store.
                PreferenceFile.AUDIO -> return
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            reportDiagnostic("A value of another type could not be removed", error)
        }
    }

    private fun appearanceOf(values: Preferences) = Appearance(
        mode = values.stringOf(PreferenceFile.SETTINGS, MODE)?.takeIf { it in PreferenceValues.modes } ?: "dark",
        glass = values.booleanOf(PreferenceFile.SETTINGS, GLASS) ?: true,
        offline = values.booleanOf(PreferenceFile.SETTINGS, OFFLINE) ?: false,
        accent = values.stringOf(PreferenceFile.SETTINGS, ACCENT)?.takeIf { value -> value in PreferenceValues.accents } ?: "cyan",
        background = values.booleanOf(PreferenceFile.SETTINGS, BACKGROUND) ?: true,
        lyricsAutoScroll = values.booleanOf(PreferenceFile.SETTINGS, LYRICS_FOLLOW) ?: true,
        reduceMotion = values.booleanOf(PreferenceFile.SETTINGS, REDUCE_MOTION) ?: false,
        tabStyle = values.stringOf(PreferenceFile.SETTINGS, TAB_STYLE)?.takeIf { it in PreferenceValues.tabStyles } ?: "floating",
        showPlatforms = values.booleanOf(PreferenceFile.SETTINGS, SHOW_PLATFORMS) ?: true,
        fontFamily = values.stringOf(PreferenceFile.SETTINGS, FONT_FAMILY)?.takeIf { it in PreferenceValues.fontFamilies } ?: "default",
        fontSizeSp = (values.intOf(PreferenceFile.SETTINGS, FONT_SIZE_SP) ?: 16)
            .coerceIn(PreferenceValues.MIN_FONT_SIZE_SP, PreferenceValues.MAX_FONT_SIZE_SP),
        glassTier = values.stringOf(PreferenceFile.SETTINGS, GLASS_TIER)?.takeIf { it in PreferenceValues.glassTiers } ?: "balanced",
        glassOpacity = (values.intOf(PreferenceFile.SETTINGS, GLASS_OPACITY) ?: 49)
            .coerceIn(PreferenceValues.MIN_GLASS_OPACITY, PreferenceValues.MAX_GLASS_OPACITY),
        glassBlurPx = (values.intOf(PreferenceFile.SETTINGS, GLASS_BLUR_PX) ?: 20)
            .coerceIn(PreferenceValues.MIN_BLUR_PX, PreferenceValues.MAX_BLUR_PX),
        backgroundBlurPx = (values.intOf(PreferenceFile.SETTINGS, BACKGROUND_BLUR_PX) ?: 0)
            .coerceIn(PreferenceValues.MIN_BLUR_PX, PreferenceValues.MAX_BLUR_PX),
        navLabels = values.booleanOf(PreferenceFile.SETTINGS, NAV_LABELS) ?: true,
        dockPlacement = values.stringOf(PreferenceFile.SETTINGS, DOCK_PLACEMENT)?.takeIf { it in PreferenceValues.dockPlacements } ?: "bottom",
        dockOnInnerScreen = values.booleanOf(PreferenceFile.SETTINGS, DOCK_ON_INNER_SCREEN) ?: true,
        miniPlayerScrub = values.booleanOf(PreferenceFile.SETTINGS, MINI_PLAYER_SCRUB) ?: true,
        swapDockBars = values.booleanOf(PreferenceFile.SETTINGS, SWAP_DOCK_BARS) ?: false,
    )

    private fun playerCustomizationOf(values: Preferences) = PlayerCustomizationState(
        style = PlayerStyle.fromKey(values.stringOf(PreferenceFile.SETTINGS, PLAYER_STYLE)),
        backgroundStyle = PlayerBackgroundStyle.fromKey(values.stringOf(PreferenceFile.SETTINGS, PLAYER_BACKGROUND)),
        queueStyle = PlayerQueueStyle.fromKey(values.stringOf(PreferenceFile.SETTINGS, PLAYER_QUEUE_STYLE)),
        titleAlignment = PlayerTitleAlignment.fromKey(values.stringOf(PreferenceFile.SETTINGS, PLAYER_TITLE_ALIGN)),
        seekBarStyle = PlayerSeekBarStyle.fromKey(values.stringOf(PreferenceFile.SETTINGS, PLAYER_SEEK_BAR_STYLE)),
        playButtonShape = PlayerPlayButtonShape.fromKey(values.stringOf(PreferenceFile.SETTINGS, PLAYER_PLAY_BUTTON_SHAPE)),
        coverInCover = values.booleanOf(PreferenceFile.SETTINGS, PLAYER_COVER_IN_COVER) ?: false,
    )

    private fun miniPlayerConfigOf(values: Preferences) = MiniPlayerConfig(
        style = MiniPlayerStyle.fromKey(values.stringOf(PreferenceFile.SETTINGS, MINI_PLAYER_STYLE)),
        background = MiniPlayerBackground.fromKey(values.stringOf(PreferenceFile.SETTINGS, MINI_PLAYER_BACKGROUND)),
        coverShape = MiniPlayerCoverShape.fromKey(values.stringOf(PreferenceFile.SETTINGS, MINI_PLAYER_COVER_SHAPE)),
        cornerRadius = MiniPlayerCornerRadius.fromKey(values.stringOf(PreferenceFile.SETTINGS, MINI_PLAYER_CORNER_RADIUS)),
        progressIndicator = MiniPlayerProgressIndicator.fromKey(
            values.stringOf(PreferenceFile.SETTINGS, MINI_PLAYER_PROGRESS_INDICATOR),
        ),
    )

    private fun profileOf(values: Preferences) = UserProfile(
        values.stringOf(PreferenceFile.SETTINGS, NAME) ?: "Моя музыка",
        values.stringOf(PreferenceFile.SETTINGS, BIO) ?: "Слушаю музыку, живу моментом",
        values.stringOf(PreferenceFile.SETTINGS, AVATAR).orEmpty())

    private fun waveSettingsOf(values: Preferences) = WaveSettings(
        mode = WaveMode.fromKey(values.stringOf(PreferenceFile.SETTINGS, WAVE_MODE)),
        mood = WaveMood.fromKey(values.stringOf(PreferenceFile.SETTINGS, WAVE_MOOD)),
    )

    companion object {
        private val MODE = stringPreferencesKey("mode")
        private val GLASS = booleanPreferencesKey("glass")
        private val OFFLINE = booleanPreferencesKey("offline")
        private val QUEUE = stringPreferencesKey("queue_v1")
        private val QUEUE_V2 = stringPreferencesKey("queue_v2")
        /** The identity of an install that kept it in the settings file. */
        private val LEGACY_LIBRARY_ID = stringPreferencesKey("library_id_v1")
        private val ACCENT = stringPreferencesKey("accent_v1")
        private val BACKGROUND = booleanPreferencesKey("background_v1")
        private val LYRICS_FOLLOW = booleanPreferencesKey("lyrics_follow_v1")
        private val NAME = stringPreferencesKey("profile_name_v1")
        private val BIO = stringPreferencesKey("profile_bio_v1")
        private val AVATAR = stringPreferencesKey("profile_avatar_v1")
        private val SEARCH_HISTORY = stringPreferencesKey("search_history_v1")
        private val LOCAL_EXCLUSIONS = stringPreferencesKey("local_scan_exclusions_v1")
        private val WELCOME_DONE = booleanPreferencesKey("welcome_done_v1")
        private val REDUCE_MOTION = booleanPreferencesKey("reduce_motion_v1")
        private val TAB_STYLE = stringPreferencesKey("tab_style_v1")
        private val SHOW_PLATFORMS = booleanPreferencesKey("show_platforms_v1")
        private val NAV_LABELS = booleanPreferencesKey("nav_labels_v1")
        private val DOCK_PLACEMENT = stringPreferencesKey("dock_placement_v1")
        private val DOCK_ON_INNER_SCREEN = booleanPreferencesKey("dock_on_inner_screen_v1")
        private val MINI_PLAYER_SCRUB = booleanPreferencesKey("mini_player_scrub_v1")
        private val SWAP_DOCK_BARS = booleanPreferencesKey("swap_dock_bars_v1")
        private val FONT_FAMILY = stringPreferencesKey("font_family_v1")
        private val FONT_SIZE_SP = intPreferencesKey("font_size_sp_v1")
        private val GLASS_TIER = stringPreferencesKey("glass_tier_v1")
        private val GLASS_OPACITY = intPreferencesKey("glass_opacity_v1")
        private val GLASS_BLUR_PX = intPreferencesKey("glass_blur_px_v1")
        private val BACKGROUND_BLUR_PX = intPreferencesKey("background_blur_px_v1")
        private val PLAYER_STYLE = stringPreferencesKey("player_style_v1")
        private val PLAYER_BACKGROUND = stringPreferencesKey("player_background_v1")
        private val PLAYER_QUEUE_STYLE = stringPreferencesKey("player_queue_style_v1")
        private val PLAYER_TITLE_ALIGN = stringPreferencesKey("player_title_align_v1")
        private val PLAYER_SEEK_BAR_STYLE = stringPreferencesKey("player_seek_bar_style_v1")
        private val PLAYER_PLAY_BUTTON_SHAPE = stringPreferencesKey("player_play_button_shape_v1")
        private val PLAYER_COVER_IN_COVER = booleanPreferencesKey("player_cover_in_cover_v1")
        private val MINI_PLAYER_STYLE = stringPreferencesKey("mini_player_style_v1")
        private val MINI_PLAYER_BACKGROUND = stringPreferencesKey("mini_player_background_v1")
        private val MINI_PLAYER_COVER_SHAPE = stringPreferencesKey("mini_player_cover_shape_v1")
        private val MINI_PLAYER_CORNER_RADIUS = stringPreferencesKey("mini_player_corner_radius_v1")
        private val MINI_PLAYER_PROGRESS_INDICATOR = stringPreferencesKey("mini_player_progress_indicator_v1")
        private val GESTURE_BINDINGS = stringPreferencesKey("gesture_bindings_v1")
        private val LYRICS_TRANSLATION = stringPreferencesKey("lyrics_translation_v1")
        private val FAVORITE_ARTISTS = stringPreferencesKey("favorite_artists_v1")
        private val TASTE_ARTIST_FREQUENCY = stringPreferencesKey("taste_artist_frequency_v1")
        private val PENDING_SCAN = stringPreferencesKey("welcome_scan_v1")
        private val PENDING_PLAYLIST = stringPreferencesKey("welcome_playlist_v1")
        private val WAVE_MODE = stringPreferencesKey("wave_mode_v1")
        private val WAVE_MOOD = stringPreferencesKey("wave_mood_v1")
        private val legacyWelcomeKeys = setOf(MODE, ACCENT, GLASS, OFFLINE, BACKGROUND, LYRICS_FOLLOW,
            NAME, BIO, AVATAR, SEARCH_HISTORY, LOCAL_EXCLUSIONS, QUEUE, QUEUE_V2, LEGACY_LIBRARY_ID)
    }
}
