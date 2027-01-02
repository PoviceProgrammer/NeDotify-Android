package ru.nedotify.app.data

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

enum class TrackAvailability(val wire: String) {
    AVAILABLE("available"),
    UNAVAILABLE("unavailable"),
    PENDING("pending"),
    UNKNOWN("unknown"),
    OFFLINE_UNAVAILABLE("offline_unavailable"),
    EXTERNAL_ONLY("external_only");

    val isPlayable: Boolean
        get() = this != UNAVAILABLE && this != OFFLINE_UNAVAILABLE && this != EXTERNAL_ONLY

    val isPersisted: Boolean
        get() = this == AVAILABLE || this == UNAVAILABLE || this == PENDING || this == UNKNOWN

    companion object {
        fun fromWire(raw: String?): TrackAvailability? = when (raw?.trim()?.lowercase()) {
            "available" -> AVAILABLE
            "unavailable" -> UNAVAILABLE
            "pending" -> PENDING
            "unknown" -> UNKNOWN
            else -> null
        }
    }
}

data class TrackAvailabilityRecord(
    val status: TrackAvailability,
    val reason: String = "",
    val checkedAt: Long = 0L,
    val isLocal: Boolean = false,
    val monotonicSequence: Long = 0L,
)

data class CollectionAvailabilitySummary(
    val total: Int,
    val available: Int,
    val unavailable: Int,
    val pending: Int,
    val unknown: Int,
    val offlineReady: Int,
) {
    val playableCount: Int get() = (total - unavailable).coerceAtLeast(0)
    val hasPlayable: Boolean get() = playableCount > 0
    val allUnavailable: Boolean get() = total > 0 && unavailable >= total
    val checking: Boolean get() = pending > 0

    fun label(offline: Boolean, entityKind: String = "список"): String? {
        if (total == 0) return null
        if (offline) {
            return when {
                offlineReady == 0 -> "Нет доступных офлайн-треков"
                offlineReady < total -> "Доступно офлайн: $offlineReady из $total"
                else -> "Доступно офлайн"
            }
        }
        return when {
            checking -> if (available > 0) "Проверяем доступность ($available из $total)…" else "Проверяем доступность…"
            allUnavailable -> if (entityKind == "альбом") "Альбом недоступен" else "Нет доступных треков"
            unavailable > 0 -> "Доступно $playableCount из $total · $unavailable недоступно"
            else -> null
        }
    }
}

internal fun summarizeAvailability(
    tracks: List<Track>,
    effective: (Track) -> TrackAvailability,
    isOfflineReady: (Track) -> Boolean,
): CollectionAvailabilitySummary {
    var available = 0
    var unavailable = 0
    var pending = 0
    var unknown = 0
    var offlineReady = 0
    for (track in tracks) {
        if (isOfflineReady(track)) offlineReady++
        when (effective(track)) {
            TrackAvailability.AVAILABLE -> available++
            TrackAvailability.UNAVAILABLE,
            TrackAvailability.OFFLINE_UNAVAILABLE,
            TrackAvailability.EXTERNAL_ONLY,
            -> unavailable++
            TrackAvailability.PENDING -> pending++
            TrackAvailability.UNKNOWN -> unknown++
        }
    }
    return CollectionAvailabilitySummary(tracks.size, available, unavailable, pending, unknown, offlineReady)
}

internal const val AVAILABILITY_UNAVAILABLE_TTL_MS = 6L * 60 * 60 * 1000L
internal const val AVAILABILITY_AVAILABLE_TTL_MS = 30L * 60 * 1000L
internal const val AVAILABILITY_PENDING_TTL_MS = 60_000L

private val permanentUnavailablePhrases = listOf(
    "подходящая версия трека не найдена",
    "воспроизведение недоступно",
    "трек удалён",
    "трек удален",
    "недоступен в источнике",
    "аудио не найдено",
    "файл не найден на устройстве",
)

