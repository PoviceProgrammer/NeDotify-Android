package ru.nedotify.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.PriorityQueue

internal data class LocalSearchMatches(
    val recordings: List<SearchLibraryEntry>,
    val artists: List<SearchLibraryEntry>,
    val albums: List<SearchLibraryEntry>,
) {
    companion object {
        val EMPTY = LocalSearchMatches(emptyList(), emptyList(), emptyList())
    }
}

/**
 * An immutable, in-memory index of Room's search projection. Updates and queries
 * use different snapshots, so a deleted or changed row cannot corrupt a query's
 * posting lists. No file descriptors or full Track objects are held here.
 */
internal class LocalSearchIndex {
    private val updates = Mutex()
    @Volatile private var snapshot: Snapshot? = null

    val isReady: Boolean get() = snapshot != null

    suspend fun replace(rows: List<SearchLibraryEntry>) = update(rows, onlyIfEmpty = false)

    suspend fun replaceIfEmpty(rows: List<SearchLibraryEntry>) = update(rows, onlyIfEmpty = true)

    private suspend fun update(rows: List<SearchLibraryEntry>, onlyIfEmpty: Boolean) = withContext(Dispatchers.Default) {
        updates.withLock {
            val previous = snapshot
            if (onlyIfEmpty && previous != null) return@withLock
            if (previous?.rows == rows) return@withLock
            val replacement = Snapshot.build(rows, previous)
            ensureActive()
            snapshot = replacement
        }
    }

    suspend fun search(query: String, originalOnly: Boolean, offline: Boolean): LocalSearchMatches =
        withContext(Dispatchers.Default) {
            snapshot?.search(query.trim(), originalOnly, offline) ?: LocalSearchMatches.EMPTY
        }

    /** Cold-start fallback. Scan a single lightweight Room projection while the
     *  persistent index is being built, retaining only relevant candidates. */
    suspend fun scan(rows: List<SearchLibraryEntry>, query: String, originalOnly: Boolean, offline: Boolean): LocalSearchMatches =
        withContext(Dispatchers.Default) {
            val ranker = SmartSearchRanker(query)
            val recordings = ArrayList<Pair<SearchLibraryEntry, Int>>()
            val artists = LinkedHashMap<Pair<String, String>, Pair<SearchLibraryEntry, Int>>()
            val albums = LinkedHashMap<Triple<String, String, String>, Pair<SearchLibraryEntry, Int>>()
            fun score(vararg fields: String): Int {
                if (originalOnly) return if (matchesLocalSearch(query, *fields)) 1000 else 0
                return ranker.score(fields.getOrElse(0) { "" }, fields.getOrElse(1) { "" }, fields.getOrElse(2) { "" })
            }
            for (row in rows) {
                currentCoroutineContext().ensureActive()
                val track = row.track
                if (!row.localCandidate && (offline || track.source != "vk")) continue
                val recordingScore = score(track.title, track.artist, track.album)
                if (recordingScore >= SmartSearchRanker.RELEVANT) recordings += row to recordingScore
                if (!row.localCandidate) continue
                val artistScore = score(track.artist)
                if (track.artist.isNotBlank() && artistScore >= SmartSearchRanker.RELEVANT) {
                    artists.putIfAbsent(track.source to SmartSearchText.normalize(track.artist), row to artistScore)
                }
                val albumScore = score(track.album, track.artist)
                if (track.album.isNotBlank() && albumScore >= SmartSearchRanker.RELEVANT) {
                    albums.putIfAbsent(Triple(track.source, SmartSearchText.normalize(track.artist),
                        SmartSearchText.normalize(track.album)), row to albumScore)
                }
            }
            fun best(values: Collection<Pair<SearchLibraryEntry, Int>>, limit: Int) =
                values.sortedWith(compareByDescending<Pair<SearchLibraryEntry, Int>> { it.second }
                    .thenBy { it.first.track.id }).take(limit).map { it.first }
            LocalSearchMatches(best(recordings, 200), best(artists.values, 100), best(albums.values, 100))
        }

    private class Field(raw: String) {
        val literal = searchText(raw.take(MAX_FIELD_LENGTH))
        val normalized: String
        val terms: List<String>

