package ru.nedotify.app.data

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Metadata evidence is independent of playback resolution and provider result order. */
internal class SmartSearchRanker(rawQuery: String) {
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

    fun rank(hits: List<MusicSearchHit>, lyricsOnly: Boolean = false): List<MusicSearchHit> =
        uniqueHits(hits).map { hit ->
            val metadata = hit.metadata()
            val hitScore = if (lyricsOnly) (hit as? MusicSearchHit.Recording)?.lyricsConfidence ?: 0 else score(hit)
            val verifiedExactArtist = !lyricsOnly && hit is MusicSearchHit.Catalog &&
                (hit.entry as? CatalogArtist)?.verified == true && hitScore == 1000
            Ranked(
                hit = hit,
                score = hitScore,
                verifiedExactArtist = verifiedExactArtist,
                reliability = reliability(hit),
                popularity = (hit as? MusicSearchHit.Recording)?.let { maxOf(it.popularity, it.track.importedPlayCount) } ?: 0,
                sourceOrder = when (hit.source()) {
                    "local" -> 0
                    "soundcloud" -> 1
                    else -> 2
                },
                titleLength = profile(metadata.title).normalized.length,
            )
        }.sortedWith(compareBy<Ranked> { (it.hit as? MusicSearchHit.Recording)?.externalOnly == true }
            .thenByDescending { it.score }
            .thenByDescending { it.verifiedExactArtist }
            .thenByDescending { it.reliability }
            .thenByDescending { it.popularity }
            .thenBy { it.sourceOrder }
            .thenBy { if (it.hit.section == SearchSection.TRACKS) 0 else 1 }
            .thenBy { it.hit.section.ordinal }
            .thenBy { if (it.score >= 815 && it.score < STRONG) it.titleLength else 0 })
            .map(Ranked::hit)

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

        val credits = if (artist.words.size > 1) {
            (listOf(metadata.artist) + creditSeparator.split(metadata.artist)).filter(String::isNotBlank).distinct().take(5)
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
        val baseTitle = cleanedBaseTitle(metadata.title)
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
            if (words.size <= available.size) {
                var exactMatched = true
                var matchedAll = true
                var titleOverlap = 0
                for (qWord in words) {
                    var wordBest = 0
                    for (cWord in available) {
                        val quality = matchWord(qWord, cWord)
                        if (quality > wordBest) wordBest = quality
                        if (wordBest == 2) break
                    }
                    if (wordBest == 0) {
                        matchedAll = false
                        break
                    }
                    if (wordBest == 1) exactMatched = false
                    if (title.words.any { matchWord(qWord, it) > 0 }) titleOverlap++
                }
                if (matchedAll && titleOverlap > 0) {
                    val penalty = if (exactMatched) 0 else 14
                    best = best.prefer(Match(760 + 48 * titleOverlap / words.size - penalty))
                }
            }
        }
        // An alternate edition (remix/cover/sped up/...) must not outrank the
        // original when the query does not ask for that edition. Per-tag:
        // a tag present in the query disables the penalty for that tag only.
        // Exact title/label matches above already imply the tag is in the query.
        return if (CatalogVersionTags.hasUnrequestedPenalized(title.normalized, term)) {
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
        val hit: MusicSearchHit, val score: Int, val verifiedExactArtist: Boolean, val reliability: Int,
        val popularity: Int, val sourceOrder: Int, val titleLength: Int,
    )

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
        this !is MusicSearchHit.Recording || !externalOnly && cataloguePlayable != false

