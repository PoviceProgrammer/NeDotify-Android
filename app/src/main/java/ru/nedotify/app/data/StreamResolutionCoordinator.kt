package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import ru.nedotify.app.downloads.InvalidDownloadedAudio
import ru.nedotify.app.downloads.DownloadOriginCooldown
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
        val admitted = ResolutionIdentity.admittedInOrder(
            track, preferredCandidates.filter { it.source in SearchPlaybackHints.audioSources },
        )
        val sources = (route.orderedSources + admitted.map(Track::source)).distinct()
            .filter { allowedAudioSources == null || it in allowedAudioSources }
            .sortedBy { it == failedSource }
        return buildList {
            for ((index, source) in sources.withIndex()) add { left ->
                val attemptBudget = when {
                    source == "youtube" && (source == directSource || index < sources.lastIndex) ->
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
            val candidates = ResolutionIdentity.admittedInOrder(track, found.filterNot { it.id in seen }).take(3)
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
        suspend fun invalidateRejectedStream(origin: String) {
            when (origin) {
                "youtube" -> invalidateStream(key)
                "vk" -> invalidateVkDownloadStream(track.id)
            }
        }

        suspend fun offer(origin: String, stream: ResolvedStream, warmYouTube: Boolean = false): Boolean {
            lastTransferStatus = null
            if (stream.expiresAt != 0L && stream.expiresAt <= now() + EXPIRY_MARGIN_MS) {
                invalidateRejectedStream(origin)
                resolution.recordFailure(origin, MediaAccessFailure(401))
                return false
            }
            currentCoroutineContext().ensureActive()
            if (isOffline()) throw SourceFailure("Включён офлайн-режим")
            if (scope != null && yandexScope() != scope) {
                throw SourceFailure("Аккаунт изменился. Повторите воспроизведение")
            }
            return resolution.transfer(origin, stream, acceptFailure = { error ->
                canTryNext(error) || warmYouTube && !hasTransferProgress() &&
                    mediaResponseStatus(error) == null && downloadRetry(error, 0, null)
            }) { candidate ->
                try {
                    transfer(candidate)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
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
            refresh: suspend () -> ResolvedStream?,
        ): ResolvedStream? {
            var failure: Exception? = null
            try {
                if (offer(origin, stream, warmYouTube)) return stream
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (mediaResponseStatus(error) !in setOf(401, 403) || !hasTransferProgress()) throw error
                failure = error
            }
            if (lastTransferStatus in setOf(401, 403) && hasTransferProgress()) {
                val refreshed = refresh()
                if (refreshed != null && offer(origin, refreshed)) return refreshed
            }
            if (resolution.isDelayed(origin)) return null
            failure?.let { throw it }
            return null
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
            for ((index, rendition) in renditions.withIndex()) {
                val limit = resolution.remaining(reserve) / (renditions.size - index)
                val resolveLimit = if (soundCloudNeedsClientId()) SOUNDCLOUD_COLD_REQUEST_BUDGET_MS else SOUNDCLOUD_RENDITION_BUDGET_MS
                val stream = resolution.resolve("soundcloud", minOf(resolveLimit, limit)) {
                    resolveSoundCloudRendition(rendition)
                } ?: continue
                offerRefreshing("soundcloud", stream) {
                    resolution.resolve("soundcloud", minOf(SOUNDCLOUD_RENDITION_BUDGET_MS, resolution.remaining(reserve))) {
                        refreshSoundCloudRendition?.invoke(recording, rendition, quality) ?: resolveSoundCloudRendition(rendition)
                    }
                }?.let { return it }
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

        suspend fun tryCachedYouTube(): ResolvedStream? {
            val cached = freshStream(key)?.takeIf { MediaUrlPolicy.accepts("youtube", it.url) } ?: return null
            return offerRefreshing("youtube", cached, warmYouTube = true) {
                if (track.source != "youtube") null
                else {
                    val limit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining())
                    resolution.resolve("youtube", limit) {
                        resolveWith(track, "youtube", quality, DOWNLOAD_DEADLINE_MESSAGE, limit)
                    }
                }
            }
        }

        suspend fun tryMatchedSource(source: String, reserveForLater: Long): ResolvedStream? {
            suspend fun tryRecording(recording: Track, limit: Long): ResolvedStream? {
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
                    trySoundCloud(
                        remembered,
                        reserve = maxOf(reserveForLater, resolution.remaining() - REMEMBERED_DOWNLOAD_BUDGET_MS),
                        metadataLimit = SOUNDCLOUD_RENDITION_BUDGET_MS,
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
                    SOUNDCLOUD_TITLE_SEARCH_BUDGET_MS + SOUNDCLOUD_RENDITION_BUDGET_MS
                } else 0L
                val searchLimit = if (source == "soundcloud") {
                    if (index == 0) SOUNDCLOUD_COLD_REQUEST_BUDGET_MS else SOUNDCLOUD_TITLE_SEARCH_BUDGET_MS
                } else FALLBACK_SEARCH_BUDGET_MS
                val found = resolution.resolve(source, minOf(searchLimit, resolution.remaining(queryReserve))) {
                    searchTracks(source, query)
                } ?: continue
                val candidates = ResolutionIdentity.admittedInOrder(track, found.filterNot { it.id in seen }).take(3)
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
                val hasRememberedSoundCloud = providerMappings(track.id).any { it.source == "soundcloud" }
                // AUD-008: When no SoundCloud mapping exists, reuse warm YouTube StreamCache before cold SC scraping.
                if (!hasRememberedSoundCloud) {
                    checkWarmYouTubeOnce()?.let { return it }
                }
                tryMatchedSource("soundcloud", reserveForLater = YOUTUBE_DOWNLOAD_BUDGET_MS)?.let { return it }
                checkWarmYouTubeOnce()?.let { return it }
                // AUD-001: Active YouTube fallback when SoundCloud fails or misses.
                val ytLimit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining())
                resolution.resolve("youtube", ytLimit) {
                    resolveWith(track, "youtube", quality, DOWNLOAD_DEADLINE_MESSAGE, ytLimit)
                }?.let { stream ->
                    offerRefreshing("youtube", stream) {
                        val retryLimit = minOf(YOUTUBE_DOWNLOAD_BUDGET_MS, resolution.remaining())
                        resolution.resolve("youtube", retryLimit) {
                            resolveWith(track, "youtube", quality, DOWNLOAD_DEADLINE_MESSAGE, retryLimit)
                        }
                    }?.let { return it }
                }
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
                        }?.let { if (offer("vk", it)) return it }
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
