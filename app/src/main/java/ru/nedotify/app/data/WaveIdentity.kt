package ru.nedotify.app.data

import java.util.Locale

enum class WaveEventKind { SHOW, LISTEN, EARLY_SKIP, FINISH, LIKE, UNLIKE, DISLIKE, UNBLOCK }

internal enum class WaveLinkReason { NEW, PROVIDER_ID, MUSICBRAINZ, ISRC, METADATA }

internal data class WaveIdentity(
    val artistKey: String,
    val titleKey: String,
    val durationMs: Long,
    val mbid: String?,
    val isrc: String?,
    val reliableCredit: Boolean,
) {
    fun match(recording: WaveRecording): WaveLinkReason? {
        if (conflict(mbid, recording.mbid) || conflict(isrc, recording.isrc)) return null
        if (titleKey.isBlank() || artistKey.isBlank() ||
            artistKey != recording.artistKey || titleKey != recording.titleKey) return null
        val knownDurations = durationMs > 0 && recording.durationMs > 0
        if (knownDurations && maxOf(durationMs, recording.durationMs) - minOf(durationMs, recording.durationMs) > 3_000) {
            return null
        }
        return when {
            mbid != null && mbid == recording.mbid -> WaveLinkReason.MUSICBRAINZ
            isrc != null && isrc == recording.isrc -> WaveLinkReason.ISRC
            knownDurations && (reliableCredit || recording.reliableCredit) -> WaveLinkReason.METADATA
            else -> null
        }
    }

    private fun conflict(first: String?, second: String?) = first != null && second != null && first != second

    companion object {
        private val uuid = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val isrcPattern = Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")

        fun of(track: Track, mbid: String?, isrc: String?): WaveIdentity {
            val credit = HomeRecordingIdentity.credits(track).firstOrNull()
            return WaveIdentity(
                credit?.name?.artist.orEmpty(), credit?.name?.title.orEmpty(), track.durationMs,
                mbid?.trim()?.lowercase(Locale.ROOT)?.takeIf(uuid::matches),
                isrc?.trim()?.uppercase(Locale.ROOT)?.replace("-", "")?.takeIf(isrcPattern::matches),
                credit?.inferred == false,
            )
        }
    }
}