    private fun uniqueHits(hits: List<MusicSearchHit>): List<MusicSearchHit> {
        val bySource = hits.groupBy { hit ->
            val id = when (hit) {
                is MusicSearchHit.Catalog -> hit.entry.key.toString()
                is MusicSearchHit.Playlist -> "${hit.source}:${hit.smart}:${hit.id}"
                is MusicSearchHit.Recording -> hit.track.let { track ->
                    if (track.sourceId.isBlank() || track.source == "local") track.id else "${track.source}:${track.sourceId}"
                }
            }
            hit.section to id
        }.values.map(::preferAvailable)
        val groups = mutableListOf<List<MusicSearchHit>>()
        val recordings = mutableMapOf<Pair<String, String>, MutableList<MutableList<MusicSearchHit.Recording>>>()
        // Establish audio editions before assigning provisional catalogue listings to them.
        for (hit in bySource.sortedBy { it is MusicSearchHit.Recording && it.isProvisionalListing() }) {
            if (hit !is MusicSearchHit.Recording) {
                groups.add(listOf(hit))
                continue
            }
            val track = hit.track
            val cleanArtist = cleanArtistForDedup(track.artist)
            val cleanTitle = cleanTitleForDedup(track.title, cleanArtist)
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
                        catalogueAudioSources(it.track.source).isEmpty() && sameRecording(track, it.track) }
                }
                audioMatch ?: sameMetadata.firstOrNull { group ->
                    group.all { (it.temporaryUnverified || catalogueAudioSources(it.track.source).isNotEmpty()) &&
                        sameRecording(track, it.track) }
                }
            } else sameMetadata.firstOrNull { group -> group.all { sameRecording(track, it.track) } }
            if (duplicate == null) {
                val group = mutableListOf(hit)
                sameMetadata.add(group)
                groups.add(group)
            } else duplicate.add(hit)
        }
        return groups.map(::preferAvailable)
    }

    private fun MusicSearchHit.Recording.isProvisionalListing() =
        temporaryUnverified && catalogueAudioSources(track.source).isNotEmpty()

    private fun sameRecording(track: Track, candidate: Track): Boolean {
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

    private fun preferAvailable(hits: List<MusicSearchHit>): MusicSearchHit {
        val preferred = hits.maxWithOrNull(compareBy<MusicSearchHit>(::reliability).thenBy { hit ->
            hit is MusicSearchHit.Recording && catalogueAudioSources(hit.track.source).isEmpty()
        }) ?: error("Search hit group is empty")
        if (preferred !is MusicSearchHit.Recording) return preferred
        val recordings = hits.filterIsInstance<MusicSearchHit.Recording>()
        val lyrics = recordings.filter { it.lyricsMatch }.maxOfOrNull { it.lyricsConfidence }
        val popularity = recordings.maxOf { it.popularity }
        val evidence = recordings.filter { it.lyricEvidence != null }.maxByOrNull { it.lyricsConfidence }?.lyricEvidence
        return preferred.copy(lyricsMatch = lyrics != null, lyricsConfidence = lyrics ?: 0, popularity = popularity,
            lyricEvidence = evidence)
    }

    private fun reliability(hit: MusicSearchHit): Int = when (hit) {
        is MusicSearchHit.Catalog -> if ((hit.entry as? CatalogArtist)?.verified == true) 3 else 2
        is MusicSearchHit.Playlist -> if (hit.url == null) 3 else 2
        is MusicSearchHit.Recording -> when {
            hit.track.localUri.isNotBlank() -> 5
            hit.externalOnly || hit.cataloguePlayable == false -> 0
            hit.temporaryUnverified -> 1
            hit.cataloguePlayable == true -> 4
            else -> 2
        }
    }

    companion object {
        const val RELEVANT = 670
        private const val VERSION_PENALTY = 120
        private const val STRONG = 900
        private const val CORRECTION = 825
        private val creditSeparator = Regex("(?i)\\s*(?:,|&|;|\\b(?:feat|ft)\\.?\\s+|\\s+x\\s+)\\s*")
        private val youtubeTopicSuffix = Regex("(?i)\\s+-\\s+topic$")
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
            var current = raw.trim()
            while (true) {
                val next = decorativeTitleSuffix.replace(current, "").trim()
                if (next == current) return current
                current = next
            }
        }

        private fun cleanArtistForDedup(artist: String): String =
            youtubeTopicSuffix.replace(artist.trim(), "").trim()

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
