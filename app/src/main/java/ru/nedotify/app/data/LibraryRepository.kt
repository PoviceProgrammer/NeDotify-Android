package ru.nedotify.app.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.channelFlow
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
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private val searchWhitespace = Regex("\\s+")

class LibraryRepository(val context:Context,val dao:LibraryDao,val preferences:Preferences,val network:MusicNetwork) {
    val audioSettings=AudioSettingsStore(context)
    val providers=ProviderConnections(context,network.http)
    val desktopImport=DesktopLibraryImport(context)
    val soundCloud=SoundCloudClient(network)
    val youtube=InnerTubeClient(network)
    private val extraSources = ExtraTrackSources(network, providers)
    val musicCatalog = MusicCatalogRepository(context, dao, preferences, soundCloud, youtube)
    internal val playlistLinks = PlaylistLinkImporter(this)
    private val localScanLock = Mutex()
    private val localScanProgress = MutableStateFlow<Int?>(null)
    val localScanState = localScanProgress.asStateFlow()
    val lyrics=LyricsClient(network,disk=LyricsDiskCache(java.io.File(context.filesDir,"lyrics")),fallback=LyricsCascade(network)::lookup)
    private val resolverScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val searchProbeSlots = Semaphore(4)
    private val searchProviderBudget = SearchProviderBudget()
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
    private suspend fun resolveRemote(track:Track,quality:String="high",expectedScope:String?=null,
        budgetMillis:Long=RESOLUTION_BUDGET_MS,deadlineMessage:String=RESOLUTION_DEADLINE_MESSAGE,
        rememberFallback:Boolean = true,onVerifiedFallback: (Track) -> Unit = {}):ResolvedStream {
        val scope=if(track.source=="yandex")providers.yandexScope() else null
        if(expectedScope!=null && scope!=expectedScope)throw SourceFailure("Аккаунт изменился. Повторите воспроизведение")
        val result=onlineSource({preferences.appearance.first().offline}) {
            // One wall-clock budget for the whole cascade: the attempts do not
            // each get a timeout of their own.
            val cascade=ResolutionCascade(budgetMillis)
            cascade.resolve(playbackResolutionAttempts(track, quality, deadlineMessage, rememberFallback, onVerifiedFallback))
        }
        if(scope!=null && providers.yandexScope()!=scope)throw SourceFailure("Аккаунт изменился. Повторите воспроизведение")
        return result
    }
    /**
     * The providers that are tried, in order, under one budget.
     *
     * The identity gate decides whether a second provider may serve the
     * track. A candidate that the caller already owns is admitted by the
     * gate; otherwise the second attempt **finds** one the way the desktop
     * finds it (`core/playback_recovery.py`): the other providers are
     * searched and the app's own matcher decides whether a candidate is the
     * same recording. After successful resolution the verified identity is
     * persisted in Room, then checked again against current metadata on reuse.
     *
     * The fallback is resolved with **its own** source: its URL lives on its
     * provider's hosts, and the media-URL policy is checked against that
     * source.
     */
    private fun playbackResolutionAttempts(
        track: Track, quality: String, deadlineMessage: String, rememberFallback: Boolean,
        onVerifiedFallback: (Track) -> Unit = {},
    ): List<suspend (Long) -> ResolvedStream?> = buildList {
        val catalogueAudio = catalogueAudioSources(track.source)
        if (catalogueAudio.isEmpty()) add { left ->
            val attemptBudget = if (track.source == "youtube") minOf(left, YOUTUBE_PLAYBACK_BUDGET_MS) else left
            resolveWith(track, track.source, quality, deadlineMessage, attemptBudget)
        }
        val fallbackSources = when {
            catalogueAudio.isNotEmpty() -> catalogueAudio
            track.source in listOf("lmusic", "hitmos") -> emptyList()
            else -> ResolutionIdentity.fallbackSources(track)
        }
        for ((index, source) in fallbackSources.withIndex()) {
            add { left ->
                val attemptBudget = when {
                    index >= fallbackSources.lastIndex -> left
                    source == "youtube" -> minOf((left / 2).coerceAtLeast(1), YOUTUBE_PLAYBACK_BUDGET_MS)
                    else -> (left / 2).coerceAtLeast(1)
                }
                resolveMatchedRecording(track, source, quality, deadlineMessage, attemptBudget, rememberFallback, onVerifiedFallback)
            }
        }
        if (catalogueAudio.isNotEmpty()) add { throw SourceFailure("Подходящая версия трека не найдена в аудиоисточниках") }
    }

