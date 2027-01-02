package ru.nedotify.app.data

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Metadata evidence is independent of playback resolution and provider result order. */
internal class SmartSearchRanker(rawQuery: String) {
    private val rawQueryText = rawQuery
    private val query = profile(rawQuery)
    private val rawQueryCompat = compatibleText(rawQuery)
    private val variants by lazy {
        SmartSearchText.variants(rawQuery).map { Variant(profile(it.text), it.confidence, it.kind) }
    }
    private val matches = SearchRankingCache<Metadata, Match>(384)

    fun score(title: String, artist: String = "", album: String = ""): Int = match(Metadata(title, artist, album)).score

    fun score(hit: MusicSearchHit): Int {
        val metadata = match(hit.metadata()).score
        val lyrics = (hit as? MusicSearchHit.Recording)?.takeIf { it.lyricsMatch } ?: return metadata
        return maxOf(metadata, 860 + lyrics.lyricsConfidence.coerceIn(0, 100) * 60 / 100)
    }

    fun isRelevant(hit: MusicSearchHit): Boolean = score(hit) >= RELEVANT

    fun hasExactMatch(hits: List<MusicSearchHit>): Boolean =
        hits.any { it.canConfirmMetadata() && match(it.metadata()).exact }

    fun hasStrongMatch(hits: List<MusicSearchHit>): Boolean = hits.any { hit ->
        hit.canConfirmMetadata() && match(hit.metadata()).let { it.exact || it.score >= STRONG }
    }

    fun suggestedQuery(hits: List<MusicSearchHit>): String? {
        if (hasExactMatch(hits)) return null
        val corrections = hits.asSequence().filter { it.canConfirmMetadata() }
            .map { match(it.metadata()) }.filter { it.suggestion != null }
            .sortedByDescending { it.score }
            .distinctBy { profile(checkNotNull(it.suggestion)).normalized }
            .take(2).toList()
        val best = corrections.firstOrNull()?.takeIf { it.score >= CORRECTION } ?: return null
        if (corrections.getOrNull(1)?.let { best.score - it.score < 30 } == true) return null
        return best.suggestion
    }

    /**
     * Refined intent for [hits] on the ranker score scale. For UI/controller
     * use later: [rank] already applies confident promotions internally, this
     * exposes the decision itself without re-running provider searches.
     */
    fun intent(
        hits: List<MusicSearchHit>,
        artistVerdicts: Map<CatalogKey, ArtistCatalogVerdict> = emptyMap(),
    ): SearchIntent {
        val excluded = artistVerdicts.filterValues { it.excludesBestResult }.keys
        val available = artistVerdicts.filterValues { it == ArtistCatalogVerdict.AVAILABLE }.keys
        val scored = dedupedHits(hits).map { ScoredSearchHit(it.hit, it.metadataScore, it.sourceCount) }
        return SearchIntent.refine(rawQueryText, scored, excluded, available)
    }

    /** Best single result for [hits] under [rank] (intent promotion included), if any. */
    fun bestResult(
        hits: List<MusicSearchHit>,
        artistVerdicts: Map<CatalogKey, ArtistCatalogVerdict> = emptyMap(),
    ): MusicSearchHit? {
        val excluded = artistVerdicts.filterValues { it.excludesBestResult }.keys
        return rank(hits, lyricsOnly = false, artistVerdicts = artistVerdicts).firstOrNull()?.takeUnless { hit ->
            val artist = (hit as? MusicSearchHit.Catalog)?.entry as? CatalogArtist
            artist != null && artist.key in excluded
        }
    }

