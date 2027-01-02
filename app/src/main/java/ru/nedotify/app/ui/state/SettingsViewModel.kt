package ru.nedotify.app.ui.state

import android.app.Application
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.*

class SettingsViewModel(application:Application,savedState:SavedStateHandle):FeatureViewModel(application,savedState) {
    val appearance=repository.preferences.appearance.stateIn(viewModelScope,SharingStarted.Eagerly,Appearance())
    val playerCustomization = repository.preferences.playerCustomization.stateIn(
        viewModelScope, SharingStarted.Eagerly, PlayerCustomizationState(),
    )
    val miniPlayerConfig = repository.preferences.miniPlayerConfig.stateIn(
        viewModelScope, SharingStarted.Eagerly, MiniPlayerConfig(),
    )
    internal val gestureSettings = repository.preferences.gestureSettings.stateIn(
        viewModelScope, SharingStarted.Eagerly, GestureSettings(),
    )
    internal fun setGesture(slot: GestureSlot, action: GestureAction) = task { repository.preferences.setGesture(slot, action) }
    internal fun resetGestures() = task { repository.preferences.resetGestures() }
    internal val lyricsTranslationSettings = repository.preferences.lyricsTranslationSettings.stateIn(
        viewModelScope, SharingStarted.Eagerly, LyricsTranslationSettings(),
    )
    internal fun setLyricsSourceLanguage(language: LyricsLanguage) = task {
        repository.preferences.updateLyricsTranslationSettings { it.copy(sourceLanguage = language) }
    }
    internal fun setLyricsTargetLanguage(language: LyricsLanguage) = task {
        repository.preferences.updateLyricsTranslationSettings { it.copy(targetLanguage = language) }
    }
    internal fun setLyricsAutoDetectSource(enabled: Boolean) = task {
        repository.preferences.updateLyricsTranslationSettings { it.copy(autoDetectSource = enabled) }
    }
    val audioSettings=repository.audioSettings.settings.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),AudioSettings())
    val audioStatus=ru.nedotify.app.player.AudioRuntime.status
    val audioFailure=repository.audioSettings.writeFailure
    val preferenceReset=repository.preferences.pendingReset
    val pendingResets=repository.preferences.pendingResets
    private val _cacheStorage = MutableStateFlow(CacheStorageSnapshot())
    val cacheStorage: StateFlow<CacheStorageSnapshot> = _cacheStorage.asStateFlow()
    fun acknowledgePreferenceReset(reset:PreferenceReset) {viewModelScope.launch(Dispatchers.IO) {repository.preferences.acknowledgeReset(reset)}}
    fun refreshCacheStorage() {
        viewModelScope.launch {
            _cacheStorage.value = CacheStorageManager.measure(getApplication())
        }
    }
    fun clearCache(categories: Set<CacheCategory>) {
        if (categories.isEmpty() || _cacheStorage.value.clearing) return
        viewModelScope.launch {
            _cacheStorage.update { it.copy(clearing = true) }
            try {
                val freed = CacheStorageManager.clear(getApplication(), categories)
                val updated = CacheStorageManager.measure(getApplication())
                _cacheStorage.value = updated
                if (freed > 0L) {
                    events.postMessage("Кэш очищен")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _cacheStorage.update { it.copy(clearing = false) }
                events.postMessage("Не удалось очистить кэш")
            }
        }
    }
    fun mode(mode:String)=task {repository.preferences.mode(mode)}
    fun glass(value:Boolean)=task {repository.preferences.glass(value)}
    fun reduceMotion(value:Boolean)=task {repository.preferences.reduceMotion(value)}
    fun dockPlacement(value:String)=task {repository.preferences.dockPlacement(value)}
    fun dockOnInnerScreen(value:Boolean)=task {repository.preferences.dockOnInnerScreen(value)}
    fun miniPlayerScrub(value:Boolean)=task {repository.preferences.miniPlayerScrub(value)}
    fun swapDockBars(value:Boolean)=task {repository.preferences.swapDockBars(value)}
    fun updateAudio(transform:(AudioSettings)->AudioSettings)=task {repository.audioSettings.update(transform)}
    fun previewEqualizerBand(index: Int, gain: Float) = repository.audioSettings.previewEqualizerBand(index, gain)
    fun saveEqualizerBand(index: Int, gain: Float) = task { repository.audioSettings.saveEqualizerBand(index, gain) }
    fun cancelEqualizerPreview() = repository.audioSettings.cancelEqualizerPreview()
    fun accent(value:String,systemDark:Boolean)=task {repository.preferences.accent(value,systemDark)}
    fun background(value:Boolean)=task {repository.preferences.background(value)}
    fun lyricsAutoScroll(value:Boolean)=task {repository.preferences.lyricsAutoScroll(value)}
    fun offline(value:Boolean)=task {repository.offline(value)}
    fun tabStyle(value: String) = task { repository.preferences.tabStyle(value) }
    fun showPlatforms(value: Boolean) = task { repository.preferences.showPlatforms(value) }
    fun navLabels(value: Boolean) = task { repository.preferences.navLabels(value) }
    fun fontFamily(value: String) = task { repository.preferences.fontFamily(value) }
    fun fontSizeSp(value: Int) = task { repository.preferences.fontSizeSp(value) }
    fun glassTier(value: String) = task { repository.preferences.glassTier(value) }
    fun glassOpacity(value: Int) = task { repository.preferences.glassOpacity(value) }
    fun glassBlurPx(value: Int) = task { repository.preferences.glassBlurPx(value) }
    fun backgroundBlurPx(value: Int) = task { repository.preferences.backgroundBlurPx(value) }
    fun resetAppearance() = task { repository.preferences.resetAppearance() }
    fun playerStyle(value: PlayerStyle) = task { repository.preferences.playerStyle(value) }
    fun playerBackgroundStyle(value: PlayerBackgroundStyle) = task { repository.preferences.playerBackgroundStyle(value) }
    fun playerQueueStyle(value: PlayerQueueStyle) = task { repository.preferences.playerQueueStyle(value) }
    fun playerTitleAlignment(value: PlayerTitleAlignment) = task { repository.preferences.playerTitleAlignment(value) }
    fun playerSeekBarStyle(value: PlayerSeekBarStyle) = task { repository.preferences.playerSeekBarStyle(value) }
    fun playerPlayButtonShape(value: PlayerPlayButtonShape) = task { repository.preferences.playerPlayButtonShape(value) }
    fun playerCoverInCover(value: Boolean) = task { repository.preferences.playerCoverInCover(value) }
    fun miniPlayerStyle(value: MiniPlayerStyle) = task { repository.preferences.miniPlayerStyle(value) }
    fun miniPlayerBackground(value: MiniPlayerBackground) = task { repository.preferences.miniPlayerBackground(value) }
    fun miniPlayerCoverShape(value: MiniPlayerCoverShape) = task { repository.preferences.miniPlayerCoverShape(value) }
    fun miniPlayerCornerRadius(value: MiniPlayerCornerRadius) = task { repository.preferences.miniPlayerCornerRadius(value) }
    fun miniPlayerProgressIndicator(value: MiniPlayerProgressIndicator) = task {
        repository.preferences.miniPlayerProgressIndicator(value)
    }
    fun updateMiniPlayerConfig(transform: (MiniPlayerConfig) -> MiniPlayerConfig) = task {
        repository.preferences.updateMiniPlayerConfig(transform)
    }
}
