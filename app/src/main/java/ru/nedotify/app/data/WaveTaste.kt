package ru.nedotify.app.data

import kotlin.math.pow

internal data class WaveTaste(
    val recordings: Map<Long, Double> = emptyMap(),
    val artists: Map<String, Double> = emptyMap(),
    val anchors: List<String> = emptyList(),
    val neighbors: Map<String, Set<String>> = emptyMap(),
    val favorites: Set<String> = emptySet(),
    val reasons: Map<Long, String> = emptyMap(),
    val mutedArtists: Set<String> = emptySet(),
    val timePreferences: Map<WaveDayPart, WaveTimePreference> = emptyMap(),
    val genrePreferences: Map<String, Double> = emptyMap(),
)

internal enum class WaveDayPart { NIGHT, MORNING, DAY, EVENING }
internal data class WaveTimePreference(val artists: Set<String>, val tags: Set<String>)

/** Only provider metadata, without text cues inferred from titles or playlist names. */
internal fun Track.waveCatalogTags() = waveCatalogTags(id, artist)

internal fun waveCatalogTags(id: String, artist: String): Set<String> {
    val meta = WaveMetadataCache.getTrack(id)
    val artistTags = WaveMetadataCache.getArtistTags(artist)
    if (meta?.tags.isNullOrEmpty() && meta?.genre.isNullOrBlank() && artistTags.isEmpty()) return emptySet()
    return (meta?.tags.orEmpty() + meta?.genre.orEmpty() + artistTags)
        .map(WaveTrackSignals::normalizeTerm).filterTo(mutableSetOf(), String::isNotBlank)
}