    fun rank(
        hits: List<MusicSearchHit>,
        lyricsOnly: Boolean = false,
        artistVerdicts: Map<CatalogKey, ArtistCatalogVerdict> = emptyMap(),
    ): List<MusicSearchHit> {
        val excludedArtistKeys = artistVerdicts.filterValues { it.excludesBestResult }.keys
        val availableArtistKeys = artistVerdicts.filterValues { it == ArtistCatalogVerdict.AVAILABLE }.keys
        val sorted = dedupedHits(hits).map { deduped ->
            val hit = deduped.hit
            val metadata = hit.metadata()
            val hitScore = if (lyricsOnly) (hit as? MusicSearchHit.Recording)?.lyricsConfidence ?: 0
                else deduped.metadataScore
            val artistEntry = (hit as? MusicSearchHit.Catalog)?.entry as? CatalogArtist
            val artistVerdict = artistEntry?.let { artistVerdicts[it.key] }
            val excludedArtist = !lyricsOnly && artistVerdict?.excludesBestResult == true
            val verifiedExactArtist = !lyricsOnly && !excludedArtist && artistEntry?.verified == true && hitScore == 1000
            val baseEffective = if (lyricsOnly) hitScore else corroborationAdjusted(hitScore, deduped.sourceCount)
            val effectiveScore = if (excludedArtist) (baseEffective - EXCLUDED_ARTIST_PENALTY).coerceAtLeast(0) else baseEffective
            Ranked(
                hit = hit,
                score = hitScore,
                effectiveScore = effectiveScore,
                sourceCount = deduped.sourceCount,
                verifiedExactArtist = verifiedExactArtist,
                reliability = reliability(hit, artistVerdict),
                popularity = (hit as? MusicSearchHit.Recording)?.let { maxOf(it.popularity, it.track.importedPlayCount) } ?: 0,
                sourceOrder = when (hit.source()) {
                    "local" -> 0
                    "soundcloud" -> 1
                    else -> 2
                },
                titleLength = profile(metadata.title).normalized.length,
            )
        }.sortedWith(compareBy<Ranked> { (it.hit as? MusicSearchHit.Recording)?.externalOnly == true }
            .thenByDescending { it.effectiveScore }
            .thenByDescending { it.verifiedExactArtist }
            .thenByDescending { it.reliability }
            .thenByDescending { it.popularity }
            .thenBy { it.sourceOrder }
            .thenBy { if (it.hit.section == SearchSection.TRACKS) 0 else 1 }
            .thenBy { it.hit.section.ordinal }
            .thenBy { if (it.score >= 815 && it.score < STRONG) it.titleLength else 0 }
            .thenBy { it.hit.stableIdentity() })
            .toMutableList()

        if (!lyricsOnly && sorted.isNotEmpty()) promoteByIntent(sorted, excludedArtistKeys, availableArtistKeys)
        return sorted.map(Ranked::hit)
    }

    /**
     * Bounded multi-source corroboration: the same recording seen from several
     * sources is slightly more trustworthy, on a tie-break scale only. It is
     * never applied at/above [STRONG] and never lifts a sub-strong score to
     * [STRONG], so it cannot overtake an exact (1000) or strong (>=900) match.
     * Popularity likewise stays a pure tie-break below metadata score.
     */
    private fun corroborationAdjusted(score: Int, sourceCount: Int): Int {
        if (score >= STRONG || sourceCount < 2) return score
        val bonus = ((sourceCount - 1) * MULTI_SOURCE_BONUS_PER_SOURCE)
            .coerceAtMost(MULTI_SOURCE_MAX_BONUS)
        return minOf(score + bonus, STRONG - 1)
    }

    /**
     * Moves the intent's best hit to the front; everything else keeps score
     * order. AMBIGUOUS and below-threshold intents change nothing. Artist
     * promotion requires a confirmed artist (see SearchIntent): a name match
     * alone, or an exact-title recording plus an unconfirmed same-name artist,
     * leaves the track first.
     */
    private fun promoteByIntent(
        sorted: MutableList<Ranked>,
        excludedArtistKeys: Set<CatalogKey> = emptySet(),
        availableArtistKeys: Set<CatalogKey> = emptySet(),
    ) {
        val scored = sorted.map { ScoredSearchHit(it.hit, it.score, it.sourceCount) }
        val refined = SearchIntent.refine(rawQueryText, scored, excludedArtistKeys, availableArtistKeys)
        if (!refined.isConfident) return
        val targetHit: MusicSearchHit? = when (refined.kind) {
            // Promotion must never overtake a higher-scoring valid artist hit: a
            // verified transliteration (937) cannot be promoted above an
            // exact-spelling artist (1000) that merely lacks corroboration —
            // unless that exact-spelling artist was confirmed empty/invalid.
            IntentKind.ARTIST -> SearchIntent.confirmedArtists(scored, excludedArtistKeys, availableArtistKeys)
                .firstOrNull()
                ?.takeIf { confirmed ->
                    val bestArtistScore = sorted.filter {
                        val artist = (it.hit as? MusicSearchHit.Catalog)?.entry as? CatalogArtist
                        artist != null && artist.key !in excludedArtistKeys
                    }.maxOfOrNull { it.score } ?: 0
                    confirmed.score >= bestArtistScore
                }?.hit
            // Non-artist kinds promote the concrete evidence hit refine()
            // found (exact track / version-carrying cut / lyric match), not
            // merely the first hit of the kind in score order — the evidence
            // hit is often not that hit (e.g. a 968 artist-credit recording
            // above a 920 phonetic exact title). Kind-based selection is
            // only the fallback when refine() attached no evidence.
            IntentKind.ALBUM -> refined.evidenceHit ?: sorted.firstOrNull {
                (it.hit as? MusicSearchHit.Catalog)?.entry is CatalogAlbum
            }?.hit
            IntentKind.PLAYLIST -> refined.evidenceHit
                ?: sorted.firstOrNull { it.hit is MusicSearchHit.Playlist }?.hit
            // No recording carries the requested edition: do not promote a
            // plain recording over other kinds on the version prior alone.
            IntentKind.SPECIFIC_VERSION -> refined.evidenceHit ?: versionCarryingHit(sorted)
            IntentKind.TRACK, IntentKind.TRACK_BY_ARTIST, IntentKind.LYRIC_FRAGMENT ->
                refined.evidenceHit ?: firstRecordingHit(sorted)
            IntentKind.AMBIGUOUS -> null
        } ?: return
        val index = sorted.indexOfFirst { it.hit == targetHit }
        if (index > 0) sorted.add(0, sorted.removeAt(index))
    }

