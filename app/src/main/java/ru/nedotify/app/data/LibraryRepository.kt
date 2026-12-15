package ru.nedotify.app.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private val searchWhitespace = Regex("\\s+")

/**
 * Builds the second-round alternative queries in priority order
 * (suggested -> keyboard-repair -> composed -> transliteration variants -> other variants),
 * capped at three. A transliteration variant is always guaranteed a slot: when the
 * first three slots are taken by higher-priority alternatives, the last slot is
 * reserved for the first transliteration instead of the third priority entry.
 */
internal fun secondRoundAlternatives(
    term: String,
    suggested: String?,
    repaired: String?,
    composed: String?,
    variants: List<SmartSearchText.Variant>,
): List<String> {
    val normalizedTerm = SmartSearchText.normalize(term)
    val transliterations = variants
        .filter { it.kind == SmartSearchText.VariantKind.TRANSLITERATION }
        .map { it.text }
    val ordered = (listOfNotNull(suggested, repaired, composed) + transliterations + variants.map { it.text })
        .distinctBy(SmartSearchText::normalize)
        .filter { SmartSearchText.normalize(it) != normalizedTerm }
    val selected = ordered.take(3).toMutableList()
    val selectedNormalized = selected.map(SmartSearchText::normalize)
    val missingTransliteration = if (transliterations.any { SmartSearchText.normalize(it) in selectedNormalized }) {
        null
    } else {
        transliterations.firstOrNull { SmartSearchText.normalize(it) != normalizedTerm }
    }
    if (missingTransliteration != null) {
        if (selected.size < 3) selected.add(missingTransliteration) else selected[selected.lastIndex] = missingTransliteration
    }
    return selected
}

class LibraryRepository(val context:Context,val dao:LibraryDao,val preferences:Preferences,val network:MusicNetwork) {
    val audioSettings=AudioSettingsStore(context)
    val providers=ProviderConnections(context,network.http)
    val desktopImport=DesktopLibraryImport(context)
    val soundCloud=SoundCloudClient(network, clientIdCacheFile = java.io.File(context.filesDir, "soundcloud-client-id.txt"))
    val youtube=InnerTubeClient(network)
    private val extraSources = ExtraTrackSources(network, providers)
    val musicCatalog = MusicCatalogRepository(context, dao, preferences, soundCloud, youtube)
    internal val vk = VkPlaylistClient(network)
    internal val playlistLinks = PlaylistLinkImporter(this)
    private val localScanLock = Mutex()
    private val localScanProgress = MutableStateFlow<Int?>(null)
    val localScanState = localScanProgress.asStateFlow()
    internal val manualLyricsStore = ManualLyricsStore(java.io.File(context.filesDir, "lyrics_manual"))
    val lyrics = LyricsClient(
        network,
        disk = LyricsDiskCache(java.io.File(context.filesDir, "lyrics")),
        fallback = LyricsCascade(network)::lookup,
        manual = manualLyricsStore,
    )
    internal val manualLyricsClient = ManualLyricsClient(network)
    internal val lyricsTranslationCache = LyricsTranslationCache(java.io.File(context.filesDir, "lyrics_translations"))
    internal val lyricsTranslator = LyricsTranslator(network, lyricsTranslationCache)
    private val resolverScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val searchProbeSlots = Semaphore(4)
    private val searchProviderBudget = SearchProviderBudget()
    private val artistBestResultResolver by lazy {
        ArtistBestResultResolver(
            sources = musicCatalog.artistCatalogSources(searchProviderBudget),
            probeCache = musicCatalog.artistProbeCache,
        )
    }
    val catalogImport by lazy {CatalogImportController.create(this)}
    internal val discoveryEngine by lazy { DiscoveryEngine(this) }
    private val libraryWrites by lazy {LibraryWrites(::track,dao::rememberSession,{id->
        preferences.excludeLocalTrack(id,true)
        try {invalidate(id);dao.deleteTrack(id)}
        catch(error:Throwable){preferences.excludeLocalTrack(id,false);throw error}
    },dao::remember)}
    /** The restore shares the fence with the checkpoint and the removal of a track. */
    val backups by lazy {LibraryBackupStorage(context,dao,preferences){ block -> libraryWrites.guarded(block) }}
    private class PendingVerification(val track: Track, var refs: Int = 1, @Volatile var fallback: Track? = null)
    private val pendingVerification = mutableMapOf<String, PendingVerification>()
    private val streams=StreamCache(resolverScope) {key ->
        val parts=key.split('|',limit=4);val id=parts[0];val quality=parts.getOrElse(1){"high"}
        val pending = synchronized(pendingVerification) { pendingVerification[id] }
        val saved = track(id)
        val track = saved ?: pending?.track ?: throw SourceFailure("Трек отсутствует в очереди")
        resolveRemote(
            track,
            quality,
            parts.getOrNull(2)?.takeIf { it.isNotBlank() },
            rememberFallback = saved != null,
            onVerifiedFallback = { candidate -> pending?.fallback = candidate },
        )
    }
    private fun acquirePendingVerification(track: Track): PendingVerification = synchronized(pendingVerification) {
        val current = pendingVerification[track.id]
        if (current != null) {
            current.refs++
            current
        } else {
            PendingVerification(track).also { pendingVerification[track.id] = it }
        }
    }
    private fun releasePendingVerification(trackId: String, entry: PendingVerification) = synchronized(pendingVerification) {
        if (--entry.refs <= 0 && pendingVerification[trackId] === entry) {
            pendingVerification.remove(trackId)
        }
    }
    private val resolutionCoordinator by lazy {
        StreamResolutionCoordinator(
            isOffline = { preferences.appearance.first().offline },
            currentQuality = { audioSettings.settings.first().quality },
            yandexScope = { providers.yandexScope(allowGuest = true) },
            soundCloudNeedsClientId = { soundCloud.needsClientId() },
            searchTracks = ::searchRemoteTracks,
            resolveDirect = ::resolveDirectStream,
            resolveSoundCloudRenditions = { recording, quality ->
                soundCloud.renditions(recording, quality, preferHls = quality == "high")
            },
            resolveSoundCloudRendition = soundCloud::resolve,
            providerMappings = dao::providerMappings,
            putProviderMapping = dao::putProviderMapping,
            deleteProviderMapping = dao::deleteProviderMapping,
            freshStream = streams::fresh,
            invalidateStream = streams::invalidate,
            resolveYandexPlan = providers.yandex::resolutionPlan,
            resolveYandexVariant = { variant, expectedMs ->
                providers.yandex.resolveVariant(variant, expectedMs, network::probeYandexMp3Duration)
            },
        )
    }

