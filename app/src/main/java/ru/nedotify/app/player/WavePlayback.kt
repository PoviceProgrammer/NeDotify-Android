package ru.nedotify.app.player

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.SessionCommand
import ru.nedotify.app.data.WaveCategory
import ru.nedotify.app.data.WaveCandidate
import ru.nedotify.app.data.WaveExplanation
import ru.nedotify.app.data.WaveMetadataCache
import ru.nedotify.app.data.WaveMode
import ru.nedotify.app.data.WavePlaybackRoute
import ru.nedotify.app.data.WaveRankingConfig
import ru.nedotify.app.data.WaveSelection
import ru.nedotify.app.data.WaveSettings
import ru.nedotify.app.data.WaveStatus
import ru.nedotify.app.data.WaveTrackSignals
import ru.nedotify.app.ui.NowPlaying
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val START_WAVE_ACTION = "ru.nedotify.app.START_WAVE"
internal val START_WAVE_COMMAND get() = SessionCommand(START_WAVE_ACTION, Bundle.EMPTY)
internal const val SET_WAVE_MODE_ACTION = "ru.nedotify.app.SET_WAVE_MODE"
internal val SET_WAVE_MODE_COMMAND get() = SessionCommand(SET_WAVE_MODE_ACTION, Bundle.EMPTY)
internal const val WAVE_MODE = "waveMode"
internal const val WAVE_MOOD = "waveMood"
internal const val WAVE_RETRY = "waveRetry"
internal const val WAVE_GENERATION = "waveStartGeneration"
internal const val WAVE_START_ERROR = "waveStartError"
internal const val WAVE_ACTIVE = "waveActive"
internal const val WAVE_STATUS = "waveStatus"
internal const val WAVE_STATUS_MESSAGE = "waveStatusMessage"
internal const val WAVE_AHEAD_COUNT = "waveAheadCount"
internal const val WAVE_TRACE = "waveTrace"
private const val WAVE_RECORDING = "waveRecording"
private const val WAVE_ARTIST = "waveArtist"
private const val WAVE_CATEGORY = "waveCategory"
private const val WAVE_GROUPS = "waveGroups"
private const val WAVE_OCCURRENCE = "waveOccurrence"
internal const val WAVE_CACHE_SCHEME = "nedotify-wave-cache"
internal const val WAVE_AHEAD = 12
internal const val WAVE_REFILL_BATCH = 4
internal const val WAVE_MIN_PAUSED_AHEAD = 2
internal const val WAVE_MAX_FAILURES_EXHAUSTED = 3

internal enum class WaveTapAction {
    PAUSE,
    RESUME,
    START_FRESH,
}

/**
 * Single pure policy deciding what tapping Play/Pause on «Моя волна» must do.
 * Prevents unpausing a stale 1-track queue or old mode when a fresh wave launch is needed.
 */
internal fun resolveWaveTapAction(
    waveActive: Boolean,
    nowPlaying: NowPlaying,
    activeWaveSettings: WaveSettings?,
    selectedWaveSettings: WaveSettings,
    waveStatus: WaveStatus,
): WaveTapAction {
    if (!waveActive) return WaveTapAction.START_FRESH
    val playingOrBuffering = nowPlaying.playing || (nowPlaying.buffering && nowPlaying.playWhenReady)
    if (playingOrBuffering) return WaveTapAction.PAUSE
    if (nowPlaying.queue.isEmpty() || nowPlaying.id.isBlank() || nowPlaying.error != null) {
        return WaveTapAction.START_FRESH
    }
    if (waveStatus == WaveStatus.EXHAUSTED || waveStatus == WaveStatus.TEMPORARY_ERROR) {
        return WaveTapAction.START_FRESH
    }
    if (activeWaveSettings != null && activeWaveSettings != selectedWaveSettings) {
        return WaveTapAction.START_FRESH
    }
    // Never simply unpause a 1-track or end-of-queue wave that has no upcoming successor.
    if (nowPlaying.activeIndex >= nowPlaying.queue.lastIndex) {
        return WaveTapAction.START_FRESH
    }
    return WaveTapAction.RESUME
}

internal fun shouldAcceptWaveRefill(
    sameRun: Boolean,
    sameDirection: Boolean,
    sameSettings: Boolean,
    online: Boolean,
): Boolean = sameRun && sameDirection && sameSettings && online

internal fun waveBackoffMs(consecutiveFailures: Int): Long = when {
    consecutiveFailures <= 1 -> 4_000L
    consecutiveFailures == 2 -> 8_000L
    consecutiveFailures == 3 -> 15_000L
    else -> 30_000L
}

