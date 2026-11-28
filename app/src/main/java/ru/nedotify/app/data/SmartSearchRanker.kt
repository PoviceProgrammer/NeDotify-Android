package ru.nedotify.app.data

import kotlin.math.abs

/** Metadata evidence is independent of playback resolution and provider result order. */
internal class SmartSearchRanker(rawQuery: String) {
    private val query = profile(rawQuery)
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

    fun rank(hits: List<MusicSearchHit>): List<MusicSearchHit> =
        uniqueHits(hits).map { hit ->
            val metadata = hit.metadata()
            Ranked(
                hit = hit,
                score = score(hit),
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
        if (term.isEmpty()) return Match.NONE
        val title = profile(metadata.title)
        val artist = profile(metadata.artist)
        val album = profile(metadata.album)
        if (title.normalized == term) return Match(1000, exact = true)

        val credits = if (artist.words.size > 1) {
            (listOf(metadata.artist) + creditSeparator.split(metadata.artist)).filter(String::isNotBlank).distinct().take(5)
        } else listOfNotNull(metadata.artist.takeIf(String::isNotBlank))

        // Try member credits as well as the full list, so collaborators can find a shared recording.
        val labels = credits.filter { metadata.title.isNotBlank() && term.length >= title.normalized.length + 3 }
            .flatMap { listOf("$it ${metadata.title}", "${metadata.title} $it") }
        for (label in labels) if (profile(label).normalized == term) return Match(990, exact = true)

        var best = evaluateLabel(title, metadata.title)
        for (label in labels) best = best.prefer(evaluateLabel(profile(label), label).penalize(4))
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
            if (words.size <= available.size && words.all(available::contains)) {
                val overlap = words.count(title.words::contains)
                if (overlap > 0) best = best.prefer(Match(760 + 48 * overlap / words.size))
            }
        }
        return best
    }

    private fun evaluateLabel(label: SmartSearchText.Profile, display: String): Match {
        val term = query.normalized
        val name = label.normalized
        if (name.isEmpty()) return Match.NONE
        if (label.compact == query.compact && query.compact.length >= 3) return Match(960, suggestion = display)
        if (label.styled == query.styled && query.styled.length >= 4) return Match(938, suggestion = display)
        if (query.compact.length >= 4) {
            variants.firstOrNull { (variant, _, kind) ->
                variant.normalized == name || variant.compact == label.compact ||
                    kind == SmartSearchText.VariantKind.KEYBOARD_LAYOUT && variant.phonetic.any(label.phonetic::contains)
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
        val hit: MusicSearchHit, val score: Int, val reliability: Int,
        val popularity: Int, val sourceOrder: Int, val titleLength: Int,
    )

    private fun MusicSearchHit.metadata(): Metadata = when (this) {
        is MusicSearchHit.Recording -> Metadata(track.title, track.artist, track.album)
        is MusicSearchHit.Catalog -> Metadata(entry.title, (entry as? CatalogAlbum)?.artistLabel.orEmpty(), "")
    }

    private fun MusicSearchHit.source(): String = when (this) {
        is MusicSearchHit.Recording -> track.source
        is MusicSearchHit.Catalog -> entry.key.source
    }

    private fun MusicSearchHit.canConfirmMetadata(): Boolean =
        this !is MusicSearchHit.Recording || !externalOnly && cataloguePlayable != false

    private fun uniqueHits(hits: List<MusicSearchHit>): List<MusicSearchHit> {
        val bySource = hits.groupBy { hit ->
            val id = when (hit) {
                is MusicSearchHit.Catalog -> hit.entry.key.toString()
                is MusicSearchHit.Recording -> hit.track.let { track ->
                    if (track.sourceId.isBlank() || track.source == "local") track.id else "${track.source}:${track.sourceId}"
                }
            }
            hit.section to id
        }.values.map(::preferAvailable)
        val groups = mutableListOf<MutableList<MusicSearchHit>>()
        val recordings = mutableMapOf<Pair<String, String>, MutableList<MutableList<MusicSearchHit>>>()
        for (hit in bySource) {
            val track = (hit as? MusicSearchHit.Recording)?.track
            if (track == null || track.durationMs <= 0) {
                groups.add(mutableListOf(hit))
                continue
            }
            val title = profile(track.title).normalized
            val artist = profile(track.artist).normalized
            if (title.isBlank() || artist in unknownArtists) {
                groups.add(mutableListOf(hit))
                continue
            }
            val sameMetadata = recordings.getOrPut(title to artist) { mutableListOf() }
            val duplicate = sameMetadata.firstOrNull { group ->
                group.all { other ->
                    val candidate = (other as MusicSearchHit.Recording).track
                    candidate.source != track.source && abs(candidate.durationMs - track.durationMs) <= 2_000 &&
                        (track.album.isBlank() || candidate.album.isBlank() || profile(track.album).normalized == profile(candidate.album).normalized)
                }
            }
            if (duplicate == null) {
                val group = mutableListOf<MusicSearchHit>(hit)
                sameMetadata.add(group)
                groups.add(group)
            } else duplicate.add(hit)
        }
        return groups.map(::preferAvailable)
    }

    private fun preferAvailable(hits: List<MusicSearchHit>): MusicSearchHit {
        val preferred = hits.maxByOrNull(::reliability) ?: error("Search hit group is empty")
        if (preferred !is MusicSearchHit.Recording) return preferred
        val recordings = hits.filterIsInstance<MusicSearchHit.Recording>()
        val lyrics = recordings.filter { it.lyricsMatch }.maxOfOrNull { it.lyricsConfidence }
        val popularity = recordings.maxOf { it.popularity }
        return preferred.copy(lyricsMatch = lyrics != null, lyricsConfidence = lyrics ?: 0, popularity = popularity)
    }

    private fun reliability(hit: MusicSearchHit): Int = when (hit) {
        is MusicSearchHit.Catalog -> if ((hit.entry as? CatalogArtist)?.verified == true) 3 else 2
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
        private const val STRONG = 900
        private const val CORRECTION = 825
        private val creditSeparator = Regex("(?i)\\s*(?:,|&|;|\\b(?:feat|ft)\\.?\\s+|\\s+x\\s+)\\s*")
        private val unknownArtists = setOf("", "unknown artist", "неизвестный исполнитель", "soundcloud")
        private val profiles = SearchRankingCache<String, SmartSearchText.Profile>(768)
        private fun profile(value: String) = profiles.getOrPut(value) { SmartSearchText.profile(value) }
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