internal fun isAvailabilityRecordFresh(record: TrackAvailabilityRecord, now: Long): Boolean = when (record.status) {
    TrackAvailability.UNAVAILABLE -> record.checkedAt > 0L && now - record.checkedAt in 0L..AVAILABILITY_UNAVAILABLE_TTL_MS
    TrackAvailability.AVAILABLE -> record.checkedAt > 0L && now - record.checkedAt in 0L..AVAILABILITY_AVAILABLE_TTL_MS
    TrackAvailability.PENDING -> record.checkedAt > 0L && now - record.checkedAt in 0L..AVAILABILITY_PENDING_TTL_MS
    TrackAvailability.UNKNOWN,
    TrackAvailability.OFFLINE_UNAVAILABLE,
    TrackAvailability.EXTERNAL_ONLY,
    -> false
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun classifyAvailabilityFailure(error: Throwable, offline: Boolean): TrackAvailability {
    val chain = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
    if (chain.any { it is CancellationException || it is TimeoutCancellationException }) {
        return TrackAvailability.UNKNOWN
    }
    if (chain.any { it is FileNotFoundException || it is SecurityException }) {
        return TrackAvailability.UNAVAILABLE
    }
    if (offline) {
        val localMsg = chain.firstNotNullOfOrNull { it.message?.takeIf(String::isNotBlank) }.orEmpty().lowercase()
        return if ("файл не найден на устройстве" in localMsg) TrackAvailability.UNAVAILABLE else TrackAvailability.UNKNOWN
    }
    if (chain.any { it is SourceConnectionFailure || it is SourceInfrastructureFailure }) {
        return TrackAvailability.UNKNOWN
    }
    var hasSourceFailure = false
    for (item in chain) {
        if (item is YouTubeGuestAudioUnavailable) {
            continue
        }
        if (item is HttpDataSource.InvalidResponseCodeException) {
            val code = item.responseCode
            if (code == 404 || code == 410) return TrackAvailability.UNAVAILABLE
            if (code == 401 || code == 403 || code == 408 || code == 429 || code in 500..599) {
                return TrackAvailability.UNKNOWN
            }
        }
        if (item is TerminalRecordingFailure || item is ru.nedotify.app.downloads.DeterministicAudioDefect) {
            return TrackAvailability.UNAVAILABLE
        }
        if (item is SourceFailure) {
            hasSourceFailure = true
            val code = item.httpCode
            if (code == 404 || code == 410) return TrackAvailability.UNAVAILABLE
            if (code == 401 || code == 403 || code == 408 || code == 429 || (code != null && code in 500..599)) {
                return TrackAvailability.UNKNOWN
            }
            val lower = item.message.orEmpty().lowercase()
            if (permanentUnavailablePhrases.any { it in lower }) {
                return TrackAvailability.UNAVAILABLE
            }
        }
    }
    if (!hasSourceFailure) {
        val message = chain.firstNotNullOfOrNull { it.message?.takeIf(String::isNotBlank) }.orEmpty().lowercase()
        if (permanentUnavailablePhrases.any { it in message }) return TrackAvailability.UNAVAILABLE
    }
    return TrackAvailability.UNKNOWN
}

internal fun resolveEffectiveTrackAvailability(
    track: Track,
    offline: Boolean,
    downloadState: String?,
    stored: TrackAvailabilityRecord?,
    override: TrackAvailability? = null,
    now: Long = System.currentTimeMillis(),
): Pair<TrackAvailability?, String?> {
    if (downloadState == "complete") return TrackAvailability.AVAILABLE to null
    if (track.source == "local") {
        if (track.localUri.isBlank()) return TrackAvailability.UNAVAILABLE to "Нужно выбрать аудиофайл"
        if (stored != null) {
            return when (stored.status) {
                TrackAvailability.PENDING -> if (isAvailabilityRecordFresh(stored, now)) {
                    TrackAvailability.PENDING to null
                } else {
                    null to null
                }
                TrackAvailability.AVAILABLE -> TrackAvailability.AVAILABLE to null
                TrackAvailability.UNAVAILABLE -> TrackAvailability.UNAVAILABLE to
                    (stored.reason.ifBlank { null } ?: "Файл не найден на устройстве")
                else -> null to null
            }
        }
        return when (override) {
            TrackAvailability.UNAVAILABLE -> TrackAvailability.UNAVAILABLE to "Файл не найден на устройстве"
            TrackAvailability.AVAILABLE -> TrackAvailability.AVAILABLE to null
            else -> null to null
        }
    }
    if (track.localUri.isNotBlank()) {
        val localUnavailable = stored?.status == TrackAvailability.UNAVAILABLE ||
            (stored == null && override == TrackAvailability.UNAVAILABLE)
        if (!localUnavailable) {
            return TrackAvailability.AVAILABLE to null
        }
    }
    if (offline) return TrackAvailability.OFFLINE_UNAVAILABLE to "Нет офлайн-копии"
    val route = DownloadAndPlaybackPolicy.route(track.source, DownloadAndPlaybackPolicy.Scenario.PLAYBACK, track.sourceId)
    if (route.directSource == null && route.fallbackSources.isEmpty()) {
        return (if (track.source == "hitmos") TrackAvailability.EXTERNAL_ONLY else TrackAvailability.UNAVAILABLE) to null
    }
    if (override == TrackAvailability.EXTERNAL_ONLY) {
        return TrackAvailability.EXTERNAL_ONLY to stored?.reason?.takeIf(String::isNotBlank)
    }
    if (stored != null && isAvailabilityRecordFresh(stored, now)) {
        return stored.status to stored.reason.takeIf(String::isNotBlank)
    }
    return when (override) {
        TrackAvailability.UNAVAILABLE -> TrackAvailability.UNAVAILABLE to stored?.reason?.takeIf(String::isNotBlank)
        TrackAvailability.AVAILABLE -> TrackAvailability.AVAILABLE to null
        else -> null to null
    }
}

internal fun availabilityDisplayLabel(status: TrackAvailability?, reason: String? = null): String? = when (status) {
    TrackAvailability.PENDING -> "Проверяется…"
    TrackAvailability.UNAVAILABLE -> reason?.takeIf(String::isNotBlank) ?: "Недоступен"
    TrackAvailability.OFFLINE_UNAVAILABLE -> "Нет офлайн-копии"
    TrackAvailability.UNKNOWN -> "Не удалось проверить"
    TrackAvailability.EXTERNAL_ONLY -> "Только на сайте"
    TrackAvailability.AVAILABLE, null -> null
}

internal fun mergeAvailabilityRecords(
    persisted: List<TrackAvailabilityEntry>,
    memory: Map<String, TrackAvailabilityRecord>,
): Map<String, TrackAvailabilityRecord> {
    if (persisted.isEmpty() && memory.isEmpty()) return emptyMap()
    val merged = LinkedHashMap<String, TrackAvailabilityRecord>(persisted.size + memory.size)
    for (entry in persisted) {
        val status = TrackAvailability.fromWire(entry.status) ?: continue
        merged[entry.trackId] = TrackAvailabilityRecord(status, entry.reason, entry.checkedAt)
    }
    for ((id, record) in memory) {
        val existing = merged[id]
        if (existing == null ||
            record.status == TrackAvailability.PENDING ||
            record.monotonicSequence > existing.monotonicSequence ||
            record.checkedAt >= existing.checkedAt ||
            (existing.status == TrackAvailability.UNAVAILABLE && record.status == TrackAvailability.AVAILABLE)
        ) {
            merged[id] = record
        }
    }
    return merged
}

internal class TrackAvailabilityStore(
    private val scope: CoroutineScope,
    private val dao: LibraryDao,
    private val isOffline: suspend () -> Boolean,
    private val hasCompletedDownload: suspend (String) -> Boolean,
    private val isLocalReadable: suspend (Track) -> Boolean,
    private val hasFreshStream: suspend (Track) -> Boolean,
    private val probeRemoteStream: suspend (Track) -> ResolvedStream,
    private val onInvalidateLocalCache: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val concurrency: Int = 3,
    private val autoProbeLimit: Int = 40,
    private val probeTimeoutMs: Long = 7_000L,
    private val pruneIntervalMs: Long = 15L * 60 * 1000L,
    private val probePersistBatchSize: Int = 8,
) {
    private data class ScopedJob(val job: Job, val localOnly: Boolean)

    private val memory = MutableStateFlow<Map<String, TrackAvailabilityRecord>>(emptyMap())
    private val scopeJobs = ConcurrentHashMap<String, ScopedJob>()
    private val pendingTokens = ConcurrentHashMap<String, Any>()
    private val localTrackIds = ConcurrentHashMap.newKeySet<String>()
    private val resetGeneration = AtomicLong(0L)
    private val sequence = AtomicLong(0L)
    private val lastPruneAt = AtomicLong(0L)
    private val probeSlots = Semaphore(concurrency.coerceAtLeast(1))

    private fun nextSequence(): Long = sequence.incrementAndGet()

    val statuses: StateFlow<Map<String, TrackAvailabilityRecord>> = combine(
        dao.observeTrackAvailability(),
        memory,
    ) { persisted, inMemory ->
        mergeAvailabilityRecords(persisted, inMemory)
    }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private fun isKnownLocalId(trackId: String): Boolean =
        trackId in localTrackIds || trackId.startsWith("local:") || trackId.startsWith("document:")

    fun currentStatus(trackId: String): TrackAvailabilityRecord? {
        val mem = memory.value[trackId]
        val combined = statuses.value[trackId]
        return when {
            mem == null -> combined
            combined == null -> mem
            mem.status == TrackAvailability.PENDING ||
                mem.monotonicSequence > combined.monotonicSequence ||
                mem.checkedAt >= combined.checkedAt ||
                (combined.status == TrackAvailability.UNAVAILABLE && mem.status == TrackAvailability.AVAILABLE) -> mem
            else -> combined
        }
    }

    fun isKnownUnavailable(trackId: String): Boolean {
        val record = currentStatus(trackId) ?: return false
        return record.status == TrackAvailability.UNAVAILABLE && isAvailabilityRecordFresh(record, now())
    }

    fun seedProviderStatuses(entries: Map<String, TrackAvailability>, reason: String = "") {
        if (entries.isEmpty()) return
        val eligible = entries.filter { (id, status) ->
            if (!status.isPersisted || status == TrackAvailability.UNKNOWN || status == TrackAvailability.PENDING) {
                return@filter false
            }
            val source = id.substringBefore(':', "")
            if (status == TrackAvailability.UNAVAILABLE) {
                if (source == "hitmos") return@filter false
                val sourceId = id.substringAfter(':', "")
                val route = DownloadAndPlaybackPolicy.route(source, DownloadAndPlaybackPolicy.Scenario.PLAYBACK, sourceId)
                if (route.fallbackSources.isNotEmpty()) return@filter false
            }
            true
        }
        if (eligible.isEmpty()) return
        val gen = resetGeneration.get()
        val timestamp = now()
        scope.launch(Dispatchers.IO) {
            val filtered = LinkedHashMap<String, TrackAvailabilityRecord>(eligible.size)
            val candidatePersist = LinkedHashMap<String, TrackAvailabilityEntry>()
            for ((id, status) in eligible) {
                if (status == TrackAvailability.UNAVAILABLE &&
                    runCatching { hasCompletedDownload(id) }.getOrDefault(false)
                ) {
                    continue
                }
                val local = isKnownLocalId(id)
                val cleanReason = if (status == TrackAvailability.UNAVAILABLE) reason.take(240) else ""
                val seq = nextSequence()
                filtered[id] = TrackAvailabilityRecord(status, cleanReason, timestamp, isLocal = local, monotonicSequence = seq)
                if (status == TrackAvailability.UNAVAILABLE) {
                    candidatePersist[id] = TrackAvailabilityEntry(id, status.wire, cleanReason, timestamp)
                }
            }
            if (filtered.isEmpty() || resetGeneration.get() != gen) return@launch
            memory.update { current ->
                if (resetGeneration.get() != gen) return@update current
                var next: MutableMap<String, TrackAvailabilityRecord>? = null
                for ((id, incoming) in filtered) {
                    val existing = current[id]
                    if (existing != null && (
                            existing.status == TrackAvailability.PENDING ||
                                existing.monotonicSequence > incoming.monotonicSequence ||
                                (existing.status == TrackAvailability.AVAILABLE && incoming.status == TrackAvailability.UNAVAILABLE &&
                                    isAvailabilityRecordFresh(existing, timestamp))
                            )
                    ) {
                        continue
                    }
                    if (next == null) next = current.toMutableMap()
                    next[id] = incoming
                }
                next ?: current
            }
            val currentMemory = memory.value
            val toPersist = candidatePersist.values.filter { entry ->
                val expectedSeq = filtered[entry.trackId]?.monotonicSequence
                expectedSeq != null && currentMemory[entry.trackId]?.monotonicSequence == expectedSeq
            }
            if (toPersist.isNotEmpty() && resetGeneration.get() == gen) {
                runCatching { dao.putTrackAvailabilityBatch(toPersist) }
            }
        }
    }

    fun recordPlaybackOutcome(
        trackId: String,
        status: TrackAvailability,
        reason: String = "",
        playlistId: String? = null,
        isLocal: Boolean = false,
    ) {
        if (trackId.isBlank() || !status.isPersisted) return
        if (status == TrackAvailability.UNAVAILABLE && trackId.startsWith("hitmos:")) return
        val local = isLocal || isKnownLocalId(trackId)
        if (local) localTrackIds.add(trackId)
        val cleanReason = if (status == TrackAvailability.UNAVAILABLE) reason.trim().take(240) else ""
        val timestamp = now()
        val gen = resetGeneration.get()
        val seq = nextSequence()
        pendingTokens.remove(trackId)
        memory.update { current ->
            current + (trackId to TrackAvailabilityRecord(status, cleanReason, timestamp, isLocal = local, monotonicSequence = seq))
        }
        scope.launch(Dispatchers.IO) {
            if (!local && resetGeneration.get() != gen) return@launch
            if (!local && status == TrackAvailability.UNAVAILABLE &&
                runCatching { hasCompletedDownload(trackId) }.getOrDefault(false)
            ) {
                val restoredAt = now()
                val restored = TrackAvailabilityRecord(TrackAvailability.AVAILABLE, "", restoredAt, isLocal = false, monotonicSequence = nextSequence())
                if (resetGeneration.get() == gen) {
                    memory.update { it + (trackId to restored) }
                    runCatching {
                        dao.putTrackAvailability(TrackAvailabilityEntry(trackId, restored.status.wire, "", restoredAt))
                        dao.updatePlaylistAvailabilityForTrack(trackId, restored.status.wire)
                    }
                }
                return@launch
            }
            runCatching {
                if (status == TrackAvailability.AVAILABLE || status == TrackAvailability.UNAVAILABLE) {
                    dao.putTrackAvailability(TrackAvailabilityEntry(trackId, status.wire, cleanReason, timestamp))
                    dao.updatePlaylistAvailabilityForTrack(trackId, status.wire)
                }
            }
        }
    }

    fun onTrackDeleted(trackId: String) {
        if (trackId.isBlank()) return
        pendingTokens.remove(trackId)
        localTrackIds.remove(trackId)
        memory.update { it - trackId }
    }

    fun cancelRemoteProbes() {
        val toCancel = mutableListOf<Job>()
        for ((key, scoped) in scopeJobs.entries) {
            if (!scoped.localOnly && scopeJobs.remove(key, scoped)) {
                toCancel += scoped.job
            }
        }
        toCancel.forEach(Job::cancel)
    }

    internal suspend fun pruneExpiredIfDue(currentTime: Long = now()) {
        val previous = lastPruneAt.get()
        if (previous > 0L && currentTime - previous in 0L until pruneIntervalMs) return
        if (!lastPruneAt.compareAndSet(previous, currentTime)) return
        memory.update { current ->
            val filtered = current.filter { (id, rec) ->
                rec.isLocal || isKnownLocalId(id) || rec.status == TrackAvailability.PENDING ||
                    isAvailabilityRecordFresh(rec, currentTime)
            }
            if (filtered.size == current.size) current else filtered
        }
        runCatching {
            dao.pruneExpiredTrackAvailability(
                availableCutoff = currentTime - AVAILABILITY_AVAILABLE_TTL_MS,
                unavailableCutoff = currentTime - AVAILABILITY_UNAVAILABLE_TTL_MS,
                otherCutoff = currentTime - AVAILABILITY_PENDING_TTL_MS,
            )
        }
    }

    fun clearTrackAvailability(trackId: String) {
        if (trackId.isBlank()) return
        pendingTokens.remove(trackId)
        memory.update { it - trackId }
        scope.launch(Dispatchers.IO) {
            runCatching {
                dao.deleteTrackAvailability(trackId)
                dao.updatePlaylistAvailabilityForTrack(trackId, null)
            }
        }
    }

    fun verifyLocalTracks(scopeKey: String, tracks: List<Track>): Job? {
        val localTracks = tracks.filter { it.source == "local" }.distinctBy(Track::id)
        if (localTracks.isEmpty()) return null
        var scopedRef: ScopedJob? = null
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                val timestamp = now()
                val updates = LinkedHashMap<String, TrackAvailabilityRecord>(localTracks.size)
                val toPersist = mutableListOf<TrackAvailabilityEntry>()
                for (track in localTracks) {
                    currentCoroutineContext().ensureActive()
                    localTrackIds.add(track.id)
                    val (status, reason) = when {
                        track.localUri.isBlank() -> TrackAvailability.UNAVAILABLE to "Нужно выбрать аудиофайл"
                        isLocalReadable(track) -> TrackAvailability.AVAILABLE to ""
                        else -> TrackAvailability.UNAVAILABLE to "Файл не найден на устройстве"
                    }
                    updates[track.id] = TrackAvailabilityRecord(status, reason, timestamp, isLocal = true, monotonicSequence = nextSequence())
                    toPersist += TrackAvailabilityEntry(track.id, status.wire, reason, timestamp)
                }
                if (updates.isNotEmpty()) {
                    memory.update { it + updates }
                    runCatching {
                        dao.putTrackAvailabilityBatch(toPersist)
                        for (entry in toPersist) {
                            dao.updatePlaylistAvailabilityForTrack(entry.trackId, entry.status)
                        }
                    }
                }
            } finally {
                scopedRef?.let { scopeJobs.remove(scopeKey, it) }
            }
        }
        val scoped = ScopedJob(job, localOnly = true)
        scopedRef = scoped
        scopeJobs.put(scopeKey, scoped)?.job?.cancel()
        job.start()
        return job
    }

    fun probeTracks(
        scopeKey: String,
        tracks: List<Track>,
        playlistId: String? = null,
        force: Boolean = false,
    ): Job? {
        val unique = tracks.distinctBy(Track::id)
        if (unique.isEmpty()) {
            scopeJobs.remove(scopeKey)?.job?.cancel()
            return null
        }
        var scopedRef: ScopedJob? = null
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val gen = resetGeneration.get()
            val runToken = Any()
            var pendingIds: Set<String> = emptySet()
            var pendingCheckedAt = 0L
            val pendingPersistQueue = ConcurrentLinkedQueue<TrackAvailabilityEntry>()
            val batchThreshold = probePersistBatchSize.coerceAtLeast(1)
            suspend fun flushProbePersistBatch(forceFlush: Boolean) {
                if (!forceFlush && pendingPersistQueue.size < batchThreshold) return
                val batch = ArrayList<TrackAvailabilityEntry>(batchThreshold)
                while (true) {
                    val item = pendingPersistQueue.poll() ?: break
                    batch += item
                }
                if (batch.isEmpty() || resetGeneration.get() != gen) return
                val deduped = LinkedHashMap<String, TrackAvailabilityEntry>(batch.size)
                for (entry in batch) deduped[entry.trackId] = entry
                val entries = deduped.values.toList()
                runCatching {
                    dao.putTrackAvailabilityBatch(entries)
                    for (entry in entries) {
                        dao.updatePlaylistAvailabilityForTrack(entry.trackId, entry.status)
                    }
                }
            }
            try {
                val offline = runCatching { isOffline() }.getOrDefault(false)
                val timestamp = now()
                pruneExpiredIfDue(timestamp)
                val snapshot = statuses.value
                val localImmediate = LinkedHashMap<String, TrackAvailabilityRecord>()
                val remoteImmediate = LinkedHashMap<String, TrackAvailabilityRecord>()
                val localPersist = mutableListOf<TrackAvailabilityEntry>()
                val remotePersist = mutableListOf<TrackAvailabilityEntry>()
                val playlistUpdates = mutableListOf<Pair<String, String>>()
                val pending = mutableListOf<Track>()
                for (track in unique) {
                    currentCoroutineContext().ensureActive()
                    val downloaded = runCatching { hasCompletedDownload(track.id) }.getOrDefault(false)
                    if (downloaded) {
                        val local = track.source == "local"
                        if (local) localTrackIds.add(track.id)
                        val rec = TrackAvailabilityRecord(TrackAvailability.AVAILABLE, "", timestamp, isLocal = local, monotonicSequence = nextSequence())
                        if (local) {
                            localImmediate[track.id] = rec
                            localPersist += TrackAvailabilityEntry(track.id, rec.status.wire, "", timestamp)
                        } else {
                            remoteImmediate[track.id] = rec
                            remotePersist += TrackAvailabilityEntry(track.id, rec.status.wire, "", timestamp)
                        }
                        playlistUpdates += track.id to rec.status.wire
                        continue
                    }
                    if (track.source == "local") {
                        localTrackIds.add(track.id)
                        if (force) onInvalidateLocalCache(track.id)
                        val (status, reason) = when {
                            track.localUri.isBlank() -> TrackAvailability.UNAVAILABLE to "Нужно выбрать аудиофайл"
                            isLocalReadable(track) -> TrackAvailability.AVAILABLE to ""
                            else -> TrackAvailability.UNAVAILABLE to "Файл не найден на устройстве"
                        }
                        localImmediate[track.id] = TrackAvailabilityRecord(status, reason, timestamp, isLocal = true, monotonicSequence = nextSequence())
                        localPersist += TrackAvailabilityEntry(track.id, status.wire, reason, timestamp)
                        playlistUpdates += track.id to status.wire
                        continue
                    }
                    if (!force) {
                        val existing = snapshot[track.id]
                        if (existing != null && existing.status != TrackAvailability.PENDING && isAvailabilityRecordFresh(existing, timestamp)) {
                            if (playlistId != null && (existing.status == TrackAvailability.AVAILABLE || existing.status == TrackAvailability.UNAVAILABLE)) {
                                playlistUpdates += track.id to existing.status.wire
                            }
                            continue
                        }
                    }
                    if (offline) continue
                    val route = DownloadAndPlaybackPolicy.route(track.source, DownloadAndPlaybackPolicy.Scenario.PLAYBACK, track.sourceId)
                    if (route.directSource == null && route.fallbackSources.isEmpty()) {
                        if (track.source != "hitmos") {
                            val rec = TrackAvailabilityRecord(TrackAvailability.UNAVAILABLE, "Недоступен в источнике", timestamp, monotonicSequence = nextSequence())
                            remoteImmediate[track.id] = rec
                            remotePersist += TrackAvailabilityEntry(track.id, rec.status.wire, rec.reason, timestamp)
                            playlistUpdates += track.id to rec.status.wire
                        }
                        continue
                    }
                    if (!force && runCatching { hasFreshStream(track) }.getOrDefault(false)) {
                        val rec = TrackAvailabilityRecord(TrackAvailability.AVAILABLE, "", timestamp, monotonicSequence = nextSequence())
                        remoteImmediate[track.id] = rec
                        remotePersist += TrackAvailabilityEntry(track.id, rec.status.wire, "", timestamp)
                        playlistUpdates += track.id to rec.status.wire
                        continue
                    }
                    pending += track
                }
                if (localImmediate.isNotEmpty()) {
                    memory.update { it + localImmediate }
                    runCatching {
                        dao.putTrackAvailabilityBatch(localPersist)
                        for (entry in localPersist) {
                            dao.updatePlaylistAvailabilityForTrack(entry.trackId, entry.status)
                        }
                    }
                }
                if (resetGeneration.get() != gen) return@launch
                if (remoteImmediate.isNotEmpty()) {
                    memory.update { current ->
                        if (resetGeneration.get() != gen) current else current + remoteImmediate
                    }
                    if (resetGeneration.get() == gen) {
                        runCatching { dao.putTrackAvailabilityBatch(remotePersist) }
                    }
                }
                if (playlistUpdates.isNotEmpty() && resetGeneration.get() == gen) {
                    for ((trackId, wire) in playlistUpdates) {
                        if (trackId in localImmediate) continue
                        if (wire == TrackAvailability.AVAILABLE.wire || wire == TrackAvailability.UNAVAILABLE.wire) {
                            runCatching { dao.updatePlaylistAvailabilityForTrack(trackId, wire) }
                        }
                    }
                }
                val bounded = if (force) pending else pending.take(autoProbeLimit)
                if (bounded.isEmpty() || offline || resetGeneration.get() != gen) return@launch
                val pendingTimestamp = now()
                pendingCheckedAt = pendingTimestamp
                pendingIds = bounded.mapTo(HashSet(bounded.size)) { it.id }
                for (id in pendingIds) pendingTokens[id] = runToken
                memory.update { current ->
                    if (resetGeneration.get() != gen) return@update current
                    val next = current.toMutableMap()
                    for (track in bounded) {
                        next[track.id] = TrackAvailabilityRecord(TrackAvailability.PENDING, "", pendingTimestamp, monotonicSequence = nextSequence())
                    }
                    next
                }
                coroutineScope {
                    bounded.map { track ->
                        async {
                            probeSlots.withPermit {
                                currentCoroutineContext().ensureActive()
                                if (resetGeneration.get() != gen) return@withPermit
                                if (runCatching { isOffline() }.getOrDefault(false)) {
                                    clearPending(track.id, runToken, pendingCheckedAt)
                                    return@withPermit
                                }
                                val outcome = try {
                                    withTimeout(probeTimeoutMs) { probeRemoteStream(track) }
                                    TrackAvailability.AVAILABLE to ""
                                } catch (cancelled: CancellationException) {
                                    if (cancelled !is TimeoutCancellationException) {
                                        clearPending(track.id, runToken, pendingCheckedAt)
                                        throw cancelled
                                    }
                                    TrackAvailability.UNKNOWN to ""
                                } catch (error: Throwable) {
                                    currentCoroutineContext().ensureActive()
                                    val offlineNow = runCatching { isOffline() }.getOrDefault(false)
                                    if (offlineNow) {
                                        clearPending(track.id, runToken, pendingCheckedAt)
                                        return@withPermit
                                    }
                                    val classified = classifyAvailabilityFailure(error, offline = false)
                                    val reason = if (classified == TrackAvailability.UNAVAILABLE) {
                                        error.message?.trim()?.take(240).orEmpty()
                                    } else ""
                                    classified to reason
                                }
                                currentCoroutineContext().ensureActive()
                                if (resetGeneration.get() != gen) return@withPermit
                                if (runCatching { isOffline() }.getOrDefault(false)) {
                                    clearPending(track.id, runToken, pendingCheckedAt)
                                    return@withPermit
                                }
                                pendingTokens.remove(track.id, runToken)
                                val doneAt = now()
                                val (status, reason) = outcome
                                val doneSeq = nextSequence()
                                memory.update { current ->
                                    if (resetGeneration.get() != gen) current
                                    else current + (track.id to TrackAvailabilityRecord(status, reason, doneAt, monotonicSequence = doneSeq))
                                }
                                if ((status == TrackAvailability.AVAILABLE || status == TrackAvailability.UNAVAILABLE) &&
                                    resetGeneration.get() == gen
                                ) {
                                    pendingPersistQueue.add(TrackAvailabilityEntry(track.id, status.wire, reason, doneAt))
                                    flushProbePersistBatch(forceFlush = false)
                                }
                            }
                        }
                    }.awaitAll()
                }
                flushProbePersistBatch(forceFlush = true)
            } finally {
                if (pendingPersistQueue.isNotEmpty() && resetGeneration.get() == gen) {
                    withContext(NonCancellable) {
                        flushProbePersistBatch(forceFlush = true)
                    }
                }
                if (pendingIds.isNotEmpty()) {
                    val ownedIds = pendingIds.filterTo(HashSet()) { pendingTokens.remove(it, runToken) }
                    if (ownedIds.isNotEmpty()) {
                        memory.update { current ->
                            var next: MutableMap<String, TrackAvailabilityRecord>? = null
                            for (id in ownedIds) {
                                val rec = current[id]
                                if (rec != null && rec.status == TrackAvailability.PENDING && rec.checkedAt == pendingCheckedAt) {
                                    if (next == null) next = current.toMutableMap()
                                    next.remove(id)
                                }
                            }
                            next ?: current
                        }
                    }
                }
                scopedRef?.let { scopeJobs.remove(scopeKey, it) }
            }
        }
        val scoped = ScopedJob(job, localOnly = false)
        scopedRef = scoped
        scopeJobs.put(scopeKey, scoped)?.job?.cancel()
        job.start()
        return job
    }

    private fun clearPending(trackId: String, runToken: Any, expectedCheckedAt: Long) {
        if (!pendingTokens.remove(trackId, runToken)) return
        memory.update { current ->
            val existing = current[trackId]
            if (existing?.status == TrackAvailability.PENDING && existing.checkedAt == expectedCheckedAt) {
                current - trackId
            } else {
                current
            }
        }
    }

    fun recheckTrack(track: Track, playlistId: String? = null) {
        if (track.source == "local") {
            localTrackIds.add(track.id)
            onInvalidateLocalCache(track.id)
        }
        pendingTokens.remove(track.id)
        memory.update { it - track.id }
        scope.launch(Dispatchers.IO) {
            runCatching {
                dao.deleteTrackAvailability(track.id)
                dao.updatePlaylistAvailabilityForTrack(track.id, null)
            }
            probeTracks("track:${track.id}", listOf(track), playlistId = playlistId, force = true)
        }
    }

    fun cancelScope(scopeKey: String, job: Job? = null) {
        if (job != null) {
            val current = scopeJobs[scopeKey]
            if (current != null && current.job === job && scopeJobs.remove(scopeKey, current)) {
                current.job.cancel()
            }
        } else {
            scopeJobs.remove(scopeKey)?.job?.cancel()
        }
    }

    fun trimMemory() {
        val timestamp = now()
        memory.update { current ->
            if (current.isEmpty()) return@update current
            val fresh = current.filterValues { rec ->
                rec.isLocal || isAvailabilityRecordFresh(rec, timestamp)
            }
            if (fresh.size <= 2_000) fresh
            else {
                val locals = fresh.filterValues { it.isLocal }
                val remotes = fresh.entries
                    .filterNot { it.value.isLocal }
                    .sortedByDescending { it.value.checkedAt }
                    .take((2_000 - locals.size).coerceAtLeast(0))
                    .associate { it.key to it.value }
                locals + remotes
            }
        }
    }

    fun onNetworkOrAccountChanged() {
        resetGeneration.incrementAndGet()
        val toCancel = mutableListOf<Job>()
        for ((key, scoped) in scopeJobs.entries) {
            if (!scoped.localOnly && scopeJobs.remove(key, scoped)) {
                toCancel += scoped.job
            }
        }
        toCancel.forEach(Job::cancel)
        for (id in pendingTokens.keys.toList()) {
            if (!isKnownLocalId(id)) pendingTokens.remove(id)
        }
        memory.update { current ->
            current.filter { (id, rec) -> rec.isLocal || isKnownLocalId(id) }
        }
        scope.launch(Dispatchers.IO) {
            runCatching {
                dao.clearNonLocalTrackAvailability()
                dao.clearNonLocalPlaylistTrackAvailability()
            }
        }
    }
}
