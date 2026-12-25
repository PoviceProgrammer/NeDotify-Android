package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import ru.nedotify.app.downloads.InvalidDownloadedAudio
import ru.nedotify.app.downloads.DownloadOriginCooldown
import ru.nedotify.app.downloads.MeteredNetworkDeferredException
import ru.nedotify.app.downloads.canTrySameRecordingFormat
import ru.nedotify.app.downloads.downloadRetry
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
        fun candidate(result: Result<PlaybackCandidate?>): PlaybackCandidate? {
            result.exceptionOrNull()?.let { if (firstFailure == null) firstFailure = it }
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
                val result = withTimeoutOrNull(minOf(budget, YOUTUBE_PARALLEL_PLAYBACK_BUDGET_MS)) {
                    originalTask.await()
                }
                result?.let {
                    jobs.remove("youtube")
                    candidate(it)
                }
            } else null
            val chosen = original ?: firstAvailable()
                ?: throw (firstFailure ?: SourceFailure("Подходящая версия трека не найдена в аудиоисточниках"))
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
                    source == directSource && source == "yandex" -> minOf(left, YANDEX_PLAYBACK_BUDGET_MS)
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
                        throw SourceFailure("Полная запись Яндекс Музыки недоступна")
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
        val queries = recordingQueries(track).let { if (source == "soundcloud") it.take(2) else it.take(1) }
        var firstError: Exception? = null
        for ((queryIndex, query) in queries.withIndex()) {
            val queriesLeft = queries.size - queryIndex
            val remaining = providerBudget.remaining()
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
                continue
            }
            val candidates = ResolutionIdentity.admittedInOrder(track, found.filter { it.source == source && it.id !in seen }).take(3)
            for ((index, candidate) in candidates.withIndex()) {
                seen += candidate.id
                val attemptBudget = slice.remaining() / (candidates.size - index)
                if (attemptBudget == 0L) break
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
                }
            }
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

        fun isMeteredError(error: Throwable): Boolean =
            generateSequence<Throwable>(error) { it.cause }.take(12).any { it is MeteredNetworkDeferredException }

        suspend fun invalidateRejectedStream(origin: String) {
            when (origin) {
                "youtube" -> invalidateStream(key)
                "vk" -> invalidateVkDownloadStream(track.id)
            }
        }

        suspend fun offer(
            origin: String,
            stream: ResolvedStream,
            warmYouTube: Boolean = false,
            allowSameRecordingIoFallback: Boolean = false,
        ): Boolean {
            lastTransferStatus = null
            lastTransferError = null
            if (stream.expiresAt != 0L && stream.expiresAt <= now() + EXPIRY_MARGIN_MS) {
                lastTransferStatus = 401
                invalidateRejectedStream(origin)
                resolution.recordFailure(origin, MediaAccessFailure(401))
                return false
            }
            currentCoroutineContext().ensureActive()
            if (isOffline()) throw SourceFailure("Включён офлайн-режим")
            if (scope != null && yandexScope() != scope) {
                throw SourceFailure("Аккаунт изменился. Повторите воспроизведение")
            }
            beforeTransfer()
            return resolution.transfer(origin, stream, acceptFailure = { error ->
                canTryNext(error) ||
                    (allowSameRecordingIoFallback &&
                        canTrySameRecordingFormat(error, hasTransferProgress(), isNetworkConnected())) ||
                    track.source == "youtube" && origin == "youtube" &&
                    downloadRetry(error, 0, mediaResponseStatus(error)) ||
                    warmYouTube && !hasTransferProgress() &&
                    mediaResponseStatus(error) == null && downloadRetry(error, 0, null)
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
                        invalidateRejectedStream(origin)
                    }
                    throw error
                }
            }
        }

        // Media3 wraps HTTP failures several levels deep. A partial transfer should
        // refresh the same rendition once before the worker schedules a later retry.
        suspend fun offerRefreshing(
            origin: String,
            stream: ResolvedStream,
            warmYouTube: Boolean = false,
            refreshBeforeProgress: Boolean = false,
            allowSameRecordingIoFallback: Boolean = false,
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
            if (lastTransferStatus in setOf(401, 403) && (refreshBeforeProgress || hasTransferProgress())) {
                val refreshed = refresh()
                if (refreshed != null && offer(origin, refreshed, allowSameRecordingIoFallback = allowSameRecordingIoFallback)) {
                    return refreshed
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
        ): List<ResolvedStream>? {
            val candidatesFn = resolveYouTubeCandidates
            if (candidatesFn == null) {
                val single = resolution.resolve("youtube", limit) {
                    resolveWith(recording, "youtube", quality, DOWNLOAD_DEADLINE_MESSAGE, limit, expectedDurationMs)
                } ?: return null
                return listOf(single)
            }
            return resolution.resolve("youtube", limit) {
                val effectiveTrack = if (expectedDurationMs > 0 && recording.durationMs <= 0) {
                    recording.copy(durationMs = expectedDurationMs)
                } else recording
                candidatesFn(effectiveTrack, quality, excluded).also { streams ->
                    streams.forEach { MediaUrlPolicy.requireAccepted("youtube", it.url) }
                }
            }
        }

        suspend fun tryYouTubeCandidates(
            recording: Track,
            initialCandidates: List<ResolvedStream>,
            expectedDurationMs: Long,
            excluded: MutableSet<String>,
            reserveForLater: Long,
            prioritizeIdentity: String? = null,
            alreadyRefreshed: Boolean = false,
            initialAttempted: Int = 0,
            initialIoSwitches: Int = 0,
        ): ResolvedStream? {
            val orderedInitial = if (prioritizeIdentity != null) {
                initialCandidates.sortedBy { if (mediaIdentity(it.url) == prioritizeIdentity) 0 else 1 }
            } else initialCandidates
            val queue = ArrayDeque(orderedInitial.filterNot { mediaIdentity(it.url) in excluded })
            var didRefresh = alreadyRefreshed
            var ioSwitches = initialIoSwitches
            var attempted = initialAttempted
            var lastIoFailure: Exception? = null
            var hadCrossRecordingFailure = false
            val seenAttempted = mutableSetOf<String>()

            while (queue.isNotEmpty() && attempted < MAX_YOUTUBE_FORMAT_ATTEMPTS) {
                if (resolution.isDelayed("youtube")) return null
                val candidate = queue.removeFirst()
                val identity = mediaIdentity(candidate.url)
                if (identity in excluded || !seenAttempted.add(identity)) continue
                attempted++
                val hasMoreInQueue = queue.any { mediaIdentity(it.url) !in excluded && mediaIdentity(it.url) !in seenAttempted }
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
                val pureIoFailure = error != null && status == null && canTrySameRecordingFormat(error, progressed, isNetworkConnected())

                if (status in setOf(401, 403)) {
                    // Preserve partial bytes only for a single same-format refresh.
                    if (progressed && !didRefresh) {
                        didRefresh = true
                        val retryLimit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining(reserveForLater))
                        val refreshed = resolveYouTubeList(recording, retryLimit, expectedDurationMs, excluded).orEmpty()
                        val sameRefreshed = refreshed.firstOrNull { mediaIdentity(it.url) == identity }
                        if (sameRefreshed != null) {
                            val resumeHasMore = refreshed.any {
                                val id = mediaIdentity(it.url)
                                id != identity && id !in excluded
                            } || queue.any { mediaIdentity(it.url) !in excluded }
                            val resumed = try {
                                offer("youtube", sameRefreshed, allowSameRecordingIoFallback = resumeHasMore && ioSwitches < MAX_SAME_RECORDING_IO_FALLBACKS && isNetworkConnected())
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                if (isMeteredError(error)) throw error
                                if (mediaResponseStatus(error) !in setOf(401, 403)) throw error
                                false
                            }
                            if (resumed) return sameRefreshed
                            if (resolution.isDelayed("youtube")) return null
                        }
                        excluded += identity
                        val remainingFromRefresh = refreshed.filterNot {
                            val id = mediaIdentity(it.url)
                            id in excluded || id in seenAttempted
                        }
                        remainingFromRefresh.forEach { queue.addLast(it) }
                        val switchingToAnother = queue.isNotEmpty()
                        val resumeStatus = lastTransferStatus
                        val resumeError = lastTransferError
                        if (switchingToAnother || resumeStatus in setOf(401, 403, 404, 410)) {
                            cleanupFailedFormat(candidate)
                        }
                        if (resumeStatus == null && resumeError != null) {
                            lastIoFailure = resumeError
                        } else if (resumeStatus != null) {
                            hadCrossRecordingFailure = true
                        }
                        continue
                    }
                    if (!hasMoreInQueue && !didRefresh && orderedInitial.size == 1 && !progressed) {
                        didRefresh = true
                        val retryLimit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining(reserveForLater))
                        val refreshed = resolveYouTubeList(recording, retryLimit, expectedDurationMs, emptySet()).orEmpty()
                        val sameRefreshed = refreshed.firstOrNull { mediaIdentity(it.url) == identity }
                        if (sameRefreshed != null) {
                            val ok = offer("youtube", sameRefreshed)
                            if (ok) return sameRefreshed
                            if (resolution.isDelayed("youtube")) return null
                        }
                        excluded += identity
                        cleanupFailedFormat(candidate)
                        refreshed.filterNot {
                            val id = mediaIdentity(it.url)
                            id in excluded || id in seenAttempted
                        }.forEach { queue.addLast(it) }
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
                        (!isNetworkConnected() || canTrySameRecordingFormat(error, false, isNetworkConnected()))
                    ) {
                        lastIoFailure = error
                    } else {
                        hadCrossRecordingFailure = true
                    }
                }
            }

            if (queue.isEmpty() && !didRefresh && attempted < MAX_YOUTUBE_FORMAT_ATTEMPTS &&
                !resolution.isDelayed("youtube") && isNetworkConnected() &&
                resolveYouTubeCandidates != null && excluded.isNotEmpty() && !hadCrossRecordingFailure
            ) {
                val retryLimit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining(reserveForLater))
                val extra = resolveYouTubeList(recording, retryLimit, expectedDurationMs, excluded).orEmpty()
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
                    )
                }
            }

            if (lastIoFailure != null && !hadCrossRecordingFailure && !resolution.isDelayed("youtube")) {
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
        ): ResolvedStream? {
            if (resolveYouTubeCandidates == null) {
                val stream = resolution.resolve("youtube", budgetLimit) {
                    resolveWith(recording, "youtube", quality, DOWNLOAD_DEADLINE_MESSAGE, budgetLimit, expectedDurationMs)
                } ?: return null
                return offerRefreshing("youtube", stream, refreshBeforeProgress = track.source == "youtube") {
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
            )
        }

        suspend fun trySoundCloud(
            recording: Track,
            reserve: Long,
            metadataLimit: Long = SOUNDCLOUD_RENDITION_BUDGET_MS,
        ): ResolvedStream? {
            val effectiveMetadataLimit = if (soundCloudNeedsClientId()) {
                maxOf(metadataLimit, SOUNDCLOUD_COLD_REQUEST_BUDGET_MS)
            } else metadataLimit
            val renditions = resolution.resolve("soundcloud", minOf(effectiveMetadataLimit, resolution.remaining(reserve))) {
                resolveSoundCloudRenditions(recording, quality)
            } ?: return null
            var ioFormatSwitches = 0
            var lastUnrecoveredIoFailure: Exception? = null
            var hadCrossRecordingEligibleFailure = false
            for ((index, rendition) in renditions.withIndex()) {
                val limit = resolution.remaining(reserve) / (renditions.size - index)
                val resolveLimit = if (soundCloudNeedsClientId()) SOUNDCLOUD_COLD_REQUEST_BUDGET_MS else SOUNDCLOUD_RENDITION_BUDGET_MS
                val stream = resolution.resolve("soundcloud", minOf(resolveLimit, limit)) {
                    resolveSoundCloudRendition(rendition)
                } ?: continue
                val hasNextRendition = index < renditions.lastIndex
                val allowIoSwitch = hasNextRendition && ioFormatSwitches < MAX_SAME_RECORDING_IO_FALLBACKS && isNetworkConnected()
                val accepted = offerRefreshing("soundcloud", stream, allowSameRecordingIoFallback = allowIoSwitch) {
                    resolution.resolve("soundcloud", minOf(SOUNDCLOUD_RENDITION_BUDGET_MS, resolution.remaining(reserve))) {
                        refreshSoundCloudRendition?.invoke(recording, rendition, quality) ?: resolveSoundCloudRendition(rendition)
                    }
                }
                if (accepted != null) return accepted
                if (resolution.isDelayed("soundcloud")) return null
                val error = lastTransferError
                val status = lastTransferStatus
                if (error != null && status == null && canTrySameRecordingFormat(error, hasTransferProgress(), isNetworkConnected())) {
                    ioFormatSwitches++
                    lastUnrecoveredIoFailure = error
                } else {
                    hadCrossRecordingEligibleFailure = true
                }
            }
            if (lastUnrecoveredIoFailure != null && !hadCrossRecordingEligibleFailure && !resolution.isDelayed("soundcloud")) {
                throw lastUnrecoveredIoFailure
            }
            return null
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
        suspend fun tryCachedYouTube(): ResolvedStream? {
            val cached = freshStream(key)?.takeIf { MediaUrlPolicy.accepts("youtube", it.url) } ?: return null
            val cachedIdentity = mediaIdentity(cached.url)
            var missingMapping = false
            return try {
                if (resolveYouTubeCandidates == null) {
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
                    if (lastTransferStatus in setOf(401, 403)) {
                        val target = if (track.source == "youtube") {
                            track
                        } else {
                            val previous = providerMappings(track.id).firstOrNull { it.source == "youtube" }?.candidate()
                            ResolutionIdentity.admitted(track, listOfNotNull(previous))
                        }
                        if (target == null) {
                            missingMapping = true
                            if (failure != null) throw failure
                            return null
                        }
                        refreshedCachedYouTube = true
                        val expectedDuration = if (track.source == "youtube") 0L else track.durationMs
                        val limit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining())
                        val refreshedList = resolveYouTubeList(target, limit, expectedDuration, failedYouTubeIdentities).orEmpty()
                        if (refreshedList.isNotEmpty()) {
                            return tryYouTubeCandidates(
                                recording = target,
                                initialCandidates = refreshedList,
                                expectedDurationMs = expectedDuration,
                                excluded = failedYouTubeIdentities,
                                reserveForLater = 0L,
                                prioritizeIdentity = if (hasTransferProgress()) cachedIdentity else null,
                                alreadyRefreshed = true,
                            )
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

        suspend fun tryMatchedSource(source: String, reserveForLater: Long,
            prefetchedSearch: Deferred<Result<List<Track>>>? = null): ResolvedStream? {
            suspend fun tryRecording(recording: Track, limit: Long): ResolvedStream? {
                if (source == "youtube") {
                    return tryYouTubeRecording(
                        recording = recording,
                        budgetLimit = limit,
                        expectedDurationMs = track.durationMs,
                        reserveForLater = reserveForLater,
                        excluded = mutableSetOf(),
                    )
                }
                val stream = resolution.resolve(source, limit) {
                    resolveWith(recording, source, quality, DOWNLOAD_DEADLINE_MESSAGE, limit, track.durationMs)
                } ?: return null
                return offerRefreshing(source, stream) {
                    val refreshLimit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining(reserveForLater))
                    resolution.resolve(source, refreshLimit) {
                        resolveWith(recording, source, quality, DOWNLOAD_DEADLINE_MESSAGE, refreshLimit, track.durationMs)
                    }
                }
            }
            val previous = providerMappings(track.id).firstOrNull { it.source == source }?.candidate()
            val remembered = ResolutionIdentity.admitted(track, listOfNotNull(previous))
            val seen = mutableSetOf<String>()
            if (remembered != null) {
                seen += remembered.id
                val rejectedBefore = resolution.rejectedTransfers
                val matchedStream = if (source == "soundcloud") {
                    val scCold = soundCloudNeedsClientId()
                    val rememberedBudget = if (scCold) {
                        maxOf(REMEMBERED_DOWNLOAD_BUDGET_MS, SOUNDCLOUD_COLD_REQUEST_BUDGET_MS + SOUNDCLOUD_RENDITION_BUDGET_MS)
                    } else {
                        REMEMBERED_DOWNLOAD_BUDGET_MS
                    }
                    trySoundCloud(
                        remembered,
                        reserve = maxOf(reserveForLater, resolution.remaining() - rememberedBudget),
                        metadataLimit = if (scCold) SOUNDCLOUD_COLD_REQUEST_BUDGET_MS else SOUNDCLOUD_RENDITION_BUDGET_MS,
                    )
                } else {
                    val limit = minOf(REMEMBERED_DOWNLOAD_BUDGET_MS, resolution.remaining(reserveForLater))
                    tryRecording(remembered, limit)
                }
                if (matchedStream != null) return matchedStream
                if (rememberFallback && resolution.rejectedTransfers > rejectedBefore) {
                    runCatching { deleteProviderMapping(track.id, remembered.source, remembered.sourceId) }
                }
            }
            val queries = if (source == "soundcloud") recordingQueries(track).take(2) else recordingQueries(track).take(1)
            for ((index, query) in queries.withIndex()) {
                val queryReserve = reserveForLater + if (index < queries.lastIndex) {
                    val titleReserve = SOUNDCLOUD_TITLE_SEARCH_BUDGET_MS + SOUNDCLOUD_RENDITION_BUDGET_MS
                    if (prefetchedSearch == null) titleReserve
                    else minOf(titleReserve, resolution.remaining(reserveForLater) / 2)
                } else 0L
                val searchLimit = if (source == "soundcloud") {
                    if (index == 0) SOUNDCLOUD_COLD_REQUEST_BUDGET_MS else SOUNDCLOUD_TITLE_SEARCH_BUDGET_MS
                } else FALLBACK_SEARCH_BUDGET_MS
                val found = resolution.resolve(source, minOf(searchLimit, resolution.remaining(queryReserve))) {
                    if (index == 0 && prefetchedSearch != null) prefetchedSearch.await().getOrThrow()
                    else searchTracks(source, query)
                } ?: continue
                val candidates = ResolutionIdentity.admittedInOrder(track, found.filter { it.source == source && it.id !in seen }).take(3)
                for ((candidateIndex, candidate) in candidates.withIndex()) {
                    seen += candidate.id
                    val fairShare = resolution.remaining(queryReserve) / (candidates.size - candidateIndex)
                    val candidateStream = if (source == "soundcloud") {
                        trySoundCloud(candidate, resolution.remaining() - fairShare)
                    } else {
                        tryRecording(candidate, fairShare)
                    }
                    if (candidateStream != null) {
                        if (rememberFallback) rememberRecording(track, candidate)
                        return candidateStream
                    }
                }
            }
            return null
        }

        val route = DownloadAndPlaybackPolicy.route(track.source, DownloadAndPlaybackPolicy.Scenario.DOWNLOAD, track.sourceId)
        var checkedWarmYouTube = false
        suspend fun checkWarmYouTubeOnce(): ResolvedStream? {
            if (checkedWarmYouTube) return null
            checkedWarmYouTube = true
            return tryCachedYouTube()
        }

        when {
            track.source == "youtube" -> {
                checkWarmYouTubeOnce()?.let { return it }
                if (!refreshedCachedYouTube) {
                    val ytLimit = minOf(RESOLUTION_BUDGET_MS, resolution.remaining())
                    tryYouTubeRecording(track, ytLimit, excluded = failedYouTubeIdentities)?.let { return it }
                }
                val fallbacks = route.fallbackSources.filterNot(resolution::isDelayed)
                for ((index, source) in fallbacks.withIndex()) {
                    val reserve = if (index < fallbacks.lastIndex) FALLBACK_SEARCH_BUDGET_MS else 0L
                    tryMatchedSource(source, reserveForLater = reserve)?.let { return it }
                }
                resolution.fail()
            }
            route.directSource != null -> {
                val direct = route.directSource
                when (direct) {
                    "soundcloud" -> trySoundCloud(track, reserve = YOUTUBE_DOWNLOAD_BUDGET_MS + FALLBACK_SEARCH_BUDGET_MS,
                        metadataLimit = SOUNDCLOUD_COLD_REQUEST_BUDGET_MS)
                        ?.let { return it }
                    "yandex" -> tryDirectYandex()?.let { return it }
                    "vk" -> {
                        val limit = minOf(VK_DOWNLOAD_BUDGET_MS, resolution.remaining())
                        resolution.resolve("vk", limit) {
                            resolveWith(track, "vk", quality, DOWNLOAD_DEADLINE_MESSAGE, limit)
                        }?.let { stream ->
                            offerRefreshing("vk", stream, refreshBeforeProgress = true) {
                                invalidateVkDownloadStream(track.id)
                                val retryLimit = minOf(VK_DOWNLOAD_BUDGET_MS, resolution.remaining())
                                resolution.resolve("vk", retryLimit) {
                                    resolveWith(track, "vk", quality, DOWNLOAD_DEADLINE_MESSAGE, retryLimit)
                                }
                            }?.let { return it }
                        }
                    }
                    else -> {
                        val limit = resolution.remaining()
                        resolution.resolve(direct, limit) {
                            resolveWith(track, direct, quality, DOWNLOAD_DEADLINE_MESSAGE, limit)
                        }?.let { if (offer(direct, it)) return it }
                    }
                }
                for ((index, fallback) in route.fallbackSources.withIndex()) {
                    val reserve = if (index < route.fallbackSources.lastIndex) FALLBACK_SEARCH_BUDGET_MS else 0L
                    if (fallback == "youtube") {
                        checkWarmYouTubeOnce()?.let { return it }
                    }
                    tryMatchedSource(fallback, reserveForLater = reserve)?.let { return it }
                }
            }
            else -> {
                // Catalogue-only tracks (Spotify / Deezer / iTunes): SoundCloud first, then warm YouTube / active YouTube search.
                val fallbacks = route.fallbackSources
                for ((index, fallback) in fallbacks.withIndex()) {
                    val reserve = if (index < fallbacks.lastIndex) YOUTUBE_DOWNLOAD_BUDGET_MS + FALLBACK_SEARCH_BUDGET_MS else 0L
                    if (fallback == "youtube") {
                        checkWarmYouTubeOnce()?.let { return it }
                    }
                    tryMatchedSource(fallback, reserveForLater = reserve)?.let { return it }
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
    ): ResolvedStream = withinBudget(remaining, deadlineMessage) {
        val effectiveTrack = if (expectedDurationMs > 0 && track.durationMs <= 0) {
            track.copy(durationMs = expectedDurationMs)
        } else track
        val stream = resolveDirect(effectiveTrack, source, quality)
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
        const val YOUTUBE_PLAYBACK_BUDGET_MS = 5_000L
        const val YOUTUBE_PARALLEL_PLAYBACK_BUDGET_MS = 8_000L
        const val YOUTUBE_DOWNLOAD_BUDGET_MS = 8_000L
        const val VK_PLAYBACK_BUDGET_MS = 5_000L
        const val VK_DOWNLOAD_BUDGET_MS = 12_000L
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
        const val MAX_SAME_RECORDING_IO_FALLBACKS = 2
        const val FALLBACK_SEARCH_BUDGET_MS = 6_000L
        const val RESOLUTION_DEADLINE_MESSAGE = "Источник не ответил вовремя. Повторите попытку"
        const val DOWNLOAD_DEADLINE_MESSAGE = "Источник не ответил вовремя. Повторите загрузку"

        fun streamKey(track: Track, quality: String, scope: String?): String =
            "${track.id}|$quality|${scope.orEmpty()}|${track.mimeType}"

        fun recordingQueries(track: Track): List<String> {
            val cleanTitle = CatalogMatcher.cleanRecordingTitle(track.title)
            val rawTitle = track.title.trim()
            return buildList {
                if (cleanTitle.isNotBlank()) {
                    add("${track.artist} $cleanTitle")
                    add(cleanTitle)
                }
                if (rawTitle.isNotBlank() && rawTitle != cleanTitle) {
                    add("${track.artist} $rawTitle")
                    add(rawTitle)
                }
            }.map { it.trim().take(200) }.filter(String::isNotBlank).distinct()
        }
    }
}