internal fun deriveWaveStatus(
    waveActive: Boolean,
    starting: Boolean,
    replenishing: Boolean,
    playWhenReady: Boolean,
    aheadCount: Int,
    consecutiveFailures: Int,
    offline: Boolean,
    hasPoolCandidates: Boolean,
    hasErrorMessage: Boolean,
): WaveStatus = when {
    starting -> WaveStatus.PREPARING
    !waveActive -> WaveStatus.IDLE
    replenishing && aheadCount == 0 -> WaveStatus.REPLENISHING
    aheadCount == 0 && (consecutiveFailures >= WAVE_MAX_FAILURES_EXHAUSTED || (offline && !hasPoolCandidates)) ->
        WaveStatus.EXHAUSTED
    aheadCount == 0 && (consecutiveFailures > 0 || hasErrorMessage) -> WaveStatus.TEMPORARY_ERROR
    playWhenReady -> if (replenishing && aheadCount < 2) WaveStatus.REPLENISHING else WaveStatus.PLAYING
    else -> WaveStatus.PAUSED
}

internal fun shouldRetryWaveRemote(
    isWaveAudio: Boolean,
    failedSource: String?,
    offline: Boolean,
): Boolean = isWaveAudio && !failedSource.isNullOrBlank() && !offline

internal fun shouldDeferWaveStartupRefill(
    playingIntent: Boolean,
    skip: Boolean,
    ended: Boolean,
    playbackState: Int,
    aheadCount: Int,
    elapsedMs: Long,
    startedElapsedMs: Long,
): Boolean = playingIntent && !skip && !ended && playbackState != Player.STATE_READY &&
    aheadCount >= 2 && (elapsedMs - startedElapsedMs) in 0L until 1_500L

internal fun shouldRetryWavePlaybackError(
    isWaveAudio: Boolean,
    failedSource: String?,
    retryCount: Int,
    playWhenReady: Boolean,
    offline: Boolean,
    retryableCode: Boolean,
): Boolean = isWaveAudio && retryCount == 0 && playWhenReady && !offline && retryableCode &&
    (failedSource == null || failedSource in setOf("youtube", "soundcloud"))

internal const val WAVE_REMOTE_FALLBACK_THRESHOLD = 2
internal const val WAVE_MAX_CONSECUTIVE_PLAYBACK_FAILURES = 4

internal fun shouldEnterWaveNetworkFallback(
    consecutiveRemoteErrors: Int,
    hasLocalPool: Boolean,
): Boolean = hasLocalPool && consecutiveRemoteErrors >= WAVE_REMOTE_FALLBACK_THRESHOLD

internal fun shouldStopWaveAfterPlaybackFailures(consecutivePlaybackFailures: Int): Boolean =
    consecutivePlaybackFailures >= WAVE_MAX_CONSECUTIVE_PLAYBACK_FAILURES

internal class WaveAudio(
    @Volatile var route: WavePlaybackRoute?,
    val failedSource: String? = null,
)
internal data class WaveCache(val key: String)

internal fun MediaItem.markWave(recordingId: Long, artist: String, trace: String, audio: WavePlaybackRoute?,
    groups: Set<String> = emptySet(), occurrence: String? = null, category: WaveCategory? = null): MediaItem {
    val metadata = mediaMetadata.buildUpon().setExtras(Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply {
        putLong(WAVE_RECORDING, recordingId)
        putString(WAVE_CATEGORY, category?.name)
        putString(WAVE_ARTIST, artist)
        if (groups.isNotEmpty()) putStringArray(WAVE_GROUPS, groups.toTypedArray())
        putString(WAVE_TRACE, trace)
        putString(WAVE_OCCURRENCE, occurrence ?: UUID.randomUUID().toString())
    }).build()
    val builder = buildUpon().setMediaMetadata(metadata)
    if (audio?.cacheKey != null) {
        builder.setUri("$WAVE_CACHE_SCHEME://track/${encodePathSegment(mediaId)}").setTag(WaveCache(audio.cacheKey))
    } else if (localConfiguration?.uri?.scheme == "nedotify") builder.setTag(WaveAudio(audio))
    return builder.build()
}

internal fun MediaItem.waveRecording() = mediaMetadata.extras?.getLong(WAVE_RECORDING)?.takeIf { it > 0 }
internal fun MediaItem.waveCategory() = mediaMetadata.extras?.getString(WAVE_CATEGORY)?.let { name ->
    WaveCategory.entries.firstOrNull { it.name == name }
}
internal fun MediaItem.waveArtist() = mediaMetadata.extras?.getString(WAVE_ARTIST).orEmpty()
internal fun MediaItem.waveGroups() = mediaMetadata.extras?.getStringArray(WAVE_GROUPS)?.toSet().orEmpty()
internal fun MediaItem.waveOccurrence() = mediaMetadata.extras?.getString(WAVE_OCCURRENCE)