    private fun firstRecordingHit(sorted: List<Ranked>): MusicSearchHit? =
        sorted.firstOrNull { it.hit is MusicSearchHit.Recording }?.hit

    private fun versionCarryingHit(sorted: List<Ranked>): MusicSearchHit? {
        val requested = CatalogVersionTags.penalizedGroups.filter { CatalogVersionTags.has(query.normalized, it) }
        if (requested.isEmpty()) return null
        return sorted.firstOrNull { ranked ->
            val recording = ranked.hit as? MusicSearchHit.Recording ?: return@firstOrNull false
            val title = profile(recording.track.title).normalized
            requested.any { CatalogVersionTags.has(title, it) }
        }?.hit
    }

    private fun match(metadata: Metadata): Match = matches.getOrPut(metadata) { evaluate(metadata) }

    private fun evaluate(metadata: Metadata): Match {
        val term = query.normalized
        if (term.isEmpty()) {
            if (rawQueryCompat.isEmpty()) return Match.NONE
            val rawTitle = compatibleText(metadata.title)
            val rawArtist = compatibleText(metadata.artist)
            val rawAlbum = compatibleText(metadata.album)
            if (rawTitle.isEmpty() && rawArtist.isEmpty() && rawAlbum.isEmpty()) return Match.NONE
            return when {
                rawTitle == rawQueryCompat -> Match(1000, exact = true)
                rawQueryCompat in rawTitle -> Match(840)
                rawQueryCompat in rawArtist || rawQueryCompat in rawAlbum -> Match(760)
                else -> Match.NONE
            }
        }
        val title = profile(metadata.title)
        val artist = profile(metadata.artist)
        val album = profile(metadata.album)
        if (title.normalized == term) return Match(1000, exact = true)

        val cleanArtist = CatalogMatcher.cleanArtistCredit(metadata.artist)
        val credits = if (artist.words.size > 1) {
            (listOf(metadata.artist, cleanArtist) + creditSeparator.split(cleanArtist)).filter(String::isNotBlank).distinct().take(5)
        } else listOfNotNull(metadata.artist.takeIf(String::isNotBlank))

        if (term.length < 3) {
            // Short normalized queries keep only the exact paths (title 1000 above,
            // artist 968, album 964); prefix/phrase/fuzzy matches are noise at this
            // length. Punctuation-only queries never reach here (empty term above).
            var exact = Match.NONE
            for (credit in credits) {
                if (profile(credit).normalized == term) exact = exact.prefer(Match(968, exact = true))
            }
            if (album.normalized.isNotEmpty() && album.normalized != title.normalized && album.normalized == term) {
                exact = exact.prefer(Match(964, exact = true))
            }
            return exact
        }

        // Build artist+title labels for all multi-word queries using both raw and cleaned base titles (AUD-018).
        val baseTitle = cleanedBaseTitle(cleanTitleForDedup(metadata.title, cleanArtist))
        val titleVariants = buildList {
            if (metadata.title.isNotBlank()) add(metadata.title to 0)
            if (baseTitle.isNotBlank() && baseTitle != metadata.title) add(baseTitle to 4)
        }
        val labels = if (query.words.size >= 2 || term.length >= title.normalized.length + 3) {
            credits.flatMap { credit ->
                titleVariants.flatMap { (candidateTitle, penalty) ->
                    listOf(
                        "$credit $candidateTitle" to penalty,
                        "$candidateTitle $credit" to penalty,
                    )
                }
            }
        } else emptyList()
        for ((label, penalty) in labels) {
            if (profile(label).normalized == term) {
                return if (penalty == 0) Match(990, exact = true) else Match(990 - penalty, exact = false)
            }
        }

        // A release qualifier can disambiguate a recording. Require distinct
        // title, artist and album evidence and exact multiset coverage before
        // assigning the high score. An artist+album query alone remains an
        // album query even if the release contains many tracks.
        if (query.words.size >= 3 && album.words.isNotEmpty()) {
            val recordingTitle = profile(CatalogMatcher.cleanRecordingTitle(metadata.title))
            for (credit in credits) {
                val artistWords = profile(credit).words
                val fields = recordingTitle.words + artistWords + album.words
                if (recordingTitle.words.isNotEmpty() && artistWords.isNotEmpty() &&
                    recordingTitle.normalized != album.normalized &&
                    recordingTitle.words.any { it !in artistWords && it !in album.words } &&
                    fields.size == query.words.size && fields.sorted() == query.words.sorted()) {
                    return Match(992, exact = true)
                }
            }
        }

        // Word order may change when a user types copied metadata. Exact
        // multiset equality cannot manufacture a match from repeated words.
        if (query.words.size >= 3) {
            for ((label, penalty) in labels) {
                if (profile(label).words.sorted() == query.words.sorted()) {
                    return Match(986 - penalty, exact = penalty == 0)
                }
            }
        }

        var best = evaluateLabel(title, metadata.title)
        if (baseTitle.isNotBlank() && baseTitle != metadata.title) {
            best = best.prefer(evaluateLabel(profile(baseTitle), baseTitle).penalize(4))
        }
        for ((label, penalty) in labels) {
            best = best.prefer(evaluateLabel(profile(label), label).penalize(4 + penalty))
        }
        for (credit in credits) {
            val author = profile(credit)
            if (author.normalized == term) best = best.prefer(Match(968, exact = true))
            else best = best.prefer(evaluateLabel(author, credit).penalize(24))
        }
        if (album.normalized.isNotEmpty() && album.normalized != title.normalized) {
            val release = if (album.normalized == term) Match(964, exact = true)
            else evaluateLabel(album, metadata.album).penalize(45)
            best = best.prefer(release)
        }

        val words = query.words
        if (words.size >= 2 && best.score < 820) {
            val available = title.words + artist.words + album.words
            var exactMatched = true
            var matchedAll = true
            var titleOverlap = 0
            var exactWords = 0
            var titleExactWords = 0
            for (qWord in words) {
                var wordBest = 0
                for (cWord in available) {
                    val quality = matchWord(qWord, cWord)
                    if (quality > wordBest) wordBest = quality
                    if (wordBest == 2) break
                }
                if (wordBest == 0) matchedAll = false
                if (wordBest == 1) exactMatched = false
                if (wordBest == 2) {
                    exactWords++
                    if (title.words.any { it == qWord }) titleExactWords++
                }
                if (title.words.any { matchWord(qWord, it) > 0 }) titleOverlap++
            }
            if (matchedAll && words.size <= available.size && titleOverlap > 0) {
                val penalty = if (exactMatched) 0 else 14
                best = best.prefer(Match(760 + 48 * titleOverlap / words.size - penalty))
            } else if (!matchedAll && exactWords >= 3 && exactWords * 2 >= words.size && titleExactWords > 0) {
                // Partial exact coverage: a long natural or lyric-style query
                // whose filler words name no field ("we watch silver lanterns
                // under quiet bridges", "... after hours original version")
                // still identifies the recording through the exact words it
                // does carry. Exact-word evidence only (fuzzy/phonetic matches
                // do not count), at least half the query and at least one title
                // word, scored strictly below the strong band via prefer().
                best = best.prefer(Match(740 + 60 * exactWords / words.size + 20 * titleExactWords / words.size))
            }
        }
        // Version handling is symmetric. An alternate edition (remix/cover/
        // slowed/sped up/radio edit/extended/...) must not outrank the original
        // when the query does not ask for it (per-tag: a tag in the query
        // disables the penalty for that tag only). Conversely, when the query
        // does ask for an edition, candidates carrying that tag get a bounded
        // boost and plain originals (or wrong editions) take the same penalty,
        // so "Blinding Lights slowed" ranks the slowed cut first while plain
        // "Blinding Lights" keeps the original first. Exact title/label
        // matches above already imply any tag is in the query, and
        // "remastered" stays decorative (never penalized here).
        val requestedGroups = CatalogVersionTags.penalizedGroups.filter { CatalogVersionTags.has(term, it) }
        return if (requestedGroups.isNotEmpty()) {
            val carriesRequested = requestedGroups.any { CatalogVersionTags.has(title.normalized, it) }
            val carriesOtherUnrequested = CatalogVersionTags.penalizedGroups.any { tags ->
                tags !in requestedGroups && CatalogVersionTags.has(title.normalized, tags) &&
                    !CatalogVersionTags.has(term, tags)
            }
            when {
                carriesRequested && best.score > 0 -> {
                    var adjusted = best.score + REQUESTED_VERSION_BOOST
                    if (carriesOtherUnrequested) adjusted -= VERSION_PENALTY
                    // Boosted partial matches must never manufacture an exact 1000.
                    best.copy(score = adjusted.coerceIn(0, BOOSTED_SCORE_CAP))
                }
                carriesRequested -> best
                else -> best.penalize(VERSION_PENALTY)
            }
        } else if (CatalogVersionTags.hasUnrequestedPenalized(title.normalized, term)) {
            best.penalize(VERSION_PENALTY)
        } else best
    }

