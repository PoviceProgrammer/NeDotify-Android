package ru.nedotify.app.data

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

class LyricsClient(
    private val network: MusicNetwork,
    private val now: () -> Long = System::currentTimeMillis,
    private val endpoint: String = "https://lrclib.net/api/get",
    private val disk: LyricsDiskCache? = null,
    private val fallback: (suspend (Track, LyricsResult) -> LyricsResult)? = null,
    private val manual: ManualLyricsStore? = null,
) {
    private data class Entry(val track: Track, val result: LyricsResult, val expiresAt: Long)
    private data class FailureEntry(val error: Exception, val expiresAt: Long)
    private data class SearchSnapshot(val generation: Long, val validUntil: Long, val documents: List<LyricsSearchDocument>)

    private val lock = Mutex()
    private val searchLock = Mutex()
    private val inFlightLock = Mutex()
    private val cache = LinkedHashMap<String, Entry>(20, .75f, true)
    private val recentFailures = LinkedHashMap<String, FailureEntry>(20, .75f, true)
    private val inFlight = mutableMapOf<String, CompletableDeferred<LyricsResult>>()
    @Volatile private var searchGeneration = 0L
    private var searchSnapshot: SearchSnapshot? = null

    internal suspend fun searchDocuments(legacyTracks: suspend () -> List<Track> = { emptyList() }): List<LyricsSearchDocument> =
        withContext(Dispatchers.IO) {
            searchLock.withLock {
                val time = now()
                val generation = searchGeneration
                searchSnapshot?.takeIf { it.generation == generation && it.validUntil > time }
                    ?.let { return@withLock it.documents }
                val memory = lock.withLock { cache.values.toList().asReversed() }.mapNotNull { entry ->
                    if (entry.expiresAt <= time || entry.result.instrumental) return@mapNotNull null
                    val text = boundedLyricsSearchText(entry.result.plain) { entry.result.lines.asSequence().map(LrcLine::text) }
                    text.takeIf(String::isNotBlank)?.let { LyricsSearchDocument(entry.track, it, entry.expiresAt) }
                }
                val diskDocuments = disk?.searchDocuments(time, legacyTracks).orEmpty()
                val documents = (memory + diskDocuments).distinctBy { it.track.id }.take(100)
                val validUntil = minOf(time + 60_000, documents.minOfOrNull(LyricsSearchDocument::expiresAt) ?: Long.MAX_VALUE)
                searchSnapshot = SearchSnapshot(generation, validUntil, documents)
                documents
            }
        }

    internal suspend fun selectManual(track: Track, result: LyricsResult): LyricsResult = withContext(Dispatchers.IO) {
        val stored = result.copy(manual = true)
        lock.withLock {
            manual?.write(track.id, stored)
            val key = lyricsCacheKey(track)
            cache[key] = Entry(track, stored, now() + MANUAL_MEMORY_TTL_MS)
            recentFailures.remove(key)
            if (!stored.instrumental && stored.hasContent()) searchGeneration++
            while (cache.size > 20) cache.remove(cache.keys.first())
        }
        stored
    }

    internal suspend fun clearManual(track: Track) = withContext(Dispatchers.IO) {
        lock.withLock {
            manual?.clear(track.id)
            val key = lyricsCacheKey(track)
            cache.remove(key)
            recentFailures.remove(key)
            searchGeneration++
        }
    }

    suspend fun cached(track: Track): LyricsResult? = withContext(Dispatchers.IO) {
        lock.withLock {
            val time = now()
            val key = lyricsCacheKey(track)
            // Manual selection always takes precedence over automatic cache and never expires.
            manual?.read(track.id)?.let { manualResult ->
                cache[key] = Entry(track, manualResult, time + MANUAL_MEMORY_TTL_MS)
                while (cache.size > 20) cache.remove(cache.keys.first())
                return@withLock manualResult
            }
            cache[key]?.takeIf { it.expiresAt > time }?.result?.let { return@withLock it }
            cache.remove(key)
            disk?.read(key, time)?.let { (result, expiry) ->
                cache[key] = Entry(track, result, expiry)
                while (cache.size > 20) cache.remove(cache.keys.first())
                if (!result.instrumental && result.hasContent()) searchGeneration++
                result
            }
        }
    }

    suspend fun lyrics(track: Track, forceRefresh: Boolean = false): LyricsResult = withContext(Dispatchers.IO) {
        val key = lyricsCacheKey(track)
        val previous = cached(track)
        // Automatic lookup / prefetch must never overwrite a manually chosen lyrics override.
        if (previous?.manual == true) return@withContext previous
        if (!forceRefresh && previous != null) return@withContext previous

        if (!forceRefresh) {
            val recentError = lock.withLock {
                val time = now()
                recentFailures[key]?.takeIf { it.expiresAt > time }?.error.also {
                    if (it == null) recentFailures.remove(key)
                }
            }
            if (recentError != null) throw recentError
        } else {
            lock.withLock { recentFailures.remove(key) }
        }

        // Single-flight deduplication: prefetch and UI open share the exact same in-flight lookup.
        val flightKey = if (forceRefresh) "$key\u0000force" else key
        var owner = false
        val deferred = inFlightLock.withLock {
            inFlight[flightKey] ?: CompletableDeferred<LyricsResult>().also {
                inFlight[flightKey] = it
                owner = true
            }
        }
        if (!owner) return@withContext deferred.await()

        try {
            val resolved = fetchAndCache(track, key, previous)
            deferred.complete(resolved)
            resolved
        } catch (cancelled: CancellationException) {
            deferred.cancel(cancelled)
            throw cancelled
        } catch (error: Exception) {
            if (!forceRefresh) {
                lock.withLock {
                    recentFailures[key] = FailureEntry(error, now() + ERROR_COOLDOWN_MS)
                    while (recentFailures.size > 20) recentFailures.remove(recentFailures.keys.first())
                }
            }
            deferred.completeExceptionally(error)
            throw error
        } finally {
            inFlightLock.withLock {
                if (inFlight[flightKey] === deferred) inFlight.remove(flightKey)
            }
        }
    }

    private suspend fun fetchAndCache(track: Track, key: String, previous: LyricsResult?): LyricsResult {
        val lookup = LyricsIdentity.queryTrack(track)
        val url = endpoint.toHttpUrl().newBuilder().addQueryParameter("track_name", lookup.title)
            .addQueryParameter("artist_name", lookup.artist)
        if (lookup.album.isNotBlank()) url.addQueryParameter("album_name", lookup.album)
        if (lookup.durationMs > 0) url.addQueryParameter("duration", (lookup.durationMs / 1000).toString())
        var primaryError: Exception? = null
        var initial = LyricsResult()
        try {
            val raw = if (fallback == null) network.get(url.build().toString())
            else withTimeout(3_500) { network.get(url.build().toString()) }
            val result = sourceObject(raw)
            // Malformed synced text must not discard a separately valid plain lyric.
            val plain = result.optText("plainLyrics").takeIf { it.length <= 256_000 }.orEmpty()
            val synced = result.optText("syncedLyrics").takeIf { it.length <= 256_000 }.orEmpty()
            if (result.optText("syncedLyrics").length > 256_000 || result.optText("plainLyrics").length > 256_000) {
                primaryError = SourceFailure("Источник вернул слишком большой текст")
            }
            val decoded = if (result.has("trackName") || result.has("artistName")) LyricsIdentity.accept(
                lookup,
                result.optText("trackName"),
                result.optText("artistName"),
                (result.optDouble("duration", 0.0) * 1000).toLong(),
                synced,
                plain,
                result.opt("instrumental") == true,
            ) ?: LyricsResult()
            else LyricsResult(plain, runCatching { parseLrc(synced) }.getOrDefault(emptyList()), result.opt("instrumental") == true)
            initial = if (decoded.hasContent()) decoded.copy(source = "LRCLIB") else decoded
        } catch (error: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            primaryError = error
        } catch (error: CancellationException) {
            throw error
        } catch (error: SourceFailure) {
            if (error.httpCode != 404) primaryError = error
        } catch (error: Exception) {
            primaryError = error
        }
        val content = try {
            if (fallback != null && initial.lines.isEmpty() && !initial.instrumental) fallback.invoke(lookup, initial) else initial
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (initial.hasContent()) initial else throw error
        }
        if (!content.hasContent() && primaryError != null) throw primaryError
        // A refresh is an upgrade attempt. A miss must never replace an offline hit.
        if (!content.hasContent() && previous?.hasContent() == true) return previous
        return lock.withLock {
            // Re-check manual store before caching: user may have selected manual lyrics while auto lookup was in flight.
            manual?.read(track.id)?.let { manualOverride ->
                cache[key] = Entry(track, manualOverride, now() + MANUAL_MEMORY_TTL_MS)
                return@withLock manualOverride
            }
            val expires = now() + if (content.hasContent()) 86_400_000 else 600_000
            cache[key] = Entry(track, content, expires)
            recentFailures.remove(key)
            disk?.write(key, content, expires, track)
            if ((!content.instrumental && content.hasContent()) || previous?.hasContent() == true) searchGeneration++
            while (cache.size > 20) cache.remove(cache.keys.first())
            content
        }
    }

    private companion object {
        const val MANUAL_MEMORY_TTL_MS = 86_400_000L
        const val ERROR_COOLDOWN_MS = 90_000L
    }
}

internal fun LyricsResult.hasContent(): Boolean = instrumental || lines.isNotEmpty() || plain.isNotBlank()

internal fun lyricsCacheKey(track: Track): String = listOf(
    "lyrics-v2", track.id, track.title, track.artist, track.album, (track.durationMs / 1000).toString(),
).joinToString("\u0000")