internal fun WaveCandidate.waveTrace(settings: WaveSettings = WaveSettings()): String {
    val audio = when (route?.source) {
        "cache" -> "кеш аудио"
        "local" -> "локальный файл"
        "offline" -> "скачанный файл"
        "youtube" -> "YouTube"
        "soundcloud" -> "SoundCloud"
        else -> route?.source.orEmpty()
    }
    val why = requireNotNull(explanation)
    fun number(value: Double) = String.format(Locale.ROOT, "%.2f", value)
    val familiarity = if (familiar) "Знакомый трек" else "Новый трек"
    val modeLabel = when (settings.mode) {
        WaveMode.FOR_YOU -> null
        WaveMode.MOOD -> "Настроение «${settings.mood.title}»"
        else -> "Режим «${settings.mode.title}»"
    }
    val meta = WaveMetadataCache.getTrack(track.id)
    val bpmNote = meta?.bpm?.takeIf { it in 30.0..260.0 }?.let { "${it.roundToInt()} BPM" }
    val reason = listOfNotNull(
        if (why.reserve) "Резерв" else category.label,
        modeLabel,
        bpmNote.takeIf { settings.mode in setOf(WaveMode.ENERGY, WaveMode.CALM, WaveMode.MOOD) },
        anchor?.let { "Ориентир — $it" },
        returnReason.takeIf { familiar },
        if (why.reserve) (why.fallbackReason ?: "Не хватило доступных записей с нужными интервалами")
        else why.fallback?.let { "Нет подходящего варианта в категории «${it.label}»" },
        if (anchor == null && !familiar && taste == 0.0) "Нет подтверждённой связи с вашими предпочтениями" else null,
        if (why.exposurePenalty > 0) "Недавний показ −${number(why.exposurePenalty)}" else null,
    ).joinToString(" · ")
    val extras = buildString {
        if (why.genreBonus != 0.0) {
            append(" · жанр ${if (why.genreBonus > 0) "+" else "−"}${number(abs(why.genreBonus))}")
        }
        if (why.transitionPenalty > 0.0) {
            append(" · переход −${number(why.transitionPenalty)}")
        }
        if (why.fatiguePenalty > 0.0) {
            append(" · усталость −${number(why.fatiguePenalty)}")
        }
    }
    return "$familiarity · $reason\n$origin · звук — $audio\n" +
        "Вкус ${number(why.taste)} · сессия ${number(why.session)} · сходство ${number(why.similarity)}\n" +
        "Готовность ${number(why.readiness)} · MMR −${number(why.diversityPenalty)} · исследование ${if (why.explored) "да" else "нет"}$extras"
}

/** Last-resort recycling only applies to audio that can already open without network. */
internal fun waveEmergency(
    pool: List<WaveCandidate>, selection: WaveSelection, failed: Set<String>, config: WaveRankingConfig,
    now: Long = System.currentTimeMillis(),
): WaveCandidate? {
    val queued = selection.queued.mapTo(mutableSetOf()) { it.recordingId }
    val viable = pool.filter { it.route?.source in setOf("cache", "local", "offline") &&
        (it.route?.validUntilMs ?: 0L) > now && !ru.nedotify.app.data.DeletedTracks.isDeleted(it.track.id) &&
        selection.memory.allowed(it.recordingId, now, recycle = true) &&
        selection.feedback.none { event -> event.recordingId == it.recordingId && config.recentSkip(event, now) } &&
        it.recordingId !in selection.blocked && it.recordingId !in queued && it.track.id !in failed &&
        selection.artistFrequencies[it.artistKey] != ru.nedotify.app.data.ArtistTasteFrequency.NEVER }
    val recent = selection.history + selection.queued
    val performers = recent.takeLast(config.artistGap).mapTo(mutableSetOf()) { it.artistKey }
    val rested = viable.filter { selection.memory.allowed(it.recordingId, now) &&
        recent.takeLast(config.recordingWindow).none { past -> past.recordingId == it.recordingId } }
    val allowed = rested.filter { it.artistKey !in performers }.ifEmpty { rested }.ifEmpty {
        viable.filter { it.recordingId != selection.history.lastOrNull()?.recordingId }
    }
    return allowed.minWithOrNull(
        compareBy<WaveCandidate> { recent.indexOfLast { past -> past.recordingId == it.recordingId } }
            .thenBy { selection.memory.records[it.recordingId]?.heard ?: it.lastPlayed }
            .thenByDescending { candidate ->
                if (selection.settings.mode == WaveMode.FOR_YOU) 0.0 else {
                    val signal = selection.trackSignals[candidate.track.id]
                        ?: WaveTrackSignals.analyze(candidate.track, selection.playlistNamesByTrack[candidate.track.id].orEmpty())
                    WaveTrackSignals.scoreForSettings(candidate, selection.settings, signal, config)
                }
            }
            .thenBy { it.route?.source != "cache" }
            .thenBy { it.recordingId },
    )?.let {
        it.copy(explanation = WaveExplanation(
            config.tasteWeight * it.taste,
            0.0,
            0.0,
            config.readinessWeight * config.readyValue,
            0.0,
            false,
            reserve = true,
            fallbackReason = "Резервный подбор из доступного локального и кешированного аудио",
        ))
    }
}