        init {
            val profile = SmartSearchText.profile(raw)
            normalized = profile.normalized
            terms = buildSet {
                addAll(literal.split(' '))
                addAll(profile.words)
                addAll(SmartSearchText.latinFromNormalized(normalized).split(' '))
                add(profile.compact)
                add(profile.styled)
                addAll(profile.phonetic)
            }.filter(String::isNotBlank)
        }
    }

    private data class Document(val title: Field, val artist: Field, val album: Field) {
        val literal = listOf(title.literal, artist.literal, album.literal).joinToString(" ")
        val terms = (title.terms + artist.terms + album.terms).distinct()
    }

    private data class Candidate(val index: Int, val score: Int)

    private class Snapshot(
        val rows: List<SearchLibraryEntry>,
        val documents: List<Document>,
        private val words: WordPostings,
        private val grams: GramPostings,
        private val exact: ExactMetadataPostings,
    ) {
        suspend fun search(query: String, originalOnly: Boolean, offline: Boolean, allowAnchor: Boolean = true): LocalSearchMatches {
            if (query.isBlank() || rows.isEmpty()) return LocalSearchMatches.EMPTY
            val context = currentCoroutineContext()
            val literal = searchText(query)
            val literalWords = literal.split(' ').filter(String::isNotBlank)
            val queryProfile = SmartSearchText.profile(query)
            val short = queryProfile.normalized.length < 3
            // An exact multiword title or track/artist query already has sufficient
            // evidence. Restrict additional candidates to actual phrase matches.
            if (!originalOnly && literalWords.size >= 2) exact.lookup(literal, rows, offline)?.let { return it }
            val queryTerms = buildSet {
                addAll(literalWords)
                if (!originalOnly) {
                    fun addProfile(profile: SmartSearchText.Profile) {
                        addAll(profile.words)
                        add(profile.compact)
                        add(profile.styled)
                        addAll(profile.phonetic)
                    }
                    addProfile(queryProfile)
                    SmartSearchText.variants(query).forEach { addProfile(SmartSearchText.profile(it.text)) }
                }
            }.filter(String::isNotBlank)
            // A rare literal token (artist credit, uncommon word, track number)
            // sharply narrows a multi-word typo without weakening fuzzy recall.
            val anchor = if (allowAnchor && !originalOnly && literalWords.size >= 2) {
                literalWords.filter { it.length >= 3 || it.any(Char::isDigit) }
                    .map { words.exactRows(it) }.filter { it.size in 1..96 }.minByOrNull { it.size }
            } else null
            val evidence = IntArray(rows.size)
            if (anchor != null) {
                for (index in anchor) evidence[index] = 80
            } else if (!short) {
                for (term in queryTerms) {
                    context.ensureActive()
                    words.addPrefixEvidence(term, evidence)
                    for (gram in characterGrams(term)) grams.addEvidence(gram, evidence)
                }
            }

            val candidates = BestCandidates(if (originalOnly || literalWords.size <= 1) MAX_SHORTLIST else 128)
            val exactArtists = BestCandidates(MAX_CATALOG)
            val exactAlbums = BestCandidates(MAX_CATALOG)
            val artistKeys = hashSetOf<Pair<String, String>>()
            val albumKeys = hashSetOf<Triple<String, String, String>>()
            val indices = anchor?.asIterable() ?: rows.indices
            for (index in indices) {
                if (index % 128 == 0) context.ensureActive()
                val row = rows[index]
                if (!row.localCandidate && (offline || row.track.source != "vk")) continue
                if (!short && evidence[index] == 0) continue
                val doc = documents[index]
                val exact = literalWords.all { it in doc.literal }
                if (originalOnly && !exact) continue
                val title = fieldScore(doc.title.literal, literal, literalWords)
                val artist = fieldScore(doc.artist.literal, literal, literalWords)
                val album = fieldScore(doc.album.literal, literal, literalWords)
                if (short && !originalOnly && maxOf(title, artist, album) < FIELD_EXACT &&
                    queryProfile.normalized.isNotEmpty()) continue
                val exactRecording = exact && (
                    combinedEquals(literal, doc.title.literal, doc.artist.literal) ||
                        combinedEquals(literal, doc.artist.literal, doc.title.literal)
                    )
                val rough = (if (exactRecording) 20_000 else maxOf(title * 3, artist * 2, album * 2)) +
                    (if (exact) 6000 else 0) + evidence[index].coerceAtMost(2000)
                if (rough == 0) continue
                candidates.add(Candidate(index, rough))
                // A broad track query can fill the entire recording shortlist
                // with one artist. Reserve separate space for catalog matches.
                // Online-only VK rows cannot open a device album/artist page.
                if (row.localCandidate) {
                    if (artist > 0 &&
                        artistKeys.add(row.track.source to doc.artist.normalized)) {
                        exactArtists.add(Candidate(index, artist))
                    }
                    if (album > 0 &&
                        albumKeys.add(Triple(row.track.source, doc.artist.normalized, doc.album.normalized))) {
                        exactAlbums.add(Candidate(index, album))
                    }
                }
            }

            val ranker = SmartSearchRanker(query)
            val recordings = ArrayList<Candidate>()
            val artists = LinkedHashMap<Pair<String, String>, Candidate>()
            val albums = LinkedHashMap<Triple<String, String, String>, Candidate>()
            fun addArtist(index: Int) {
                val row = rows[index].track
                val doc = documents[index]
                if (doc.artist.normalized.isBlank()) return
                val key = row.source to doc.artist.normalized
                if (artists.containsKey(key)) return
                val exact = literalWords.all { it in doc.artist.literal }
                if (originalOnly && !exact) return
                val score = ranker.score(row.artist)
                if (score >= SmartSearchRanker.RELEVANT ||
                    (exact && (!short || originalOnly))) {
                    artists[key] = Candidate(index, score)
                }
            }
            fun addAlbum(index: Int) {
                val row = rows[index].track
                val doc = documents[index]
                if (doc.album.normalized.isBlank()) return
                val key = Triple(row.source, doc.artist.normalized, doc.album.normalized)
                if (albums.containsKey(key)) return
                val exact = literalWords.all { it in doc.album.literal || it in doc.artist.literal }
                if (originalOnly && !exact) return
                val score = ranker.score(row.album, row.artist)
                if (score >= SmartSearchRanker.RELEVANT ||
                    (exact && (!short || originalOnly))) {
                    albums[key] = Candidate(index, score)
                }
            }

            for (candidate in candidates.sorted()) {
                context.ensureActive()
                val row = rows[candidate.index]
                val track = row.track
                val doc = documents[candidate.index]
                val exact = literalWords.all { it in doc.literal }
                val score = ranker.score(track.title, track.artist, track.album)
                if (score >= SmartSearchRanker.RELEVANT || (exact && (!short || originalOnly))) {
                    recordings.add(Candidate(candidate.index, score))
                }
                if (row.localCandidate) {
                    addArtist(candidate.index)
                    addAlbum(candidate.index)
                }
            }
            for (candidate in exactArtists.sorted()) {
                context.ensureActive()
                addArtist(candidate.index)
            }
            for (candidate in exactAlbums.sorted()) {
                context.ensureActive()
                addAlbum(candidate.index)
            }
            fun entries(values: Collection<Candidate>, limit: Int): List<SearchLibraryEntry> =
                values.sortedWith(candidateOrder).take(limit).map { rows[it.index] }

            if (anchor != null && recordings.none { it.score >= 850 } && artists.values.none { it.score >= 850 } && albums.values.none { it.score >= 850 })
                return search(query, originalOnly, offline, allowAnchor = false)
            return LocalSearchMatches(
                recordings = entries(recordings, MAX_RECORDINGS),
                artists = entries(artists.values, MAX_CATALOG),
                albums = entries(albums.values, MAX_CATALOG),
            )
        }

        companion object {
            suspend fun build(rows: List<SearchLibraryEntry>, old: Snapshot?): Snapshot {
                val context = currentCoroutineContext()
                val previous = old?.rows?.mapIndexed { index, row -> row.track.id to index }?.toMap().orEmpty()
                val fields = HashMap<String, Field>()
                fun field(value: String): Field = fields.getOrPut(value) { Field(value) }
                val documents = ArrayList<Document>(rows.size)
                for ((index, row) in rows.withIndex()) {
                    if (index % 128 == 0) context.ensureActive()
                    val oldIndex = previous[row.track.id]
                    val prior = oldIndex?.let { old?.rows?.get(it)?.track }
                    val track = row.track
                    documents += if (prior != null && prior.title == track.title &&
                        prior.artist == track.artist && prior.album == track.album) {
                        checkNotNull(old).documents[checkNotNull(oldIndex)]
                    } else {
                        Document(field(track.title), field(track.artist), field(track.album))
                    }
                }
                // Availability-only updates retain the full compact dictionary.
                // Changed rows reuse unchanged documents and only rebuild postings.
                if (old != null && old.documents.size == documents.size &&
                    documents.indices.all { documents[it] === old.documents[it] }) {
                    return Snapshot(rows.toList(), documents, old.words, old.grams, old.exact)
                }
                val wordLists = HashMap<String, IntVector>()
                val gramLists = HashMap<Long, IntVector>()
                // Terms shared across albums or artists also share their gram list.
                val tokenGrams = HashMap<String, LongArray>()
                for ((index, document) in documents.withIndex()) {
                    if (index % 128 == 0) context.ensureActive()
                    for (term in document.terms) {
                        wordLists.getOrPut(term, ::IntVector).appendDistinct(index)
                        for (gram in tokenGrams.getOrPut(term) { characterGrams(term) }) {
                            gramLists.getOrPut(gram, ::IntVector).appendDistinct(index)
                        }
                    }
                }
                return Snapshot(rows.toList(), documents, WordPostings(wordLists), GramPostings(gramLists), ExactMetadataPostings(documents))
            }
        }
    }

