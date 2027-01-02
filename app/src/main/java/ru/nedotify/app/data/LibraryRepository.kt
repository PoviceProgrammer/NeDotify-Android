package ru.nedotify.app.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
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
import ru.nedotify.app.downloads.DownloadOriginCooldown
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private val searchWhitespace = Regex("\\s+")

/**
 * Revalidates an already-cached search stream URL.
 * Invalidates `StreamCache` on explicit `401`/`403`/`404`/`410` or `false`,
 * but preserves the cache entry when the 1-second probe times out (`null`) or hits transient errors.
 */
internal suspend fun confirmCachedSearchStream(
    resolved: ResolvedStream,
    confirm: suspend (origin: String) -> Boolean?,
    invalidate: suspend () -> Unit,
): Boolean {
    val origin = resolved.url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor)
    if (origin == null || origin !in SearchPlaybackHints.audioSources) {
        invalidate()
        return false
    }
    return try {
        when (confirm(origin)) {
            true -> true
            false -> {
                invalidate()
                false
            }
            null -> false
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: SourceFailure) {
        if (error.httpCode in setOf(401, 403, 404, 410)) {
            invalidate()
        }
        false
    } catch (_: Exception) {
        false
    }
}

/**
 * Checks whether an opened local `AssetFileDescriptor` represents a non-empty readable asset.
 * When `length == UNKNOWN_LENGTH` (`< 0L`), reads 1 byte to reject empty SAF/virtual streams.
 */
internal fun checkLocalAssetReadable(length: Long, readFirstByte: () -> Int): Boolean = when {
    length > 0L -> true
    length == 0L -> false
    else -> readFirstByte() != -1
}

internal suspend fun filterLegacyLocalSearchTrack(
    track: Track,
    offline: Boolean,
    hasIntactDownload: Boolean,
    isLocalReadable: suspend (Track) -> Boolean,
    isKnownUnavailable: (String) -> Boolean,
): Track? {
    if (track.source == "hitmos") return null
    if (track.localUri.isNotBlank()) {
        if (isLocalReadable(track)) return track
        if (hasIntactDownload) return track.copy(localUri = "")
        if (track.source == "local" || offline || SearchSourcePolicy.localOnly(track.source)) return null
        return if (!isKnownUnavailable(track.id)) track.copy(localUri = "") else null
    }
    if (track.source == "local") return null
    if (hasIntactDownload) return track
    if (offline || SearchSourcePolicy.localOnly(track.source)) return null
    return if (!isKnownUnavailable(track.id)) track else null
}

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