    private fun matchWord(queryWord: String, candidateWord: String): Int {
        if (queryWord == candidateWord) return 2
        val maxLen = maxOf(queryWord.length, candidateWord.length)
        if (minOf(queryWord.length, candidateWord.length) >= 4 && maxLen <= 40) {
            val limit = if (maxLen <= 5) 1 else 2
            val edits = boundedDamerauDistance(queryWord, candidateWord, limit)
            if (edits <= limit && edits * 3 <= maxLen) return 1
        }
        val qPhon = profile(queryWord).phonetic
        val cPhon = profile(candidateWord).phonetic
        if (qPhon.isNotEmpty() && cPhon.isNotEmpty()) {
            if (qPhon.any(cPhon::contains)) return 1
            for (qp in qPhon) for (cp in cPhon) {
                val maxP = maxOf(qp.length, cp.length)
                if (minOf(qp.length, cp.length) >= 4 && maxP <= 40) {
                    val edits = boundedDamerauDistance(qp, cp, 1)
                    if (edits <= 1 && edits * 3 <= maxP) return 1
                }
            }
        }
        return 0
    }

    private fun evaluateLabel(label: SmartSearchText.Profile, display: String): Match {
        val term = query.normalized
        val name = label.normalized
        if (name.isEmpty()) return Match.NONE
        if (label.compact == query.compact && query.compact.length >= 3) return Match(960, suggestion = display)
        if (label.styled == query.styled && query.styled.length >= 4) return Match(938, suggestion = display)
        if (query.compact.length >= 4) {
            // Transliteration phonetic matches get the variant score only across
            // scripts. Within one script the calibrated phonetic block below
            // already scores them (875), and raising them here would break the
            // ambiguity margin between close corrections (e.g. Lunna/Luna/Lunda).
            val differentScript = term.any { it in 'а'..'я' } != name.any { it in 'а'..'я' }
            variants.firstOrNull { (variant, _, kind) ->
                variant.normalized == name || variant.compact == label.compact ||
                    kind == SmartSearchText.VariantKind.KEYBOARD_LAYOUT && variant.phonetic.any(label.phonetic::contains) ||
                    kind == SmartSearchText.VariantKind.TRANSLITERATION && differentScript &&
                    variant.phonetic.any(label.phonetic::contains)
            }?.let { (_, confidence) -> return Match(890 + (confidence * 55).toInt(), suggestion = display) }
        }
        if (query.compact.length >= 4 && label.phonetic.any(query.phonetic::contains)) {
            val differentScript = term.any { it in 'а'..'я' } != name.any { it in 'а'..'я' }
            return Match(if (differentScript) 920 else 875, suggestion = display)
        }
        val partial = when {
            name.startsWith("$term ") -> 868
            term.length >= 3 && name.startsWith(term) -> 833
            containsPhrase(name, term) -> 835
            term.length >= 5 && term in name -> 798
            else -> 0
        }
        if (partial >= 833) return Match(partial)

        var best = maxOf(partial, fuzzy(query.compact, label.compact))
        for (input in query.phonetic) for (candidate in label.phonetic) {
            val phonetic = fuzzy(input, candidate)
            if (phonetic > 0) best = maxOf(best, phonetic - 17)
        }
        val suggestion = display.takeIf { best >= CORRECTION }
        return Match(best, suggestion = suggestion)
    }