    /** Full-field and full-phrase postings avoid fuzzy scoring thousands of
     *  candidates that share common words with an already exact title. */
    private class ExactMetadataPostings(documents: List<Document>) {
        private class Postings(lists: Map<String, IntVector>) {
            private val keys = lists.keys.sorted()
            private val offsets = IntArray(keys.size + 1)
            private val rows: IntArray
            init {
                keys.forEachIndexed { index, key -> offsets[index + 1] = offsets[index] + lists.getValue(key).size }
                rows = IntArray(offsets.last())
                keys.forEachIndexed { index, key -> lists.getValue(key).copyInto(rows, offsets[index]) }
            }
            fun exact(key: String): IntArray {
                val index = keys.binarySearch(key)
                return if (index < 0) IntArray(0) else rows.copyOfRange(offsets[index], offsets[index + 1])
            }
            fun phrases(key: String, limit: Int): List<Int> {
                val prefix = "$key "
                val found = keys.binarySearch(prefix)
                var cursor = if (found >= 0) found else -found - 1
                val result = ArrayList<Int>(limit)
                while (cursor < keys.size && keys[cursor].startsWith(prefix) && result.size < limit) {
                    for (position in offsets[cursor] until offsets[cursor + 1]) {
                        result.add(rows[position])
                        if (result.size == limit) break
                    }
                    cursor++
                }
                return result
            }
        }