class LibraryRepository(
    val context: Context,
    val dao: LibraryDao,
    val preferences: Preferences,
    val network: MusicNetwork,
    internal val isDownloadPackageIntact: (OfflineDownload) -> Boolean = {
        it.state == "complete" && it.uri.isNotBlank() && it.bytes > 0L
    },
) {
    val audioSettings=AudioSettingsStore(context)
    val providers=ProviderConnections(context,network.http)
    val desktopImport=DesktopLibraryImport(context)
    val soundCloud=SoundCloudClient(network, clientIdCacheFile = java.io.File(context.filesDir, "soundcloud-client-id.txt"))
    val youtube=InnerTubeClient(network)
    private val extraSources = ExtraTrackSources(network, providers)
    val musicCatalog = MusicCatalogRepository(context, dao, preferences, soundCloud, youtube, network,
        onProviderAvailability = { entries, reason -> availability.seedProviderStatuses(entries, reason) },
        isLocalReadable = ::isLocalTrackReadable,
        hasCompletedDownload = ::hasIntactCompletedDownload)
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
    internal val searchPlaybackHints = SearchPlaybackHints()
    private val searchMetadata by lazy { MusicBrainzSearch(network) }
    private val localIndex = LocalSearchIndex()
    private val localAvailability = LocalAvailabilityCache()
    internal val availability: TrackAvailabilityStore by lazy {
        TrackAvailabilityStore(
            scope = resolverScope,
            dao = dao,
            isOffline = { preferences.appearance.first().offline },
            hasCompletedDownload = ::hasIntactCompletedDownload,
            isLocalReadable = ::isLocalTrackReadable,
            hasFreshStream = ::hasFreshStreamForTrack,
            probeRemoteStream = { track -> probeRemoteForAvailability(track) },
            onInvalidateLocalCache = localAvailability::invalidate,
        )
    }
    private val indexedLibrary by lazy {
        dao.observeSearchLibrary().distinctUntilChanged().map { rows ->
            localAvailability.clear()
            localIndex.replace(rows)
            rows
        }.stateIn(resolverScope, SharingStarted.Lazily, null)
    }
    internal val searchProviderBudget = SearchProviderBudget()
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
        try {
            invalidate(id)
            dao.deleteTrack(id)
            availability.onTrackDeleted(id)
        }
        catch(error:Throwable){preferences.excludeLocalTrack(id,false);throw error}
    },dao::remember)}
    /** The restore shares the fence with the checkpoint and the removal of a track. */
    val backups by lazy {LibraryBackupStorage(context,dao,preferences){ block -> libraryWrites.guarded(block) }}
    private class PendingVerification(val track: Track, var refs: Int = 1, @Volatile var fallback: Track? = null)
    private val pendingVerification = mutableMapOf<String, PendingVerification>()
    private val lastNetworkFingerprint = java.util.concurrent.atomic.AtomicReference<String?>(null)
    @Volatile private var networkFingerprintInitialized = false

    private fun activeNetworkFingerprint(manager: android.net.ConnectivityManager?): String? {
        if (manager == null) return null
        return try {
            val active = manager.activeNetwork ?: return null
            val caps = manager.getNetworkCapabilities(active)
            val links = manager.getLinkProperties(active)
            val transports = listOf(
                android.net.NetworkCapabilities.TRANSPORT_WIFI,
                android.net.NetworkCapabilities.TRANSPORT_CELLULAR,
                android.net.NetworkCapabilities.TRANSPORT_ETHERNET,
                android.net.NetworkCapabilities.TRANSPORT_VPN,
            ).filter { caps?.hasTransport(it) == true }.joinToString(",")
            val iface = links?.interfaceName.orEmpty()
            val dns = links?.dnsServers?.mapNotNull { it.hostAddress }?.sorted()?.joinToString(",").orEmpty()
            val addrs = links?.linkAddresses?.mapNotNull { it.address?.hostAddress }?.sorted()?.joinToString(",").orEmpty()
            "${active.networkHandle}|$transports|$iface|$dns|$addrs"
        } catch (_: Exception) {
            null
        }
    }

    private fun handleNetworkCallbackChange(manager: android.net.ConnectivityManager?) {
        val next = activeNetworkFingerprint(manager)
        val prev = lastNetworkFingerprint.getAndSet(next)
        if (networkFingerprintInitialized && prev != next && next != null) {
            resolverScope.launch { streams.onExternalNetworkChange() }
            availability.onNetworkOrAccountChanged()
        }
        networkFingerprintInitialized = true
    }

    private val streams=StreamCache(
        resolverScope,
        networkIdentity = {
            if (networkFingerprintInitialized) lastNetworkFingerprint.get()
            else activeNetworkFingerprint(context.getSystemService(android.net.ConnectivityManager::class.java))
        },
        onNetworkChanged = { availability.onNetworkOrAccountChanged() },
    ) {key ->
        val parts=key.split('|',limit=4);val id=parts[0];val quality=parts.getOrElse(1){"high"}
        val pending = synchronized(pendingVerification) { pendingVerification[id] }
        val saved = track(id)
        val track = saved ?: pending?.track ?: throw SourceFailure("Трек отсутствует в очереди")
        resolveRemote(
            track,
            quality,
            parts.getOrNull(2)?.takeIf { it.isNotBlank() },
            rememberFallback = saved != null,
            preferredCandidates = searchPlaybackHints.candidates(track),
            onVerifiedFallback = { candidate -> pending?.fallback = candidate },
        )
    }
    fun onTrimMemory(level: Int) {
        availability.trimMemory()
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
            searchTracks = { source, query ->
                if (currentCoroutineContext()[SearchTransport.Key] != null)
                    searchProviderBudget.request(source, 2_500) { searchRemoteTracks(source, query) }
                else searchRemoteTracks(source, query)
            },
            resolveDirect = { track, source, quality ->
                if (currentCoroutineContext()[SearchTransport.Key] != null)
                    searchProviderBudget.request(source, 4_500) { resolveDirectStream(track, source, quality) }
                else resolveDirectStream(track, source, quality)
            },
            resolveDirectForDownload = { track, source, quality, budgetMs ->
                resolveDirectStream(track, source, quality, forDownload = true, budgetMs = budgetMs)
            },
            resolveYouTubeCandidates = { track, quality, excluded ->
                if (currentCoroutineContext()[SearchTransport.Key] != null)
                    searchProviderBudget.request("youtube", 4_500) { youtube.resolveCandidates(track, quality, excluded) }
                else youtube.resolveCandidates(track, quality, excluded)
            },
            resolveYouTubeCandidatesWithClients = { track, quality, excluded, excludedClients ->
                if (currentCoroutineContext()[SearchTransport.Key] != null)
                    searchProviderBudget.request("youtube", 4_500) {
                        youtube.resolveCandidates(track, quality, excluded, excludedClients)
                    }
                else youtube.resolveCandidates(track, quality, excluded, excludedClients)
            },
            isNetworkConnected = {
                try {
                    val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
                    val active = manager?.activeNetwork
                    val caps = active?.let(manager::getNetworkCapabilities)
                    active != null && caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                } catch (_: Exception) {
                    true
                }
            },
            resolveSoundCloudRenditions = { recording, quality ->
                if (currentCoroutineContext()[SearchTransport.Key] != null)
                    searchProviderBudget.request("soundcloud", 3_500) {
                        soundCloud.renditions(recording, quality, preferHls = quality == "high")
                    }
                else soundCloud.renditions(recording, quality, preferHls = quality == "high")
            },
            resolveSoundCloudRendition = { rendition ->
                if (currentCoroutineContext()[SearchTransport.Key] != null)
                    searchProviderBudget.request("soundcloud", 3_500) { soundCloud.resolve(rendition) }
                else soundCloud.resolve(rendition)
            },
            providerMappings = dao::providerMappings,
            putProviderMapping = dao::putProviderMapping,
            deleteProviderMapping = dao::deleteProviderMapping,
            freshStream = streams::fresh,
            invalidateStream = streams::invalidate,
            invalidateStreamIfUrl = streams::invalidateIfUrl,
            resolveYandexPlan = providers.yandex::resolutionPlan,
            resolveYandexVariant = { variant, expectedMs ->
                providers.yandex.resolveVariant(variant, expectedMs, network::probeYandexMp3Duration)
            },
            downloadCooldown = DownloadOriginCooldown(
                context.getSharedPreferences("nedotify-download-origin-cooldown", Context.MODE_PRIVATE)
            ),
            invalidateVkDownloadStream = vk::invalidateStream,
            refreshSoundCloudRendition = { recording, rendition, quality ->
                soundCloud.reResolve(recording, rendition, quality, preferHls = quality == "high")
            },
        )
    }

    init {
        resolverScope.launch {
            var lastYandexRevision = 0L
            providers.status
                .map { it.yandexRevision to it.spotifyRevision }
                .distinctUntilChanged()
                .drop(1)
                .collect { (yandexRev, _) ->
                    if (yandexRev != lastYandexRevision) {
                        lastYandexRevision = yandexRev
                        streams.invalidateMatching { it.startsWith("yandex:") }
                    }
                    availability.onNetworkOrAccountChanged()
                }
        }
        runCatching {
            val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
            if (manager != null) {
                lastNetworkFingerprint.set(activeNetworkFingerprint(manager))
                networkFingerprintInitialized = true
                manager.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) = handleNetworkCallbackChange(manager)
                    override fun onLost(network: android.net.Network) = handleNetworkCallbackChange(manager)
                    override fun onCapabilitiesChanged(
                        network: android.net.Network,
                        capabilities: android.net.NetworkCapabilities,
                    ) = handleNetworkCallbackChange(manager)
                    override fun onLinkPropertiesChanged(
                        network: android.net.Network,
                        linkProperties: android.net.LinkProperties,
                    ) = handleNetworkCallbackChange(manager)
                })
            }
        }
    }

    internal suspend fun hasIntactCompletedDownload(trackId: String): Boolean {
        val record = dao.download(trackId) ?: return false
        if (record.state != "complete") return false
        return runCatching { isDownloadPackageIntact(record) }.getOrDefault(false)
    }

    internal suspend fun intactCompletedDownloadIds(trackIds: List<String>): Set<String> {
        if (trackIds.isEmpty()) return emptySet()
        val rows = trackIds.distinct().chunked(900).flatMap { dao.completedDownloads(it) }
        val intact = HashSet<String>(rows.size)
        for (row in rows) {
            if (runCatching { isDownloadPackageIntact(row) }.getOrDefault(false)) {
                intact += row.trackId
            }
        }
        return intact
    }

    private suspend fun hasFreshStreamForTrack(track: Track): Boolean {
        val quality = audioSettings.settings.first().quality
        val scope = if (track.source == "yandex") providers.yandexScope(allowGuest = true) else null
        val key = streamKey(track, quality, scope)
        return streams.hasFresh(key)
    }

    internal suspend fun isLocalTrackReadable(track: Track): Boolean {
        if (track.localUri.isBlank()) return false
        return localAvailability.checkTrack(track) {
            if (readableLocalAsset(track)) LocalAvailability.FILE else LocalAvailability.UNAVAILABLE
        } == LocalAvailability.FILE
    }

    internal suspend fun probeRemoteForAvailability(track: Track): ResolvedStream {
        val quality = audioSettings.settings.first().quality
        val scope = if (track.source == "yandex") providers.yandexScope(allowGuest = true) else null
        // Isolated from StreamCache inflight entries so a Play tap never joins a 6.5s
        // speculative probe with rememberFallback = false ([A-19]).
        return streamResolution {
            resolveRemote(
                track = track,
                quality = quality,
                expectedScope = scope,
                budgetMillis = 6_500L,
                rememberFallback = false,
                acceptStream = { stream ->
                    val origin = stream.url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor)
                    origin != null && withinBudget(2_000L, RESOLUTION_DEADLINE_MESSAGE) {
                        when {
                            origin == "vk" && (stream.mimeType.equals("application/x-mpegURL", ignoreCase = true) ||
                                stream.url.toHttpUrlOrNull()?.encodedPath?.endsWith(".m3u8", ignoreCase = true) == true) ->
                                vk.probeHlsManifest(stream.url, track.durationMs) && network.confirmWaveAudio(stream, origin)
                            origin == "vk" && track.durationMs > 0L -> {
                                if (!network.confirmWaveAudio(stream, origin)) false
                                else {
                                    val probed = try {
                                        network.probeMp3DurationDetailed(stream.url, "vk")
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        Mp3DurationProbe(null, false)
                                    }
                                    !probed.hasSeekHeader || probed.durationMs == null ||
                                        matchesRecordingDuration(track.durationMs, probed.durationMs)
                                }
                            }
                            else -> network.confirmWaveAudio(stream, origin)
                        }
                    }
                },
            )
        }
    }

    suspend fun filterAvailableTracks(items: List<Track>): List<Track> = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext emptyList()
        val offline = preferences.appearance.first().offline
        val completed = intactCompletedDownloadIds(items.map(Track::id))
        items.filter { track ->
            if (DeletedTracks.isDeleted(track.id)) return@filter false
            if (track.source == "hitmos") return@filter false
            if (availability.currentStatus(track.id)?.status == TrackAvailability.EXTERNAL_ONLY) return@filter false
            if (track.id in completed) return@filter true
            if (track.source == "local") {
                return@filter track.localUri.isNotBlank() && isLocalTrackReadable(track)
            }
            if (offline) {
                return@filter track.localUri.isNotBlank() && isLocalTrackReadable(track)
            }
            if (track.localUri.isNotBlank() && isLocalTrackReadable(track)) return@filter true
            val route = DownloadAndPlaybackPolicy.route(track.source, DownloadAndPlaybackPolicy.Scenario.PLAYBACK, track.sourceId)
            if (route.directSource == null && route.fallbackSources.isEmpty()) return@filter false
            !availability.isKnownUnavailable(track.id)
        }
    }

    private suspend fun resolveRemote(track:Track,quality:String="high",expectedScope:String?=null,
        budgetMillis:Long=RESOLUTION_BUDGET_MS,deadlineMessage:String=RESOLUTION_DEADLINE_MESSAGE,
        rememberFallback:Boolean = true, failedSource:String?=null,
        acceptStream: (suspend (ResolvedStream) -> Boolean)? = null,
        onVerifiedFallback: (Track) -> Unit = {}, preferredCandidates: List<Track> = emptyList()):ResolvedStream =
        resolutionCoordinator.resolveRemote(
            track = track,
            quality = quality,
            expectedScope = expectedScope,
            budgetMillis = budgetMillis,
            deadlineMessage = deadlineMessage,
            rememberFallback = rememberFallback,
            failedSource = failedSource,
            acceptStream = acceptStream,
            onVerifiedFallback = onVerifiedFallback,
            preferredCandidates = preferredCandidates,
        )

    internal suspend fun resolveWaveAudio(
        track: Track,
        allowedSources: Set<String>,
        failedSource: String? = null,
    ): ResolvedStream? {
        if (allowedSources.isEmpty() || preferences.appearance.first().offline) return null
        val quality = audioSettings.settings.first().quality
        return resolutionCoordinator.resolveRemote(
            track,
            quality,
            budgetMillis = 12_000,
            rememberFallback = false,
            failedSource = failedSource,
            allowedAudioSources = allowedSources,
            acceptStream = { stream ->
                val origin = stream.url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor)
                origin != null && origin in allowedSources &&
                    withTimeoutOrNull(2_800) { network.confirmWaveAudio(stream, origin) } == true
            },
        ).copy(requestedQuality = quality)
    }

    internal suspend fun prepareYandexCatalogTrack(item: CatalogTrack): Track =
        resolutionCoordinator.prepareYandexCatalogTrack(item, providers.yandex.playable(item))

    internal suspend fun searchExtra(source: String, query: String): List<Track> = extraSources.search(source, query)

    internal suspend fun probePlaylistTrack(track: Track) {
        if (hasIntactCompletedDownload(track.id)) return
        if (track.localUri.isNotBlank()) {
            if (isLocalTrackReadable(track)) return
            if (track.source == "local") throw SourceFailure("Файл не найден на устройстве")
        }
        if (track.source == "local") throw SourceFailure("Нужно выбрать аудиофайл")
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

    private suspend fun resolveDirectStream(
        track: Track,
        source: String,
        quality: String,
        forDownload: Boolean = false,
        budgetMs: Long = ExtraTrackSources.PLAYBACK_LMUSIC_TIMEOUT_MS,
    ): ResolvedStream = when (source) {
        "soundcloud" -> soundCloud.resolve(track, quality)
        "youtube" -> youtube.resolve(track, quality)
        "yandex" -> providers.yandex.resolve(track, network::probeYandexMp3Duration)
        "lmusic" -> extraSources.resolveLMusic(
            id = track.sourceId,
            expectedDurationMs = track.durationMs,
            timeoutMs = if (forDownload) {
                minOf(budgetMs, ExtraTrackSources.DOWNLOAD_LMUSIC_TIMEOUT_MS)
                    .coerceAtLeast(ExtraTrackSources.PLAYBACK_LMUSIC_TIMEOUT_MS)
            } else {
                ExtraTrackSources.PLAYBACK_LMUSIC_TIMEOUT_MS
            },
        )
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
        beforeTransfer: suspend () -> Unit = {},
        cleanupFailedFormat: suspend (ResolvedStream) -> Unit = {},
        transfer: suspend (ResolvedStream) -> Unit,
    ): ResolvedStream = resolutionCoordinator.resolveDownload(
        track = track,
        canTryNext = canTryNext,
        rememberFallback = true,
        hasTransferProgress = hasTransferProgress,
        qualityOverride = quality,
        beforeTransfer = beforeTransfer,
        cleanupFailedFormat = cleanupFailedFormat,
        transfer = transfer,
    )
    internal suspend fun invalidatePlaybackStream(id: String, url: String) {
        streams.invalidateUrlMatching({ it.startsWith("$id|") }, url)
    }

    suspend fun invalidate(id:String) {
        streams.invalidateMatching {it.startsWith("$id|")}
        vk.invalidateStream(id)
    }
    suspend fun saveYandexToken(token: String) {
        providers.saveYandexToken(token)
        streams.invalidateMatching { it.startsWith("yandex:") }
    }
    suspend fun logoutProvider(provider:String) {
        providers.logout(provider)
        if(provider=="yandex")streams.invalidateMatching {it.startsWith("yandex:")}
    }
    suspend fun offline(value:Boolean) {
        preferences.offline(value)
        if (value) {
            availability.cancelRemoteProbes()
            streams.cancelAll()
            searchPlaybackHints.clear()
            soundCloud.cancelPending()
        }
    }

    internal fun searchEverywhere(query: String, offline: Boolean, downloadedBytes: (String) -> Long) =
        searchEverywhere(query, offline, originalOnly = false, downloadedBytes = downloadedBytes)

    internal suspend fun warmSearchTrack(track: Track, quality: String): Track? {
        if (SearchSourcePolicy.localOnly(track.source) || preferences.appearance.first().offline) return null
        val key = streamKey(track, quality, null)
        var checked = false
        var matched: Track? = null
        val resolved = streamResolution { streams.get(key) { withContext(SearchTransport) {
            val stream = resolutionCoordinator.resolveRemote(track, quality,
                budgetMillis = 5_500, rememberFallback = false,
                allowedAudioSources = SearchPlaybackHints.audioSources.filter(searchProviderBudget::available).toSet(),
                preferredCandidates = searchPlaybackHints.candidates(track),
                onVerifiedFallback = { matched = it },
                acceptStream = { resolved ->
                    val origin = resolved.url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor)
                    origin in SearchPlaybackHints.audioSources &&
                        withTimeoutOrNull(2_500) { network.confirmWaveAudio(resolved, checkNotNull(origin)) } == true
                })
            matched?.let { searchPlaybackHints.confirm(track, it) }
            checked = true
            stream.copy(expiresAt = if (stream.expiresAt > 0) stream.expiresAt else System.currentTimeMillis() + 30_000,
                requestedQuality = quality)
        } } }
        if (!checked) {
            val confirmed = confirmCachedSearchStream(
                resolved = resolved,
                confirm = { origin -> withTimeoutOrNull(2_500) { network.confirmWaveAudio(resolved, origin) } },
                invalidate = { streams.invalidateIfUrl(key, resolved.url) },
            )
            if (!confirmed) return null
        }
        matched?.let { searchPlaybackHints.confirm(track, it) }

        return track
    }

    private val searchCoordinator by lazy {
        SearchCoordinator(
            isOffline = { preferences.appearance.first().offline },
            audioQuality = { audioSettings.settings.first().quality },
            spotifyConnected = providers::hasSpotifyConnection,
            spotifyRevision = { providers.status.value.spotifyRevision },
            primary = listOf("youtube" to youtube::searchMusicPage, "soundcloud" to soundCloud::searchMusicPage),
            searchRemoteTracks = ::searchRemoteTracks,
            searchLocalResults = ::searchLocalPage,
            findLyricTracks = ::findLyricTracks,
            resolveLyricsMetadata = ::resolveLyricsMetadata,
            artistBestResultResolver = artistBestResultResolver,
            onlineLyricsSearch = onlineLyricsSearch,
            deezerPlaylists = deezerPlaylists,
            searchProviderBudget = searchProviderBudget,
            warmAudio = ::warmSearchTrack,
            isTrackUnavailable = availability::isKnownUnavailable,
            onTrackAvailabilityResolved = { id, status -> availability.recordPlaybackOutcome(id, status) },
            rememberAlternatives = searchPlaybackHints::remember,
            metadataHint = searchMetadata::hint,
            onMetrics = { metrics -> if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) android.util.Log.d("SearchMetrics", metrics.toString()) },
        )
    }

    internal fun searchEverywhere(
        query: String,
        offline: Boolean,
        originalOnly: Boolean,
        cursors: List<SearchCursor> = emptyList(),
        lyricsOnly: Boolean = false,
        downloadedBytes: (String) -> Long,
    ) = searchCoordinator.search(SearchRequest(query, offline, originalOnly, cursors, lyricsOnly), downloadedBytes)

    internal suspend fun searchLocalResults(
        query: String, originalOnly: Boolean, offline: Boolean, downloadedBytes: (String) -> Long,
    ): List<MusicSearchHit> = searchLocalPage(query, originalOnly, offline, downloadedBytes, 0)

    private suspend fun searchLocalPage(
        query: String, originalOnly: Boolean, offline: Boolean, downloadedBytes: (String) -> Long,
        offset: Int,
    ): List<MusicSearchHit> = withContext(Dispatchers.IO) {
        val term = query.trim().replace(searchWhitespace, " ")
        val playlists = if (offset > 0) emptyList() else dao.playlists().first().filter { matchesLocalSearch(term, it.playlist.name) }
        val covers = if (playlists.isEmpty()) emptyMap() else dao.playlistCovers().first().associateBy(PlaylistCover::playlistId)
        val collections = playlists.map {
            MusicSearchHit.Playlist("local", it.playlist.id, it.playlist.name,
                covers[it.playlist.id]?.coverUrl.orEmpty(), trackCount = it.count)
        } + (if (offset > 0) emptyList() else dao.smartPlaylists().first()).filter { matchesLocalSearch(term, it.name) }.map {
            MusicSearchHit.Playlist("local", it.id, it.name, smart = true)
        }
        val ready = withTimeoutOrNull(1_200) { indexedLibrary.first { it != null } }
        val matches = if (ready != null) localIndex.search(term, originalOnly, offline)
            else localIndex.scan(dao.observeSearchLibrary().first(), term, originalOnly, offline)
        val ordered = if (offset == 0) matches.recordings + matches.artists + matches.albums else matches.recordings
        val ids = ordered.map { it.track.id }.distinct()
        val byId = ids.chunked(200).flatMap { dao.tracks(it) }.associateBy(Track::id)
        suspend fun available(row: SearchLibraryEntry): Track? {
            val track = byId[row.track.id] ?: return null
            val availability = localAvailability.check(row) {
                when {
                    searchReadableLocalAsset(track) -> LocalAvailability.FILE
                    row.downloadedBytes > 0 && downloadedBytes(track.id) >= row.downloadedBytes -> LocalAvailability.DOWNLOAD
                    else -> LocalAvailability.UNAVAILABLE
                }
            }
            return when (availability) {
                LocalAvailability.FILE -> track
                LocalAvailability.DOWNLOAD -> track.copy(localUri = "")
                LocalAvailability.UNAVAILABLE -> null
            }
        }
        val recordings = mutableListOf<MusicSearchHit.Recording>()
        var skipped = 0
        for (row in matches.recordings) {
            ensureActive()
            if (recordings.size >= 24) break
            val local = available(row)
            if (local != null) {
                if (skipped++ < offset) continue
                recordings += MusicSearchHit.Recording(local, cataloguePlayable = true,
                    availability = SearchAvailability.LOCAL_VERIFIED)
            } else if (!offline && row.track.source == "vk") {
                if (availability.isKnownUnavailable(row.track.id)) continue
                if (skipped++ < offset) continue
                byId[row.track.id]?.let {
                    recordings += MusicSearchHit.Recording(it.copy(localUri = ""), temporaryUnverified = true,
                        availability = SearchAvailability.UNVERIFIED)
                }
            }
        }
        val artists = (if (offset > 0) emptyList() else matches.artists).asSequence().filter { it.localCandidate }.take(24).toList()
            .filter { available(it) != null }.map { it.track }
        val albums = (if (offset > 0) emptyList() else matches.albums).asSequence().filter { it.localCandidate }.take(24).toList()
            .filter { available(it) != null }.map { it.track }
        val catalog = musicCatalog.deviceSearchHits(artists, albums).map { MusicSearchHit.Catalog(it) }
        val lyricHits = if (offset == 0 && offline && !originalOnly && lyricsQueryLooksLikeFragment(term) &&
            !SmartSearchRanker(term).hasStrongMatch(recordings + catalog + collections))
            findLyricTracks(term, online = false, downloadedBytes) else emptyList()
        (recordings + collections + catalog + lyricHits).mapNotNull { SearchSourcePolicy.admit(it, local = true) }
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
            if (local == null && (SearchSourcePolicy.localOnly(cached.source) || SearchSourcePolicy.localOnly(saved?.source.orEmpty()))) return@mapNotNull null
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
                    lyricsMatch = true, lyricsConfidence = match.confidence,
                    availability = SearchAvailability.LOCAL_VERIFIED.takeIf { local != null })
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

    private suspend fun availableLocalTracks(tracks: List<Track>, downloadedBytes: (String) -> Long): List<Track> {
        if (tracks.isEmpty()) return emptyList()
        val downloads = dao.completedDownloads(tracks.map(Track::id)).associateBy(OfflineDownload::trackId)
        return tracks.mapNotNull { track ->
            currentCoroutineContext().ensureActive()
            if (searchReadableLocalAsset(track)) track else downloads[track.id]?.takeIf {
                it.bytes > 0 && downloadedBytes(track.id) >= it.bytes
            }?.let { track.copy(localUri = "") }
        }
    }

    internal fun searchReadableLocalAsset(track: Track): Boolean {
        if (!readableLocalAsset(track)) return false
        if (!SearchSourcePolicy.localOnly(track.source)) return true
        // Previously attached Yandex assets need positive audio evidence before
        // becoming local-only search candidates.
        return try {
            android.media.MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(context, track.localUri.toUri())
                retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes" &&
                    (retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: 0L) > 0L
            }
        } catch (_: Exception) { false }
    }

    internal fun readableLocalAsset(track: Track): Boolean = track.localUri.isNotBlank() && try {
        context.contentResolver.openAssetFileDescriptor(track.localUri.toUri(), "r")?.use { afd ->
            checkLocalAssetReadable(afd.length) {
                afd.createInputStream().use { it.read() }
            }
        } == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: java.io.IOException) {
        false
    } catch (_: RuntimeException) {
        false
    }

    internal fun observeSearchLibrary() = combine(
        indexedLibrary.filterNotNull(), dao.playlists().distinctUntilChanged(),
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
            val offlineNow = preferences.appearance.first().offline
            val matches=mutableListOf<String>();var offset=0
            while(matches.size<100) {
                ensureActive()
                val page=dao.searchPage(500,offset)
                matches+=page.filter { matchesLocalSearch(cleanQuery, it.title, it.artist, it.album) }.map { it.id }
                if(page.size<500)break
                offset+=page.size
            }
            val candidateIds = matches.take(100)
            val found = dao.tracks(candidateIds).associateBy { it.id }
            val intactDownloads = intactCompletedDownloadIds(candidateIds)
            candidateIds.mapNotNull { id ->
                val track = found[id] ?: return@mapNotNull null
                filterLegacyLocalSearchTrack(
                    track = track,
                    offline = offlineNow,
                    hasIntactDownload = id in intactDownloads,
                    isLocalReadable = { searchReadableLocalAsset(it) },
                    isKnownUnavailable = availability::isKnownUnavailable,
                )
            }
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
            val result = try {
                streams.get(key)
            } catch (error: Exception) {
                val offlineNow = runCatching { preferences.appearance.first().offline }.getOrDefault(false)
                if (track.source != "hitmos" && classifyAvailabilityFailure(error, offlineNow) == TrackAvailability.UNAVAILABLE) {
                    availability.recordPlaybackOutcome(track.id, TrackAvailability.UNAVAILABLE, error.message.orEmpty())
                }
                throw error
            }
            if(scope!=null && providers.yandexScope(allowGuest = true)!=scope)throw SourceFailure("Аккаунт изменился. Повторите воспроизведение")
            result
        }}
    }

    internal suspend fun recoverPlayback(track: Track, failedSource: String?): ResolvedStream {
        invalidate(track.id)
        if (failedSource == null) return resolve(track)
        return streamResolution {
            resolveRemote(track, audioSettings.settings.first().quality, failedSource = failedSource, preferredCandidates = searchPlaybackHints.candidates(track))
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
            "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND COALESCE(${MediaStore.Audio.Media.RELATIVE_PATH}, '') NOT LIKE 'Music/NeDotify%'",null,null)?.use { cursor ->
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
        if (items.any { it.id == requestedId && it.source == "hitmos" }) {
            throw SourceFailure("Для этого источника воспроизведение недоступно")
        }
        val playable = eligibleQueueTracks(items)
        if (playable.none { it.id == requestedId }) throw SourceFailure("Трек удалён из библиотеки")
        dao.ensureTracks(playable)
        playable
    }

    /** Verify remote playability and warm StreamCache before persisting an unverified track in Room. */
    suspend fun prepareVerifiedPlayback(items: List<Track>, requestedId: String): List<Track> {
        val initial = libraryWrites.guarded {
            if (items.any { it.id == requestedId && it.source == "hitmos" }) {
                throw SourceFailure("Для этого источника воспроизведение недоступно")
            }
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
                (pending.fallback ?: searchPlaybackHints.verifiedFallback(requested))?.let { resolutionCoordinator.rememberRecording(requested, it) }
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
        if (track.source == "hitmos") throw SourceFailure("Для этого трека загрузка недоступна")
        if (DeletedTracks.isDeleted(track.id)) throw SourceFailure("Трек удалён из библиотеки")
        dao.remember(track)
    }

    private suspend fun eligibleQueueTracks(items: List<Track>): List<Track> {
        val excluded = preferences.excludedLocalTracks()
        return items.filterNot {
            it.source == "hitmos" ||
                DeletedTracks.isDeleted(it.id) ||
                (it.id in excluded && dao.track(it.id) == null)
        }
    }

    suspend fun track(id:String):Track?=dao.track(id)
    suspend fun flowCandidates(excluding:Set<String>,limit:Int):List<Track> = discoveryEngine.selectFlow(excluding,limit)
    suspend fun attachLocal(trackId:String,uri:Uri)=withContext(Dispatchers.IO) {
        if(uri.scheme!="content")throw SourceFailure("Выберите файл в системном окне")
        val resolver=context.contentResolver
        val mime=resolver.getType(uri).orEmpty()
        if(mime.isNotBlank() && !mime.startsWith("audio/") && mime!="application/ogg")
            throw SourceFailure("Выберите аудиофайл")
        val readable = try {
            resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                checkLocalAssetReadable(afd.length) {
                    afd.createInputStream().use { it.read() }
                }
            } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: java.io.IOException) {
            false
        } catch (_: RuntimeException) {
            false
        }
        if (!readable) throw SourceFailure("Не удалось открыть аудиофайл")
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
        localAvailability.invalidate(trackId)
        availability.recordPlaybackOutcome(trackId, TrackAvailability.AVAILABLE, isLocal = true)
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
