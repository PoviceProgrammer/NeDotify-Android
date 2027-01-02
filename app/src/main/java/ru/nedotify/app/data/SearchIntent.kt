package ru.nedotify.app.data

/**
 * Query/result intent for search, kept pure and Android-free so it can be unit
 * tested without a device and reused by [SmartSearchRanker] without a cycle:
 * the ranker supplies already-computed metadata scores (the 0..1000 scale of
 * `SmartSearchRanker.score`), this file never calls back into the ranker.
 *
 * Ideas only, own implementation: artist cards are confirmed from the top
 * recordings credited to that artist, explicit version words are honoured,
 * and conflicting strong evidence degrades to [IntentKind.AMBIGUOUS] instead
 * of guessing categorically.
 *
 * Artist identity is name-based only: `Track` has no artistId. A catalog
 * artist is therefore "confirmed" by credit names that match under the same
 * tolerant comparison used for search text (normalized / phonetic /
 * transliteration / bounded edit). Recordings from the artist key's own
 * source corroborate more strongly than cross-source name matches, and a
 * single recording duplicated across several sources corroborates via its
 * multi-source group (approximated by normalized title+artist).
 */
internal enum class IntentKind {
    TRACK,
    ARTIST,
    ALBUM,
    PLAYLIST,
    TRACK_BY_ARTIST,
    SPECIFIC_VERSION,
    LYRIC_FRAGMENT,
    AMBIGUOUS,
}

/**
 * One already-scored hit. [sourceCount] is the number of distinct sources the
 * dedup group behind this representative was seen from (1 when unknown/raw).
 */
internal data class ScoredSearchHit(
    val hit: MusicSearchHit,
    val score: Int,
    val sourceCount: Int = 1,
)

/** A catalog artist whose name match is corroborated beyond the name alone. */
internal data class ConfirmedArtist(
    val hit: MusicSearchHit.Catalog,
    val entry: CatalogArtist,
    val score: Int,
    val distinctRecordings: Int,
    val sameSourceRecordings: Int,
    val multiSourceRecordings: Int,
    val verified: Boolean,
) {
    /** Corroboration by recordings, as opposed to the verified flag alone. */
    val recordingCorroborated: Boolean
        get() = distinctRecordings >= 2 ||
            (distinctRecordings >= 1 && (sameSourceRecordings >= 1 || multiSourceRecordings >= 1))
}