        private val title: Postings
        private val combined: Postings
        private val artist: Postings
        private val album: Postings
        init {
            val titles = HashMap<String, IntVector>()
            val credits = HashMap<String, IntVector>()
            val artists = HashMap<String, IntVector>()
            val albums = HashMap<String, IntVector>()
            fun put(map: MutableMap<String, IntVector>, text: String, index: Int) {
                if (text.isNotBlank()) map.getOrPut(text, ::IntVector).appendDistinct(index)
            }
            documents.forEachIndexed { index, doc ->
                val t = doc.title.literal
                val a = doc.artist.literal
                val l = doc.album.literal
                put(titles, t, index)
                put(artists, a, index)
                put(albums, l, index)
                if (a.isNotBlank()) {
                    put(credits, "$t $a", index)
                    put(credits, "$a $t", index)
                    put(credits, signature("$t $a"), index)
                }
                if (a.isNotBlank() && l.isNotBlank()) put(credits, signature("$t $a $l"), index)
                if (a.isNotBlank() && l.isNotBlank()) {
                    put(albums, "$a $l", index)
                    put(albums, "$l $a", index)
                }
            }
            title = Postings(titles)
            combined = Postings(credits)
            artist = Postings(artists)
            album = Postings(albums)
        }

        fun lookup(query: String, rows: List<SearchLibraryEntry>, offline: Boolean): LocalSearchMatches? {
            fun admissible(index: Int) = rows[index].localCandidate || !offline && rows[index].track.source == "vk"
            val exactTracks = (title.exact(query).asList() + combined.exact(query).asList() +
                combined.exact(signature(query)).asList()).distinct().filter(::admissible)
            val exactArtist = artist.exact(query).asSequence().filter(::admissible).take(200).toList()
            val exactAlbum = album.exact(query).asSequence().filter(::admissible).take(200).toList()
            if (exactTracks.isEmpty() && exactArtist.isEmpty() && exactAlbum.isEmpty()) return null
            val artistRows = (artist.exact(query).asList() + artist.phrases(query, 200))
                .filter { rows[it].localCandidate }.distinctBy { rows[it].track.source to rows[it].track.artist }
                .take(100)
            val albumRows = (album.exact(query).asList() + album.phrases(query, 200))
                .filter { rows[it].localCandidate }.distinctBy {
                    val track = rows[it].track
                    Triple(track.source, track.artist, track.album)
                }.take(100)
            val records = (exactTracks + title.phrases(query, 200) + exactArtist + exactAlbum).distinct().filter(::admissible).take(200).map { rows[it] }
            return LocalSearchMatches(records, artistRows.map { rows[it] }, albumRows.map { rows[it] })
        }