    private fun fuzzy(first: String, second: String): Int {
        val length = maxOf(first.length, second.length)
        if (minOf(first.length, second.length) < 4 || length > 100) return 0
        val limit = when {
            length <= 5 -> 1
            length <= 11 -> 2
            else -> 3
        }
        val edits = boundedDamerauDistance(first, second, limit)
        if (edits > limit || edits * 3 > length) return 0
        return 905 - edits * 27 - edits * 115 / length
    }

    private fun containsPhrase(text: String, phrase: String): Boolean {
        var start = text.indexOf(phrase)
        while (start >= 0) {
            val end = start + phrase.length
            if ((start == 0 || text[start - 1] == ' ') && (end == text.length || text[end] == ' ')) return true
            start = text.indexOf(phrase, start + 1)
        }
        return false
    }

    private data class Match(val score: Int, val exact: Boolean = false, val suggestion: String? = null) {
        fun prefer(other: Match): Match = if (other.score > score) other.copy(exact = exact || other.exact)
            else if (other.exact && !exact) copy(exact = true) else this
        fun penalize(points: Int) = copy(score = (score - points).coerceAtLeast(0))

        companion object { val NONE = Match(0) }
    }

    private data class Metadata(val title: String, val artist: String, val album: String)
    private data class Variant(
        val profile: SmartSearchText.Profile,
        val confidence: Double,
        val kind: SmartSearchText.VariantKind,
    )
    private data class Ranked(
        val hit: MusicSearchHit, val score: Int, val effectiveScore: Int, val sourceCount: Int,
        val verifiedExactArtist: Boolean, val reliability: Int,
        val popularity: Int, val sourceOrder: Int, val titleLength: Int,
    )
    private data class DedupedHit(val hit: MusicSearchHit, val sourceCount: Int, val metadataScore: Int)

