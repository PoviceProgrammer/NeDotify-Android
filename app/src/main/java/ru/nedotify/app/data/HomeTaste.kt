package ru.nedotify.app.data

private const val RECENT_LISTEN_WINDOW_MS = 7 * 86_400_000L

/** Keep the leading stable and recent interests, then visit other anchors across successful refreshes. */
internal fun homeAnchors(taste: List<RiffTasteSeed>, chosen: List<RiffTasteSeed>, edition: Long): List<RiffTasteSeed> {
    val leading = taste.take(2)
    val fixed = (leading + chosen).take(6)
    val remaining = taste.drop(leading.size)
    val slots = (6 - fixed.size).coerceAtMost(remaining.size)
    if (slots == 0) return fixed
    val start = ((edition % remaining.size) * slots).toInt()
    return fixed + List(slots) { remaining[(start + it) % remaining.size] }
}
private val unknownArtists = setOf("", "unknown", "unknown artist", "various artists", "неизвестный исполнитель")

private data class TasteRecording(
    val track: Track,
    val artist: String,
    val stable: Double,
    val recent: Double,
    val imported: Double,
) {
    val weight: Double get() = stable + recent + imported
    val displayArtist: String get() = RiffTrackIdentity.stripYoutubeTopic(track.artist).trim()
}

private data class TasteArtist(val recordings: List<TasteRecording>) {
    val key: String get() = recordings.first().artist
    // Count evidence from a few recordings so the size of one artist's catalogue cannot dominate.
    val stable = recordings.map { it.stable }.sortedDescending().take(3).sum()
    val recent = recordings.map { it.recent }.sortedDescending().take(3).sum()
}

internal fun homeTaste(
    candidates: List<DiscoveryCandidate>,
    now: Long,
    artistFrequencies: Map<String, ArtistTasteFrequency> = emptyMap(),
): RiffTasteProfile {
    val evidence = candidates.mapNotNull { it.tasteRecording(now, artistFrequencies) }
    // Imports are a starting point until we can anchor recommendations in user activity.
    val preferred = evidence.filter { it.stable > 0.0 || it.recent > 0.0 }.ifEmpty { evidence }
    val seen = HomeRecordingIndex()
    val artists = preferred.sortedWith(compareByDescending<TasteRecording> { it.weight }
        .thenByDescending { it.track.sourceId.isNotBlank() }
        .thenBy { it.track.id })
        .filter { seen.add(it.track) }
        .groupBy { it.artist }.values.map(::TasteArtist)

    val stable = artists.sortedWith(compareByDescending<TasteArtist> { it.stable }
        .thenByDescending { it.recordings.first().weight }
        .thenBy { it.key })
    val recent = artists.filter { it.recent > 0.0 }.sortedWith(compareByDescending<TasteArtist> { it.recent }
        .thenByDescending { it.stable }
        .thenBy { it.key })
    val ordered = linkedSetOf<TasteArtist>()
    // Reserve room for recent listening before filling the remaining places from the stable profile.
    stable.firstOrNull()?.let(ordered::add)
    recent.firstOrNull { it !in ordered }?.let(ordered::add)
    stable.firstOrNull { it !in ordered }?.let(ordered::add)
    recent.firstOrNull { it !in ordered }?.let(ordered::add)
    ordered.addAll(stable)

    val groups = ordered.take(10)
    val seeds = (0 until 4).flatMap { index ->
        groups.mapNotNull { artist -> artist.recordings.getOrNull(index)?.seed() }
    }
    return RiffTasteProfile(
        topArtists = groups.map { it.recordings.first().displayArtist },
        dominantCyrillic = seeds.count {
            RiffTrackIdentity.containsCyrillic(it.title) || RiffTrackIdentity.containsCyrillic(it.artist)
        } > seeds.size * 0.35,
        seeds = seeds,
        trackCount = artists.sumOf { it.recordings.size },
    )
}

private fun DiscoveryCandidate.tasteRecording(
    now: Long,
    artistFrequencies: Map<String, ArtistTasteFrequency> = emptyMap(),
): TasteRecording? {
    val artist = RiffTrackIdentity.normalizedPrimaryArtist(track.artist)
    if (artist in unknownArtists || track.title.isBlank()) return null
    val waveKey = HomeRecordingIdentity.artistKey(track)
    val frequencyFactor = when (artistFrequencies[waveKey]) {
        ArtistTasteFrequency.MORE -> 1.5
        ArtistTasteFrequency.LESS -> 0.4
        ArtistTasteFrequency.NEVER -> return null
        else -> 1.0
    }

    val saved = (if (track.favorite) 4.0 else 0.0) + (if (playlistSaved) 2.5 else 0.0)
    val played = if (meaningfulPlays > 0) 0.75 + 1.5 * (listeningDays - 1).coerceIn(0, 4) else 0.0
    val replayed = 1.25 * manualReplays.coerceIn(0, 2)
    val elapsed = now - lastMeaningfulPlay
    val recent = if (recentMeaningfulPlays > 0 && elapsed in 0..RECENT_LISTEN_WINDOW_MS) {
        1.0 + 1.5 * (1.0 - elapsed.toDouble() / RECENT_LISTEN_WINDOW_MS)
    } else 0.0
    val stable = saved + played + replayed
    val imported = when {
        stable > 0.0 || recent > 0.0 -> 0.0
        track.importedPlayCount > 0 -> 0.6
        playlistLinked -> 0.35
        else -> 0.0
    }
    val skipFactor = when (recentEarlySkips) {
        0 -> 1.0
        1 -> 0.95
        2 -> 0.78
        else -> 0.58
    }
    if (stable + recent + imported == 0.0) return null
    val factor = skipFactor * frequencyFactor
    return TasteRecording(track, artist, stable * factor, recent * factor, imported * factor)
}

private fun TasteRecording.seed() = RiffTasteSeed(
    trackId = track.id,
    title = track.title.trim(),
    artist = displayArtist,
    source = track.source,
    sourceId = track.sourceId,
    weight = weight,
    favorite = track.favorite,
    durationMs = track.durationMs,
)