    private suspend fun resolveMatchedRecording(
        track: Track, source: String, quality: String, deadlineMessage: String,
        budget: Long, rememberFallback: Boolean, onVerifiedFallback: (Track) -> Unit = {},
    ): ResolvedStream? = withinBudget(budget, deadlineMessage) {
        val providerBudget = ResolutionCascade(budget)
        val remembered = dao.providerMappings(track.id).firstOrNull { it.source == source }?.candidate()
        val cached = ResolutionIdentity.admitted(track, listOfNotNull(remembered))
        if (cached != null) {
            try {
                return@withinBudget resolveWith(cached, source, quality, deadlineMessage, minOf(2_000, providerBudget.remaining()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: SourceFailure) {
                if (failure.requestsDelay()) throw failure
            } catch (_: Exception) {
                // Look for a new match if the remembered recording stopped working.
            }
        }
        val queries = recordingQueries(track).let { if (source == "soundcloud") it else it.take(1) }
        val seen = mutableSetOf<String>()
        cached?.let { seen += it.id }
        var firstError: Exception? = null
        for ((queryIndex, query) in queries.withIndex()) {
            val queriesLeft = queries.size - queryIndex
            val remaining = providerBudget.remaining()
            val coldSoundCloudSearch = source == "soundcloud" && queryIndex == 0 && soundCloud.needsClientId()
            val slice = ResolutionCascade(if (coldSoundCloudSearch) remaining else (remaining / queriesLeft).coerceAtLeast(1))
            val found = try {
                val searchBudget = if (coldSoundCloudSearch) {
                    minOf((slice.remaining() - 2_000L).coerceAtLeast(1), 13_000L)
                } else minOf(slice.remaining(), FALLBACK_SEARCH_BUDGET_MS)
                withinBudget(searchBudget, deadlineMessage) { searchRemoteTracks(source, query) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (failure is SourceFailure && failure.requestsDelay()) throw failure
                if (firstError == null) firstError = failure
                continue
            }
            val candidates = ResolutionIdentity.admittedInOrder(track, found.filterNot { it.id in seen }).take(3)
            for ((index, candidate) in candidates.withIndex()) {
                seen += candidate.id
                val attemptBudget = slice.remaining() / (candidates.size - index)
                if (attemptBudget == 0L) break
                try {
                    val stream = resolveWith(candidate, source, quality, deadlineMessage, attemptBudget)
                    if (rememberFallback) rememberRecording(track, candidate)
                    else onVerifiedFallback(candidate)
                    return@withinBudget stream
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (failure is SourceFailure && failure.requestsDelay()) throw failure
                    if (firstError == null) firstError = failure
                }
            }
        }
        firstError?.let { throw it }
        null
    }

    private suspend fun rememberRecording(track: Track, recording: Track) {
        ProviderMapping.verified(track, recording)?.let { mapping ->
            try {
                dao.putProviderMapping(mapping)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The resolved stream is still valid if persisting the mapping fails.
            }
        }
    }

    private suspend fun searchRemoteTracks(source: String, query: String): List<Track> = when (source) {
        "youtube" -> youtube.search(query)
        "soundcloud" -> soundCloud.search(query)
        else -> extraSources.search(source, query)
    }

    private suspend fun resolveWith(track:Track,source:String,quality:String,deadlineMessage:String,
        remaining:Long):ResolvedStream=
        withinBudget(remaining,deadlineMessage) {
            val stream=when(source) {
                "soundcloud"->soundCloud.resolve(track,quality)
                "youtube"->youtube.resolve(track,quality)
                "yandex"->providers.yandex.resolve(track.sourceId)
                "lmusic" -> extraSources.resolveLMusic(track.sourceId)
                else->throw SourceFailure("Неизвестный источник")
            }
            // The media-URL policy: a stream may only live on a host of the
            // source that produced it. A prefix check would let a provider
            // point the playback or the download at any host on the internet.
            MediaUrlPolicy.requireAccepted(source,stream.url)
            stream
        }
    /** Resolves a download URL without saving an untested provider match. */
    suspend fun resolveForDownload(track: Track): ResolvedStream =
        resolveDownload(track, canTryNext = { false }, rememberFallback = false) {}

    /** Advances to the next rendition or recording when the transfer rejects a candidate. */
    internal suspend fun downloadWithCandidates(
        track: Track, canTryNext: (Exception) -> Boolean, transfer: suspend (ResolvedStream) -> Unit,
    ): ResolvedStream = resolveDownload(track, canTryNext, rememberFallback = true, transfer = transfer)

    private suspend fun resolveDownload(
        track: Track, canTryNext: (Exception) -> Boolean, rememberFallback: Boolean,
        transfer: suspend (ResolvedStream) -> Unit,
    ): ResolvedStream {
        if (!canDownloadTrack(track)) throw SourceFailure("Для этого трека загрузка недоступна")
        val isOffline: suspend () -> Boolean = { preferences.appearance.first().offline }
        if (isOffline()) throw SourceFailure("Включён офлайн-режим")
        val quality = audioSettings.settings.first().quality
        val scope = if (track.source == "yandex") providers.yandexScope() else null
        val resolution = DownloadResolution(DOWNLOAD_RESOLUTION_BUDGET_MS, DOWNLOAD_DEADLINE_MESSAGE, canTryNext)
        suspend fun offer(stream: ResolvedStream): Boolean {
            if (stream.expiresAt != 0L && stream.expiresAt <= System.currentTimeMillis() + EXPIRY_MARGIN_MS) {
                resolution.recordFailure(MediaAccessFailure(401))
                return false
            }
            currentCoroutineContext().ensureActive()
            if (isOffline()) throw SourceFailure("Включён офлайн-режим")
            if (scope != null && providers.yandexScope() != scope)
                throw SourceFailure("Аккаунт изменился. Повторите воспроизведение")
            return resolution.transfer(stream, transfer)
        }
        suspend fun trySoundCloud(
            recording: Track, reserve: Long, metadataLimit: Long = SOUNDCLOUD_RENDITION_BUDGET_MS,
        ): ResolvedStream? {
            val renditions = resolution.resolve(minOf(metadataLimit, resolution.remaining(reserve))) {
                soundCloud.renditions(recording, quality)
            } ?: return null
            for ((index, rendition) in renditions.withIndex()) {
                val limit = resolution.remaining(reserve) / (renditions.size - index)
                val stream = resolution.resolve(minOf(SOUNDCLOUD_RENDITION_BUDGET_MS, limit)) {
                    soundCloud.resolve(rendition)
                } ?: continue
                if (offer(stream)) return stream
            }
            return null
        }

        val needsMatch = track.source == "youtube" || catalogueAudioSources(track.source).isNotEmpty()
        if (needsMatch) {
            val previous = dao.providerMappings(track.id).firstOrNull { it.source == "soundcloud" }?.candidate()
            val remembered = ResolutionIdentity.admitted(track, listOfNotNull(previous))
            val seen = mutableSetOf<String>()
            if (remembered != null) {
                seen += remembered.id
                val rejectedBefore = resolution.rejectedTransfers
                trySoundCloud(remembered, resolution.remaining() - REMEMBERED_DOWNLOAD_BUDGET_MS)?.let { return it }
                if (rememberFallback && resolution.rejectedTransfers > rejectedBefore) {
                    try {
                        dao.deleteProviderMapping(track.id, remembered.source, remembered.sourceId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // A failed cache write must not block another recording.
                    }
                }
            }
            val queries = recordingQueries(track)
            for ((index, query) in queries.withIndex()) {
                val reserve = if (index < queries.lastIndex) {
                    SOUNDCLOUD_TITLE_SEARCH_BUDGET_MS + SOUNDCLOUD_RENDITION_BUDGET_MS
                } else 0L
                val searchLimit = if (index == 0) SOUNDCLOUD_COLD_REQUEST_BUDGET_MS else SOUNDCLOUD_TITLE_SEARCH_BUDGET_MS
                val found = resolution.resolve(minOf(searchLimit, resolution.remaining(reserve))) {
                    soundCloud.search(query)
                } ?: continue
                val candidates = ResolutionIdentity.admittedInOrder(track, found.filterNot { it.id in seen }).take(3)
                for ((candidateIndex, candidate) in candidates.withIndex()) {
                    seen += candidate.id
                    val fairShare = resolution.remaining(reserve) / (candidates.size - candidateIndex)
                    trySoundCloud(candidate, resolution.remaining() - fairShare)?.let { stream ->
                        if (rememberFallback) rememberRecording(track, candidate)
                        return stream
                    }
                }
            }
        } else if (track.source == "soundcloud") {
            trySoundCloud(track, 0, metadataLimit = SOUNDCLOUD_COLD_REQUEST_BUDGET_MS)?.let { return it }
        } else {
            resolution.resolve(resolution.remaining()) {
                resolveWith(track, track.source, quality, DOWNLOAD_DEADLINE_MESSAGE, resolution.remaining())
            }?.let { if (offer(it)) return it }
        }
        // Downloads may reuse a current YouTube playback URL without starting a player request.
        if (needsMatch || track.source == "soundcloud") {
            val cached = streams.fresh(streamKey(track, quality, null))?.takeIf { MediaUrlPolicy.accepts("youtube", it.url) }
            if (cached != null && offer(cached)) return cached
        }
        resolution.fail()
    }

    private fun recordingQueries(track: Track): List<String> =
        listOf("${track.artist} ${track.title}", track.title).map { it.trim().take(200) }.filter(String::isNotBlank).distinct()
    suspend fun invalidate(id:String) {streams.invalidateMatching {it.startsWith("$id|")}}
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
        downloadedBytes: (String) -> Long,
    ) = channelFlow {
        val term = query.trim().replace(searchWhitespace, " ")
        if (term.isEmpty() || query.length > 200 || query.any { it.isISOControl() && it !in "\r\n\t" })
            throw SourceFailure("Укажите поисковый запрос до 200 символов")
        val online = !offline && !preferences.appearance.first().offline
        val quality = if (online) audioSettings.settings.first().quality else "high"
        val ranker = SmartSearchRanker(term)
        val verification = ConcurrentHashMap.newKeySet<String>()
        val probeCounts = ConcurrentHashMap<String, AtomicInteger>()
        val primary = listOf("youtube" to youtube::searchMusicPage, "soundcloud" to soundCloud::searchMusicPage)
        val sections = listOf(null, CatalogKind.ARTIST, CatalogKind.ALBUM)

        suspend fun <T> load(
            provider: String?,
            timeout: Long,
            reportFailure: Boolean,
            request: suspend () -> T,
        ): T? = try {
            withTimeout(timeout) {
                if (provider == null) request() else searchProviderBudget.request(provider, request)
            }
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

        suspend fun publishHits(hits: List<MusicSearchHit>, checkAudio: Boolean = false) {
            if (hits.isEmpty()) return
            if (!checkAudio) {
                send(SearchBatch.Results(hits))
                return
            }
            val (ready, verify) = hits.filterNot { it is MusicSearchHit.Recording && it.cataloguePlayable == false }
                .partition { it !is MusicSearchHit.Recording || it.cataloguePlayable == true || it.externalOnly }
            if (ready.isNotEmpty()) send(SearchBatch.Results(ready))
            val pending = verify.filterIsInstance<MusicSearchHit.Recording>().sortedByDescending(ranker::score)
                .filter { verification.add(it.track.id) }
            if (pending.isEmpty()) return

            // Initial cards stay actionable. Only the best few unresolved records per source
            // receive proactive confirmation. Other audio is verified if selected.
            val (probe, onDemand) = pending.partition {
                probeCounts.getOrPut(it.track.source) { AtomicInteger() }.getAndIncrement() < 2
            }
            if (onDemand.isNotEmpty()) send(SearchBatch.Results(onDemand.map {
                it.copy(temporaryUnverified = true)
            }))
            launch(Dispatchers.IO) {
                publishAvailableSearchHits(probe, searchProbeSlots, probe = { track ->
                    val key = streamKey(track, quality, null)
                    if (!streams.hasFresh(key)) {
                        val budget = if (catalogueAudioSources(track.source).size > 1) CATALOGUE_PROBE_BUDGET_MS
                            else SEARCH_PROBE_BUDGET_MS
                        resolveRemote(track, quality, budgetMillis = budget, rememberFallback = false)
                    }
                    track
                }, onUnverified = { send(SearchBatch.Unavailable) }, publish = { send(SearchBatch.Results(it)) })
            }
        }

        suspend fun remoteRound(
            phrase: String,
            kinds: List<CatalogKind?>,
            initial: Boolean,
        ): List<MusicSearchHit> = coroutineScope {
            val phaseRanker = if (initial) ranker else SmartSearchRanker(phrase)
            val tasks = buildList {
                for (kind in kinds) for ((provider, searchPage) in primary) add(async(start = CoroutineStart.UNDISPATCHED) {
                    val hits = mutableListOf<MusicSearchHit>()
                    var cursor: String? = null
                    val seenCursors = mutableSetOf<String>()
                    repeat(if (initial && originalOnly) 3 else 1) { pageIndex ->
                        val timeout = if (pageIndex > 0) 3_000L else if (initial) 12_000L else 5_000L
                        val page = load(provider, timeout, initial) { searchPage(phrase, kind, cursor) }
                            ?: return@async hits
                        hits += page.results
                        publishHits(if (originalOnly) page.results else page.results.filter(phaseRanker::isRelevant),
                            checkAudio = true)
                        cursor = page.next?.takeIf(seenCursors::add) ?: return@async hits
                    }
                    hits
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
            }
            tasks.awaitAll().flatten()
        }

        val local = async(Dispatchers.IO) {
            val localTasks = sections.map { kind ->
                async {
                    val hits = load(null, 12_000, true) {
                        if (kind == null) availableLocalTracks(search(term, "local"), downloadedBytes)
                            .map { MusicSearchHit.Recording(it) }
                        else musicCatalog.search(term, "local", kind) {}.map { MusicSearchHit.Catalog(it) }
                    }.orEmpty()
                    publishHits(hits)
                    hits
                }
            }
            localTasks.awaitAll().flatten()
        }
        val raw = if (online) remoteRound(term, sections, initial = true) + local.await() else local.await()
        if (originalOnly || ranker.hasExactMatch(raw)) return@channelFlow

        val localSmart = async(Dispatchers.IO) {
            val hits = load(null, 5_000, false) { smartLocalSearch(ranker, downloadedBytes) }.orEmpty()
            publishHits(hits)
            hits
        }
        val lyricsTask = if (lyricsQueryLooksLikeFragment(term)) launch(Dispatchers.IO) {
            val matches = load(null, 5_000, false) { findLyricTracks(term, online, downloadedBytes) }.orEmpty()
            // A lyric match may enrich a card that already passed through the search audio gate.
            val (known, additional) = matches.partition { it.track.id in verification }
            publishHits(known.map { it.copy(temporaryUnverified = true) })
            publishHits(additional, checkAudio = online)
        } else null

        val evidence = (raw + localSmart.await()).toMutableList()
        if (online && !ranker.hasStrongMatch(evidence)) {
            val variants = SmartSearchText.variants(term)
            val repaired = variants.firstOrNull { it.kind == SmartSearchText.VariantKind.KEYBOARD_LAYOUT && it.confidence >= .9 }
            val composed = repaired?.let { variant ->
                SmartSearchText.variants(variant.text).firstOrNull {
                    it.kind in setOf(SmartSearchText.VariantKind.ALIAS, SmartSearchText.VariantKind.TRANSLITERATION)
                }?.text
            }
            val alternatives = (listOfNotNull(ranker.suggestedQuery(evidence), repaired?.text, composed) + variants.map { it.text })
                .distinctBy(SmartSearchText::normalize)
                .filter { SmartSearchText.normalize(it) != SmartSearchText.normalize(term) }
                .take(2)
            for ((index, alternative) in alternatives.withIndex()) {
                val kinds = if (index == 0) sections else listOf(null)
                val hits = remoteRound(alternative, kinds, initial = false)
                evidence += hits
                if (ranker.hasStrongMatch(evidence) || SmartSearchRanker(alternative).hasExactMatch(hits)) break
            }
        }
        ranker.suggestedQuery(evidence)?.let { send(SearchBatch.Results(emptyList(), suggestedQuery = it)) }
        lyricsTask?.join()
    }.flowOn(Dispatchers.IO)

    private val lyricsSearch by lazy { CachedLyricsSearchProvider { lyrics.searchDocuments(dao::recentLyricsCandidates) } }

    private suspend fun findLyricTracks(
        query: String,
        online: Boolean,
        downloadedBytes: (String) -> Long,
    ): List<MusicSearchHit.Recording> {
        val matches = lyricsSearch.search(query)
        return matches.take(if (online) 3 else 8).mapNotNull { match ->
            currentCoroutineContext().ensureActive()
            val cached = match.track
            val saved = dao.track(cached.id)
            val local = saved?.let { availableLocalTracks(listOf(it), downloadedBytes).firstOrNull() }
            val track = local ?: if (online) {
                if (cached.localUri.isEmpty() && cached.source in setOf("youtube", "soundcloud") &&
                    cached.id == cached.source + ":" + cached.sourceId) saved ?: cached
                else if (saved != null && saved.localUri.isEmpty() && canDownloadTrack(saved)) saved
                else resolveLyricsMetadata(cached)
            } else null
            track?.let {
                MusicSearchHit.Recording(it, cataloguePlayable = true.takeIf { local != null },
                    lyricsMatch = true, lyricsConfidence = match.confidence)
            }
        }
    }

    private suspend fun resolveLyricsMetadata(track: Track): Track? {
        val phrase = (track.artist + " " + track.title).take(200)
        val metadata = CatalogTrack("lyrics", track.id, track.title, listOf(track.artist), track.album, track.durationMs)
        return coroutineScope {
            listOf("youtube", "soundcloud").map { provider ->
                async {
                    try {
                        withTimeoutOrNull(1_800) { searchProviderBudget.request(provider) { searchRemoteTracks(provider, phrase) } }
                            .orEmpty()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll().flatten().let { CatalogMatcher.match(metadata, it)?.track }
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
            val readable = track.localUri.isNotBlank() && try {
                context.contentResolver.openAssetFileDescriptor(track.localUri.toUri(), "r")
                    ?.use { it.length != 0L } == true
            } catch (_: java.io.IOException) { false }
              catch (_: SecurityException) { false }
              catch (_: IllegalArgumentException) { false }
            if (readable) track else downloads[track.id]?.takeIf {
                it.bytes > 0 && downloadedBytes(track.id) >= it.bytes
            }?.let { track.copy(localUri = "") }
        }
    }

    internal fun observeSearchLibrary() = dao.observeSearchLibrary()
        .distinctUntilChanged()
        .drop(1)
        .map { Unit }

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
                matches+=page.filter {it.title.contains(cleanQuery,true)||it.artist.contains(cleanQuery,true)||it.album.contains(cleanQuery,true)}.map {it.id}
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
            val scope=if(track.source=="yandex")providers.yandexScope() else null
            // The format belongs in the in-memory key: a track whose mimeType changed must
            // not keep the resolution of the old format until the process restarts.
            val key=streamKey(track,audioSettings.settings.first().quality,scope)
            if(force)streams.invalidate(key)
            val result=streams.get(key)
            if(scope!=null && providers.yandexScope()!=scope)throw SourceFailure("Аккаунт изменился. Повторите воспроизведение")
            result
        }}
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
                pending.fallback?.let { rememberRecording(requested, it) }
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
        /** Leave enough of the playback budget to find and resolve the SoundCloud recording. */
        private const val YOUTUBE_PLAYBACK_BUDGET_MS = 5_000L
        private const val SEARCH_PROBE_BUDGET_MS = 4_000L
        private const val CATALOGUE_PROBE_BUDGET_MS = 5_500L
        /**
         * The budget of a download resolution. It is shorter than the 30 s
         * budget of the metadata client, because the signed URL the providers
         * hand out is alive for about a minute: a resolution that took longer
         * would return a URL that is already dying.
         */
        const val DOWNLOAD_RESOLUTION_BUDGET_MS=30_000L
        // Cold SoundCloud requests include up to 12 seconds to discover the guest client ID.
        private const val SOUNDCLOUD_COLD_REQUEST_BUDGET_MS = 18_000L
        private const val SOUNDCLOUD_TITLE_SEARCH_BUDGET_MS = 6_000L
        private const val SOUNDCLOUD_RENDITION_BUDGET_MS = 4_000L
        private const val REMEMBERED_DOWNLOAD_BUDGET_MS = 4_500L
        /** A URL that expires within this margin is not worth downloading. */
        const val EXPIRY_MARGIN_MS=5_000L
        const val RESOLUTION_DEADLINE_MESSAGE="Источник не ответил вовремя. Повторите попытку"
        const val DOWNLOAD_DEADLINE_MESSAGE="Источник не ответил вовремя. Повторите загрузку"
        /**
         * The budget of the search that finds a cross-provider fallback.
         *
         * The search is a means, not the goal: it may not use the whole
         * budget of the cascade, or a provider that is down would keep the
         * user waiting for the fallback's own resolution.
         */
        const val FALLBACK_SEARCH_BUDGET_MS=6_000L
    }
}
