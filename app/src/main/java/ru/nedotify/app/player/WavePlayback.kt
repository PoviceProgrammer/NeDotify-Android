package ru.nedotify.app.player

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.session.SessionCommand
import ru.nedotify.app.data.WaveCandidate
import ru.nedotify.app.data.WaveExplanation
import ru.nedotify.app.data.WavePlaybackRoute
import ru.nedotify.app.data.WaveRankingConfig
import ru.nedotify.app.data.WaveSelection
import java.util.Locale
import java.util.UUID

internal const val START_WAVE_ACTION = "ru.nedotify.app.START_WAVE"
internal val START_WAVE_COMMAND get() = SessionCommand(START_WAVE_ACTION, Bundle.EMPTY)
internal const val WAVE_GENERATION = "waveStartGeneration"
internal const val WAVE_ACTIVE = "waveActive"
internal const val WAVE_TRACE = "waveTrace"
private const val WAVE_RECORDING = "waveRecording"
private const val WAVE_ARTIST = "waveArtist"
private const val WAVE_GROUPS = "waveGroups"
private const val WAVE_OCCURRENCE = "waveOccurrence"
internal const val WAVE_CACHE_SCHEME = "nedotify-wave-cache"

internal class WaveAudio(@Volatile var route: WavePlaybackRoute?)
internal data class WaveCache(val key: String)

internal fun MediaItem.markWave(recordingId: Long, artist: String, trace: String, audio: WavePlaybackRoute?,
    groups: Set<String> = emptySet()): MediaItem {
    val metadata = mediaMetadata.buildUpon().setExtras(Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply {
        putLong(WAVE_RECORDING, recordingId)
        putString(WAVE_ARTIST, artist)
        if (groups.isNotEmpty()) putStringArray(WAVE_GROUPS, groups.toTypedArray())
        putString(WAVE_TRACE, trace)
        putString(WAVE_OCCURRENCE, UUID.randomUUID().toString())
    }).build()
    val builder = buildUpon().setMediaMetadata(metadata)
    if (audio?.cacheKey != null) {
        builder.setUri("$WAVE_CACHE_SCHEME://track/${encodePathSegment(mediaId)}").setTag(WaveCache(audio.cacheKey))
    } else if (localConfiguration?.uri?.scheme == "nedotify") builder.setTag(WaveAudio(audio))
    return builder.build()
}

internal fun MediaItem.waveRecording() = mediaMetadata.extras?.getLong(WAVE_RECORDING)?.takeIf { it > 0 }
internal fun MediaItem.waveArtist() = mediaMetadata.extras?.getString(WAVE_ARTIST).orEmpty()
internal fun MediaItem.waveGroups() = mediaMetadata.extras?.getStringArray(WAVE_GROUPS)?.toSet().orEmpty()
internal fun MediaItem.waveOccurrence() = mediaMetadata.extras?.getString(WAVE_OCCURRENCE)

internal fun WaveCandidate.waveTrace(): String {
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
    return "$origin · звук: $audio${if (why.reserve) " · резерв" else ""}\n" +
        "Вкус ${number(why.taste)} · сессия ${number(why.session)} · сходство ${number(why.similarity)}\n" +
        "Готовность ${number(why.readiness)} · MMR −${number(why.diversityPenalty)} · исследование ${if (why.explored) "да" else "нет"}"
}

/** Last-resort recycling only applies to audio that can already open without network. */
internal fun waveEmergency(
    pool: List<WaveCandidate>, selection: WaveSelection, failed: Set<String>, config: WaveRankingConfig,
): WaveCandidate? {
    val queued = selection.queued.mapTo(mutableSetOf()) { it.recordingId }
    val viable = pool.filter { it.route?.source in setOf("cache", "local", "offline") &&
        it.recordingId !in selection.blocked && it.recordingId !in queued && it.track.id !in failed }
    val recent = selection.history + selection.queued
    val performers = recent.takeLast(config.artistGap).mapTo(mutableSetOf()) { it.artistKey }
    val allowed = viable.filter { it.artistKey !in performers }.ifEmpty { viable }
    return allowed.minWithOrNull(compareBy<WaveCandidate> { recent.indexOfLast { past -> past.recordingId == it.recordingId } }
        .thenBy { it.lastPlayed }.thenBy { it.route?.source != "cache" }.thenBy { it.recordingId })?.let {
        it.copy(explanation = WaveExplanation(config.tasteWeight * it.taste, 0.0, 0.0,
            config.readinessWeight * config.readyValue, 0.0, false, reserve = true))
    }
}
