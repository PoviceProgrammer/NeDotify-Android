package ru.nedotify.app.data

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private val searchWhitespace = Regex("\\s+")

internal data class SearchMetrics(
    val localFirstMs: Long?, val networkFirstMs: Long?, val publishedFirstMs: Long?,
    val totalMs: Long, val pages: Int, val auxiliary: Int, val audioChecks: Int,
    val cacheHits: Int, val completed: Boolean,
)

internal data class SearchRequest(
    val query: String,
    val offline: Boolean,
    val originalOnly: Boolean,
    val cursors: List<SearchCursor>,
    val lyricsOnly: Boolean,
)

internal class SearchSessionBudget(
    durationMs: Long,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val deadline = now() + durationMs
    private val pages = AtomicInteger()
    private val auxiliary = AtomicInteger()
    fun remaining(): Long = (deadline - now()).coerceAtLeast(0)
    fun page(): Boolean = pages.incrementAndGet() <= 20
    fun auxiliary(): Boolean = auxiliary.incrementAndGet() <= 12
    fun counts(): Pair<Int, Int> = pages.get().coerceAtMost(20) to auxiliary.get().coerceAtMost(12)
}

internal data class SearchPlan(val sections: List<CatalogKind?>, val primaryExtras: List<String>) {
    companion object {
        fun create(query: String, spotifyConnected: Boolean): SearchPlan {
            val kind = SearchIntent.detect(query).kind
            val sections = listOf(null, CatalogKind.ARTIST, CatalogKind.ALBUM, CatalogKind.PLAYLIST)
            val preferred = when (kind) {
                IntentKind.ARTIST -> CatalogKind.ARTIST
                IntentKind.ALBUM -> CatalogKind.ALBUM
                IntentKind.PLAYLIST -> CatalogKind.PLAYLIST
                else -> null
            }
            return SearchPlan(listOf(preferred) + sections.filter { it != preferred },
                listOf("deezer") + if (spotifyConnected) listOf("spotify") else emptyList())
        }
    }
}