    private fun MusicSearchHit.metadata(): Metadata = when (this) {
        is MusicSearchHit.Recording -> Metadata(track.title, track.artist, track.album)
        is MusicSearchHit.Catalog -> Metadata(entry.title, (entry as? CatalogAlbum)?.artistLabel.orEmpty(), "")
        is MusicSearchHit.Playlist -> Metadata(title, owner, "")
    }

    private fun MusicSearchHit.source(): String = when (this) {
        is MusicSearchHit.Recording -> track.source
        is MusicSearchHit.Catalog -> entry.key.source
        is MusicSearchHit.Playlist -> source
    }

    private fun MusicSearchHit.canConfirmMetadata(): Boolean =
        this !is MusicSearchHit.Recording || !externalOnly && cataloguePlayable != false &&
            availability !in setOf(SearchAvailability.UNAVAILABLE, SearchAvailability.EXTERNAL_ONLY)

    private fun MusicSearchHit.stableIdentity(): String = when (this) {
        is MusicSearchHit.Recording -> "track:${track.id}"
        is MusicSearchHit.Catalog -> "${section.name}:${entry.key}"
        is MusicSearchHit.Playlist -> "playlist:$source:$smart:$id"
    }

    /** Group members remain available to playback resolution even when only
     *  one representative is displayed. Input order is not an identity rule. */
    fun recordingGroups(hits: List<MusicSearchHit>): List<SearchRecordingGroup> =
        hitGroups(hits).mapNotNull { group ->
            val members = group.filterIsInstance<MusicSearchHit.Recording>()
            if (members.isEmpty()) null else SearchRecordingGroup(preferAvailable(members) as MusicSearchHit.Recording, members)
        }

    /**
     * Dedup groups with their representative and distinct-source count. The
     * count feeds only the bounded corroboration bonus and artist
     * confirmation in [SearchIntent]; dedup behaviour itself is unchanged.
     */
    private fun dedupedHits(hits: List<MusicSearchHit>): List<DedupedHit> =
        hitGroups(hits).map { group ->
            if (group.size == 1) return@map DedupedHit(group.single(), 1, score(group.single()))
            val representative = preferAvailable(group)
            DedupedHit(
                hit = representative,
                sourceCount = group.map {
                    val recording = it as? MusicSearchHit.Recording
                    DownloadAndPlaybackPolicy.canonicalSource(it.source(), recording?.track?.sourceId.orEmpty())
                }.distinct().size.coerceAtLeast(1),
                metadataScore = maxOf(score(representative), group.maxOf { score(it) }),
            )
        }