    private suspend fun resolveRemote(track:Track,quality:String="high",expectedScope:String?=null,
        budgetMillis:Long=RESOLUTION_BUDGET_MS,deadlineMessage:String=RESOLUTION_DEADLINE_MESSAGE,
        rememberFallback:Boolean = true, failedSource:String?=null,
        onVerifiedFallback: (Track) -> Unit = {}):ResolvedStream =
        resolutionCoordinator.resolveRemote(
            track = track,
            quality = quality,
            expectedScope = expectedScope,
            budgetMillis = budgetMillis,
            deadlineMessage = deadlineMessage,
            rememberFallback = rememberFallback,
            failedSource = failedSource,
            onVerifiedFallback = onVerifiedFallback,
        )

    internal suspend fun resolveWaveAudio(track: Track, allowedSources: Set<String>): ResolvedStream? {
        if (allowedSources.isEmpty() || preferences.appearance.first().offline) return null
        val quality = audioSettings.settings.first().quality
        return resolutionCoordinator.resolveRemote(track, quality, budgetMillis = 12_000,
            rememberFallback = false, allowedAudioSources = allowedSources, acceptStream = { stream ->
                val origin = stream.url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor)
                origin != null && origin in allowedSources &&
                    withTimeoutOrNull(2_800) { network.confirmWaveAudio(stream, origin) } == true
            }).copy(requestedQuality = quality)
    }

    internal suspend fun prepareYandexCatalogTrack(item: CatalogTrack): Track =
        resolutionCoordinator.prepareYandexCatalogTrack(item, providers.yandex.playable(item))

    internal suspend fun searchExtra(source: String, query: String): List<Track> = extraSources.search(source, query)

    internal suspend fun probePlaylistTrack(track: Track) {
        if (track.localUri.isNotBlank()) return
        resolveRemote(track, audioSettings.settings.first().quality, rememberFallback = false)
    }

    internal suspend fun searchPlaylistReplacement(query: String): List<Track> = coroutineScope {
        val term = query.trim().take(200)
        if (term.isEmpty()) return@coroutineScope emptyList()
        val candidates = listOf("youtube", "soundcloud").map { source ->
            async {
                try {
                    withTimeoutOrNull(7_000) { searchProviderBudget.request(source) { search(source = source, query = term) } }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
        }.awaitAll().filterNotNull()
        if (candidates.isEmpty()) throw SourceFailure("Музыкальные источники недоступны. Повторите поиск")
        val ranker = SmartSearchRanker(term)
        val hits = candidates.flatten().map { MusicSearchHit.Recording(it) }.filter(ranker::isRelevant)
        ranker.rank(hits).filterIsInstance<MusicSearchHit.Recording>().map { it.track }.take(12)
    }

    private suspend fun searchRemoteTracks(source: String, query: String): List<Track> = when (source) {
        "youtube" -> youtube.search(query)
        "soundcloud" -> soundCloud.search(query)
        else -> extraSources.search(source, query)
    }

    private suspend fun resolveDirectStream(track: Track, source: String, quality: String): ResolvedStream = when (source) {
        "soundcloud" -> soundCloud.resolve(track, quality)
        "youtube" -> youtube.resolve(track, quality)
        "yandex" -> providers.yandex.resolve(track, network::probeYandexMp3Duration)
        "lmusic" -> extraSources.resolveLMusic(track.sourceId, track.durationMs)
        "vk" -> vk.resolve(track)
        else -> throw SourceFailure("Неизвестный источник")
    }

    /** Resolves a download URL without saving an untested provider match. */
    suspend fun resolveForDownload(track: Track): ResolvedStream =
        resolutionCoordinator.resolveDownload(track, canTryNext = { false }, rememberFallback = false) {}

    /** Advances to the next rendition or recording when the transfer rejects a candidate. */
    internal suspend fun downloadWithCandidates(
        track: Track,
        canTryNext: (Exception) -> Boolean,
        quality: String? = null,
        hasTransferProgress: () -> Boolean = { false },
        transfer: suspend (ResolvedStream) -> Unit,
    ): ResolvedStream = resolutionCoordinator.resolveDownload(
        track = track,
        canTryNext = canTryNext,
        rememberFallback = true,
        hasTransferProgress = hasTransferProgress,
        qualityOverride = quality,
        transfer = transfer,
    )
    suspend fun invalidate(id:String) {
        streams.invalidateMatching {it.startsWith("$id|")}
        vk.invalidateStream(id)
    }
    suspend fun logoutProvider(provider:String) {
        providers.logout(provider)
        if(provider=="yandex")streams.invalidateMatching {it.startsWith("yandex:")}
    }
    suspend fun offline(value:Boolean) {preferences.offline(value);if(value){streams.cancelAll();soundCloud.cancelPending()}}

    internal fun searchEverywhere(query: String, offline: Boolean, downloadedBytes: (String) -> Long) =
        searchEverywhere(query, offline, originalOnly = false, downloadedBytes = downloadedBytes)

    internal fun searchEverywhere(
        query: String,
        offline: Boolean,
        originalOnly: Boolean,
        cursors: List<SearchCursor> = emptyList(),
        lyricsOnly: Boolean = false,
        downloadedBytes: (String) -> Long,
    ) = channelFlow {
        val term = query.trim().replace(searchWhitespace, " ")
        if (term.isEmpty() || query.length > 200 || query.any { it.isISOControl() && it !in "\r\n\t" })
            throw SourceFailure("Укажите поисковый запрос до 200 символов")
        val online = !offline && !preferences.appearance.first().offline
        // The online fan runs from two characters; a one-character query is
        // served by the local library alone (which works from one character).
        val onlineFan = online && term.length >= 2
        val quality = if (online) audioSettings.settings.first().quality else "high"
        val ranker = SmartSearchRanker(term)
        val verification = ConcurrentHashMap.newKeySet<String>()
        val probeCounts = ConcurrentHashMap<String, AtomicInteger>()
        val published = java.util.concurrent.ConcurrentLinkedQueue<MusicSearchHit>()
        val probes = java.util.concurrent.ConcurrentLinkedQueue<Job>()
        val artistVerdicts = ConcurrentHashMap<CatalogKey, ArtistCatalogVerdict>()
        val artistResolveLock = Mutex()
        val localSnapshot = java.util.concurrent.atomic.AtomicReference<List<MusicSearchHit>>(emptyList())
        val primary = listOf("youtube" to youtube::searchMusicPage, "soundcloud" to soundCloud::searchMusicPage)
        val sections = listOf(null, CatalogKind.ARTIST, CatalogKind.ALBUM, CatalogKind.PLAYLIST)

        suspend fun <T> load(
            provider: String?,
            timeout: Long,
            reportFailure: Boolean,
            request: suspend () -> T,
        ): T? = try {
            if (provider == null) withTimeout(timeout) { request() }
            else searchProviderBudget.request(provider, timeout) { request() }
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

        suspend fun publish(
            hits: List<MusicSearchHit>,
            verdicts: Map<CatalogKey, ArtistCatalogVerdict> = emptyMap(),
        ) {
            if (hits.isEmpty() && verdicts.isEmpty()) return
            if (hits.isNotEmpty()) published.addAll(hits)
            send(SearchBatch.Results(hits, artistVerdicts = verdicts))
        }

        suspend fun resolveAndPublishArtists(pendingArtists: List<MusicSearchHit> = emptyList()) {
            artistResolveLock.withLock {
                val combined = localSnapshot.get() + published.toList() + pendingArtists
                val outcome = if (combined.isEmpty()) ArtistResolutionOutcome.EMPTY
                else artistBestResultResolver.resolve(
                    query = term,
                    hits = combined,
                    online = online,
                    knownVerdicts = artistVerdicts.toMap(),
                )
                val merged = artistVerdicts.toMutableMap()
                val newVerdicts = if (mergeArtistVerdicts(merged, outcome.verdicts)) {
                    outcome.verdicts.filter { (key, verdict) -> artistVerdicts[key] != verdict && merged[key] == verdict }
                } else emptyMap()
                if (newVerdicts.isNotEmpty()) {
                    artistVerdicts.putAll(newVerdicts)
                }
                val hitsToSend = (pendingArtists + outcome.addedHits).distinct()
                if (hitsToSend.isNotEmpty() || newVerdicts.isNotEmpty()) {
                    publish(hitsToSend, newVerdicts)
                }
            }
        }

        suspend fun publishHits(hits: List<MusicSearchHit>, checkAudio: Boolean = false) {
            if (hits.isEmpty()) return
            if (!checkAudio) {
                publish(hits)
                return
            }
            val (ready, verify) = hits.filterNot { it is MusicSearchHit.Recording && it.cataloguePlayable == false }
                .partition { it !is MusicSearchHit.Recording || it.cataloguePlayable == true || it.externalOnly }
            publish(ready)
            val pending = verify.filterIsInstance<MusicSearchHit.Recording>().sortedByDescending(ranker::score)
                .filter { verification.add(it.track.id) }
            if (pending.isEmpty()) return

            // Initial cards stay actionable. Only the best few unresolved records per source
            // receive proactive confirmation. Other audio is verified if selected.
            val (probe, onDemand) = pending.partition {
                probeCounts.getOrPut(it.track.source) { AtomicInteger() }.getAndIncrement() < 2
            }
            publish(onDemand.map {
                it.copy(temporaryUnverified = true)
            })
            probes.add(launch(Dispatchers.IO) {
                publishAvailableSearchHits(probe, searchProbeSlots, probe = { track ->
                    val probeScope = if (track.source == "yandex") providers.yandexScope(allowGuest = true) else null
                    val key = streamKey(track, quality, probeScope)
                    if (!streams.hasFresh(key)) {
                        val budget = if (catalogueAudioSources(track.source).size > 1) CATALOGUE_PROBE_BUDGET_MS
                            else SEARCH_PROBE_BUDGET_MS
                        resolveRemote(track, quality, expectedScope = probeScope, budgetMillis = budget, rememberFallback = false)
                    }
                    track
                }, publish = { publish(it) })
            })
        }

        suspend fun publishLyricHits(matches: List<MusicSearchHit.Recording>) {
            val (known, additional) = matches.partition { it.track.id in verification }
            publishHits(known.map { it.copy(temporaryUnverified = true) })
            publishHits(additional, checkAudio = online)
        }

        suspend fun searchOnlineLyrics() {
            val attempted = java.util.concurrent.ConcurrentHashMap.newKeySet<Triple<String, String, Long>>()
            val resolved = AtomicInteger()
            suspend fun verify(matches: List<OnlineLyricMatch>) = coroutineScope {
                val candidates = matches.asSequence().filter { match ->
                    val metadata = match.metadata
                    attempted.add(Triple(searchText(lyricRemasterSuffix.replace(metadata.title, "")),
                        searchText(metadata.artist), metadata.durationMs / 4_000))
                }.take(4).toList()
                for (match in candidates) launch {
                    if (resolved.get() >= 4) return@launch
                    val track = load(null, 7_000, lyricsOnly) { resolveLyricsMetadata(match.metadata) } ?: return@launch
                    resolved.incrementAndGet()
                    publishLyricHits(listOf(MusicSearchHit.Recording(track, lyricsMatch = true,
                        lyricsConfidence = match.confidence, lyricEvidence = match.evidence)))
                }
            }
            val primaryMatches = load(null, 4_000, lyricsOnly) { onlineLyricsSearch.lrcRed(term) }.orEmpty()
            verify(primaryMatches)
            if (resolved.get() == 0) coroutineScope {
                launch {
                    verify(load(null, 4_000, false) { onlineLyricsSearch.lrcRed(term, anchorOnly = true) }.orEmpty())
                }
                launch {
                    val ids = load(null, 4_000, lyricsOnly) { onlineLyricsSearch.unisonCandidates(term) }.orEmpty()
                    for (id in ids) {
                        if (resolved.get() >= 4) break
                        val match = load(null, 4_000, lyricsOnly) { onlineLyricsSearch.unisonMatch(term, id) }
                        if (match != null) verify(listOf(match))
                    }
                }
            }
        }

        if (lyricsOnly) {
            if (!lyricsQueryIsSearchable(term)) return@channelFlow
            launch {
                val matches = load(null, 9_000, true) {
                    findLyricTracks(term, online, downloadedBytes, explicit = true)
                }.orEmpty()
                publishLyricHits(matches)
            }
            if (online) load(null, 22_000, true) { searchOnlineLyrics() }
            return@channelFlow
        }

        if (cursors.isNotEmpty()) {
            coroutineScope {
                for (cursor in cursors) launch {
                    if (!onlineFan) return@launch
                    val searchPage = primary.firstOrNull { it.first == cursor.provider }?.second ?: return@launch
                    val page = load(cursor.provider, 8_000, true) {
                        searchPage(cursor.query, cursor.kind, cursor.token)
                    } ?: return@launch
                    val pageRanker = SmartSearchRanker(cursor.query)
                    publishHits(if (originalOnly) page.results else page.results.filter(pageRanker::isRelevant), checkAudio = true)
                    val next = page.next?.takeIf { it != cursor.token }?.let { cursor.copy(token = it) }
                    send(SearchBatch.Continuation(cursor, next))
                }
            }
            return@channelFlow
        }

        suspend fun remoteRound(
            phrase: String,
            kinds: List<CatalogKind?>,
            initial: Boolean,
        ): List<MusicSearchHit> = coroutineScope {
            val phaseRanker = if (initial) ranker else SmartSearchRanker(phrase)
            val playlistProviderFailed = java.util.concurrent.atomic.AtomicBoolean(false)
            val playlistTasks = mutableListOf<Deferred<List<MusicSearchHit>>>()
            val deferredArtistFlush = initial && CatalogKind.ARTIST in kinds
            val artistLock = Mutex()
            val stagedArtists = mutableListOf<MusicSearchHit>()
            var initialArtistsFlushed = false
            val firstArtistArrived = CompletableDeferred<Unit>()
            val artistTasks = mutableListOf<Deferred<List<MusicSearchHit>>>()
            val tasks = buildList {
                for (kind in kinds) for ((provider, searchPage) in primary) {
                    val task = async(start = CoroutineStart.UNDISPATCHED) {
                        val hits = mutableListOf<MusicSearchHit>()
                        var cursor: String? = null
                        val seenCursors = mutableSetOf<String>()
                        repeat(if (initial && originalOnly) 3 else 1) { pageIndex ->
                            val timeout = if (pageIndex > 0) 3_000L else if (initial) 12_000L else 5_000L
                            val page = load(provider, timeout, initial) { searchPage(phrase, kind, cursor) }
                            if (page == null) {
                                if (kind == CatalogKind.PLAYLIST) playlistProviderFailed.set(true)
                                return@async hits
                            }
                            hits += page.results
                            val filtered = if (originalOnly) page.results else page.results.filter(phaseRanker::isRelevant)
                            if (deferredArtistFlush && kind == CatalogKind.ARTIST && pageIndex == 0) {
                                val publishImmediately = artistLock.withLock {
                                    if (!initialArtistsFlushed) {
                                        stagedArtists += filtered
                                        false
                                    } else true
                                }
                                firstArtistArrived.complete(Unit)
                                if (publishImmediately) {
                                    resolveAndPublishArtists(filtered)
                                }
                            } else {
                                publishHits(filtered, checkAudio = true)
                            }
                            cursor = page.next?.takeIf(seenCursors::add) ?: return@async hits
                        }
                        cursor?.let { send(SearchBatch.Continuation(null, SearchCursor(provider, phrase, kind, it))) }
                        hits
                    }
                    if (kind == CatalogKind.PLAYLIST) playlistTasks += task
                    if (deferredArtistFlush && kind == CatalogKind.ARTIST) artistTasks += task
                    add(task)
                }
                if (deferredArtistFlush) add(async(start = CoroutineStart.UNDISPATCHED) {
                    // Wait for the primary artist providers to converge (bounded grace after
                    // the first arrives so a slow provider never stalls results), then verify
                    // the Best Result artist once before publishing to prevent UI flickering.
                    withTimeoutOrNull(3_500L) {
                        val anyDone = launch {
                            artistTasks.forEach { it.join() }
                            firstArtistArrived.complete(Unit)
                        }
                        firstArtistArrived.await()
                        withTimeoutOrNull(1_200L) { anyDone.join() }
                        anyDone.cancel()
                    }
                    val batch = artistLock.withLock {
                        initialArtistsFlushed = true
                        stagedArtists.toList().also { stagedArtists.clear() }
                    }
                    if (batch.isNotEmpty()) {
                        resolveAndPublishArtists(batch)
                    }
                    emptyList<MusicSearchHit>()
                })
                if (initial) for (provider in extraSearchSources) add(async(start = CoroutineStart.UNDISPATCHED) {
                    val hits = load(provider, 12_000, true) {
                        searchRemoteTracks(provider, phrase).map {
                            MusicSearchHit.Recording(it, externalOnly = provider == "hitmos")
                        }
                    }.orEmpty()
                    publishHits(if (originalOnly) hits else hits.filter(phaseRanker::isRelevant), checkAudio = true)
                    hits
                })
                // Deezer playlists are reserve-only: this runs solely on the initial
                // round (which the caller launches only when onlineFan) and only when
                // the PLAYLIST section is part of the round. It waits for the primary
                // playlist tasks, then skips the request entirely when they already
                // produced at least 3 relevant playlists and neither provider failed.
                // The cursors/load-more path returns before remoteRound, so it never
                // reaches Deezer; the initial page (limit 25) is its whole contribution.
                // load(null, ...) is a plain timeout here: the Deezer client owns the
                // shared "deezer" budget permit itself, so nesting two budget
                // requests for the same single-permit provider would deadlock.
                // reportFailure=false keeps a Deezer failure from sending Unavailable.
                if (initial && CatalogKind.PLAYLIST in kinds) add(async(start = CoroutineStart.UNDISPATCHED) {
                    val primaryPlaylists = playlistTasks.awaitAll().flatten()
                    val relevantPlaylists = primaryPlaylists.filterIsInstance<MusicSearchHit.Playlist>()
                        .count(phaseRanker::isRelevant)
                    if (relevantPlaylists >= 3 && !playlistProviderFailed.get()) return@async emptyList<MusicSearchHit>()
                    val hits = load(null, 8_000, false) {
                        deezerPlaylists.searchPage(phrase, limit = 25, index = 0).items
                    }.orEmpty()
                    val deezerHits = if (originalOnly) hits else hits.filter(phaseRanker::isRelevant)
                    publishHits(deezerHits, checkAudio = false)
                    deezerHits
                })
            }
            tasks.awaitAll().flatten()
        }

        val local = async {
            val hits = load(null, 12_000, true) { searchLocalResults(term, originalOnly, offline, downloadedBytes) }
            if (hits != null) {
                localSnapshot.set(hits)
                send(SearchBatch.Results(hits, local = true))
            }
            hits.orEmpty()
        }
        val lyricsTask = if (online && !originalOnly && lyricsQueryLooksLikeFragment(term)) launch(Dispatchers.IO) {
            val matches = load(null, 5_000, false) { findLyricTracks(term, online, downloadedBytes) }.orEmpty()
            publishLyricHits(matches)
        } else null

        val raw = if (onlineFan) remoteRound(term, sections, initial = true) else emptyList()
        val localHits = local.await()
        resolveAndPublishArtists()
        if (originalOnly) return@channelFlow
        if (ranker.hasExactMatch(raw)) probes.toList().joinAll()
        val evidence = (localHits + published.filter { hit ->
            val excludedArtist = (hit as? MusicSearchHit.Catalog)?.entry?.let { entry ->
                entry is CatalogArtist && artistVerdicts[entry.key]?.excludesBestResult == true
            } == true
            !excludedArtist && (hit !is MusicSearchHit.Recording || !hit.temporaryUnverified && hit.cataloguePlayable == true)
        }).toMutableList()
        if (ranker.hasExactMatch(evidence)) {
            lyricsTask?.join()
            return@channelFlow
        }
        val onlineLyricsTask = if (online && !ranker.hasStrongMatch(raw + evidence) &&
            lyricsQueryLooksLikeFragment(term) && SmartSearchText.normalize(term).count { it == ' ' } >= 3) {
            launch { load(null, 22_000, false) { searchOnlineLyrics() } }
        } else null
        if (onlineFan && !ranker.hasStrongMatch(evidence)) {
            val variants = SmartSearchText.variants(term)
            val repaired = variants.firstOrNull { it.kind == SmartSearchText.VariantKind.KEYBOARD_LAYOUT && it.confidence >= .9 }
            val composed = repaired?.let { variant ->
                SmartSearchText.variants(variant.text).firstOrNull {
                    it.kind in setOf(SmartSearchText.VariantKind.ALIAS, SmartSearchText.VariantKind.TRANSLITERATION)
                }?.text
            }
            val alternatives = secondRoundAlternatives(
                term = term,
                suggested = ranker.suggestedQuery(evidence),
                repaired = repaired?.text,
                composed = composed,
                variants = variants,
            )
            for ((index, alternative) in alternatives.withIndex()) {
                val kinds = if (index == 0) sections else listOf(null)
                remoteRound(alternative, kinds, initial = false)
                probes.toList().joinAll()
                resolveAndPublishArtists()
                evidence.clear()
                evidence += localHits
                evidence += published.filter { hit ->
                    val excludedArtist = (hit as? MusicSearchHit.Catalog)?.entry?.let { entry ->
                        entry is CatalogArtist && artistVerdicts[entry.key]?.excludesBestResult == true
                    } == true
                    !excludedArtist && (hit !is MusicSearchHit.Recording || hit.cataloguePlayable == true)
                }
                if (ranker.hasStrongMatch(evidence) || SmartSearchRanker(alternative).hasExactMatch(evidence)) break
            }
        }
        ranker.suggestedQuery(evidence)?.let { send(SearchBatch.Results(emptyList(), suggestedQuery = it)) }
        lyricsTask?.join()
        onlineLyricsTask?.join()
    }.flowOn(Dispatchers.IO)

    internal suspend fun searchLocalResults(
        query: String, originalOnly: Boolean, offline: Boolean, downloadedBytes: (String) -> Long,
    ): List<MusicSearchHit> = withContext(Dispatchers.IO) {
        val term = query.trim().replace(searchWhitespace, " ")
        val ranker = SmartSearchRanker(term)
        val playlists = dao.playlists().first().filter { matchesLocalSearch(term, it.playlist.name) }
        val covers = if (playlists.isEmpty()) emptyMap() else dao.playlistCovers().first().associateBy(PlaylistCover::playlistId)
        val collections = playlists.map {
            MusicSearchHit.Playlist("local", it.playlist.id, it.playlist.name,
                covers[it.playlist.id]?.coverUrl.orEmpty(), trackCount = it.count)
        } + dao.smartPlaylists().first().filter { matchesLocalSearch(term, it.name) }.map {
            MusicSearchHit.Playlist("local", it.id, it.name, smart = true)
        }
        val recordings = mutableListOf<Track>()
        var offset = 0
        do {
            ensureActive()
            val page = dao.searchPage(500, offset)
            val matching = page.filter { matchesLocalSearch(term, it.title, it.artist, it.album) }
            val byId = if (matching.isEmpty()) emptyMap() else dao.tracks(matching.map { it.id }).associateBy(Track::id)
            recordings += availableLocalTracks(matching.mapNotNull { byId[it.id] }, downloadedBytes)
            offset += page.size
        } while (page.size == 500 && recordings.size < 100)
        val exact = recordings.take(100).map { MusicSearchHit.Recording(it, cataloguePlayable = true) } +
            listOf(CatalogKind.ARTIST, CatalogKind.ALBUM).flatMap { kind ->
                musicCatalog.search(term, "local", kind) {}.map { MusicSearchHit.Catalog(it) }
            }
        val smart = if (originalOnly) emptyList()
            else {
                val exactIds = exact.filterIsInstance<MusicSearchHit.Recording>().mapTo(hashSetOf()) { it.track.id }
                smartLocalSearch(ranker, downloadedBytes).filterNot {
                    it is MusicSearchHit.Recording && it.track.id in exactIds
                }
            }
        val lyricHits = if (offline && !originalOnly && lyricsQueryLooksLikeFragment(term))
            findLyricTracks(term, online = false, downloadedBytes) else emptyList()
        exact + collections + smart + lyricHits
    }

    private val lyricsSearch by lazy { CachedLyricsSearchProvider { lyrics.searchDocuments(dao::recentLyricsCandidates) } }
    private val onlineLyricsSearch by lazy { OnlineLyricsSearch(network, searchProviderBudget) }
    // Shared with PlaylistLinkImporter so search and playlist preview use the
    // one "deezer" budget permit/cooldown (and one cache), never two clients.
    internal val deezerPlaylists by lazy { DeezerPlaylists(network, searchProviderBudget) }

    private suspend fun findLyricTracks(
        query: String,
        online: Boolean,
        downloadedBytes: (String) -> Long,
        explicit: Boolean = false,
    ): List<MusicSearchHit.Recording> {
        val matches = lyricsSearch.search(query, explicit)
        return matches.take(if (online) 3 else 8).mapNotNull { match ->
            currentCoroutineContext().ensureActive()
            val cached = match.track
            val saved = dao.track(cached.id)
            val local = saved?.let { availableLocalTracks(listOf(it), downloadedBytes).firstOrNull() }
            val track = local ?: if (online) {
                if (cached.localUri.isEmpty() && cached.source in setOf("youtube", "soundcloud") &&
                    cached.id == cached.source + ":" + cached.sourceId) saved ?: cached
                else if (saved != null && saved.localUri.isEmpty() && canDownloadTrack(saved)) saved
                else try {
                    resolveLyricsMetadata(CatalogTrack("lyrics", cached.id, cached.title,
                        listOf(cached.artist), cached.album, cached.durationMs))
                } catch (_: SourceFailure) {
                    null
                }
            } else null
            track?.let {
                MusicSearchHit.Recording(it, cataloguePlayable = true.takeIf { local != null },
                    lyricsMatch = true, lyricsConfidence = match.confidence)
            }
        }
    }

    private suspend fun resolveLyricsMetadata(metadata: CatalogTrack): Track? {
        val baseTitle = lyricRemasterSuffix.replace(metadata.title, "")
        val phrase = (metadata.artist + " " + baseTitle).take(200)
        return coroutineScope {
            listOf("youtube", "soundcloud").map { provider ->
                async {
                    try {
                        withTimeoutOrNull(5_000) { searchProviderBudget.request(provider) { searchRemoteTracks(provider, phrase) } }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll().filterNotNull().let { results ->
                if (results.isEmpty()) throw SourceFailure("Музыкальные источники не ответили на поиск записи")
                matchLyricsRecording(metadata, results.flatten())
            }
        }
    }

    private suspend fun smartLocalSearch(ranker: SmartSearchRanker, downloadedBytes: (String) -> Long): List<MusicSearchHit> {
        val tracks = mutableListOf<Pair<SearchTrack, Int>>()
        val artists = LinkedHashMap<Pair<String, String>, SearchTrack>()
        val albums = LinkedHashMap<Triple<String, String, String>, SearchTrack>()
        var offset = 0
        do {
            currentCoroutineContext().ensureActive()
            val page = dao.searchPage(500, offset)
            for (row in page) {
                val score = ranker.score(row.title, row.artist, row.album)
                if (score >= SmartSearchRanker.RELEVANT) tracks += row to score
                if (artists.size < 100 && ranker.score(row.artist) >= SmartSearchRanker.RELEVANT) {
                    artists.putIfAbsent(row.source to row.artist, row)
                }
                if (albums.size < 100 && ranker.score(row.album, row.artist) >= SmartSearchRanker.RELEVANT) {
                    albums.putIfAbsent(Triple(row.source, row.artist, row.album), row)
                }
            }
            if (tracks.size > 150) {
                val best = tracks.sortedByDescending { it.second }.take(100)
                tracks.clear()
                tracks.addAll(best)
            }
            offset += page.size
        } while (page.size == 500)
        val ids = tracks.sortedByDescending { it.second }.take(100).map { it.first.id }
        val byId = if (ids.isEmpty()) emptyMap() else dao.tracks(ids).associateBy(Track::id)
        val recordings = availableLocalTracks(ids.mapNotNull(byId::get), downloadedBytes)
            .map { MusicSearchHit.Recording(it) }
        return recordings + musicCatalog.deviceSearchHits(artists.values, albums.values).map { MusicSearchHit.Catalog(it) }
    }

    private suspend fun availableLocalTracks(tracks: List<Track>, downloadedBytes: (String) -> Long): List<Track> {
        if (tracks.isEmpty()) return emptyList()
        val downloads = dao.completedDownloads(tracks.map(Track::id)).associateBy(OfflineDownload::trackId)
        return tracks.mapNotNull { track ->
            currentCoroutineContext().ensureActive()
            if (readableLocalAsset(track)) track else downloads[track.id]?.takeIf {
                it.bytes > 0 && downloadedBytes(track.id) >= it.bytes
            }?.let { track.copy(localUri = "") }
        }
    }

    internal fun readableLocalAsset(track: Track): Boolean = track.localUri.isNotBlank() && try {
        context.contentResolver.openAssetFileDescriptor(track.localUri.toUri(), "r")
            ?.use { it.length != 0L } == true
    } catch (_: java.io.IOException) { false }
      catch (_: SecurityException) { false }
      catch (_: IllegalArgumentException) { false }

    internal fun observeSearchLibrary() = combine(
        dao.observeSearchLibrary().distinctUntilChanged(), dao.playlists().distinctUntilChanged(),
        dao.smartPlaylists().distinctUntilChanged(), dao.playlistCovers().distinctUntilChanged(),
    ) { _, _, _, _ -> Unit }
        .drop(1)

    private fun streamKey(track: Track, quality: String, scope: String?) =
        "${track.id}|$quality|${scope.orEmpty()}|${track.mimeType}"

    suspend fun search(query:String,source:String,onPartialFailure:(suspend (String)->Unit)?=null):List<Track> = withContext(Dispatchers.IO) search@ {
        val cleanQuery=query.trim()
        if(cleanQuery.isEmpty() || cleanQuery.length>200 || cleanQuery.any {it.isISOControl()})
            throw SourceFailure("Укажите поисковый запрос до 200 символов")
        if(source !in setOf("all","local","soundcloud","youtube") && source !in extraSearchSources)
            throw SourceFailure("Неизвестный источник поиска")
        if(source=="local")return@search withContext(Dispatchers.IO) {
            // SQLite LIKE is ASCII-only for case folding; keep Cyrillic matching correct.
            val matches=mutableListOf<String>();var offset=0
            while(matches.size<100) {
                ensureActive()
                val page=dao.searchPage(500,offset)
                matches+=page.filter { matchesLocalSearch(cleanQuery, it.title, it.artist, it.album) }.map { it.id }
                if(page.size<500)break
                offset+=page.size
            }
            val found=dao.tracks(matches.take(100)).associateBy {it.id}
            matches.take(100).mapNotNull {found[it]}
        }
        if(preferences.appearance.first().offline)throw SourceFailure("Включён офлайн-режим. Доступна локальная библиотека")
        if (source == "all") {
            val sources = listOf("soundcloud", "youtube") + extraSearchSources
            return@search aggregateSearch(listOf<suspend () -> List<Track>>({ search(cleanQuery, "local") }) +
                sources.map { remote -> suspend { searchRemoteTracks(remote, cleanQuery) } },
                onPartialFailure = onPartialFailure, timeoutExemptIndices = setOf(0))
        }
        searchRemoteTracks(source, cleanQuery)
    }
    suspend fun resolve(track:Track,force:Boolean=false):ResolvedStream {
        if(track.localUri.isNotBlank())return ResolvedStream(track.localUri)
        if(track.source=="local")throw SourceFailure("Укажите аудиофайл заново через меню трека")
        if(preferences.appearance.first().offline)throw SourceFailure("Трек недоступен без сети")
        return streamResolution {sourceDeadline(RESOLUTION_BUDGET_MS,"Источник не ответил вовремя. Повторите попытку") {
            val scope=if(track.source=="yandex")providers.yandexScope(allowGuest = true) else null
            // The format belongs in the in-memory key: a track whose mimeType changed must
            // not keep the resolution of the old format until the process restarts.
            val key=streamKey(track,audioSettings.settings.first().quality,scope)
            if(force) {
                streams.invalidate(key)
                vk.invalidateStream(track.id)
            }
            val result=streams.get(key)
            if(scope!=null && providers.yandexScope(allowGuest = true)!=scope)throw SourceFailure("Аккаунт изменился. Повторите воспроизведение")
            result
        }}
    }

    internal suspend fun recoverPlayback(track: Track, failedSource: String?): ResolvedStream {
        invalidate(track.id)
        if (failedSource == null) return resolve(track)
        return streamResolution {
            resolveRemote(track, audioSettings.settings.first().quality, failedSource = failedSource)
        }
    }
    suspend fun importUris(uris:List<Uri>)=withContext(Dispatchers.IO) {
        importLocalBatch(uris) { uri ->
            if (context.contentResolver.openInputStream(uri)?.use { it.read() != -1 } != true)
                throw SourceFailure("Не удалось прочитать аудиофайл")
            val existing=dao.localTrack(uri.toString())
            val id=existing?.id ?: "document:"+UUID.nameUUIDFromBytes(uri.toString().toByteArray())
            var name:String?=null
            context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { if(it.moveToFirst())name=it.getString(0) }
            ensureActive()
            val base=Track(id,localImportTitle(name,uri.lastPathSegment),source="local",localUri=uri.toString(),mimeType=context.contentResolver.getType(uri).orEmpty())
            // The user chose this file again: the track is theirs, the tombstone of an earlier
            // deletion does not apply any more.
            val enriched=LocalAudioMetadata.read(context,uri,base)
            ensureActive()
            libraryWrites.guarded {
                val current=dao.localTrack(uri.toString())
                val selected=enriched.copy(id=current?.id ?: enriched.id)
                preferences.excludeLocalTrack(selected.id,false)
                DeletedTracks.restore(selected.id)
                dao.refresh(listOf(selected))
            }
        }
    }
    suspend fun scanLocal() = withContext(Dispatchers.IO) {
        localScanLock.withLock {
            localScanProgress.value = 0
            try { scanMediaStore() } finally { localScanProgress.value = null }
        }
    }

    private suspend fun scanMediaStore() {
        val excluded=preferences.excludedLocalTracks()
        val collection=MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        context.contentResolver.query(collection,arrayOf(MediaStore.Audio.Media._ID,MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,MediaStore.Audio.Media.ALBUM,MediaStore.Audio.Media.DURATION,MediaStore.Audio.Media.ALBUM_ID,MediaStore.Audio.Media.MIME_TYPE),
            "${MediaStore.Audio.Media.IS_MUSIC} != 0",null,null)?.use { cursor ->
            val batch=mutableListOf<Track>()
            val albumArtwork=android.util.LruCache<Long,String>(128)
            while(cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val id="local:${cursor.getLong(0)}"
                if(id in excluded)continue
                val uri=ContentUris.withAppendedId(collection,cursor.getLong(0))
                val current=dao.localTrack(uri.toString())
                val albumId=cursor.getLong(5)
                val savedCover=current?.coverUrl.orEmpty()
                val cover=when {
                    savedCover.isNotBlank()->savedCover
                    albumId<=0->LocalAudioMetadata.thumbnail(context,uri)
                    else->albumArtwork.get(albumId)?.takeIf {it.isNotBlank()}
                        ?: LocalAudioMetadata.thumbnail(context,uri).also {if(it.isNotBlank())albumArtwork.put(albumId,it)}
                }
                batch+=Track(current?.id ?: id,localMetadataText(cursor.getString(1)).ifBlank {"Без названия"},localMetadataText(cursor.getString(2)).takeUnless {it.equals(MediaStore.UNKNOWN_STRING,ignoreCase=true)}.orEmpty().ifBlank {"Неизвестный исполнитель"},
                    localMetadataText(cursor.getString(3)),cursor.getLong(4).coerceIn(0,604_800_000),"local",localUri=ContentUris.withAppendedId(collection,cursor.getLong(0)).toString(),
                    coverUrl=cover,mimeType=cursor.getString(6).orEmpty())
                if(batch.size>=250){
                    libraryWrites.refresh(batch.toList()){rows->dao.refresh(rows)}
                    localScanProgress.value = (localScanProgress.value ?: 0) + batch.size
                    batch.clear()
                }
            }
            if(batch.isNotEmpty())libraryWrites.refresh(batch){rows->dao.refresh(rows)}
        }
    }
    /** A write of a track row shares the fence with the checkpoint and the removal. */
    suspend fun remember(track:Track) = libraryWrites.remember(track)
    suspend fun deleteTrack(id:String)=withContext(Dispatchers.IO) {
        // Persist the user's scan exclusion before removing their row. Missing files
        // discovered by a scan retain all library metadata; only this explicit action deletes.
        val old=dao.track(id)
        libraryWrites.delete(id)
        libraryWrites.guarded {old?.coverUrl?.let {cover->
            if(!dao.usesArtwork(cover))LocalAudioMetadata.removeArtwork(context,cover)
        }}
        Unit
    }
    /** Resolve the current row under the same fence as deletion; stale checkpoints cannot resurrect it. */
    suspend fun recordSession(session:ListeningSession)=libraryWrites.record(session)
    /** Persist an explicit selection without restoring a deleted row from an old queue. */
    suspend fun preparePlayback(items: List<Track>, requestedId: String): List<Track> = libraryWrites.guarded {
        val playable = eligibleQueueTracks(items)
        if (playable.none { it.id == requestedId }) throw SourceFailure("Трек удалён из библиотеки")
        dao.ensureTracks(playable)
        playable
    }

    /** Verify remote playability and warm StreamCache before persisting an unverified track in Room. */
    suspend fun prepareVerifiedPlayback(items: List<Track>, requestedId: String): List<Track> {
        val initial = libraryWrites.guarded {
            val playable = eligibleQueueTracks(items)
            val requested = playable.firstOrNull { it.id == requestedId }
                ?: throw SourceFailure("Трек удалён из библиотеки")
            if (dao.track(requestedId) != null) {
                dao.ensureTracks(playable)
                return@guarded playable to null
            }
            playable to requested
        }
        val (initialPlayable, requested) = initial
        if (requested == null) return initialPlayable
        if (requested.localUri.isNotBlank()) return preparePlayback(items, requestedId)

        val pending = acquirePendingVerification(requested)
        try {
            resolve(requested)
            return libraryWrites.guarded {
                val playable = eligibleQueueTracks(items)
                if (playable.none { it.id == requestedId }) throw SourceFailure("Трек удалён из библиотеки")
                dao.ensureTracks(playable)
                pending.fallback?.let { resolutionCoordinator.rememberRecording(requested, it) }
                playable
            }
        } finally {
            releasePendingVerification(requested.id, pending)
        }
    }

    /** A checkpoint may reference recommendations only after their metadata is durable. */
    internal suspend fun persistAutoplayQueue(items: List<Track>): List<Track> = libraryWrites.guarded {
        val playable = eligibleQueueTracks(items)
        if (playable.isNotEmpty()) dao.ensureTracks(playable)
        playable
    }

    internal suspend fun prepareDownload(track: Track) = libraryWrites.guarded {
        if (DeletedTracks.isDeleted(track.id)) throw SourceFailure("Трек удалён из библиотеки")
        dao.remember(track)
    }

    private suspend fun eligibleQueueTracks(items: List<Track>): List<Track> {
        val excluded = preferences.excludedLocalTracks()
        return items.filterNot { DeletedTracks.isDeleted(it.id) || (it.id in excluded && dao.track(it.id) == null) }
    }

    suspend fun track(id:String):Track?=dao.track(id)
    suspend fun flowCandidates(excluding:Set<String>,limit:Int):List<Track> = discoveryEngine.selectFlow(excluding,limit)
    suspend fun attachLocal(trackId:String,uri:Uri)=withContext(Dispatchers.IO) {
        if(uri.scheme!="content")throw SourceFailure("Выберите файл в системном окне")
        val resolver=context.contentResolver
        val mime=resolver.getType(uri).orEmpty()
        if(mime.isNotBlank() && !mime.startsWith("audio/") && mime!="application/ogg")
            throw SourceFailure("Выберите аудиофайл")
        resolver.openAssetFileDescriptor(uri,"r")?.use { /* Check the grant before storing it. */ }
            ?:throw SourceFailure("Не удалось открыть аудиофайл")
        val base=dao.track(trackId)?.takeIf {it.source=="local"} ?:throw SourceFailure("Локальный трек не найден")
        val enriched=LocalAudioMetadata.read(context,uri,base.copy(localUri=uri.toString(),mimeType=mime))
        ensureActive()
        libraryWrites.guarded {
            val current=dao.track(trackId)
            if(DeletedTracks.isDeleted(trackId) || current==null)throw SourceFailure("Локальный трек не найден")
            val duplicate=dao.localTrack(uri.toString())
            if(duplicate!=null && duplicate.id!=trackId)throw SourceFailure("Этот файл уже добавлен в библиотеку")
            dao.put(enriched.preservingLibraryState(current.copy(localUri="",mimeType=""),refreshLocalMetadata=true))
        }
    }
    suspend fun createPlaylist(name:String) { require(name.isNotBlank());dao.putPlaylist(Playlist(UUID.randomUUID().toString(),name.trim().take(120))) }
    suspend fun queueTracks(ids:List<String>):Map<String,Track> =
        ids.distinct().chunked(900).flatMap {dao.tracks(it)}.associateBy {it.id}
    companion object {
        /** The wall-clock budget of one streaming resolution. */
        const val RESOLUTION_BUDGET_MS=15_000L
        private const val SEARCH_PROBE_BUDGET_MS = 4_000L
        private const val CATALOGUE_PROBE_BUDGET_MS = 5_500L
        const val DOWNLOAD_RESOLUTION_BUDGET_MS=30_000L
        /** A URL that expires within this margin is not worth downloading. */
        const val EXPIRY_MARGIN_MS=5_000L
        const val RESOLUTION_DEADLINE_MESSAGE="Источник не ответил вовремя. Повторите попытку"
        const val DOWNLOAD_DEADLINE_MESSAGE="Источник не ответил вовремя. Повторите загрузку"
        const val FALLBACK_SEARCH_BUDGET_MS=6_000L
    }
}