/** Coordinates one bounded search without owning library storage or playback. */
internal class SearchCoordinator(
    private val isOffline: suspend () -> Boolean,
    private val audioQuality: suspend () -> String,
    private val spotifyConnected: suspend () -> Boolean,
    private val spotifyRevision: () -> Long,
    private val primary: List<Pair<String, suspend (String, CatalogKind?, String?) -> SearchPage<MusicSearchHit>>>,
    private val searchRemoteTracks: suspend (String, String) -> List<Track>,
    private val searchLocalResults: suspend (String, Boolean, Boolean, (String) -> Long, Int) -> List<MusicSearchHit>,
    private val findLyricTracks: suspend (String, Boolean, (String) -> Long, Boolean) -> List<MusicSearchHit.Recording>,
    private val resolveLyricsMetadata: suspend (CatalogTrack) -> Track?,
    private val artistBestResultResolver: ArtistBestResultResolver,
    private val onlineLyricsSearch: OnlineLyricsSearch,
    private val deezerPlaylists: DeezerPlaylists,
    private val searchProviderBudget: SearchProviderBudget,
    private val warmAudio: suspend (Track, String) -> Track?,
    private val rememberAlternatives: (Track, List<Track>) -> Unit,
    private val metadataHint: suspend (String) -> String?,
    private val isTrackUnavailable: (String) -> Boolean = { false },
    private val onTrackAvailabilityResolved: (String, TrackAvailability) -> Unit = { _, _ -> },
    private val onMetrics: (SearchMetrics) -> Unit = {},
) {
    private val searchProbeSlots = Semaphore(1)
    private val pageCache = SearchPageCache()

    fun search(request: SearchRequest, downloadedBytes: (String) -> Long): Flow<SearchBatch> = channelFlow {
        val (query, offline, originalOnly, cursors, lyricsOnly) = request
        val term = query.trim().replace(searchWhitespace, " ")
        if (term.isEmpty() || query.length > 200 || query.any { it.isISOControl() && it !in "\r\n\t" })
            throw SourceFailure("Укажите поисковый запрос до 200 символов")
        val duration = when {
            lyricsOnly -> 22_000L
            cursors.isNotEmpty() -> 8_000L
            else -> 12_000L
        }
        val budget = SearchSessionBudget(duration)
        val online = !offline && !isOffline()
        val onlineFan = online && term.length >= 2
        val quality = if (online) audioQuality() else "high"
        val ranker = SmartSearchRanker(term)
        val plan = SearchPlan.create(term, onlineFan && spotifyConnected())
        val published = linkedMapOf<String, MusicSearchHit>()
        val publishLock = Mutex()
        val artistVerdicts = linkedMapOf<CatalogKey, ArtistCatalogVerdict>()
        val started = System.nanoTime() / 1_000_000L
        var firstLocalMs: Long? = null
        var firstNetworkMs: Long? = null
        var firstPublishedMs: Long? = null
        var audioChecks = 0
        var cacheHits = 0
        fun elapsed() = System.nanoTime() / 1_000_000L - started
        var firstRemote = true
        var flushScheduled = false
        val initialRemote = linkedMapOf<String, MusicSearchHit>()

        suspend fun <T> load(
            provider: String?,
            timeout: Long,
            reportFailure: Boolean,
            action: suspend () -> T,
        ): T? {
            val left = minOf(timeout, budget.remaining())
            if (left <= 0) return null
            return try {
                if (provider == null) withTimeout(left) { action() }
                else searchProviderBudget.request(provider, left, action)
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                if (reportFailure) send(SearchBatch.Unavailable)
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (reportFailure) send(SearchBatch.Unavailable)
                null
            }
        }

        suspend fun publish(hits: List<MusicSearchHit>, local: Boolean = false, appendLocal: Boolean = false) {
            val safe = hits.mapNotNull { SearchSourcePolicy.admit(it, local) }
            if (safe.isEmpty() && !local) return
            val shouldFlush = publishLock.withLock {
                val updated = safe.map { hit ->
                    val id = hit.searchIdentity()
                    val merged = mergeSearchHit(published[id], hit)
                    published[id] = merged
                    if (!local && (merged as? MusicSearchHit.Recording)?.availability == SearchAvailability.LOCAL_VERIFIED)
                        hit else merged
                }
                if (local) {
                    if (updated.isNotEmpty() && firstLocalMs == null) firstLocalMs = elapsed()
                    send(SearchBatch.Results(updated, local = true, localAppend = appendLocal))
                    false
                } else if (firstRemote && !lyricsOnly && cursors.isEmpty()) {
                    if (firstNetworkMs == null) firstNetworkMs = elapsed()
                    updated.forEach { initialRemote[it.searchIdentity()] = it }
                    if (ranker.hasExactMatch(initialRemote.values.toList())) {
                        firstRemote = false
                        if (firstPublishedMs == null) firstPublishedMs = elapsed()
                        send(SearchBatch.Results(initialRemote.values.toList()))
                        initialRemote.clear()
                        false
                    } else if (!flushScheduled) {
                        flushScheduled = true
                        true
                    } else false
                } else {
                    if (firstNetworkMs == null) firstNetworkMs = elapsed()
                    if (firstPublishedMs == null) firstPublishedMs = elapsed()
                    send(SearchBatch.Results(updated))
                    false
                }
            }
            if (shouldFlush) {
                delay((started + 350 - System.nanoTime() / 1_000_000L).coerceAtLeast(0))
                publishLock.withLock {
                    firstRemote = false
                    if (initialRemote.isNotEmpty()) {
                        if (firstPublishedMs == null) firstPublishedMs = elapsed()
                        send(SearchBatch.Results(initialRemote.values.toList()))
                        initialRemote.clear()
                    }
                }
            }
        }

        suspend fun snapshot(): List<MusicSearchHit> = publishLock.withLock { published.values.toList() }

        suspend fun publishRemote(hits: List<MusicSearchHit>) {
            val unavailable = hits.filterIsInstance<MusicSearchHit.Recording>()
                .filter { it.cataloguePlayable == false }.map { it.searchIdentity() }.toSet()
            if (unavailable.isNotEmpty()) publishLock.withLock {
                val removed = unavailable.filter { id ->
                    (published[id] as? MusicSearchHit.Recording)?.availability != SearchAvailability.LOCAL_VERIFIED
                }.toSet()
                for (id in removed) {
                    published.remove(id)
                    initialRemote.remove(id)
                }
                if (removed.isNotEmpty()) send(SearchBatch.Results(emptyList(), removed = removed))
            }
            publish(hits.mapNotNull { hit ->
                when {
                    hit !is MusicSearchHit.Recording -> hit
                    hit.cataloguePlayable == false -> null
                    hit.externalOnly -> hit.copy(availability = SearchAvailability.EXTERNAL_ONLY)
                    else -> if (hit.availability == SearchAvailability.LOCAL_VERIFIED) hit
                    else if (isTrackUnavailable(hit.track.id)) hit.copy(
                        temporaryUnverified = false,
                        availability = SearchAvailability.UNAVAILABLE,
                    )
                    else hit.copy(
                        temporaryUnverified = hit.cataloguePlayable != true,
                        availability = if (hit.cataloguePlayable == true) SearchAvailability.CATALOG_PLAYABLE else SearchAvailability.UNVERIFIED)
                }
            })
        }

        suspend fun page(
            provider: String,
            phrase: String,
            kind: CatalogKind?,
            cursor: String?,
            reportFailure: Boolean = true,
        ): SearchPage<MusicSearchHit>? {
            val key = SearchPageCache.Key(provider, phrase, kind, cursor,
                if (provider == "spotify") spotifyRevision() else 0)
            pageCache.get(key)?.let { publishLock.withLock { cacheHits++ }; return it }
            if (!budget.page()) return null
            val loader = primary.firstOrNull { it.first == provider }?.second
            val timeout = if (provider in setOf("youtube", "soundcloud", "deezer", "spotify")) 4_000L else 2_500L
            val result = load(provider, timeout, reportFailure) {
                if (loader != null) loader(phrase, kind, cursor)
                else SearchPage<MusicSearchHit>(searchRemoteTracks(provider, phrase).map {
                    MusicSearchHit.Recording(it, externalOnly = provider == "hitmos", recordingIds = SearchRecordingIdentityCache.get(it.id))
                })
            }
            if (result != null) pageCache.put(key, result)
            return result
        }

        suspend fun runPage(provider: String, phrase: String, kind: CatalogKind?, cursor: String? = null,
                            previous: SearchCursor? = null, initial: Boolean = true): List<MusicSearchHit> {
            val response = page(provider, phrase, kind, cursor, initial) ?: return emptyList()
            val scorer = if (phrase == term) ranker else SmartSearchRanker(phrase)
            val hits = if (originalOnly) response.results else response.results.filter(scorer::isRelevant)
            publishRemote(hits)
            val next = response.next?.takeIf { it.isNotBlank() && it != cursor }?.let {
                SearchCursor(provider, phrase, kind, it)
            }
            if (previous != null || next != null) send(SearchBatch.Continuation(previous, next))
            return hits
        }

        suspend fun verifyLeaders() {
            if (!online || cursors.isNotEmpty()) return

            val hits = snapshot()
            val groups = ranker.recordingGroups(hits)
            for (group in groups) {
                for (member in group.members) {
                    if (SearchSourcePolicy.localOnly(member.track.source)) continue
                    rememberAlternatives(member.track, group.members.map { it.track })
                }
            }
            if (originalOnly) return
            val candidates = ranker.rank(hits, lyricsOnly = lyricsOnly).filterIsInstance<MusicSearchHit.Recording>()
                .filter { !it.externalOnly && !SearchSourcePolicy.localOnly(it.track.source) &&
                    it.track.localUri.isBlank() && it.availability != SearchAvailability.LOCAL_VERIFIED && (it.lyricsMatch || ranker.score(it) >= 900) }
                .take(5)
            if (candidates.isEmpty()) return
            if (!lyricsOnly) delay((started + 900 - System.nanoTime() / 1_000_000L).coerceAtLeast(0))
            var confirmedLeaders = 0
            for (hit in candidates) {
                if (budget.remaining() < 500) break
                audioChecks++
                val verified = load(null, minOf(5_500L, budget.remaining()), false) {
                    searchProbeSlots.withPermitCompat { warmAudio(hit.track, quality) }
                }
                if (verified != null) {
                    onTrackAvailabilityResolved(hit.track.id, TrackAvailability.AVAILABLE)
                    publish(listOf(hit.copy(cataloguePlayable = true, temporaryUnverified = false,
                        availability = SearchAvailability.STREAM_VERIFIED)))
                    // Confirm up to two leaders to avoid excessive audio traffic.
                    if (++confirmedLeaders >= 2) break
                } else {
                    val unavailable = isTrackUnavailable(hit.track.id)
                    publish(listOf(hit.copy(
                        cataloguePlayable = if (unavailable) false else null,
                        temporaryUnverified = !unavailable,
                        availability = if (unavailable) SearchAvailability.UNAVAILABLE else SearchAvailability.TEMPORARY_FAILURE,
                    )))
                }
            }
        }

        suspend fun publishLyricHits(matches: List<MusicSearchHit.Recording>) {
            for (hit in matches) {
                if (hit.availability == SearchAvailability.LOCAL_VERIFIED) publish(listOf(hit), local = true, appendLocal = true)
                else if (!SearchSourcePolicy.localOnly(hit.track.source)) publishRemote(listOf(hit))
            }
        }

        suspend fun searchOnlineLyrics() {
            val attempted = java.util.concurrent.ConcurrentHashMap.newKeySet<Triple<String, String, Long>>()
            val resolved = AtomicInteger()
            suspend fun verify(matches: List<OnlineLyricMatch>) = coroutineScope {
                for (match in matches.take(4)) {
                    val metadata = match.metadata
                    if (!attempted.add(Triple(searchText(metadata.title), searchText(metadata.artist), metadata.durationMs / 4_000))) continue
                    if (resolved.get() >= 4 || !budget.auxiliary()) break
                    launch {
                        val track = load(null, 5_000, lyricsOnly) { resolveLyricsMetadata(metadata) } ?: return@launch
                        resolved.incrementAndGet()
                        publishLyricHits(listOf(MusicSearchHit.Recording(track, lyricsMatch = true,
                            lyricsConfidence = match.confidence, lyricEvidence = match.evidence,
                            recordingIds = SearchRecordingIds.from(metadata.isrc, metadata.mbid))))
                    }
                }
            }
            if (budget.auxiliary()) verify(load(null, 4_000, lyricsOnly) { onlineLyricsSearch.lrcRed(term) }.orEmpty())
            if (resolved.get() != 0) return
            coroutineScope {
                launch {
                    if (budget.auxiliary()) verify(load(null, 4_000, false) {
                        onlineLyricsSearch.lrcRed(term, anchorOnly = true)
                    }.orEmpty())
                }
                launch {
                    if (!budget.auxiliary()) return@launch
                    val ids = load(null, 4_000, lyricsOnly) { onlineLyricsSearch.unisonCandidates(term) }.orEmpty()
                    for (id in ids) {
                        if (resolved.get() >= 4 || !budget.auxiliary()) break
                        val match = load(null, 4_000, lyricsOnly) { onlineLyricsSearch.unisonMatch(term, id) }
                        if (match != null) verify(listOf(match))
                    }
                }
            }
        }

        suspend fun validateBestArtist() {
            if (!budget.auxiliary()) return
            val outcome = load(null, minOf(5_500L, budget.remaining()), false) {
                artistBestResultResolver.resolve(term, snapshot(), online, artistVerdicts.toMap())
            } ?: return
            if (mergeArtistVerdicts(artistVerdicts, outcome.verdicts) || outcome.addedHits.isNotEmpty()) {
                publish(outcome.addedHits)
                send(SearchBatch.Results(emptyList(), artistVerdicts = artistVerdicts.toMap()))
            }
        }

        suspend fun runSearch() = coroutineScope {
            if (lyricsOnly) {
                if (!lyricsQueryIsSearchable(term)) return@coroutineScope
                val cached = launch {
                    publishLyricHits(load(null, 9_000, true) {
                        findLyricTracks(term, online, downloadedBytes, true)
                    }.orEmpty())
                }
                if (online) searchOnlineLyrics()
                cached.join()
                verifyLeaders()
                return@coroutineScope
            }
            if (cursors.isNotEmpty()) {
                for (cursor in cursors.distinct()) launch {
                    if (cursor.provider == "local") {
                        val offset = cursor.token.toIntOrNull()?.takeIf { it in 24..192 && it % 24 == 0 } ?: return@launch
                        val results = load(null, 7_000, true) {
                            searchLocalResults(term, originalOnly, !online, downloadedBytes, offset)
                        } ?: return@launch
                        publish(results, local = true)
                        val next = if (results.filterIsInstance<MusicSearchHit.Recording>().size >= 24 && offset < 192)
                            cursor.copy(token = (offset + 24).toString()) else null
                        send(SearchBatch.Continuation(cursor, next))
                        return@launch
                    }
                    if (!onlineFan) return@launch
                    if (primary.none { it.first == cursor.provider }) return@launch
                    runPage(cursor.provider, cursor.query, cursor.kind, cursor.token, previous = cursor)
                }
                return@coroutineScope
            }

            val local = launch {
                load(null, 10_000, true) { searchLocalResults(term, originalOnly, !online, downloadedBytes, 0) }
                    ?.let { rows ->
                        publish(rows, local = true)
                        if (rows.filterIsInstance<MusicSearchHit.Recording>().size >= 24)
                            send(SearchBatch.Continuation(null, SearchCursor("local", term, null, "24")))
                    }
            }
            if (!onlineFan) {
                local.join()
                return@coroutineScope
            }

            // Start the high-value track searches first. Other categories are added
            // in intent order; reserve lower-priority slots at SearchProviderBudget.
            val primaries = buildList {
                for (kind in plan.sections) for ((provider, _) in primary) {
                    add(async(start = CoroutineStart.UNDISPATCHED) { runPage(provider, term, kind) })
                }
                for (provider in plan.primaryExtras) {
                    add(async(start = CoroutineStart.UNDISPATCHED) { runPage(provider, term, null) })
                }
            }
            val lyricCache = if (!originalOnly && lyricsQueryLooksLikeFragment(term)) launch {
                publishLyricHits(load(null, 4_000, false) {
                    findLyricTracks(term, false, downloadedBytes, false)
                }.orEmpty())
            } else null
            primaries.awaitAll()
            local.join()

            val primaryPlaylists = snapshot().filterIsInstance<MusicSearchHit.Playlist>()
                .count { it.source != "local" && ranker.isRelevant(it) }
            if (primaryPlaylists < 3 && budget.page()) launch {
                val hits = load(null, 2_500, false) { deezerPlaylists.searchPage(term, 25, 0).items }.orEmpty()
                publish(if (originalOnly) hits else hits.filter(ranker::isRelevant))
            }

            val evidence = snapshot()
            val strong = ranker.hasStrongMatch(evidence)
            val usableRecording = evidence.filterIsInstance<MusicSearchHit.Recording>().any {
                ranker.score(it) >= 900 && it.cataloguePlayable == true && !it.externalOnly
            }
            if (!strong || !usableRecording) {
                coroutineScope {
                    for (provider in listOf("itunes", "lmusic", "hitmos")) launch {
                        runPage(provider, term, null, initial = false)
                    }
                }
            }
            if (!originalOnly && !ranker.hasStrongMatch(snapshot())) {
                val variants = SmartSearchText.variants(term)
                val repaired = variants.firstOrNull {
                    it.kind == SmartSearchText.VariantKind.KEYBOARD_LAYOUT && it.confidence >= .9
                }
                val composed = repaired?.let { variant ->
                    SmartSearchText.variants(variant.text).firstOrNull {
                        it.kind in setOf(SmartSearchText.VariantKind.ALIAS, SmartSearchText.VariantKind.TRANSLITERATION)
                    }?.text
                }
                val alternatives = (variants.filter { it.kind == SmartSearchText.VariantKind.ALIAS }.map { it.text } +
                    secondRoundAlternatives(term, ranker.suggestedQuery(snapshot()), repaired?.text,
                        composed, variants)).distinctBy(SmartSearchText::normalize).take(2)
                var reformulations = 0
                for (alternative in alternatives) {
                    reformulations++
                    // Reserve calls for both spellings before allowing category expansion.
                    coroutineScope {
                        for ((provider, _) in primary) launch {
                            runPage(provider, alternative, null, initial = false)
                        }
                    }
                    val alternativeRanker = SmartSearchRanker(alternative)
                    if (ranker.hasStrongMatch(snapshot()) || alternativeRanker.hasStrongMatch(snapshot())) {
                        if (alternativeRanker.hasStrongMatch(snapshot())) {
                            coroutineScope {
                                for (kind in plan.sections.filterNotNull()) for ((provider, _) in primary) launch {
                                    runPage(provider, alternative, kind, initial = false)
                                }
                            }
                        }
                        break
                    }
                }
                if (!ranker.hasStrongMatch(snapshot()) && SearchIntent.shouldSearchLyrics(term, strongMetadata = false)) {
                    launch { searchOnlineLyrics() }
                }
                if (reformulations < 2 && !ranker.hasStrongMatch(snapshot()) && budget.remaining() > 2_000 && budget.auxiliary()) {
                    // A small correction hint is useful without creating a catalogue-only artist card.
                    val hint = load(null, 1_500, false) { metadataHint(term) }
                    if (hint != null && budget.remaining() > 500) {
                        for ((provider, _) in primary) launch { runPage(provider, hint, null, initial = false) }
                    }
                }
            }
            lyricCache?.join()
            validateBestArtist()
            if (!originalOnly) {
                val results = snapshot()
                val suggestion = ranker.suggestedQuery(results)
                    ?: SmartSearchText.variants(term).firstOrNull { variant ->
                        variant.kind == SmartSearchText.VariantKind.ALIAS &&
                            SmartSearchRanker(variant.text).hasStrongMatch(results)
                    }?.text
                suggestion?.let { send(SearchBatch.Results(emptyList(), suggestedQuery = it)) }
            }
            verifyLeaders()
        }

        val completed = withTimeoutOrNull(budget.remaining().coerceAtLeast(1)) {
            runSearch()
            true
        } ?: false
        if (!completed) send(SearchBatch.Unavailable)
        val (pages, auxiliary) = budget.counts()
        onMetrics(SearchMetrics(firstLocalMs, firstNetworkMs, firstPublishedMs, elapsed(), pages, auxiliary, audioChecks, cacheHits, completed))
    }.flowOn(Dispatchers.IO + SearchTransport)
}

private suspend fun <T> Semaphore.withPermitCompat(action: suspend () -> T): T {
    acquire()
    try { return action() } finally { release() }
}
