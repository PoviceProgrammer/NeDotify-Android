package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.nedotify.app.downloads.DeterministicAudioDefect
import ru.nedotify.app.downloads.InvalidDownloadedAudio
import ru.nedotify.app.downloads.DownloadOriginCooldown
import ru.nedotify.app.downloads.MeteredNetworkDeferredException
import ru.nedotify.app.downloads.canTrySameRecordingFormat
import ru.nedotify.app.downloads.downloadRetry
import ru.nedotify.app.downloads.isProgressiveRestartRequired
import ru.nedotify.app.downloads.mediaResponseStatus

/**
 * Coordinates playback cascades, catalog-track preparation, and download resolution
 * independently of Android `Context` or Room database wiring (`AUD-062`).
 */
internal class StreamResolutionCoordinator(
    private val isOffline: suspend () -> Boolean,
    private val currentQuality: suspend () -> String,
    private val yandexScope: suspend () -> String,
    private val soundCloudNeedsClientId: suspend () -> Boolean,
    private val searchTracks: suspend (source: String, query: String) -> List<Track>,
    private val resolveDirect: suspend (track: Track, source: String, quality: String) -> ResolvedStream,
    private val resolveSoundCloudRenditions: suspend (track: Track, quality: String) -> List<SoundCloudRendition>,
    private val resolveSoundCloudRendition: suspend (rendition: SoundCloudRendition) -> ResolvedStream,
    private val providerMappings: suspend (trackId: String) -> List<ProviderMapping>,
    private val putProviderMapping: suspend (ProviderMapping) -> Unit,
    private val deleteProviderMapping: suspend (trackId: String, source: String, sourceId: String) -> Unit,
    private val freshStream: suspend (key: String) -> ResolvedStream?,
    private val invalidateStream: suspend (key: String) -> Unit,
    private val resolveYandexPlan: (suspend (track: Track) -> YandexCatalog.ResolutionPlan)? = null,
    private val resolveYandexVariant: (suspend (variant: YandexDownloadVariant, expectedDurationMs: Long) -> ResolvedStream)? = null,
    private val now: () -> Long = System::currentTimeMillis,
    private val cascadeFactory: (Long) -> ResolutionCascade = { ResolutionCascade(it) },
    private val downloadCooldown: DownloadOriginCooldown = DownloadOriginCooldown(),
    private val invalidateVkDownloadStream: (String) -> Unit = {},
    private val refreshSoundCloudRendition: (suspend (Track, SoundCloudRendition, String) -> ResolvedStream)? = null,
    private val resolveYouTubeCandidates: (suspend (track: Track, quality: String, excludedIdentities: Set<String>) -> List<ResolvedStream>)? = null,
    private val isNetworkConnected: () -> Boolean = { true },
    private val invalidateStreamIfUrl: (suspend (key: String, url: String) -> Unit)? = null,
    private val resolveYouTubeCandidatesWithClients: (suspend (
        track: Track,
        quality: String,
        excludedIdentities: Set<String>,
        excludedClients: Set<YouTubeClientProfile>,
    ) -> List<ResolvedStream>)? = null,
    private val resolveDirectForDownload: (suspend (
        track: Track,
        source: String,
        quality: String,
        budgetMs: Long,
    ) -> ResolvedStream)? = null,
) {
    suspend fun resolveRemote(
        track: Track,
        quality: String = "high",
        expectedScope: String? = null,
        budgetMillis: Long = RESOLUTION_BUDGET_MS,
        deadlineMessage: String = RESOLUTION_DEADLINE_MESSAGE,
        rememberFallback: Boolean = true,
        failedSource: String? = null,
        allowedAudioSources: Set<String>? = null,
        acceptStream: (suspend (ResolvedStream) -> Boolean)? = null,
        preferredCandidates: List<Track> = emptyList(),
        onVerifiedFallback: (Track) -> Unit = {},
    ): ResolvedStream {
        val scope = if (track.source == "yandex") yandexScope() else null
        if (expectedScope != null && scope != expectedScope) {
            throw SourceFailure("Аккаунт изменился. Повторите воспроизведение")
        }
        val result = onlineSource(isOffline) {
            if (track.source == "youtube") {
                return@onlineSource resolveYouTubePlayback(track, quality, budgetMillis, deadlineMessage,
                    rememberFallback, failedSource, allowedAudioSources, acceptStream, preferredCandidates, onVerifiedFallback)
            }
            val cascade = cascadeFactory(budgetMillis)
            cascade.resolve(
                playbackResolutionAttempts(
                    track = track,
                    quality = quality,
                    deadlineMessage = deadlineMessage,
                    rememberFallback = rememberFallback,
                    failedSource = failedSource,
                    allowedAudioSources = allowedAudioSources,
                    acceptStream = acceptStream,
                    preferredCandidates = preferredCandidates,
                    onVerifiedFallback = onVerifiedFallback,
                )
            )
        }
        if (scope != null && yandexScope() != scope) {
            throw SourceFailure("Аккаунт изменился. Повторите воспроизведение")
        }
        return result
    }

    private data class PlaybackCandidate(val stream: ResolvedStream, val recording: Track?)

    /** The original gets a bounded head start in selection; every provider starts its work immediately. */
    private suspend fun resolveYouTubePlayback(
        track: Track,
        quality: String,
        budget: Long,
        message: String,
        rememberFallback: Boolean,
        failedSource: String?,
        allowedAudioSources: Set<String>?,
        acceptStream: (suspend (ResolvedStream) -> Boolean)?,
        preferredCandidates: List<Track>,
        onVerifiedFallback: (Track) -> Unit,
    ): ResolvedStream = coroutineScope {
        val admitted = ResolutionIdentity.admittedInOrder(track, preferredCandidates)
        val sources = DownloadAndPlaybackPolicy.orderedSources("youtube")
            .filter { allowedAudioSources == null || it in allowedAudioSources }
        val allJobs = sources.associateWith { source ->
            async {
                try {
                    var recording: Track? = null
                    val stream = if (source == "youtube") {
                        resolveWith(track, source, quality, message, budget)
                    } else {
                        resolveMatchedRecording(track, source, quality, message, budget,
                            rememberFallback = false, preferredCandidates = admitted.filter { it.source == source },
                            onVerifiedFallback = { recording = it })
                    }
                    val accepted = stream?.takeIf { acceptStream == null || acceptStream(it) }
                    Result.success(accepted?.let { PlaybackCandidate(it, recording) })
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Result.failure<PlaybackCandidate?>(failure)
                }
            }
        }
        val jobs = allJobs.toMutableMap()
        var firstFailure: Throwable? = null
        var transientFailure: Throwable? = null
        fun candidate(result: Result<PlaybackCandidate?>): PlaybackCandidate? {
            result.exceptionOrNull()?.let { error ->
                if (firstFailure == null) firstFailure = error
                if (transientFailure == null && isTransientResolutionFailure(error)) transientFailure = error
            }
            return result.getOrNull()
        }
        suspend fun firstAvailable(): PlaybackCandidate? {
            // A provider that failed during playback is held in reserve during recovery.
            val retry = failedSource?.let(jobs::remove)
            while (jobs.isNotEmpty()) {
                val (source, result) = select<Pair<String, Result<PlaybackCandidate?>>> {
                    jobs.forEach { (source, task) -> task.onAwait { source to it } }
                }
                jobs.remove(source)
                candidate(result)?.let { return it }
            }
            return retry?.await()?.let(::candidate)
        }
        try {
            val originalTask = jobs["youtube"]
            val original = if (failedSource == null && originalTask != null) {
                val headStart = if (jobs.size > 1) {
                    minOf((budget * 6L) / 10L, YOUTUBE_PARALLEL_PLAYBACK_BUDGET_MS).coerceAtLeast(1L)
                } else {
                    minOf(budget, YOUTUBE_PARALLEL_PLAYBACK_BUDGET_MS)
                }
                val result = withTimeoutOrNull(headStart) {
                    originalTask.await()
                }
                result?.let {
                    jobs.remove("youtube")
                    candidate(it)
                }
            } else null
            val chosen = original ?: firstAvailable()
                ?: throw (transientFailure ?: firstFailure ?: SourceFailure("Подходящая версия трека не найдена в аудиоисточниках"))
            chosen.recording?.let {
                if (rememberFallback) rememberRecording(track, it) else onVerifiedFallback(it)
            }
            chosen.stream
        } finally {
            // Cancel even a reserved retry when another provider has won.
            allJobs.values.forEach { it.cancel() }
        }
    }

    fun playbackResolutionAttempts(
        track: Track,
        quality: String,
        deadlineMessage: String,
        rememberFallback: Boolean,
        failedSource: String?,
        allowedAudioSources: Set<String>? = null,
        acceptStream: (suspend (ResolvedStream) -> Boolean)? = null,
        preferredCandidates: List<Track> = emptyList(),
        onVerifiedFallback: (Track) -> Unit = {},
    ): List<suspend (Long) -> ResolvedStream?> {
        val route = DownloadAndPlaybackPolicy.route(track.source, DownloadAndPlaybackPolicy.Scenario.PLAYBACK, track.sourceId)
        val directSource = route.directSource
        if (directSource == null && route.fallbackSources.isEmpty()) {
            throw SourceFailure("Для этого источника воспроизведение недоступно")
        }
        val admitted = ResolutionIdentity.admittedInOrder(
            track, preferredCandidates.filter { it.source in SearchPlaybackHints.audioSources },
        )
        val sources = (route.orderedSources + admitted.map(Track::source)).distinct()
            .filter { allowedAudioSources == null || it in allowedAudioSources }
            .sortedBy { it == failedSource }
        return buildList {
            for ((index, source) in sources.withIndex()) add { left ->
                val attemptBudget = when {
                    source == "youtube" && index < sources.lastIndex ->
                        minOf((left / 2).coerceAtLeast(1), YOUTUBE_PLAYBACK_BUDGET_MS)
                    source == directSource && source == "vk" -> minOf(left, VK_PLAYBACK_BUDGET_MS)
                    source == directSource && source == "yandex" ->
                        if (index < sources.lastIndex) minOf((left / 2).coerceAtLeast(1), YANDEX_PLAYBACK_BUDGET_MS)
                        else minOf(left, YANDEX_PLAYBACK_BUDGET_MS)
                    index == sources.lastIndex || (source == directSource && failedSource == null) -> left
                    else -> (left / 2).coerceAtLeast(1)
                }
                var fallback: Track? = null
                val resolved = if (source == directSource) {
                    resolveWith(track, source, quality, deadlineMessage, attemptBudget)
                } else {
                    resolveMatchedRecording(
                        track, source, quality, deadlineMessage, attemptBudget,
                        rememberFallback = rememberFallback && acceptStream == null,
                        preferredCandidates = admitted.filter { it.source == source },
                        onVerifiedFallback = { fallback = it },
                    )
                }
                if (resolved != null && (acceptStream == null || acceptStream(resolved))) {
                    fallback?.let {
                        if (rememberFallback) rememberRecording(track, it) else onVerifiedFallback(it)
                    }
                    resolved
                } else null
            }
            if (route.catalogueOnly) {
                add { throw SourceFailure("Подходящая версия трека не найдена в аудиоисточниках") }
            }
        }
    }

    suspend fun prepareYandexCatalogTrack(item: CatalogTrack, playable: Track): Track {
        val quality = currentQuality()
        val scope = yandexScope()
        val fallbacks = DownloadAndPlaybackPolicy.fallbackSources(
            "yandex",
            DownloadAndPlaybackPolicy.Scenario.CATALOG_IMPORT,
        )
        val attempts = buildList<suspend (Long) -> Track?> {
            add { remaining ->
                try {
                    resolveWith(playable, "yandex", quality, RESOLUTION_DEADLINE_MESSAGE, minOf(remaining, YANDEX_PLAYBACK_BUDGET_MS))
                } catch (failure: SourceFailure) {
                    if (failure.httpCode == 403 || (failure.httpCode == 401 && item.provider == "yandex-public")) {
                        throw SourceFailure("Полная запись Яндекс Музыки недоступна", failure.httpCode)
                    }
                    throw failure
                }
                if (yandexScope() != scope) {
                    throw SourceFailure("Аккаунт изменился. Повторите действие")
                }
                playable
            }
            for ((index, source) in fallbacks.withIndex()) {
                add { remaining ->
                    val budget = (remaining / (fallbacks.size - index)).coerceAtLeast(1)
                    var candidate: Track? = null
                    resolveMatchedRecording(
                        playable, source, quality, RESOLUTION_DEADLINE_MESSAGE, budget, rememberFallback = false,
                    ) { candidate = it }
                    candidate?.let {
                        it.copy(
                            title = playable.title,
                            artist = playable.artist,
                            album = playable.album,
                            coverUrl = playable.coverUrl.ifBlank { it.coverUrl },
                        )
                    }
                }
            }
        }
        return cascadeFactory(RESOLUTION_BUDGET_MS).resolve(attempts)
    }

    suspend fun resolveMatchedRecording(
        track: Track,
        source: String,
        quality: String,
        deadlineMessage: String,
        budget: Long,
        rememberFallback: Boolean,
        preferredCandidates: List<Track> = emptyList(),
        onVerifiedFallback: (Track) -> Unit = {},
    ): ResolvedStream? = withinBudget(budget, deadlineMessage) {
        val providerBudget = cascadeFactory(budget)
        val remembered = providerMappings(track.id).firstOrNull { it.source == source }?.candidate()
        val cached = ResolutionIdentity.admittedInOrder(
            track, (preferredCandidates + listOfNotNull(remembered)).distinctBy(Track::id),
        ).take(3)
        val seen = mutableSetOf<String>()
        for (candidate in cached) {
            seen += candidate.id
            try {
                // Allocate enough budget for a cold SoundCloud client_id scrape after process restart (AUD-011).
                val rememberedBudget = if (source == "soundcloud" && soundCloudNeedsClientId()) {
                    minOf(SOUNDCLOUD_COLD_REQUEST_BUDGET_MS, providerBudget.remaining())
                } else {
                    minOf(2_000L, providerBudget.remaining())
                }
                val stream = resolveWith(
                    candidate, source, quality, deadlineMessage, rememberedBudget, expectedDurationMs = track.durationMs,
                )
                if (!rememberFallback) onVerifiedFallback(candidate)
                else if (candidate.id != remembered?.id) rememberRecording(track, candidate)
                return@withinBudget stream
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: SourceFailure) {
                if (failure.requestsDelay()) throw failure
            } catch (_: Exception) {
                // Look for a new match if the remembered recording stopped working.
            }
        }
        val queries = recordingQueries(track).let { if (source == "soundcloud" || source == "lmusic") it.take(2) else it.take(1) }
        var firstError: Exception? = null
        var transientError: Exception? = null
        var budgetExhausted = false
        for ((queryIndex, query) in queries.withIndex()) {
            val queriesLeft = queries.size - queryIndex
            val remaining = providerBudget.remaining()
            if (remaining <= 0L) {
                budgetExhausted = true
                break
            }
            val coldSoundCloudSearch = source == "soundcloud" && queryIndex == 0 && soundCloudNeedsClientId()
            val slice = cascadeFactory(
                if (coldSoundCloudSearch) remaining else (remaining / queriesLeft).coerceAtLeast(1)
            )
            val found = try {
                val searchBudget = if (coldSoundCloudSearch) {
                    minOf((slice.remaining() - 2_000L).coerceAtLeast(1), 13_000L)
                } else {
                    minOf(slice.remaining(), FALLBACK_SEARCH_BUDGET_MS)
                }
                withinBudget(searchBudget, deadlineMessage) { searchTracks(source, query) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (failure is SourceFailure && failure.requestsDelay()) throw failure
                if (firstError == null) firstError = failure
                if (transientError == null && isTransientResolutionFailure(failure)) transientError = failure
                continue
            }
            val candidates = ResolutionIdentity.admittedInOrder(track, found.filter { it.source == source && it.id !in seen }).take(3)
            for ((index, candidate) in candidates.withIndex()) {
                seen += candidate.id
                val attemptBudget = slice.remaining() / (candidates.size - index)
                if (attemptBudget == 0L) {
                    budgetExhausted = true
                    break
                }
                try {
                    val stream = resolveWith(
                        candidate, source, quality, deadlineMessage, attemptBudget, expectedDurationMs = track.durationMs,
                    )
                    if (rememberFallback) rememberRecording(track, candidate) else onVerifiedFallback(candidate)
                    return@withinBudget stream
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (failure is SourceFailure && failure.requestsDelay()) throw failure
                    if (firstError == null) firstError = failure
                    if (transientError == null && isTransientResolutionFailure(failure)) transientError = failure
                }
            }
        }
        transientError?.let { throw it }
        if (budgetExhausted) {
            throw SourceConnectionFailure(deadlineMessage, firstError ?: RuntimeException("Fallback budget exhausted"))
        }
        firstError?.let { throw it }
        null
    }

    suspend fun resolveDownload(
        track: Track,
        canTryNext: (Exception) -> Boolean,
        rememberFallback: Boolean,
        hasTransferProgress: () -> Boolean = { false },
        qualityOverride: String? = null,
        beforeTransfer: suspend () -> Unit = {},
        cleanupFailedFormat: suspend (ResolvedStream) -> Unit = {},
        transfer: suspend (ResolvedStream) -> Unit,
    ): ResolvedStream {
        if (!canDownloadTrack(track)) throw SourceFailure("Для этого трека загрузка недоступна")
        if (isOffline()) throw SourceFailure("Включён офлайн-режим")
        val quality = qualityOverride ?: currentQuality()
        val scope = if (track.source == "yandex") yandexScope() else null
        val key = streamKey(track, quality, scope)
        val resolution = DownloadResolution(DOWNLOAD_RESOLUTION_BUDGET_MS, DOWNLOAD_DEADLINE_MESSAGE,
            canTryNext, downloadCooldown, now)

        var lastTransferStatus: Int? = null
        var lastTransferError: Exception? = null
        val failedYouTubeIdentities = mutableSetOf<String>()
        val exhaustedYouTubeTargets = mutableSetOf<String>()
        val hasYouTubeCandidates = resolveYouTubeCandidatesWithClients != null || resolveYouTubeCandidates != null

        fun isMeteredError(error: Throwable): Boolean =
            generateSequence<Throwable>(error) { it.cause }.take(12).any { it is MeteredNetworkDeferredException }

        fun isAudioDefect(error: Throwable): Boolean =
            error is InvalidDownloadedAudio ||
                generateSequence<Throwable>(error) { it.cause }.take(12).any { it is DeterministicAudioDefect }

        fun isPureTransportIo(error: Exception, progressed: Boolean, connected: Boolean): Boolean =
            mediaResponseStatus(error) == null &&
                !isAudioDefect(error) &&
                !isProgressiveRestartRequired(error) &&
                canTrySameRecordingFormat(error, progressed, connected)

        fun youTubeClientOf(stream: ResolvedStream): YouTubeClientProfile? =
            YouTubeClientProfile.forClientName(stream.clientName)
                ?: stream.url.toHttpUrlOrNull()?.let(YouTubeClientProfile::forMediaUrl)

        suspend fun invalidateRejectedStream(origin: String, url: String) {
            when (origin) {
                "youtube" -> invalidateStreamIfUrl?.invoke(key, url) ?: invalidateStream(key)
                "vk" -> invalidateVkDownloadStream(track.id)
            }
        }

        suspend fun offer(
            origin: String,
            stream: ResolvedStream,
            warmYouTube: Boolean = false,
            allowSameRecordingIoFallback: Boolean = false,
            preserveProgress: Boolean = false,
        ): Boolean {
            lastTransferStatus = null
            lastTransferError = null
            currentCoroutineContext().ensureActive()
            if (isOffline()) throw SourceFailure("Включён офлайн-режим")
            if (scope != null && yandexScope() != scope) {
                throw SourceFailure("Аккаунт изменился. Повторите воспроизведение")
            }
            // Reset per-attempt progress state before the TTL check so an expired candidate never
            // inherits a stale `hasTransferProgress() == true` from a prior candidate ([D-21]).
            beforeTransfer()
            if (stream.expiresAt != 0L && stream.expiresAt <= now() + EXPIRY_MARGIN_MS) {
                lastTransferStatus = 401
                invalidateRejectedStream(origin, stream.url)
                resolution.recordFailure(origin, MediaAccessFailure(401))
                return false
            }
            return resolution.transfer(origin, stream, acceptFailure = { error ->
                if (preserveProgress) {
                    val status = mediaResponseStatus(error)
                    isAudioDefect(error) || isProgressiveRestartRequired(error) || status in setOf(404, 410)
                } else {
                    canTryNext(error) ||
                        isProgressiveRestartRequired(error) ||
                        (allowSameRecordingIoFallback &&
                            canTrySameRecordingFormat(error, hasTransferProgress(), isNetworkConnected())) ||
                        (track.source == "youtube" && origin == "youtube" &&
                            !hasTransferProgress() && isNetworkConnected() &&
                            downloadRetry(error, 0, mediaResponseStatus(error))) ||
                        (warmYouTube && !hasTransferProgress() && isNetworkConnected() &&
                            mediaResponseStatus(error) == null && downloadRetry(error, 0, null))
                }
            }) { candidate ->
                try {
                    transfer(candidate)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (metered: MeteredNetworkDeferredException) {
                    throw metered
                } catch (error: Exception) {
                    lastTransferError = error
                    lastTransferStatus = mediaResponseStatus(error)
                    if (isCacheInvalidatingError(error) || warmYouTube && !hasTransferProgress() &&
                        lastTransferStatus != 429 && downloadRetry(error, 0, lastTransferStatus)) {
                        invalidateRejectedStream(origin, candidate.url)
                    }
                    throw error
                }
            }
        }

        // Media3 wraps HTTP failures several levels deep. A partial transfer should
        // refresh the same rendition once before switching renditions/fallback or retrying later.
        suspend fun offerRefreshing(
            origin: String,
            stream: ResolvedStream,
            warmYouTube: Boolean = false,
            refreshBeforeProgress: Boolean = false,
            allowSameRecordingIoFallback: Boolean = false,
            allowFallbackAfterFailedRefresh: Boolean = false,
            refresh: suspend () -> ResolvedStream?,
        ): ResolvedStream? {
            var failure: Exception? = null
            try {
                if (offer(origin, stream, warmYouTube, allowSameRecordingIoFallback)) return stream
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isMeteredError(error)) throw error
                if (mediaResponseStatus(error) !in setOf(401, 403) ||
                    (!refreshBeforeProgress && !hasTransferProgress())) throw error
                failure = error
            }
            val initialProgressed = hasTransferProgress()
            if (lastTransferStatus in setOf(401, 403) && (refreshBeforeProgress || initialProgressed)) {
                val refreshed = refresh()
                if (refreshed != null) {
                    val resumed = try {
                        offer(
                            origin = origin,
                            stream = refreshed,
                            allowSameRecordingIoFallback = if (initialProgressed) false else allowSameRecordingIoFallback,
                            preserveProgress = initialProgressed,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (resumeError: Exception) {
                        if (isMeteredError(resumeError)) throw resumeError
                        val resumeStatus = mediaResponseStatus(resumeError)
                        if (initialProgressed && resumeStatus !in setOf(401, 403, 404, 410) &&
                            !isAudioDefect(resumeError) && !isProgressiveRestartRequired(resumeError)
                        ) {
                            throw resumeError
                        }
                        if (!allowFallbackAfterFailedRefresh) throw resumeError
                        failure = resumeError
                        false
                    }
                    if (resumed) return refreshed
                    if (resolution.isDelayed(origin)) return null
                    if (allowFallbackAfterFailedRefresh) {
                        cleanupFailedFormat(stream)
                        if (refreshed.url != stream.url) cleanupFailedFormat(refreshed)
                        failure?.let { resolution.recordFailure(origin, it) }
                        return null
                    }
                } else if (!resolution.isDelayed(origin) && allowFallbackAfterFailedRefresh) {
                    cleanupFailedFormat(stream)
                    failure?.let { resolution.recordFailure(origin, it) }
                    return null
                }
            }
            if (resolution.isDelayed(origin)) return null
            failure?.let { throw it }
            return null
        }

        suspend fun resolveYouTubeList(
            recording: Track,
            limit: Long,
            expectedDurationMs: Long,
            excluded: Set<String>,
            excludedClients: Set<YouTubeClientProfile> = emptySet(),
        ): List<ResolvedStream>? {
            if (!hasYouTubeCandidates) {
                val single = resolution.resolve("youtube", limit) {
                    resolveWith(recording, "youtube", quality, DOWNLOAD_DEADLINE_MESSAGE, limit, expectedDurationMs)
                } ?: return null
                return listOf(single)
            }
            return resolution.resolve("youtube", limit) {
                val effectiveTrack = if (expectedDurationMs > 0) {
                    recording.copy(durationMs = expectedDurationMs)
                } else recording
                val raw = resolveYouTubeCandidatesWithClients?.invoke(effectiveTrack, quality, excluded, excludedClients)
                    ?: resolveYouTubeCandidates!!.invoke(effectiveTrack, quality, excluded)
                val excludedClientNames = excludedClients.mapTo(HashSet()) { it.clientName }
                val accepted = raw.filter { stream ->
                    MediaUrlPolicy.accepts("youtube", stream.url) &&
                        youTubeClientOf(stream)?.clientName !in excludedClientNames
                }
                if (raw.isNotEmpty() && accepted.isEmpty() && raw.none { MediaUrlPolicy.accepts("youtube", it.url) }) {
                    MediaUrlPolicy.requireAccepted("youtube", raw.first().url)
                }
                accepted
            }
        }

        fun mergeRefreshedCandidates(
            queue: ArrayDeque<ResolvedStream>,
            fresh: List<ResolvedStream>,
            excluded: Set<String>,
            seenAttempted: Set<Pair<String, String>>,
        ) {
            if (fresh.isEmpty()) return
            val freshIds = fresh.mapTo(HashSet()) { mediaIdentity(it.url) }
            val remainingStale = queue.filter { existing ->
                val id = mediaIdentity(existing.url)
                val attemptKey = (youTubeClientOf(existing)?.clientName.orEmpty()) to id
                id !in excluded && attemptKey !in seenAttempted && id !in freshIds
            }
            queue.clear()
            fresh.forEach { queue.addLast(it) }
            remainingStale.forEach { queue.addLast(it) }
        }

        suspend fun tryYouTubeCandidates(
            recording: Track,
            initialCandidates: List<ResolvedStream>,
            expectedDurationMs: Long,
            excluded: MutableSet<String>,
            reserveForLater: Long,
            prioritizeIdentity: String? = null,
            alreadyRefreshed: Boolean = false,
            fromCachedRefresh: Boolean = false,
            initialAttempted: Int = 0,
            initialIoSwitches: Int = 0,
            allowProviderFallbackOnIo: Boolean = false,
        ): ResolvedStream? {
            val orderedInitial = if (prioritizeIdentity != null) {
                initialCandidates.sortedBy { if (mediaIdentity(it.url) == prioritizeIdentity) 0 else 1 }
            } else initialCandidates
            val queue = ArrayDeque(orderedInitial.filterNot { mediaIdentity(it.url) in excluded })
            var didRefresh = alreadyRefreshed
            var ioSwitches = initialIoSwitches
            var attempted = initialAttempted
            var clientSwitches = 0
            var lastIoFailure: Exception? = null
            var hadCrossRecordingFailure = false
            val seenAttempted = mutableSetOf<Pair<String, String>>()
            val excludedClients = mutableSetOf<YouTubeClientProfile>()

            while (queue.isNotEmpty() && attempted < MAX_YOUTUBE_FORMAT_ATTEMPTS) {
                if (resolution.isDelayed("youtube")) return null
                val candidate = queue.removeFirst()
                val identity = mediaIdentity(candidate.url)
                val clientProfile = youTubeClientOf(candidate)
                val attemptKey = (clientProfile?.clientName.orEmpty()) to identity
                if (identity in excluded || !seenAttempted.add(attemptKey)) continue
                attempted++
                val hasMoreInQueue = queue.any { queued ->
                    val qId = mediaIdentity(queued.url)
                    val qKey = (youTubeClientOf(queued)?.clientName.orEmpty()) to qId
                    qId !in excluded && qKey !in seenAttempted
                }
                val canSwitchOnIo = hasMoreInQueue && ioSwitches < MAX_SAME_RECORDING_IO_FALLBACKS && isNetworkConnected()

                val transferred = try {
                    offer("youtube", candidate, allowSameRecordingIoFallback = canSwitchOnIo)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (isMeteredError(error)) throw error
                    if (mediaResponseStatus(error) !in setOf(401, 403)) throw error
                    false
                }
                if (transferred) return candidate
                if (resolution.isDelayed("youtube")) return null

                val status = lastTransferStatus
                val error = lastTransferError
                val progressed = hasTransferProgress()

                if (error != null && isAudioDefect(error)) {
                    // Recording-level audio defect (wrong duration, missing audio, bad container):
                    // stop trying further itags of the same video and let fallback proceed ([D-01]).
                    excluded += identity
                    cleanupFailedFormat(candidate)
                    hadCrossRecordingFailure = true
                    break
                }

                if (error != null && isProgressiveRestartRequired(error)) {
                    // Repeated restart failure after worker's single restart: switch format/source, never loop on this URL.
                    excluded += identity
                    cleanupFailedFormat(candidate)
                    hadCrossRecordingFailure = true
                    continue
                }

                val pureIoFailure = error != null && isPureTransportIo(error, progressed, isNetworkConnected())

                if (status in setOf(401, 403)) {
                    // Preserve partial bytes only for a single same-format refresh.
                    if (progressed && !didRefresh) {
                        didRefresh = true
                        val retryLimit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining(reserveForLater))
                        val refreshed = resolveYouTubeList(
                            recording = recording,
                            limit = retryLimit,
                            expectedDurationMs = expectedDurationMs,
                            excluded = excluded,
                            excludedClients = excludedClients,
                        ).orEmpty()
                        if (resolution.isDelayed("youtube")) return null
                        if (refreshed.isEmpty()) {
                            // Transient refresh failure: keep downloaded bytes intact for WorkManager retry ([D-08]).
                            throw (error ?: MediaAccessFailure(status ?: 403))
                        }
                        val sameRefreshed = refreshed.firstOrNull { mediaIdentity(it.url) == identity }
                        if (sameRefreshed != null) {
                            val resumed = try {
                                offer(
                                    origin = "youtube",
                                    stream = sameRefreshed,
                                    allowSameRecordingIoFallback = false,
                                    preserveProgress = true,
                                )
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (resumeError: Exception) {
                                if (isMeteredError(resumeError)) throw resumeError
                                val resumeStatus = mediaResponseStatus(resumeError)
                                // Pure IO / 5xx during resumed transfer: preserve partial bytes and hand back to WorkManager ([D-07]).
                                if (resumeStatus !in setOf(401, 403, 404, 410) &&
                                    !isAudioDefect(resumeError) &&
                                    !isProgressiveRestartRequired(resumeError)
                                ) {
                                    throw resumeError
                                }
                                false
                            }
                            if (resumed) return sameRefreshed
                            if (resolution.isDelayed("youtube")) return null
                            if (lastTransferError?.let(::isAudioDefect) == true) {
                                excluded += identity
                                cleanupFailedFormat(candidate)
                                hadCrossRecordingFailure = true
                                break
                            }
                        }
                        excluded += identity
                        val remainingFromRefresh = refreshed.filterNot { item ->
                            val id = mediaIdentity(item.url)
                            val keyPair = (youTubeClientOf(item)?.clientName.orEmpty()) to id
                            id in excluded || keyPair in seenAttempted
                        }
                        mergeRefreshedCandidates(queue, remainingFromRefresh, excluded, seenAttempted)
                        cleanupFailedFormat(candidate)
                        hadCrossRecordingFailure = true
                        continue
                    }
                    if (!progressed && hasYouTubeCandidates &&
                        clientProfile != null &&
                        clientProfile !in excludedClients &&
                        clientSwitches < MAX_YOUTUBE_CLIENT_SWITCHES &&
                        isNetworkConnected() &&
                        attempted < MAX_YOUTUBE_FORMAT_ATTEMPTS
                    ) {
                        excludedClients += clientProfile
                        clientSwitches++
                        cleanupFailedFormat(candidate)
                        val retryLimit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining(reserveForLater))
                        val nextClientStreams = resolveYouTubeList(
                            recording = recording,
                            limit = retryLimit,
                            expectedDurationMs = expectedDurationMs,
                            excluded = excluded,
                            excludedClients = excludedClients,
                        ).orEmpty()
                        if (resolution.isDelayed("youtube")) return null
                        if (nextClientStreams.isNotEmpty()) {
                            val remainingOtherClients = queue.filter {
                                youTubeClientOf(it)?.clientName != clientProfile.clientName
                            }
                            queue.clear()
                            nextClientStreams.forEach { queue.addLast(it) }
                            remainingOtherClients.forEach { queue.addLast(it) }
                            hadCrossRecordingFailure = true
                            continue
                        }
                    }
                    if (!hasMoreInQueue && !didRefresh && !fromCachedRefresh &&
                        clientSwitches == 0 && orderedInitial.size == 1 && !progressed &&
                        attempted < MAX_YOUTUBE_FORMAT_ATTEMPTS
                    ) {
                        didRefresh = true
                        val retryLimit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining(reserveForLater))
                        val refreshed = resolveYouTubeList(
                            recording = recording,
                            limit = retryLimit,
                            expectedDurationMs = expectedDurationMs,
                            excluded = emptySet(),
                            excludedClients = excludedClients,
                        ).orEmpty()
                        val sameRefreshed = refreshed.firstOrNull { mediaIdentity(it.url) == identity }
                        if (sameRefreshed != null) {
                            val ok = offer("youtube", sameRefreshed)
                            if (ok) return sameRefreshed
                            if (resolution.isDelayed("youtube")) return null
                        }
                        excluded += identity
                        cleanupFailedFormat(candidate)
                        val remainingFromRefresh = refreshed.filterNot { item ->
                            val id = mediaIdentity(item.url)
                            val keyPair = (youTubeClientOf(item)?.clientName.orEmpty()) to id
                            id in excluded || keyPair in seenAttempted
                        }
                        mergeRefreshedCandidates(queue, remainingFromRefresh, excluded, seenAttempted)
                        hadCrossRecordingFailure = true
                        continue
                    }
                    excluded += identity
                    if (hasMoreInQueue || error != null) cleanupFailedFormat(candidate)
                    hadCrossRecordingFailure = true
                } else if (pureIoFailure && hasMoreInQueue) {
                    ioSwitches++
                    lastIoFailure = error
                    excluded += identity
                    cleanupFailedFormat(candidate)
                } else {
                    excluded += identity
                    if (!progressed) cleanupFailedFormat(candidate)
                    if (error != null && status == null && !progressed &&
                        !isAudioDefect(error) && !isProgressiveRestartRequired(error) &&
                        (!isNetworkConnected() || isPureTransportIo(error, false, isNetworkConnected()))
                    ) {
                        lastIoFailure = error
                    } else {
                        hadCrossRecordingFailure = true
                    }
                }
            }

            if (queue.isEmpty() && !didRefresh && attempted < MAX_YOUTUBE_FORMAT_ATTEMPTS &&
                !resolution.isDelayed("youtube") && isNetworkConnected() &&
                hasYouTubeCandidates && excluded.isNotEmpty() && !hadCrossRecordingFailure
            ) {
                val retryLimit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining(reserveForLater))
                val extra = resolveYouTubeList(
                    recording = recording,
                    limit = retryLimit,
                    expectedDurationMs = expectedDurationMs,
                    excluded = excluded,
                    excludedClients = excludedClients,
                ).orEmpty()
                if (extra.isNotEmpty()) {
                    return tryYouTubeCandidates(
                        recording = recording,
                        initialCandidates = extra,
                        expectedDurationMs = expectedDurationMs,
                        excluded = excluded,
                        reserveForLater = reserveForLater,
                        alreadyRefreshed = true,
                        initialAttempted = attempted,
                        initialIoSwitches = ioSwitches,
                        allowProviderFallbackOnIo = allowProviderFallbackOnIo,
                    )
                }
            }

            if (lastIoFailure != null && !hadCrossRecordingFailure && !resolution.isDelayed("youtube")) {
                if (allowProviderFallbackOnIo && isNetworkConnected() && !hasTransferProgress()) {
                    resolution.recordFailure("youtube", lastIoFailure)
                    return null
                }
                throw lastIoFailure
            }
            return null
        }

        suspend fun tryYouTubeRecording(
            recording: Track,
            budgetLimit: Long,
            expectedDurationMs: Long = 0L,
            reserveForLater: Long = 0L,
            excluded: MutableSet<String> = failedYouTubeIdentities,
            allowProviderFallbackOnIo: Boolean = false,
        ): ResolvedStream? {
            if (!hasYouTubeCandidates) {
                val stream = resolution.resolve("youtube", budgetLimit) {
                    resolveWith(recording, "youtube", quality, DOWNLOAD_DEADLINE_MESSAGE, budgetLimit, expectedDurationMs)
                } ?: return null
                return offerRefreshing(
                    origin = "youtube",
                    stream = stream,
                    refreshBeforeProgress = track.source == "youtube",
                    allowSameRecordingIoFallback = allowProviderFallbackOnIo && isNetworkConnected(),
                    allowFallbackAfterFailedRefresh = allowProviderFallbackOnIo,
                ) {
                    val retryLimit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining(reserveForLater))
                    resolution.resolve("youtube", retryLimit) {
                        resolveWith(recording, "youtube", quality, DOWNLOAD_DEADLINE_MESSAGE, retryLimit, expectedDurationMs)
                    }
                }
            }
            val initial = resolveYouTubeList(recording, budgetLimit, expectedDurationMs, excluded) ?: return null
            if (initial.isEmpty()) return null
            return tryYouTubeCandidates(
                recording = recording,
                initialCandidates = initial,
                expectedDurationMs = expectedDurationMs,
                excluded = excluded,
                reserveForLater = reserveForLater,
                allowProviderFallbackOnIo = allowProviderFallbackOnIo,
            )
        }

        data class SoundCloudAttempt(
            val stream: ResolvedStream? = null,
            val attempted: Boolean = true,
            val providerIoError: Exception? = null,
        )

        suspend fun trySoundCloud(
            recording: Track,
            reserve: Long,
            metadataLimit: Long = SOUNDCLOUD_RENDITION_BUDGET_MS,
            allowProviderFallbackOnIo: Boolean = false,
        ): SoundCloudAttempt {
            val effectiveMetadataLimit = if (soundCloudNeedsClientId()) {
                maxOf(metadataLimit, SOUNDCLOUD_COLD_REQUEST_BUDGET_MS)
            } else metadataLimit
            val metadataBudget = minOf(effectiveMetadataLimit, resolution.remaining(reserve))
            if (metadataBudget < MIN_SOUNDCLOUD_REQUEST_FLOOR_MS || resolution.isDelayed("soundcloud")) {
                return SoundCloudAttempt(stream = null, attempted = false)
            }
            val renditions = resolution.resolve("soundcloud", metadataBudget) {
                resolveSoundCloudRenditions(recording, quality)
            } ?: return SoundCloudAttempt(stream = null, attempted = true)
            var ioFormatSwitches = 0
            var lastUnrecoveredIoFailure: Exception? = null
            var hadCrossRecordingEligibleFailure = false
            for ((index, rendition) in renditions.withIndex()) {
                val available = resolution.remaining(reserve)
                if (available <= 0L || (index > 0 && available < MIN_SOUNDCLOUD_REQUEST_FLOOR_MS)) break
                val rawShare = available / (renditions.size - index)
                val limit = minOf(available, maxOf(rawShare, MIN_SOUNDCLOUD_RENDITION_FLOOR_MS))
                val resolveLimit = if (soundCloudNeedsClientId()) SOUNDCLOUD_COLD_REQUEST_BUDGET_MS else SOUNDCLOUD_RENDITION_BUDGET_MS
                var resolveError: Exception? = null
                val stream = resolution.resolve("soundcloud", minOf(resolveLimit, limit)) {
                    try {
                        resolveSoundCloudRendition(rendition)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (err: Exception) {
                        resolveError = err
                        throw err
                    }
                }
                if (stream == null) {
                    if (resolution.isDelayed("soundcloud")) return SoundCloudAttempt(stream = null)
                    val err = resolveError
                    if (err != null && !isPureTransportIo(err, progressed = false, connected = isNetworkConnected())) {
                        hadCrossRecordingEligibleFailure = true
                    }
                    continue
                }
                val hasNextRendition = index < renditions.lastIndex
                val allowIoSwitch = isNetworkConnected() && (
                    (hasNextRendition && ioFormatSwitches < MAX_SAME_RECORDING_IO_FALLBACKS) ||
                        (!hasNextRendition && allowProviderFallbackOnIo)
                    )
                val accepted = offerRefreshing(
                    origin = "soundcloud",
                    stream = stream,
                    allowSameRecordingIoFallback = allowIoSwitch,
                    allowFallbackAfterFailedRefresh = hasNextRendition || allowProviderFallbackOnIo,
                ) {
                    resolution.resolve("soundcloud", minOf(SOUNDCLOUD_COLD_REQUEST_BUDGET_MS, resolution.remaining(reserve))) {
                        refreshSoundCloudRendition?.invoke(recording, rendition, quality) ?: resolveSoundCloudRendition(rendition)
                    }
                }
                if (accepted != null) return SoundCloudAttempt(stream = accepted)
                if (resolution.isDelayed("soundcloud")) return SoundCloudAttempt(stream = null)
                val error = lastTransferError
                val progressed = hasTransferProgress()
                cleanupFailedFormat(stream)
                if (error != null && isPureTransportIo(error, progressed, isNetworkConnected())) {
                    ioFormatSwitches++
                    lastUnrecoveredIoFailure = error
                } else {
                    hadCrossRecordingEligibleFailure = true
                }
            }
            if (lastUnrecoveredIoFailure != null && !hadCrossRecordingEligibleFailure && !resolution.isDelayed("soundcloud")) {
                if (allowProviderFallbackOnIo && isNetworkConnected() && !hasTransferProgress()) {
                    resolution.recordFailure("soundcloud", lastUnrecoveredIoFailure)
                    return SoundCloudAttempt(stream = null, attempted = true, providerIoError = lastUnrecoveredIoFailure)
                }
                throw lastUnrecoveredIoFailure
            }
            return SoundCloudAttempt(stream = null, attempted = true)
        }

        suspend fun tryDirectYandex(): ResolvedStream? {
            val planFn = resolveYandexPlan
            val variantFn = resolveYandexVariant
            if (planFn == null || variantFn == null) {
                val limit = minOf(YANDEX_PLAYBACK_BUDGET_MS, resolution.remaining())
                val stream = resolution.resolve("yandex", limit) {
                    resolveWith(track, "yandex", quality, DOWNLOAD_DEADLINE_MESSAGE, limit)
                } ?: return null
                return if (offer("yandex", stream)) stream else null
            }
            val plan = resolution.resolve("yandex", minOf(YANDEX_PLAYBACK_BUDGET_MS, resolution.remaining())) {
                planFn(track)
            } ?: return null
            for ((index, variant) in plan.variants.withIndex()) {
                val slice = resolution.remaining() / (plan.variants.size - index)
                if (slice <= 0L) break
                val stream = resolution.resolve("yandex", minOf(YANDEX_PLAYBACK_BUDGET_MS, slice)) {
                    variantFn(variant, plan.expectedDurationMs).also {
                        MediaUrlPolicy.requireAccepted("yandex", it.url)
                    }
                } ?: continue
                if (offer("yandex", stream)) return stream
            }
            return null
        }

        var refreshedCachedYouTube = false
        suspend fun tryCachedYouTube(allowProviderFallbackOnIo: Boolean = false): ResolvedStream? {
            val cached = freshStream(key)?.takeIf { MediaUrlPolicy.accepts("youtube", it.url) } ?: return null
            val cachedIdentity = mediaIdentity(cached.url)
            var missingMapping = false
            return try {
                if (!hasYouTubeCandidates) {
                    offerRefreshing("youtube", cached, warmYouTube = true) {
                        val target = if (track.source == "youtube") {
                            track
                        } else {
                            val previous = providerMappings(track.id).firstOrNull { it.source == "youtube" }?.candidate()
                            ResolutionIdentity.admitted(track, listOfNotNull(previous))
                        }
                        if (target == null) {
                            missingMapping = true
                            null
                        } else {
                            refreshedCachedYouTube = true
                            val limit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining())
                            resolution.resolve("youtube", limit) {
                                resolveWith(target, "youtube", quality, DOWNLOAD_DEADLINE_MESSAGE, limit,
                                    if (track.source == "youtube") 0L else track.durationMs)
                            }
                        }
                    }
                } else {
                    var failure: Exception? = null
                    val succeeded = try {
                        offer("youtube", cached, warmYouTube = true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (isMeteredError(error)) throw error
                        if (mediaResponseStatus(error) !in setOf(401, 403)) throw error
                        failure = error
                        false
                    }
                    if (succeeded) return cached
                    val cachedProgressed = hasTransferProgress()
                    if (lastTransferStatus in setOf(401, 403)) {
                        val target = if (track.source == "youtube") {
                            track
                        } else {
                            val previous = providerMappings(track.id).firstOrNull { it.source == "youtube" }?.candidate()
                            ResolutionIdentity.admitted(track, listOfNotNull(previous))
                        }
                        if (target == null) {
                            missingMapping = true
                            if (!cachedProgressed) {
                                failedYouTubeIdentities += cachedIdentity
                                cleanupFailedFormat(cached)
                            }
                            if (failure != null) throw failure
                            return null
                        }
                        refreshedCachedYouTube = true
                        val rejectedBefore = resolution.rejectedTransfers
                        val expectedDuration = if (track.source == "youtube") 0L else track.durationMs
                        val limit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining())
                        val refreshedList = resolveYouTubeList(target, limit, expectedDuration, failedYouTubeIdentities).orEmpty()
                        if (refreshedList.isNotEmpty()) {
                            val result = tryYouTubeCandidates(
                                recording = target,
                                initialCandidates = refreshedList,
                                expectedDurationMs = expectedDuration,
                                excluded = failedYouTubeIdentities,
                                reserveForLater = 0L,
                                prioritizeIdentity = if (cachedProgressed) cachedIdentity else null,
                                alreadyRefreshed = cachedProgressed,
                                fromCachedRefresh = true,
                                allowProviderFallbackOnIo = allowProviderFallbackOnIo,
                            )
                            if (result != null) return result
                            if (track.source != "youtube") {
                                exhaustedYouTubeTargets += target.id
                                if (rememberFallback && resolution.rejectedTransfers > rejectedBefore) {
                                    runCatching { deleteProviderMapping(track.id, target.source, target.sourceId) }
                                }
                            }
                            return null
                        }
                        if (track.source != "youtube") {
                            exhaustedYouTubeTargets += target.id
                            if (resolution.rejectedTransfers > rejectedBefore) {
                                if (rememberFallback) {
                                    runCatching { deleteProviderMapping(track.id, target.source, target.sourceId) }
                                }
                                cleanupFailedFormat(cached)
                                return null
                            }
                        }
                        if (!cachedProgressed) {
                            failedYouTubeIdentities += cachedIdentity
                            cleanupFailedFormat(cached)
                        }
                    } else {
                        failedYouTubeIdentities += cachedIdentity
                        if (!cachedProgressed || lastTransferError?.let(::isAudioDefect) == true ||
                            lastTransferStatus in setOf(404, 410)
                        ) {
                            cleanupFailedFormat(cached)
                        }
                        if (track.source != "youtube" && lastTransferError?.let(::isAudioDefect) == true) {
                            val previous = providerMappings(track.id).firstOrNull { it.source == "youtube" }?.candidate()
                            ResolutionIdentity.admitted(track, listOfNotNull(previous))?.let { target ->
                                exhaustedYouTubeTargets += target.id
                                if (rememberFallback) {
                                    runCatching { deleteProviderMapping(track.id, target.source, target.sourceId) }
                                }
                            }
                        }
                    }
                    if (resolution.isDelayed("youtube")) return null
                    failure?.let { throw it }
                    null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isMeteredError(error)) throw error
                if (missingMapping && mediaResponseStatus(error) in setOf(401, 403)) null else throw error
            }
        }

        suspend fun tryMatchedSource(
            source: String,
            reserveForLater: Long,
            hasFallbackProvider: Boolean = false,
            prefetchedSearch: Deferred<Result<List<Track>>>? = null,
        ): ResolvedStream? {
            suspend fun tryRecording(recording: Track, limit: Long): ResolvedStream? {
                if (source == "youtube") {
                    return tryYouTubeRecording(
                        recording = recording,
                        budgetLimit = limit,
                        expectedDurationMs = track.durationMs,
                        reserveForLater = reserveForLater,
                        excluded = mutableSetOf(),
                        allowProviderFallbackOnIo = hasFallbackProvider,
                    )
                }
                val stream = resolution.resolve(source, limit) {
                    resolveWith(recording, source, quality, DOWNLOAD_DEADLINE_MESSAGE, limit, track.durationMs, forDownload = true)
                } ?: return null
                val accepted = offerRefreshing(
                    origin = source,
                    stream = stream,
                    allowSameRecordingIoFallback = hasFallbackProvider && isNetworkConnected(),
                    allowFallbackAfterFailedRefresh = hasFallbackProvider,
                ) {
                    val refreshLimit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining(reserveForLater))
                    resolution.resolve(source, refreshLimit) {
                        resolveWith(recording, source, quality, DOWNLOAD_DEADLINE_MESSAGE, refreshLimit, track.durationMs, forDownload = true)
                    }
                }
                if (accepted == null && !resolution.isDelayed(source)) {
                    cleanupFailedFormat(stream)
                }
                return accepted
            }
            val previous = providerMappings(track.id).firstOrNull { it.source == source }?.candidate()
            val remembered = ResolutionIdentity.admitted(track, listOfNotNull(previous))
            val seen = mutableSetOf<String>()
            if (source == "youtube") {
                seen += exhaustedYouTubeTargets
            }
            if (remembered != null && remembered.id !in seen) {
                seen += remembered.id
                val rejectedBefore = resolution.rejectedTransfers
                if (source == "soundcloud") {
                    val scCold = soundCloudNeedsClientId()
                    val rememberedBudget = if (scCold) {
                        maxOf(REMEMBERED_DOWNLOAD_BUDGET_MS, SOUNDCLOUD_COLD_REQUEST_BUDGET_MS + SOUNDCLOUD_RENDITION_BUDGET_MS)
                    } else {
                        REMEMBERED_DOWNLOAD_BUDGET_MS
                    }
                    val attempt = trySoundCloud(
                        recording = remembered,
                        reserve = maxOf(reserveForLater, resolution.remaining() - rememberedBudget),
                        metadataLimit = if (scCold) SOUNDCLOUD_COLD_REQUEST_BUDGET_MS else SOUNDCLOUD_RENDITION_BUDGET_MS,
                        allowProviderFallbackOnIo = hasFallbackProvider,
                    )
                    if (attempt.stream != null) return attempt.stream
                    if (attempt.providerIoError != null) return null
                } else {
                    val limit = minOf(REMEMBERED_DOWNLOAD_BUDGET_MS, resolution.remaining(reserveForLater))
                    val matchedStream = tryRecording(remembered, limit)
                    if (matchedStream != null) return matchedStream
                }
                if (rememberFallback && resolution.rejectedTransfers > rejectedBefore) {
                    runCatching { deleteProviderMapping(track.id, remembered.source, remembered.sourceId) }
                }
            }
            val queries = if (source == "soundcloud") recordingQueries(track).take(2) else recordingQueries(track).take(1)
            for ((index, query) in queries.withIndex()) {
                val titleReserve = if (index < queries.lastIndex) {
                    val desired = SOUNDCLOUD_TITLE_SEARCH_BUDGET_MS + SOUNDCLOUD_RENDITION_BUDGET_MS
                    minOf(desired, resolution.remaining(reserveForLater) / 2)
                } else 0L
                val searchReserve = reserveForLater + titleReserve
                val searchLimit = if (source == "soundcloud") {
                    if (index == 0) SOUNDCLOUD_COLD_REQUEST_BUDGET_MS else SOUNDCLOUD_TITLE_SEARCH_BUDGET_MS
                } else FALLBACK_SEARCH_BUDGET_MS
                val found = resolution.resolve(source, minOf(searchLimit, resolution.remaining(searchReserve))) {
                    if (index == 0 && prefetchedSearch != null) prefetchedSearch.await().getOrThrow()
                    else searchTracks(source, query)
                } ?: continue
                val candidates = ResolutionIdentity.admittedInOrder(track, found.filter { it.source == source && it.id !in seen }).take(3)
                // Release titleReserve once candidates from the primary query are available ([D-14]).
                val candidateReserve = reserveForLater
                for ((candidateIndex, candidate) in candidates.withIndex()) {
                    val available = resolution.remaining(candidateReserve)
                    if (available <= 0L || (source == "soundcloud" && available < MIN_SOUNDCLOUD_REQUEST_FLOOR_MS)) {
                        break
                    }
                    val rawShare = available / (candidates.size - candidateIndex)
                    val fairShare = minOf(available, maxOf(rawShare, MIN_SOUNDCLOUD_RENDITION_FLOOR_MS))
                    if (source == "soundcloud") {
                        val attempt = trySoundCloud(
                            recording = candidate,
                            reserve = resolution.remaining() - fairShare,
                            allowProviderFallbackOnIo = hasFallbackProvider,
                        )
                        if (attempt.attempted) seen += candidate.id
                        if (attempt.stream != null) {
                            if (rememberFallback) rememberRecording(track, candidate)
                            return attempt.stream
                        }
                        if (attempt.providerIoError != null) return null
                    } else {
                        seen += candidate.id
                        val candidateStream = tryRecording(candidate, fairShare)
                        if (candidateStream != null) {
                            if (rememberFallback) rememberRecording(track, candidate)
                            return candidateStream
                        }
                    }
                }
            }
            return null
        }

        val route = DownloadAndPlaybackPolicy.route(track.source, DownloadAndPlaybackPolicy.Scenario.DOWNLOAD, track.sourceId)
        var checkedWarmYouTube = false
        suspend fun checkWarmYouTubeOnce(allowProviderFallbackOnIo: Boolean = false): ResolvedStream? {
            if (checkedWarmYouTube) return null
            checkedWarmYouTube = true
            return tryCachedYouTube(allowProviderFallbackOnIo = allowProviderFallbackOnIo)
        }

        fun scaledFallbackReserve(
            remaining: Long,
            remainingAfter: Int,
            basePerFallback: Long = FALLBACK_SEARCH_BUDGET_MS,
        ): Long {
            if (remainingAfter <= 0 || remaining <= 0L) return 0L
            val proportionalCap = (remaining * remainingAfter.toLong()) / (remainingAfter + 1L)
            return minOf(basePerFallback * remainingAfter.toLong(), proportionalCap)
        }

        when {
            track.source == "youtube" -> {
                val hasFallbacks = route.fallbackSources.any { !resolution.isDelayed(it) }
                checkWarmYouTubeOnce(allowProviderFallbackOnIo = hasFallbacks)?.let { return it }
                if (!refreshedCachedYouTube) {
                    val ytLimit = minOf(RESOLUTION_BUDGET_MS, resolution.remaining())
                    tryYouTubeRecording(
                        recording = track,
                        budgetLimit = ytLimit,
                        excluded = failedYouTubeIdentities,
                        allowProviderFallbackOnIo = hasFallbacks,
                    )?.let { return it }
                }
                val fallbacks = route.fallbackSources.filterNot(resolution::isDelayed)
                for ((index, source) in fallbacks.withIndex()) {
                    val remainingAfter = fallbacks.size - 1 - index
                    val hasMore = remainingAfter > 0
                    val reserve = scaledFallbackReserve(resolution.remaining(), remainingAfter)
                    tryMatchedSource(source, reserveForLater = reserve, hasFallbackProvider = hasMore)?.let { return it }
                }
                resolution.fail()
            }
            route.directSource != null -> {
                val direct = route.directSource
                val hasFallbacks = route.fallbackSources.isNotEmpty()
                when (direct) {
                    "soundcloud" -> trySoundCloud(
                        recording = track,
                        reserve = YOUTUBE_DOWNLOAD_BUDGET_MS + FALLBACK_SEARCH_BUDGET_MS,
                        metadataLimit = SOUNDCLOUD_COLD_REQUEST_BUDGET_MS,
                        allowProviderFallbackOnIo = hasFallbacks,
                    ).stream?.let { return it }
                    "yandex" -> tryDirectYandex()?.let { return it }
                    "vk" -> {
                        val limit = minOf(VK_DOWNLOAD_BUDGET_MS, resolution.remaining())
                        resolution.resolve("vk", limit) {
                            resolveWith(track, "vk", quality, DOWNLOAD_DEADLINE_MESSAGE, limit)
                        }?.let { stream ->
                            val accepted = offerRefreshing(
                                origin = "vk",
                                stream = stream,
                                refreshBeforeProgress = true,
                                allowSameRecordingIoFallback = hasFallbacks && isNetworkConnected(),
                                allowFallbackAfterFailedRefresh = hasFallbacks,
                            ) {
                                invalidateVkDownloadStream(track.id)
                                val retryLimit = minOf(VK_DOWNLOAD_BUDGET_MS, resolution.remaining())
                                resolution.resolve("vk", retryLimit) {
                                    resolveWith(track, "vk", quality, DOWNLOAD_DEADLINE_MESSAGE, retryLimit)
                                }
                            }
                            if (accepted != null) return accepted
                            if (!resolution.isDelayed("vk")) cleanupFailedFormat(stream)
                        }
                    }
                    "lmusic" -> {
                        val lmusicReserve = scaledFallbackReserve(resolution.remaining(), route.fallbackSources.size)
                        val limit = minOf(LMUSIC_DOWNLOAD_BUDGET_MS, resolution.remaining(lmusicReserve))
                        resolution.resolve("lmusic", limit) {
                            resolveWith(track, "lmusic", quality, DOWNLOAD_DEADLINE_MESSAGE, limit, track.durationMs, forDownload = true)
                        }?.let { stream ->
                            val accepted = offerRefreshing(
                                origin = "lmusic",
                                stream = stream,
                                refreshBeforeProgress = true,
                                allowSameRecordingIoFallback = hasFallbacks && isNetworkConnected(),
                                allowFallbackAfterFailedRefresh = hasFallbacks,
                            ) {
                                val retryLimit = minOf(LMUSIC_DOWNLOAD_BUDGET_MS, resolution.remaining(lmusicReserve))
                                resolution.resolve("lmusic", retryLimit) {
                                    resolveWith(track, "lmusic", quality, DOWNLOAD_DEADLINE_MESSAGE, retryLimit, track.durationMs, forDownload = true)
                                }
                            }
                            if (accepted != null) return accepted
                            if (!resolution.isDelayed("lmusic")) cleanupFailedFormat(stream)
                        }
                    }
                    else -> {
                        val limit = resolution.remaining()
                        resolution.resolve(direct, limit) {
                            resolveWith(track, direct, quality, DOWNLOAD_DEADLINE_MESSAGE, limit)
                        }?.let { stream ->
                            if (offer(direct, stream, allowSameRecordingIoFallback = hasFallbacks && isNetworkConnected())) {
                                return stream
                            }
                            if (!resolution.isDelayed(direct)) cleanupFailedFormat(stream)
                        }
                    }
                }
                val fallbacks = route.fallbackSources.filterNot(resolution::isDelayed)
                for ((index, fallback) in fallbacks.withIndex()) {
                    val remainingAfter = fallbacks.size - 1 - index
                    val hasMore = remainingAfter > 0
                    val reserve = scaledFallbackReserve(resolution.remaining(), remainingAfter)
                    if (fallback == "youtube") {
                        checkWarmYouTubeOnce(allowProviderFallbackOnIo = hasMore)?.let { return it }
                    }
                    tryMatchedSource(fallback, reserveForLater = reserve, hasFallbackProvider = hasMore)?.let { return it }
                }
            }
            else -> {
                // Catalogue-only tracks (Spotify / Deezer / iTunes / MusicBrainz): SoundCloud first, then warm/active YouTube.
                val fallbacks = route.fallbackSources.filterNot(resolution::isDelayed)
                for ((index, fallback) in fallbacks.withIndex()) {
                    val remainingAfter = fallbacks.size - 1 - index
                    val hasMore = remainingAfter > 0
                    val reserve = if (remainingAfter == 1 && fallbacks.last() == "youtube") {
                        minOf(YOUTUBE_DOWNLOAD_BUDGET_MS + FALLBACK_SEARCH_BUDGET_MS, resolution.remaining() / 2)
                    } else {
                        scaledFallbackReserve(resolution.remaining(), remainingAfter)
                    }
                    if (fallback == "youtube") {
                        checkWarmYouTubeOnce(allowProviderFallbackOnIo = hasMore)?.let { return it }
                    }
                    tryMatchedSource(fallback, reserveForLater = reserve, hasFallbackProvider = hasMore)?.let { return it }
                }
                checkWarmYouTubeOnce()?.let { return it }
            }
        }

        resolution.fail()
    }

    private suspend fun resolveWith(
        track: Track,
        source: String,
        quality: String,
        deadlineMessage: String,
        remaining: Long,
        expectedDurationMs: Long = 0,
        forDownload: Boolean = false,
    ): ResolvedStream = withinBudget(remaining, deadlineMessage) {
        val effectiveTrack = if (expectedDurationMs > 0) {
            track.copy(durationMs = expectedDurationMs)
        } else track
        val stream = if (forDownload && resolveDirectForDownload != null) {
            resolveDirectForDownload.invoke(effectiveTrack, source, quality, remaining)
        } else {
            resolveDirect(effectiveTrack, source, quality)
        }
        MediaUrlPolicy.requireAccepted(source, stream.url)
        stream
    }

    internal suspend fun rememberRecording(track: Track, recording: Track) {
        ProviderMapping.verified(track, recording)?.let { mapping ->
            try {
                putProviderMapping(mapping)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The resolved stream is still valid if persisting the mapping fails.
            }
        }
    }

    private fun isCacheInvalidatingError(error: Exception): Boolean {
        if (error is InvalidDownloadedAudio) return true
        val status = mediaResponseStatus(error)
        return status in setOf(401, 403, 404, 410)
    }

    companion object {
        const val RESOLUTION_BUDGET_MS = 15_000L
        const val YOUTUBE_PLAYBACK_BUDGET_MS = 7_000L
        const val YOUTUBE_PARALLEL_PLAYBACK_BUDGET_MS = 8_000L
        const val YOUTUBE_DOWNLOAD_BUDGET_MS = 8_000L
        const val VK_PLAYBACK_BUDGET_MS = 5_000L
        const val VK_DOWNLOAD_BUDGET_MS = 12_000L
        const val LMUSIC_DOWNLOAD_BUDGET_MS = 10_000L
        const val YANDEX_PLAYBACK_BUDGET_MS = 6_000L
        const val SEARCH_PROBE_BUDGET_MS = 4_000L
        const val CATALOGUE_PROBE_BUDGET_MS = 5_500L
        const val DOWNLOAD_RESOLUTION_BUDGET_MS = 40_000L
        const val SOUNDCLOUD_COLD_REQUEST_BUDGET_MS = 18_000L
        const val SOUNDCLOUD_TITLE_SEARCH_BUDGET_MS = 6_000L
        const val SOUNDCLOUD_RENDITION_BUDGET_MS = 4_000L
        const val REMEMBERED_DOWNLOAD_BUDGET_MS = 4_500L
        const val EXPIRY_MARGIN_MS = 5_000L
        const val MAX_YOUTUBE_FORMAT_ATTEMPTS = 4
        const val MAX_YOUTUBE_CLIENT_SWITCHES = 3
        const val MAX_SAME_RECORDING_IO_FALLBACKS = 2
        const val MIN_SOUNDCLOUD_RENDITION_FLOOR_MS = 2_000L
        const val MIN_SOUNDCLOUD_REQUEST_FLOOR_MS = 500L
        const val FALLBACK_SEARCH_BUDGET_MS = 6_000L
        const val RESOLUTION_DEADLINE_MESSAGE = "Источник не ответил вовремя. Повторите попытку"
        const val DOWNLOAD_DEADLINE_MESSAGE = "Источник не ответил вовремя. Повторите загрузку"

        fun streamKey(track: Track, quality: String, scope: String?): String =
            "${track.id}|$quality|${scope.orEmpty()}|${track.mimeType}"

        fun recordingQueries(track: Track): List<String> {
            val cleanTitle = CatalogMatcher.cleanMatchingTitle(track.title)
            val rawTitle = track.title.trim()
            val fullArtist = track.artist.trim()
            val primaryArtist = MusicCatalogRepository.primaryArtistName(fullArtist).trim()
            val hasPrimaryVariant = primaryArtist.isNotBlank() && !primaryArtist.equals(fullArtist, ignoreCase = true)
            return buildList {
                if (cleanTitle.isNotBlank()) {
                    add("$fullArtist $cleanTitle")
                    if (hasPrimaryVariant) add("$primaryArtist $cleanTitle")
                    add(cleanTitle)
                }
                if (rawTitle.isNotBlank() && rawTitle != cleanTitle) {
                    add("$fullArtist $rawTitle")
                    if (hasPrimaryVariant) add("$primaryArtist $rawTitle")
                    add(rawTitle)
                }
            }.map { it.trim().take(200) }.filter(String::isNotBlank).distinct()
        }
    }
}