private const val DAY_MS = 86_400_000L
private const val NEIGHBOR_DISTANCE = 5
private const val HISTORY_NEIGHBOR_MS = 30 * 60_000L
private val featuredArtist = Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s+""")
private val embeddedArtist = Regex("""\s+[-–—|]\s+""")

private data class TasteCredit(val key: String, val name: String)
private data class TasteEvidence(val points: Double, val reason: String, val softSkip: Boolean = false)
private data class TastePlay(val recording: Long, val trackId: String, val at: Long, val evidence: TasteEvidence)

private class DailyTaste {
    var positive: TasteEvidence? = null
        private set
    private var confirmedPenalty = 0.0
    private var softPenalty = 0.0
    val penalty get() = minOf(confirmedPenalty, softPenalty)

    fun add(evidence: TasteEvidence) {
        when {
            evidence.softSkip -> softPenalty = minOf(softPenalty, evidence.points)
            evidence.points < 0.0 -> confirmedPenalty = minOf(confirmedPenalty, evidence.points)
            evidence.points > 0.0 -> {
                // A later real listen to the recording (even another copy) supersedes an incomplete play.
                softPenalty = 0.0
                if (evidence.points > (positive?.points ?: 0.0)) positive = evidence
            }
        }
    }
}

internal fun waveTaste(
    library: WaveLibrary,
    chosenArtists: List<String>,
    now: Long,
    config: WaveRankingConfig,
    artistFrequencies: Map<String, ArtistTasteFrequency> = emptyMap(),
    activeSessionId: String? = null,
): WaveTaste {
    val rowsByTrack = library.rows.associateBy { it.track.id }
    val rowsByRecording = library.rows.mapNotNull { row ->
        library.links[row.track.id]?.takeUnless { it in library.blocked }?.let { it to row }
    }.groupBy({ it.first }, { it.second })
    val credits = rowsByRecording.mapNotNull { (id, rows) ->
        rows.firstNotNullOfOrNull { it.track.tasteCredit() }?.let { id to it }
    }.toMap()
    val saved = library.playlistLinks.filter(PlaylistTrack::savedByUser)
        .mapNotNullTo(hashSetOf()) { library.links[it.trackId] }

    val plays = tastePlays(library, rowsByTrack, now, config, activeSessionId)
    val daily = mutableMapOf<Pair<Long, Long>, DailyTaste>()
    for (play in plays) {
        val decay = 0.5.pow((now - play.at).toDouble() / config.tasteHalfLifeMs)
        daily.getOrPut(play.recording to (play.at / DAY_MS), ::DailyTaste)
            .add(play.evidence.copy(points = play.evidence.points * decay))
    }
    val dailyByRecording = daily.entries.groupBy({ it.key.first }, { it.value })
    val recordingPoints = mutableMapOf<Long, Double>()
    val genrePoints = mutableMapOf<String, Double>()
    val genreSupport = mutableMapOf<String, Int>()
    val muted = artistFrequencies.filterValues { it == ArtistTasteFrequency.NEVER }.keys
    val artistPoints = mutableMapOf<String, Double>()
    val names = mutableMapOf<String, String>()
    val reasons = mutableMapOf<Long, String>()
    for ((id, rows) in rowsByRecording) {
        val days = dailyByRecording[id].orEmpty()
        val positives = days.mapNotNull { it.positive }.toMutableList()
        if (rows.any { it.track.favorite }) positives += TasteEvidence(config.favoritePoints, "В избранном")
        if (id in saved || rows.any { it.playlistSaved }) positives += TasteEvidence(config.playlistPoints, "Сохранено в плейлисте")
        val points = positives.sumOf(TasteEvidence::points) + days.sumOf(DailyTaste::penalty)
        if (points > 0) {
            recordingPoints[id] = points
            reasons[id] = positives.maxBy(TasteEvidence::points).reason
        }
        val credit = credits[id] ?: continue
        if (points == 0.0) continue
        if (config.genreWeight > 0.0 && credit.key !in muted) {
            // Count each recording once per tag, even for multiple releases or repeated plays.
            val tags = rows.asSequence().map { it.track }.filterNot { DeletedTracks.isDeleted(it.id) }
                .flatMap { it.waveCatalogTags() }.toSet()
            for (tag in tags) {
                genrePoints.merge(tag, points.coerceAtMost(config.favoritePoints), Double::plus)
                if (points > 0) genreSupport.merge(tag, 1, Int::plus)
            }
        }
        artistPoints.merge(credit.key, points, Double::plus)
        names.putIfAbsent(credit.key, credit.name)
    }
    for (name in chosenArtists.map(RiffTrackIdentity::stripYoutubeTopic).distinctBy(HomeRecordingIdentity::artistKey)) {
        val key = HomeRecordingIdentity.artistKey(name)
        if (key.isBlank()) continue
        artistPoints.merge(key, config.listenPoints, Double::plus)
        names.putIfAbsent(key, name)
    }
    val adjustedArtists = buildMap {
        for ((key, points) in artistPoints) {
            if (points <= 0.0 || key in muted) continue
            val multiplier = when (artistFrequencies[key]) {
                ArtistTasteFrequency.MORE -> 1.65
                ArtistTasteFrequency.LESS -> 0.35
                ArtistTasteFrequency.NEVER -> 0.0
                else -> 1.0
            }
            val weighted = points * multiplier
            if (weighted > 0.0) put(key, weighted)
        }
    }
    val anchors = adjustedArtists.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }
        .thenBy { it.key }).take(config.anchorLimit).map { names.getValue(it.key) }
    fun normalized(points: Double) = points / (points + config.favoritePoints.coerceAtLeast(1.0))
    val timePreferences = if (config.timeOfDayWeight == 0.0) emptyMap() else plays.asSequence()
        .filter { it.evidence.points > 0 && credits[it.recording]?.key !in muted }
        .groupBy { config.dayPart(it.at) }
        .mapValues { (_, heard) ->
            WaveTimePreference(
                artists = heard.mapNotNullTo(mutableSetOf()) { credits[it.recording]?.key },
                tags = heard.distinctBy { it.trackId }.flatMapTo(mutableSetOf()) {
                    rowsByTrack[it.trackId]?.track?.waveCatalogTags().orEmpty()
                },
            )
        }
    return WaveTaste(
        recordings = recordingPoints.mapValues { normalized(it.value) },
        artists = adjustedArtists.mapValues { normalized(it.value) },
        anchors = anchors,
        neighbors = tasteNeighbors(library, plays, credits, adjustedArtists.keys),
        favorites = adjustedArtists.keys,
        reasons = reasons,
        mutedArtists = muted,
        timePreferences = timePreferences,
        genrePreferences = genrePoints.filter { (tag, points) ->
            points > 0 && (genreSupport[tag] ?: 0) >= config.genreMinimumRecordings
        }.mapValues { normalized(it.value) },
    )
}

private fun Track.tasteCredit(): TasteCredit? {
    val key = HomeRecordingIdentity.artistKey(this)
    if (key.isBlank()) return null
    val credited = RiffTrackIdentity.stripYoutubeTopic(artist).split(featuredArtist, limit = 2).first().trim()
    val name = sequenceOf(credited, title.split(embeddedArtist, limit = 2).first().trim())
        .firstOrNull { HomeRecordingIdentity.artistKey(it) == key } ?: return null
    return TasteCredit(key, name)
}

private fun tastePlays(
    library: WaveLibrary,
    rows: Map<String, DiscoveryCandidate>,
    now: Long,
    config: WaveRankingConfig,
    activeSessionId: String?,
): List<TastePlay> {
    val since = (now - config.memoryMs).coerceAtLeast(0)
    val sessionEvents = library.events.filter {
        it.sessionId != null && it.occurredAt in since..now &&
            (it.kind == WaveEventKind.FINISH.name || it.kind == WaveEventKind.EARLY_SKIP.name || it.kind == WAVE_MANUAL_NEXT)
    }.groupBy { it.sessionId }
    val firstListen = mutableMapOf<Long, Long>()
    val plays = mutableListOf<TastePlay>()
    for (session in mergeWaveProgress(library.sessions)) {
        if (session.startedAt !in since..now || session.listenedMs <= 0) continue
        val recording = library.links[session.trackId] ?: continue
        if (recording in library.blocked) continue
        val duration = rows[session.trackId]?.track?.durationMs ?: 0L
        val facts = sessionEvents[session.id].orEmpty().filter {
            it.recordingId == recording && it.occurredAt >= session.startedAt
        }
        val skip = config.earlySkip(session.listenedMs) &&
            (session.earlySkip || facts.any { it.kind == WaveEventKind.EARLY_SKIP.name })
        val meaningful = session.listenedMs >= meaningfulWaveMs(duration)
        val completed = session.completed || facts.any { it.kind == WaveEventKind.FINISH.name }
        val finished = (duration > 0 && session.listenedMs >= duration * config.finishRatio) ||
            (meaningful && completed)
        val replay = !skip && meaningful && session.startedAt >
            firstListen.getOrPut(recording) { session.startedAt } && session.selectedByUser
        val evidence = when {
            skip -> TasteEvidence(config.skipPoints, "")
            replay -> TasteEvidence(config.replayPoints, "Вы выбирали запись повторно")
            finished -> TasteEvidence(config.finishPoints, "Вы дослушивали запись")
            meaningful -> TasteEvidence(config.listenPoints, "Вы слушали запись")
            !completed && session.id != activeSessionId && session.listenedMs > config.maximumEarlySkipMs &&
                facts.any { it.kind == WAVE_MANUAL_NEXT && it.trackId == session.trackId } ->
                TasteEvidence(config.softSkipPoints, "", softSkip = true)
            else -> continue
        }
        plays += TastePlay(recording, session.trackId, session.startedAt, evidence)
    }
    return plays
}

private fun tasteNeighbors(
    library: WaveLibrary,
    plays: List<TastePlay>,
    credits: Map<Long, TasteCredit>,
    positiveArtists: Set<String>,
): Map<String, Set<String>> {
    val neighbors = mutableMapOf<String, MutableSet<String>>()
    fun relate(first: Long, second: Long) {
        val left = credits[first]?.key ?: return
        val right = credits[second]?.key ?: return
        if (left == right) return
        if (left in positiveArtists) neighbors.getOrPut(right) { linkedSetOf() } += left
        if (right in positiveArtists) neighbors.getOrPut(left) { linkedSetOf() } += right
    }

    val heard = plays.filter { it.evidence.points > 0 }
    for ((index, play) in heard.withIndex()) {
        for (next in index + 1 until minOf(index + NEIGHBOR_DISTANCE + 1, heard.size)) {
            val neighbor = heard[next]
            if (neighbor.at - play.at > HISTORY_NEIGHBOR_MS) break
            relate(play.recording, neighbor.recording)
        }
    }
    for (playlist in library.playlistLinks.groupBy(PlaylistTrack::playlistId).values) {
        val ordered = playlist.sortedBy(PlaylistTrack::position)
        for ((index, link) in ordered.withIndex()) {
            val id = library.links[link.trackId] ?: continue
            for (next in index + 1 until ordered.size) {
                val neighbor = ordered[next]
                if (neighbor.position - link.position > NEIGHBOR_DISTANCE) break
                library.links[neighbor.trackId]?.let { relate(id, it) }
            }
        }
    }
    return neighbors
}