        private companion object {
            fun signature(value: String): String = value.split(' ').filter(String::isNotBlank).sorted().joinToString(" ")
        }
    }

    private class BestCandidates(private val capacity: Int) {
        private val queue = PriorityQueue(candidateOrder.reversed())

        fun add(candidate: Candidate) {
            if (queue.size < capacity) queue.add(candidate)
            else if (candidateOrder.compare(candidate, queue.peek()) < 0) {
                queue.poll()
                queue.add(candidate)
            }
        }

        fun sorted(): List<Candidate> = queue.sortedWith(candidateOrder)
    }

    private class IntVector {
        private var values = IntArray(4)
        var size = 0
            private set

        fun appendDistinct(value: Int) {
            if (size > 0 && values[size - 1] == value) return
            if (size == values.size) values = values.copyOf(values.size * 2)
            values[size++] = value
        }

        fun copyInto(destination: IntArray, offset: Int) {
            values.copyInto(destination, offset, endIndex = size)
        }
    }

    private class WordPostings(lists: Map<String, IntVector>) {
        private val tokens = lists.keys.sorted()
        private val offsets = IntArray(tokens.size + 1)
        private val postings: IntArray

        init {
            for (index in tokens.indices) offsets[index + 1] = offsets[index] + lists.getValue(tokens[index]).size
            postings = IntArray(offsets.last())
            tokens.forEachIndexed { index, token -> lists.getValue(token).copyInto(postings, offsets[index]) }
        }

        fun exactRows(term: String): IntArray {
            val index = tokens.binarySearch(term)
            return if (index < 0) IntArray(0) else postings.copyOfRange(offsets[index], offsets[index + 1])
        }

        fun addPrefixEvidence(term: String, evidence: IntArray) {
            val found = tokens.binarySearch(term)
            var index = if (found >= 0) found else -found - 1
            while (index < tokens.size && tokens[index].startsWith(term)) {
                val weight = if (tokens[index] == term) 80 else 30
                for (position in offsets[index] until offsets[index + 1]) evidence[postings[position]] += weight
                index++
            }
        }
    }

    private class GramPostings(lists: Map<Long, IntVector>) {
        private val keys = lists.keys.toLongArray().apply { sort() }
        private val offsets = IntArray(keys.size + 1)
        private val postings: IntArray

        init {
            for (index in keys.indices) offsets[index + 1] = offsets[index] + lists.getValue(keys[index]).size
            postings = IntArray(offsets.last())
            keys.forEachIndexed { index, key -> lists.getValue(key).copyInto(postings, offsets[index]) }
        }

        fun addEvidence(gram: Long, evidence: IntArray) {
            val index = keys.binarySearch(gram)
            if (index < 0) return
            val weight = if (gram > BIGRAM_LIMIT) 6 else 2
            for (position in offsets[index] until offsets[index + 1]) evidence[postings[position]] += weight
        }
    }