    private fun hitGroups(hits: List<MusicSearchHit>): List<List<MusicSearchHit>> {
        val bySource = hits.groupBy { hit ->
            val id = when (hit) {
                is MusicSearchHit.Catalog -> hit.entry.key.toString()
                is MusicSearchHit.Playlist -> "${hit.source}:${hit.smart}:${hit.id}"
                is MusicSearchHit.Recording -> hit.track.let { track ->
                    if (track.sourceId.isBlank() || track.source == "local") track.id else "${track.source}:${track.sourceId}"
                }
            }
            hit.section to id
        }.values.map { sameIdentity ->
            if (sameIdentity.size == 1) return@map sameIdentity.single()
            val authoritative = sameIdentity.filter {
                it is MusicSearchHit.Recording && it.availability != null
            }
            preferAvailable(sameIdentity, authoritative.ifEmpty { sameIdentity })
        }.filterNot { it is MusicSearchHit.Recording && it.availability == SearchAvailability.UNAVAILABLE }
        val groups = mutableListOf<List<MusicSearchHit>>()
        val recordings = mutableMapOf<Pair<String, String>, MutableList<MutableList<MusicSearchHit.Recording>>>()
        // Establish audio editions before assigning provisional catalogue listings to them.
        for (hit in bySource.sortedWith(compareBy<MusicSearchHit> {
            it is MusicSearchHit.Recording && it.isProvisionalListing()
        }.thenBy { it.stableIdentity() })) {
            if (hit !is MusicSearchHit.Recording) {
                groups.add(listOf(hit))
                continue
            }
            val track = hit.track
            val cleanArtist = if (track.source == "youtube") CatalogMatcher.cleanArtistCredit(track.artist) else track.artist
            val cleanTitle = CatalogMatcher.cleanRecordingTitle(cleanTitleForDedup(track.title, cleanArtist))
            val title = profile(cleanTitle).normalized
            val artist = profile(cleanArtist).normalized
            if (title.isBlank() || artist in unknownArtists) {
                groups.add(mutableListOf(hit))
                continue
            }
            val sameMetadata = recordings.getOrPut(title to artist) { mutableListOf() }
            val duplicate = if (hit.isProvisionalListing() && track.durationMs > 0) {
                val audioMatch = sameMetadata.singleOrNull { group ->
                    val anchors = group.filterNot { it.isProvisionalListing() }
                    anchors.isNotEmpty() && anchors.all { !it.temporaryUnverified && it.canConfirmMetadata() && it.track.durationMs > 0 &&
                        catalogueAudioSources(it.track.source).isEmpty() && sameRecording(hit, it) }
                }
                val compatibleAudio = sameMetadata.filter { group ->
                    group.any { catalogueAudioSources(it.track.source).isEmpty() } &&
                        group.all { sameRecording(hit, it) }
                }
                audioMatch ?: compatibleAudio.singleOrNull() ?: sameMetadata.firstOrNull { group ->
                    compatibleAudio.isEmpty() &&
                    group.all { (it.temporaryUnverified || catalogueAudioSources(it.track.source).isNotEmpty()) &&
                        sameRecording(hit, it) }
                }
            } else sameMetadata.firstOrNull { group -> group.all { sameRecording(hit, it) } }
            if (duplicate == null) {
                val group = mutableListOf(hit)
                sameMetadata.add(group)
                groups.add(group)
            } else duplicate.add(hit)
        }
        return groups
    }

    private fun MusicSearchHit.Recording.isProvisionalListing() =
        cataloguePlayable != true && availability !in setOf(SearchAvailability.LOCAL_VERIFIED, SearchAvailability.STREAM_VERIFIED) &&
            catalogueAudioSources(track.source).isNotEmpty()

    private fun sameRecording(first: MusicSearchHit.Recording, second: MusicSearchHit.Recording): Boolean {
        if (first.recordingIds.conflicts(second.recordingIds)) return false
        val track = first.track
        val candidate = second.track
        if (track.durationMs > 0 && candidate.durationMs > 0 && abs(candidate.durationMs - track.durationMs) > 2_000) {
            return false
        }
        val trackIsLocal = track.source == "local" || track.localUri.isNotBlank()
        val candidateIsLocal = candidate.source == "local" || candidate.localUri.isNotBlank()
        if (trackIsLocal && candidateIsLocal) return false
        val sameAlbum = track.album.isBlank() || candidate.album.isBlank() ||
            profile(track.album).normalized == profile(candidate.album).normalized
        if (!sameAlbum) return false
        if ((track.durationMs <= 0 || candidate.durationMs <= 0) && trackIsLocal != candidateIsLocal &&
            track.source == candidate.source) {
            return false
        }
        return true
    }

    private fun preferAvailable(hits: List<MusicSearchHit>, candidates: List<MusicSearchHit> = hits): MusicSearchHit {
        if (hits.size == 1) return hits.single()
        val preferred = candidates.maxWithOrNull(compareBy<MusicSearchHit>(::reliability).thenBy { hit ->
            hit is MusicSearchHit.Recording && catalogueAudioSources(hit.track.source).isEmpty()
        }.thenBy { score(it) }.thenBy { hit ->
            hit is MusicSearchHit.Recording && hit.track.id == "${hit.track.source}:${hit.track.sourceId}"
        }.thenByDescending { it.stableIdentity() }) ?: error("Search hit group is empty")
        if (preferred !is MusicSearchHit.Recording) return preferred
        val recordings = hits.filterIsInstance<MusicSearchHit.Recording>()
        val lyrics = recordings.filter { it.lyricsMatch }.maxOfOrNull { it.lyricsConfidence }
        val popularity = recordings.maxOf { it.popularity }
        val evidence = recordings.filter { it.lyricEvidence != null }
            .maxWithOrNull(compareBy<MusicSearchHit.Recording> { it.lyricsConfidence }
                .thenByDescending { it.stableIdentity() })?.lyricEvidence
        return preferred.copy(lyricsMatch = lyrics != null, lyricsConfidence = lyrics ?: 0, popularity = popularity,
            lyricEvidence = evidence)
    }