internal data class SearchIntent(
    val kind: IntentKind,
    val confidence: Double,
    /** Canonical version label ("slowed", "live", "radio edit", ...) or the matched Russian surface word. */
    val requestedVersion: String? = null,
    val signals: List<String> = emptyList(),
    /**
     * The concrete hit that satisfied the refined evidence (exact track,
     * version-carrying recording, exact album/playlist, ...), when refine()
     * found one. Callers promoting a best result must use this hit rather
     * than re-selecting the first hit of the kind in score order: the
     * evidence hit is often not the top-scored hit of its kind.
     */
    val evidenceHit: MusicSearchHit? = null,
) {
    init {
        require(confidence in 0.0..1.0) { "confidence must be in 0..1" }
    }

    val isConfident: Boolean get() = confidence >= CONFIDENT_THRESHOLD

    companion object {
        /** Calibrated threshold: at/above it a kind may categorically promote its best hit. */
        const val CONFIDENT_THRESHOLD = 0.72

        // Mirrors of the ranker score scale (SmartSearchRanker.RELEVANT / strong band),
        // kept local so this file does not depend on ranker internals.
        private const val RELEVANT_SCORE = 670
        private const val STRONG_SCORE = 900
        private const val MAX_EVIDENCE_HITS = 24
        private const val MAX_CORROBORATION_RECORDINGS = 15

        private val dashSeparator = Regex("\\s+[-–—|]\\s+")
        private val creditSeparator = Regex("(?i)\\s*(?:,|&|;|\\b(?:feat|ft)\\.?\\s+|\\s+x\\s+)\\s*")
        // Bounded profile cache: refine() runs inside rank(), and the same
        // titles/artists are compared several times per call.
        private val profileCache = object : LinkedHashMap<String, SmartSearchText.Profile>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SmartSearchText.Profile>?): Boolean =
                size > 256
        }

        private fun profileOf(value: String): SmartSearchText.Profile {
            synchronized(profileCache) { profileCache[value] }?.let { return it }
            val created = SmartSearchText.profile(value)
            return synchronized(profileCache) { profileCache.getOrPut(value) { created } }
        }

        private val playlistCues = listOf("playlist", "плейлист")
        private val albumCues = listOf("album", "альбом")
        private val lyricConnectors = setOf(
            "i", "you", "we", "youre", "your", "me", "my", "our", "the", "a", "to", "of", "in", "on",
            "when", "where", "but", "and", "under", "beneath", "above", "back", "with", "for", "from",
            "я", "ты", "мы", "тебя", "меня", "твой", "моя", "тебе", "свой", "снова", "когда",
            "где", "как", "не", "и", "но", "на", "в", "у", "под", "над", "из", "с",
        )

        /** Automatic text search needs sentence-like evidence and no strong
         *  metadata match. The explicit lyrics category is independent. */
        fun shouldSearchLyrics(query: String, strongMetadata: Boolean): Boolean {
            if (strongMetadata || detect(query).kind != IntentKind.LYRIC_FRAGMENT) return false
            val words = profileOf(query).words
            return words.size >= 5 && words.count { it in lyricConnectors } >= 2
        }

        private data class VersionRequest(val label: String, val tags: List<String>, val position: Int)

        /**
         * Query-only intent. Deliberately conservative: a bare name ("The Weeknd",
         * "Blinding Lights", a typo, a wrong-layout string) is AMBIGUOUS until
         * results corroborate one reading. Explicit signals win in order:
         * playlist/album cue, requested version, lyric fragment (>= 4 words),
         * spaced dash separator (both orders).
         */
        fun detect(query: String): SearchIntent {
            val normalized = SmartSearchText.normalize(query)
            val words = normalized.split(' ').filter(String::isNotEmpty)
            if (words.isEmpty()) {
                return SearchIntent(IntentKind.AMBIGUOUS, 0.0, signals = listOf("empty-query"))
            }
            val signals = mutableListOf<String>()
            val version = requestedVersionOf(normalized)
            if (version != null) signals += "version-tag:${version.label}"
            // A bare cue word alone ("альбом", "playlist") names no entity:
            // it is an ambiguous one-word query, not an entity intent.
            val playlistCue = words.size >= 2 && words.any { word -> playlistCues.any { word.startsWith(it) } }
            if (playlistCue) signals += "playlist-cue"
            val albumCue = words.size >= 2 && words.any { word -> albumCues.any { word.startsWith(it) } }
            if (albumCue) signals += "album-cue"
            // >= 5 words: a 4-word query is at least as likely to be
            // "artist title" ("The Weeknd Blinding Lights", resolvable from
            // results) as a lyric fragment; lyric evidence in refine() can
            // still resolve shorter fragments from actual lyric matches.
            val lyricFragment = words.size >= 5 && lyricsQueryLooksLikeFragment(query)
            if (lyricFragment) signals += "lyric-fragment"
            if (dashSeparator.containsMatchIn(query)) signals += "dash-separator"
            if (SmartSearchText.variants(query).any { it.kind == SmartSearchText.VariantKind.KEYBOARD_LAYOUT }) {
                signals += "keyboard-layout-variant"
            }

            fun restAfterVersion(): List<String> {
                if (version == null) return words
                val versionWords = version.tags.flatMap { tag ->
                    if (tag.endsWith('*')) listOf(tag.dropLast(1)) else tag.split(' ')
                }
                return words.filterNot { word ->
                    versionWords.any { it.endsWith('*') || word == it || word.startsWith(it) }
                }
            }

            return when {
                playlistCue -> SearchIntent(
                    IntentKind.PLAYLIST, 0.86, version?.label, signals,
                )
                albumCue -> SearchIntent(
                    IntentKind.ALBUM, 0.84, version?.label, signals,
                )
                version != null && restAfterVersion().isNotEmpty() -> SearchIntent(
                    IntentKind.SPECIFIC_VERSION, 0.82, version.label, signals,
                )
                // A spaced dash is a structural artist/title separator and wins
                // over the lyric-fragment heuristic, which also fires on any
                // 4+ word query ("The Weeknd - Blinding Lights" is not a lyric).
                "dash-separator" in signals -> SearchIntent(
                    IntentKind.TRACK_BY_ARTIST, 0.78, version?.label, signals,
                )
                lyricFragment -> SearchIntent(
                    IntentKind.LYRIC_FRAGMENT, 0.78, version?.label, signals,
                )
                version != null -> {
                    signals += "version-tag-only"
                    SearchIntent(IntentKind.AMBIGUOUS, 0.50, version.label, signals)
                }
                words.size == 1 -> {
                    signals += "single-word"
                    SearchIntent(IntentKind.AMBIGUOUS, 0.40, signals = signals)
                }
                else -> {
                    signals += if (words.size >= 4) "multi-word>=4" else "multi-word"
                    SearchIntent(IntentKind.AMBIGUOUS, if (words.size >= 4) 0.50 else 0.55, signals = signals)
                }
            }
        }

        /** Convenience for callers that only have hits plus a score function. */
        fun refine(query: String, hits: List<MusicSearchHit>, scorer: (MusicSearchHit) -> Int): SearchIntent =
            refine(query, hits.map { ScoredSearchHit(it, scorer(it)) })

        /**
         * Result-based refinement on the ranker score scale. Strong evidence for
         * two different entity kinds at a similar score drops the result to
         * AMBIGUOUS (confidence below [CONFIDENT_THRESHOLD]) rather than letting
         * one categorical guess win; the caller then keeps plain score order.
         */
        fun refine(
            query: String,
            scored: List<ScoredSearchHit>,
            excludedArtistKeys: Set<CatalogKey> = emptySet(),
            availableArtistKeys: Set<CatalogKey> = emptySet(),
        ): SearchIntent {
            val base = detect(query)
            val version = requestedVersionOf(SmartSearchText.normalize(query))
            if (scored.isEmpty()) return base

            val top = scored.sortedByDescending(ScoredSearchHit::score).take(MAX_EVIDENCE_HITS)
            val groups = recordingGroups(top)
            val bestRecordingScore = groups.maxOfOrNull { it.maxScore } ?: 0
            val exactTrack = groups.firstOrNull { it.exactTitle(query) }
            val trackByArtist = groups.firstOrNull { it.artistTitleMatch(query) }
            val versionTrack = if (version == null) null else groups.firstOrNull {
                it.maxScore >= RELEVANT_SCORE && CatalogVersionTags.has(it.titleNormalized, version.tags)
            }
            val lyricTrack = groups.firstOrNull { it.lyricsConfidence >= LYRIC_CONFIDENCE_MIN }
            val albums = top.filter { (it.hit as? MusicSearchHit.Catalog)?.entry is CatalogAlbum }
            val exactAlbum = albums.firstOrNull { album ->
                val entry = (album.hit as MusicSearchHit.Catalog).entry as CatalogAlbum
                album.score >= STRONG_SCORE &&
                    (namesEquivalent(entry.title, query) || combinedMatchesQuery(entry.artistLabel, entry.title, query))
            }
            val playlists = top.filterIsInstancePlaylist()
            val exactPlaylist = playlists.firstOrNull { playlist ->
                val hit = playlist.hit as MusicSearchHit.Playlist
                playlist.score >= STRONG_SCORE &&
                    (namesEquivalent(hit.title, query) || combinedMatchesQuery(hit.owner, hit.title, query))
            }
            val confirmed = confirmedArtists(scored, excludedArtistKeys, availableArtistKeys)
            val bestArtist = confirmed.firstOrNull()

            fun result(
                kind: IntentKind, confidence: Double, evidenceHit: MusicSearchHit? = null,
                vararg extra: String,
            ): SearchIntent =
                SearchIntent(
                    kind, confidence.coerceIn(0.0, 1.0), version?.label ?: base.requestedVersion,
                    (base.signals + extra.toList()).distinct(), evidenceHit,
                )

            // An album name can itself contain an album cue. A query covering
            // all three distinct metadata fields still specifies a recording.
            val completeRecording = groups.firstOrNull { group ->
                val track = group.representative.track
                val q = profileOf(query).words.toSet()
                val title = profileOf(CatalogMatcher.cleanRecordingTitle(track.title)).words.toSet()
                val artist = profileOf(track.artist).words.toSet()
                val album = profileOf(track.album).words.toSet()
                group.maxScore >= 900 && title.isNotEmpty() && artist.isNotEmpty() && album.isNotEmpty() &&
                    (title - artist - album).isNotEmpty() && (album - title - artist).isNotEmpty() &&
                    q == title + artist + album
            }
            if (completeRecording != null && version == null) {
                return result(IntentKind.TRACK_BY_ARTIST, 0.96, completeRecording.representative, "complete-recording-metadata")
            }

            // Explicit entity cues with an exact entity hit are the clearest
            // intent — unless the cue word is part of a track title that also
            // matches exactly ("Family Album"): a comparable exact track
            // degrades the cue to the album/track conflict resolution below,
            // and a far stronger track wins outright.
            if (base.kind == IntentKind.PLAYLIST && exactPlaylist != null &&
                (exactTrack == null || exactPlaylist.score > exactTrack.maxScore + 50)
            ) {
                return result(IntentKind.PLAYLIST, 0.90, exactPlaylist.hit, "exact-playlist")
            }
            if (base.kind == IntentKind.ALBUM && exactAlbum != null &&
                (exactTrack == null || exactAlbum.score > exactTrack.maxScore + 50)
            ) {
                return result(IntentKind.ALBUM, 0.90, exactAlbum.hit, "exact-album")
            }
            // A requested version the results actually carry beats plain exactness.
            if (version != null && versionTrack != null) {
                return result(
                    IntentKind.SPECIFIC_VERSION, 0.90, versionTrack.representative,
                    "version-carrying-recording",
                )
            }
            if (version != null && base.kind == IntentKind.SPECIFIC_VERSION) {
                return result(IntentKind.SPECIFIC_VERSION, base.confidence, null, "version-requested-no-carrying-hit")
            }
            if (base.kind == IntentKind.LYRIC_FRAGMENT && lyricTrack != null && exactTrack == null) {
                return result(IntentKind.LYRIC_FRAGMENT, 0.88, lyricTrack.representative, "lyrics-match-recording")
            }

            if (bestArtist != null) {
                val artistScore = bestArtist.score
                val trackScore = exactTrack?.maxScore
                if (trackScore != null) {
                    when {
                        // Recording-corroborated artist at an equal (within tolerance)
                        // score beats a homonym track title; that is the promotion rule.
                        bestArtist.recordingCorroborated && artistScore >= trackScore - 20 ->
                            return result(
                                IntentKind.ARTIST,
                                if (bestArtist.distinctRecordings >= 2) 0.94 else 0.88,
                                bestArtist.hit, "confirmed-artist",
                            )
                        // Verified flag alone against an equally exact track is a real
                        // conflict: ambiguous here, the ranker's existing verified
                        // tie-break still decides the visible order.
                        bestArtist.verified && artistScore >= trackScore ->
                            return result(IntentKind.AMBIGUOUS, 0.60, null, "verified-artist-vs-exact-track-conflict")
                        artistScore >= trackScore - 100 ->
                            return result(IntentKind.AMBIGUOUS, 0.60, null, "confirmed-artist-vs-exact-track-conflict")
                        else -> return result(
                            IntentKind.TRACK, 0.90, exactTrack.representative, "exact-track-outscores-artist",
                        )
                    }
                }
                return result(
                    IntentKind.ARTIST,
                    when {
                        bestArtist.distinctRecordings >= 2 -> 0.94
                        bestArtist.recordingCorroborated -> 0.88
                        else -> 0.90 // verified name match, no corroborating recording needed
                    },
                    bestArtist.hit, "confirmed-artist",
                )
            }

            val albumScore = exactAlbum?.score ?: 0
            if (exactAlbum != null && exactTrack != null) {
                if (kotlin.math.abs(albumScore - exactTrack.maxScore) <= 50) {
                    return result(IntentKind.AMBIGUOUS, 0.60, null, "exact-album-vs-exact-track-conflict")
                }
                if (albumScore > exactTrack.maxScore) {
                    return result(IntentKind.ALBUM, 0.90, exactAlbum.hit, "exact-album")
                }
                return result(IntentKind.TRACK, 0.92, exactTrack.representative, "exact-track-title")
            }
            if (exactAlbum != null && (bestRecordingScore < STRONG_SCORE || albumScore > bestRecordingScore)) {
                return result(IntentKind.ALBUM, 0.90, exactAlbum.hit, "exact-album")
            }
            if (exactPlaylist != null && bestRecordingScore < STRONG_SCORE) {
                return result(IntentKind.PLAYLIST, 0.88, exactPlaylist.hit, "exact-playlist")
            }
            if (trackByArtist != null) {
                return result(IntentKind.TRACK_BY_ARTIST, 0.90, trackByArtist.representative, "artist-title-match")
            }
            if (exactTrack != null) {
                return result(IntentKind.TRACK, 0.92, exactTrack.representative, "exact-track-title")
            }

            // Name match alone never reaches the confident threshold: it stays
            // visible as a low-confidence ARTIST guess and score order decides.
            // A high recording score only counts as track evidence when the
            // title itself covers the query; a score earned through the artist
            // credit (968 for an exact artist name) is artist evidence.
            // Lyric evidence resolves the intent even when the query-only
            // prior was below the lyric threshold (short fragments).
            if (lyricTrack != null) {
                return result(IntentKind.LYRIC_FRAGMENT, 0.85, lyricTrack.representative, "lyrics-match-recording")
            }
            val unconfirmedArtist = top.filterIsInstanceArtistCatalog()
                .firstOrNull { scoredHit ->
                    val artist = (scoredHit.hit as MusicSearchHit.Catalog).entry as CatalogArtist
                    artist.key !in excludedArtistKeys && scoredHit.score >= STRONG_SCORE
                }
            val titleEvidence = groups.firstOrNull {
                it.maxScore >= 820 && it.titleCoversQuery(query)
            }
            if (unconfirmedArtist != null && titleEvidence == null) {
                return result(IntentKind.ARTIST, 0.68, unconfirmedArtist.hit, "artist-name-match-unconfirmed")
            }
            if (titleEvidence != null && titleEvidence.maxScore >= STRONG_SCORE) {
                return result(IntentKind.TRACK, 0.84, titleEvidence.representative, "strong-track-match")
            }
            if (titleEvidence != null && titleEvidence.maxScore >= 850) {
                return result(IntentKind.TRACK, 0.75, titleEvidence.representative, "strong-track-match")
            }
            if (base.kind == IntentKind.TRACK_BY_ARTIST && bestRecordingScore >= 820) {
                return result(
                    IntentKind.TRACK_BY_ARTIST, 0.76, groups.firstOrNull()?.representative,
                    "dash-separator", "strong-track-match",
                )
            }
            if (base.kind == IntentKind.PLAYLIST || base.kind == IntentKind.ALBUM) {
                // Explicit cue word but no exact entity: keep the queried kind,
                // promotion (if any) can only pick the best-scoring one present.
                return base.copy(signals = (base.signals + "cue-without-exact-hit").distinct())
            }
            if (bestRecordingScore >= 820) {
                return result(IntentKind.TRACK, 0.68, null, "moderate-track-match")
            }
            return SearchIntent(
                IntentKind.AMBIGUOUS,
                minOf(0.68, (base.confidence * 0.9).coerceAtLeast(0.35)),
                version?.label ?: base.requestedVersion,
                (base.signals + "no-confident-evidence").distinct(),
            )
        }

        /**
         * Catalog artists corroborated by top recordings. Best first: recording
         * corroboration, then verified, then ranker score. Homonym artists with
         * the same title stay distinct entries; only the first is promoted.
         */
        fun confirmedArtists(
            scored: List<ScoredSearchHit>,
            excludedArtistKeys: Set<CatalogKey> = emptySet(),
            availableArtistKeys: Set<CatalogKey> = emptySet(),
        ): List<ConfirmedArtist> {
            if (scored.isEmpty()) return emptyList()
            val top = scored.sortedByDescending(ScoredSearchHit::score).take(MAX_EVIDENCE_HITS)
            val groups = recordingGroups(top).filter { it.maxScore >= RELEVANT_SCORE }
                .sortedByDescending { it.maxScore }
                .take(MAX_CORROBORATION_RECORDINGS)
            return top.mapNotNull { scoredHit ->
                val catalog = scoredHit.hit as? MusicSearchHit.Catalog ?: return@mapNotNull null
                val entry = catalog.entry as? CatalogArtist ?: return@mapNotNull null
                if (entry.key in excludedArtistKeys) return@mapNotNull null
                // The ranker score encodes the name match to the query (exact,
                // fuzzy, phonetic, keyboard-layout and transliteration paths all
                // score into this band); below it the name does not match enough
                // for either confirmation route.
                if (scoredHit.score < 820) return@mapNotNull null
                val corroborating = groups.filter { it.creditsMatch(entry.title) }
                val sameSource = corroborating.count {
                    entry.key.source.equals(it.representativeSource, ignoreCase = true) ||
                        entry.key.source.lowercase() in it.sources
                }
                val multiSource = corroborating.count { it.effectiveSourceCount >= 2 }
                val verified = entry.verified
                val confirmedByRecordings = corroborating.size >= 2 ||
                    (corroborating.isNotEmpty() && (sameSource >= 1 || multiSource >= 1 || entry.key in availableArtistKeys))
                if (!verified && !confirmedByRecordings) return@mapNotNull null
                ConfirmedArtist(
                    hit = catalog, entry = entry, score = scoredHit.score,
                    distinctRecordings = corroborating.size,
                    sameSourceRecordings = sameSource,
                    multiSourceRecordings = multiSource,
                    verified = verified,
                )
            }.sortedWith(
                // Exactness of the name match to the query first (the ranker
                // score: an exact Cyrillic spelling is 1000, a transliteration
                // of it is not), then verified catalog availability, then the
                // verified badge, then recording corroboration.
                compareByDescending<ConfirmedArtist> { it.score }
                    .thenByDescending { it.entry.key in availableArtistKeys }
                    .thenByDescending { it.verified }
                    .thenByDescending { it.recordingCorroborated }
                    .thenByDescending { it.distinctRecordings }
                    .thenBy { it.entry.key.source }
                    .thenBy { it.entry.key.id },
            )
        }

        private const val LYRIC_CONFIDENCE_MIN = 60

        private fun requestedVersionOf(normalizedQuery: String): VersionRequest? {
            if (normalizedQuery.isEmpty()) return null
            var best: VersionRequest? = null
            for (tags in CatalogVersionTags.penalizedGroups) {
                for (tag in tags) {
                    if (!CatalogVersionTags.has(normalizedQuery, listOf(tag))) continue
                    val position = if (tag.endsWith('*')) {
                        normalizedQuery.indexOf(tag.dropLast(1)).coerceAtLeast(0)
                    } else {
                        normalizedQuery.indexOf(tag).coerceAtLeast(0)
                    }
                    val label = if (tag.endsWith('*')) {
                        normalizedQuery.split(' ').firstOrNull { it.startsWith(tag.dropLast(1)) } ?: tag.dropLast(1)
                    } else {
                        tag
                    }
                    if (best == null || position < best.position) best = VersionRequest(label, tags, position)
                }
            }
            return best
        }

        private data class RecordingGroup(
            val representative: MusicSearchHit.Recording,
            val maxScore: Int,
            val sources: Set<String>,
            val effectiveSourceCount: Int,
            val lyricsConfidence: Int,
        ) {
            val titleNormalized: String get() = profileOf(representative.track.title).normalized
            val representativeSource: String get() = representative.track.source

            fun creditsMatch(artistName: String): Boolean {
                val artist = representative.track.artist
                if (namesEquivalent(artist, artistName)) return true
                return creditParts(artist).any { namesEquivalent(it, artistName) }
            }

            /** Every query word is covered by the title itself (not just the artist credit). */
            fun titleCoversQuery(query: String): Boolean {
                val queryWords = profileOf(query).words
                if (queryWords.isEmpty()) return false
                val titleWords = profileOf(representative.track.title).words
                return queryWords.all { queryWord ->
                    titleWords.any { titleWord -> wordsEquivalent(queryWord, titleWord) }
                }
            }

            fun exactTitle(query: String): Boolean {
                if (maxScore < 900) return false
                if (namesEquivalent(representative.track.title, query)) return true
                val base = representative.track.title
                    .replace(Regex("\\([^)]*\\)|\\[[^]]*]"), " ")
                return namesEquivalent(base, query)
            }

            fun artistTitleMatch(query: String): Boolean {
                if (maxScore < 900) return false
                val title = representative.track.title
                val artists = listOf(representative.track.artist) + creditParts(representative.track.artist)
                return artists.any { artist ->
                    namesEquivalent("$artist $title", query) ||
                        namesEquivalent("$title $artist", query) ||
                        combinedMatchesQuery(artist, title, query)
                }
            }
        }

        private fun recordingGroups(scored: List<ScoredSearchHit>): List<RecordingGroup> =
            scored.filter { it.hit is MusicSearchHit.Recording }
                .groupBy { scoredHit ->
                    val track = (scoredHit.hit as MusicSearchHit.Recording).track
                    profileOf(track.title).normalized + "\u0000" +
                        profileOf(track.artist).normalized
                }
                .values
                .map { group ->
                    val recordings = group.map { (it.hit as MusicSearchHit.Recording) to it }
                    val (representative, _) = recordings.maxByOrNull { it.second.score } ?: recordings.first()
                    val sources = recordings.map { it.first.track.source.lowercase() }.toSet()
                    RecordingGroup(
                        representative = representative,
                        maxScore = group.maxOf { it.score },
                        sources = sources,
                        effectiveSourceCount = maxOf(sources.size, group.maxOf { it.sourceCount }.coerceAtLeast(1)),
                        lyricsConfidence = recordings.filter { it.first.lyricsMatch }.maxOfOrNull { it.first.lyricsConfidence } ?: 0,
                    )
                }
                .sortedByDescending { it.maxScore }

        private fun creditParts(artist: String): List<String> =
            creditSeparator.split(artist).map { it.trim() }.filter(String::isNotEmpty)

        private fun List<ScoredSearchHit>.filterIsInstancePlaylist(): List<ScoredSearchHit> =
            filter { it.hit is MusicSearchHit.Playlist }

        private fun List<ScoredSearchHit>.filterIsInstanceArtistCatalog(): List<ScoredSearchHit> =
            filter { (it.hit as? MusicSearchHit.Catalog)?.entry is CatalogArtist }

        /**
         * Combined artist+title text essentially equalling the query (either
         * order, tolerant per word). Query words must all be covered, and any
         * candidate words left over must be version-tag words only — so an
         * artist-name query does not "match" every track credited to that
         * artist merely because the query words appear inside artist+title.
         */
        private fun combinedMatchesQuery(artist: String, title: String, query: String): Boolean {
            val queryWords = profileOf(query).words
            if (queryWords.isEmpty()) return false
            val candidateWords = profileOf("$artist $title").words
            if (candidateWords.isEmpty()) return false
            val covered = queryWords.all { queryWord ->
                candidateWords.any { candidateWord -> wordsEquivalent(queryWord, candidateWord) }
            }
            if (!covered) return false
            val unmatched = candidateWords.filterNot { candidateWord ->
                queryWords.any { queryWord -> wordsEquivalent(queryWord, candidateWord) }
            }
            return unmatched.all { isVersionWord(it) }
        }

        private fun isVersionWord(word: String): Boolean =
            CatalogVersionTags.penalizedGroups.any { tags ->
                tags.any { tag ->
                    if (tag.endsWith('*')) word.startsWith(tag.dropLast(1))
                    else word in tag.split(' ')
                }
            }

        private fun wordsEquivalent(first: String, second: String): Boolean {
            if (first == second) return true
            val a = profileOf(first)
            val b = profileOf(second)
            if (a.normalized == b.normalized) return true
            if (a.phonetic.intersect(b.phonetic).isNotEmpty()) return true
            return compactClose(a.compact, b.compact)
        }

        /** Tolerant name comparison: normalized, styled, phonetic (transliteration-folded), or one bounded edit. */
        private fun namesEquivalent(first: String, second: String): Boolean {
            if (first.isBlank() || second.isBlank()) return false
            val a = profileOf(first)
            val b = profileOf(second)
            if (a.normalized == b.normalized) return true
            if (a.compact.length >= 3 && a.compact == b.compact) return true
            if (a.styled.length >= 4 && a.styled == b.styled) return true
            if (a.phonetic.intersect(b.phonetic).isNotEmpty()) return true
            return compactClose(a.compact, b.compact)
        }

        private fun compactClose(first: String, second: String): Boolean {
            val minLength = minOf(first.length, second.length)
            if (minLength < 5 || kotlin.math.abs(first.length - second.length) > 1) return false
            return boundedDamerauDistance(first, second, 1) <= 1
        }
    }
}