    companion object {
        private const val MAX_RECORDINGS = 200
        private const val MAX_SHORTLIST = 240
        private const val MAX_CATALOG = 100
        private const val MAX_FIELD_LENGTH = 1024
        private const val FIELD_EXACT = 3000
        private const val BIGRAM_LIMIT = 0xFFFFFFFFL
        private val candidateOrder = compareByDescending<Candidate> { it.score }.thenBy { it.index }

        private fun fieldScore(field: String, query: String, words: List<String>): Int = when {
            field.isBlank() -> 0
            field == query -> FIELD_EXACT
            query.isNotEmpty() && field.startsWith(query) -> 2000
            query.isNotEmpty() && query in field -> 1400
            else -> words.count { it in field } * 100
        }

        private fun combinedEquals(query: String, first: String, second: String): Boolean =
            first.isNotBlank() && second.isNotBlank() &&
                query.length == first.length + second.length + 1 &&
                query.startsWith(first) && query[first.length] == ' ' && query.endsWith(second)

        private fun characterGrams(term: String): LongArray {
            val padded = "^$term$"
            val values = LongArray(padded.length * 2 - 3)
            var size = 0
            for (i in 0 until padded.length - 1) {
                values[size++] = (padded[i].code.toLong() shl 16) or padded[i + 1].code.toLong()
                if (i + 2 < padded.length) {
                    values[size++] = (padded[i].code.toLong() shl 32) or
                        (padded[i + 1].code.toLong() shl 16) or padded[i + 2].code.toLong()
                }
            }
            return values
        }
    }
}

internal enum class LocalAvailability { FILE, DOWNLOAD, UNAVAILABLE }

internal enum class LocalCheckMode { BASIC, STRICT_SEARCH }

/**
 * Bounds repeated SAF/cache reads while typing. The entry and download
 * generation are part of the key, so a rewritten URI or package is checked
 * again even when its ID survives. Playback must still check its selected file.
 */
internal class LocalAvailabilityCache(
    private val capacity: Int = 512,
    private val ttlMs: Long = 30_000,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    init {
        require(capacity > 0 && ttlMs >= 0)
    }

    private data class Key(
        val id: String,
        val uri: String,
        val generation: String,
        val bytes: Long,
        val mimeType: String,
        val durationMs: Long,
        val mode: LocalCheckMode,
    )
    private data class Cached(val result: LocalAvailability, val checkedAt: Long)
    private val results = LinkedHashMap<Key, Cached>(16, 0.75f, true)
    private var revision = 0L

    suspend fun check(
        entry: SearchLibraryEntry,
        mode: LocalCheckMode = LocalCheckMode.STRICT_SEARCH,
        verify: suspend () -> LocalAvailability,
    ): LocalAvailability {
        val key = Key(entry.track.id, entry.localUri, entry.downloadGeneration, entry.downloadedBytes,
            entry.mimeType, entry.durationMs, mode)
        val token = synchronized(results) {
            val cached = results[key]
            if (cached != null && now() - cached.checkedAt < ttlMs) return cached.result
            results.remove(key)
            revision
        }
        val result = verify()
        currentCoroutineContext().ensureActive()
        synchronized(results) {
            if (token == revision) {
                results[key] = Cached(result, now())
                while (results.size > capacity) results.remove(results.keys.first())
            }
        }
        return result
    }

    suspend fun checkTrack(
        track: Track,
        force: Boolean = false,
        verify: suspend () -> LocalAvailability,
    ): LocalAvailability {
        if (force) invalidate(track.id)
        return check(
            SearchLibraryEntry(
                track = SearchTrack(track.id, track.title, track.artist, track.album, track.source, track.coverUrl),
                localUri = track.localUri,
                mimeType = track.mimeType,
                durationMs = track.durationMs,
                downloadedBytes = 0L,
            ),
            mode = LocalCheckMode.BASIC,
            verify = verify,
        )
    }

    fun invalidate(id: String) = synchronized(results) {
        revision++
        results.keys.removeAll { it.id == id }
        Unit
    }

    fun clear() = synchronized(results) {
        revision++
        results.clear()
    }
}