    private fun reliability(hit: MusicSearchHit, artistVerdict: ArtistCatalogVerdict? = null): Int = when (hit) {
        is MusicSearchHit.Catalog -> when {
            hit.entry is CatalogArtist && artistVerdict?.excludesBestResult == true -> 0
            hit.entry is CatalogArtist && artistVerdict == ArtistCatalogVerdict.AVAILABLE ->
                if (hit.entry.verified) 4 else 3
            (hit.entry as? CatalogArtist)?.verified == true -> 3
            else -> 2
        }
        is MusicSearchHit.Playlist -> if (hit.url == null) 3 else 2
        is MusicSearchHit.Recording -> when {
            hit.availability == SearchAvailability.LOCAL_VERIFIED -> 6
            hit.availability == SearchAvailability.STREAM_VERIFIED -> 5
            hit.availability == SearchAvailability.UNAVAILABLE || hit.availability == SearchAvailability.EXTERNAL_ONLY -> 0
            hit.availability == SearchAvailability.TEMPORARY_FAILURE || hit.availability == SearchAvailability.UNVERIFIED -> 1
            hit.availability == SearchAvailability.CATALOG_PLAYABLE -> 4
            hit.track.localUri.isNotBlank() -> 5
            hit.externalOnly || hit.cataloguePlayable == false -> 0
            hit.temporaryUnverified -> 1
            hit.cataloguePlayable == true -> 4
            else -> 2
        }
    }

    companion object {
        const val RELEVANT = 670
        private const val EXCLUDED_ARTIST_PENALTY = 400
        private const val VERSION_PENALTY = 120
        /** Bounded boost for a candidate carrying the edition the query asked for. */
        private const val REQUESTED_VERSION_BOOST = 70
        /** A requested-version boost may approach but never reach an exact match. */
        private const val BOOSTED_SCORE_CAP = 999
        /** Multi-source corroboration: +10 per extra source, capped at +20 (tie-break scale). */
        private const val MULTI_SOURCE_BONUS_PER_SOURCE = 10
        private const val MULTI_SOURCE_MAX_BONUS = 20
        private const val STRONG = 900
        private const val CORRECTION = 825
        private val creditSeparator = Regex("(?i)\\s*(?:,|&|;|\\b(?:feat|ft)\\.?\\s+|\\s+x\\s+)\\s*")
        private val artistTitlePrefix = Regex("""\s+[-–—|]\s+|\s*:\s+""")
        private val decorativeTitleSuffix = Regex(
            "(?i)\\s*(?:[\\[(](?:(?:\\d{4}\\s+)?remaster(?:ed)?(?:\\s+\\d{4})?|official(?:\\s+(?:audio|video|music video))?|lyrics?|visuali[sz]er|ncs release|hd|hq|4k)[\\])]|[-–—]\\s*(?:\\d{4}\\s+)?remaster(?:ed)?(?:\\s+\\d{4})?)\\s*$"
        )
        private val unknownArtists = setOf("", "unknown artist", "неизвестный исполнитель", "soundcloud")
        private val profiles = SearchRankingCache<String, SmartSearchText.Profile>(768)
        private fun profile(value: String) = profiles.getOrPut(value) { SmartSearchText.profile(value) }
        private fun compatibleText(value: String): String =
            Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё', 'е').trim()

        private fun cleanedBaseTitle(raw: String): String {
            var current = CatalogMatcher.cleanRecordingTitle(raw)
            while (true) {
                val next = decorativeTitleSuffix.replace(current, "").trim()
                if (next == current) return current
                current = next
            }
        }

        private fun cleanTitleForDedup(title: String, cleanArtist: String): String {
            val trimmed = title.trim()
            val artistNorm = profile(cleanArtist).normalized
            if (artistNorm.isEmpty()) return trimmed
            val parts = artistTitlePrefix.split(trimmed, limit = 2)
            if (parts.size == 2 && parts[1].isNotBlank()) {
                val leftNorm = profile(parts[0]).normalized
                val leftCredits = (listOf(parts[0]) + creditSeparator.split(parts[0])).map { profile(it).normalized }
                if (leftNorm == artistNorm || leftCredits.any { it == artistNorm }) {
                    return parts[1].trim()
                }
            }
            return trimmed
        }
    }
}

private class SearchRankingCache<K, V : Any>(private val capacity: Int) {
    private val values = object : LinkedHashMap<K, V>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > capacity
    }

    fun getOrPut(key: K, compute: () -> V): V {
        synchronized(values) { values[key] }?.let { return it }
        val result = compute()
        return synchronized(values) { values.getOrPut(key) { result } }
    }
}
