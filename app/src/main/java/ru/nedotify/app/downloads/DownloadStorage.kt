package ru.nedotify.app.downloads

import android.content.Context
import android.os.StatFs
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.common.util.Util
import androidx.media3.database.DatabaseProvider
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.ProgressiveDownloader
import androidx.media3.exoplayer.hls.offline.HlsDownloader
import androidx.media3.exoplayer.hls.playlist.*
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.inspector.MetadataRetriever
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import ru.nedotify.app.data.*
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * What one attempt of a download has observed.
 *
 * The record belongs to the **attempt**, not to the process: a key of an
 * earlier attempt of the same track must not keep the bytes of an earlier
 * package alive, and it must not be counted for the package that is being
 * judged. `DownloadStorage.observedKeys()` returns a **new** record for every
 * call.
 */
class ObservedKeys {
    /** The cache keys the attempt used. */
    val keys: MutableSet<String> = ConcurrentHashMap.newKeySet()
}

internal enum class HlsResourceRole {
    MEDIA_SEGMENT,
    INITIALIZATION,
    ENCRYPTION_KEY,
}

internal data class HlsResource(
    val url: String,
    val offset: Long = 0,
    val length: Long = C.LENGTH_UNSET.toLong(),
    val role: HlsResourceRole = HlsResourceRole.MEDIA_SEGMENT,
)

internal data class HlsPackage(
    val url: String,
    val manifest: ByteArray,
    val revision: String,
    val resources: List<HlsResource>,
    val durationUs: Long,
    val shortestSegmentUs: Long,
    val variant: String? = null,
    val medianSegmentUs: Long = shortestSegmentUs,
    val segmentCount: Int = resources.count { it.role == HlsResourceRole.MEDIA_SEGMENT },
) {
    val segments get() = resources.map(HlsResource::url).distinct()
}

internal fun canonicalPackageKeys(trackId: String, url: String, hlsManifest: HlsPackage?): Set<String> =
    if (hlsManifest != null) {
        linkedSetOf(downloadCacheKey(trackId, url)).apply {
            hlsManifest.resources.forEach { add(downloadCacheKey(trackId, it.url)) }
        }
    } else {
        setOf(downloadCacheKey(trackId, url))
    }

internal fun hlsMedianSegmentUs(segmentDurationsUs: List<Long>): Long {
    if (segmentDurationsUs.isEmpty()) return 0L
    val body = if (segmentDurationsUs.size > 1) segmentDurationsUs.dropLast(1) else segmentDurationsUs
    val sorted = body.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2L
}

internal fun hlsToleranceUs(
    medianSegmentUs: Long,
    segmentCount: Int = 0,
    durationUs: Long = 0L,
): Long {
    val base = (medianSegmentUs / 3L).coerceIn(400_000L, 1_000_000L)
    if (segmentCount <= 0 && durationUs <= 0L) return base
    // Nominal #EXTINF rounding accumulates across segments on long HLS tracks.
    val driftUs = maxOf(
        segmentCount.coerceAtLeast(0).toLong() * 40_000L,
        durationUs.coerceAtLeast(0L) / 100L,
    )
    val maxCapUs = if (durationUs > 0L) minOf(15_000_000L, maxOf(base, durationUs / 20L)) else 15_000_000L
    return (base + driftUs).coerceAtMost(maxCapUs)
}

internal enum class ProgressiveDurationReliability {
    /** Container or MP3 Xing/Info/VBRI header declares an exact duration. */
    EXACT_CONTAINER,

    /** MP3 without Xing/Info/VBRI where Media3 Mp3Extractor uses ConstantBitrateSeeker. */
    CBR_ESTIMATE_ONLY,
}

internal data class ProgressiveVerificationInput(
    val expectedMs: Long,
    val containerDurationMs: Long,
    val decodedUs: Long,
    val reliability: ProgressiveDurationReliability,
    val cachedBytes: Long,
    val contentLength: Long,
    val resourceComplete: Boolean,
    val maxBytesRead: Long? = null,
)

internal fun id3v2AudioStartOffset(header10: ByteArray): Long {
    if (header10.size < 10) return 0L
    if (header10[0] != 'I'.code.toByte() || header10[1] != 'D'.code.toByte() || header10[2] != '3'.code.toByte()) {
        return 0L
    }
    val b6 = header10[6].toInt() and 0xFF
    val b7 = header10[7].toInt() and 0xFF
    val b8 = header10[8].toInt() and 0xFF
    val b9 = header10[9].toInt() and 0xFF
    if ((b6 or b7 or b8 or b9) and 0x80 != 0) return 0L
    val tagSize = (b6 shl 21) or (b7 shl 14) or (b8 shl 7) or b9
    val hasFooter = (header10[5].toInt() and 0x10) != 0
    return 10L + tagSize.toLong() + if (hasFooter) 10L else 0L
}

internal fun hasMp3ExactSeekHeader(frameWindow: ByteArray): Boolean {
    fun matchesTag(offset: Int, a: Char, b: Char, c: Char, d: Char): Boolean =
        offset >= 0 && offset + 4 <= frameWindow.size &&
            frameWindow[offset] == a.code.toByte() &&
            frameWindow[offset + 1] == b.code.toByte() &&
            frameWindow[offset + 2] == c.code.toByte() &&
            frameWindow[offset + 3] == d.code.toByte()

    fun hasXingWithFrames(offset: Int): Boolean {
        if (offset + 8 > frameWindow.size) return false
        if (!matchesTag(offset, 'X', 'i', 'n', 'g') && !matchesTag(offset, 'I', 'n', 'f', 'o')) return false
        val flags = ((frameWindow[offset + 4].toInt() and 0xFF) shl 24) or
            ((frameWindow[offset + 5].toInt() and 0xFF) shl 16) or
            ((frameWindow[offset + 6].toInt() and 0xFF) shl 8) or
            (frameWindow[offset + 7].toInt() and 0xFF)
        return (flags and 0x01) != 0
    }

    var i = 0
    while (i <= frameWindow.size - 4) {
        val b0 = frameWindow[i].toInt() and 0xFF
        val b1 = frameWindow[i + 1].toInt() and 0xFF
        if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) {
            val versionBits = (b1 ushr 3) and 0x03
            val layerBits = (b1 ushr 1) and 0x03
            val b2 = frameWindow[i + 2].toInt() and 0xFF
            val bitrateIndex = (b2 ushr 4) and 0x0F
            val sampleRateIndex = (b2 ushr 2) and 0x03
            if (versionBits != 1 && layerBits != 0 && bitrateIndex != 0x0F && sampleRateIndex != 0x03) {
                val channelMode = (frameWindow[i + 3].toInt() ushr 6) and 0x03
                val sideInfoBytes = when {
                    versionBits == 3 && channelMode != 3 -> 32
                    versionBits == 3 -> 17
                    channelMode != 3 -> 17
                    else -> 9
                }
                val xingOffset = i + 4 + sideInfoBytes
                if (hasXingWithFrames(xingOffset)) return true
                val hasCrc = (b1 and 0x01) == 0
                if (hasCrc && hasXingWithFrames(xingOffset + 2)) return true
                val vbriOffset = i + 4 + 32
                if (vbriOffset + 18 <= frameWindow.size && matchesTag(vbriOffset, 'V', 'B', 'R', 'I')) {
                    return true
                }
                return false
            }
        }
        i++
    }
    return false
}

internal fun validateProgressiveDecodedAudio(input: ProgressiveVerificationInput) {
    if (input.cachedBytes <= 0L) {
        throw SourceFailure("Источник вернул пустой файл")
    }
    if (input.contentLength > 0L && (input.cachedBytes != input.contentLength || !input.resourceComplete)) {
        throw SourceFailure("Файл загружен не полностью")
    }
    if (input.decodedUs <= 0L) {
        throw SourceFailure("В скачанной записи отсутствует часть аудио")
    }
    audioDurationDefect(input.expectedMs, input.decodedUs / 1_000L)?.let {
        throw DeterministicAudioDefect(it)
    }
    if (input.reliability == ProgressiveDurationReliability.EXACT_CONTAINER && input.containerDurationMs > 0L) {
        val containerUs = input.containerDurationMs * 1_000L
        if (input.decodedUs < containerUs - 750_000L) {
            throw SourceFailure("В скачанной записи отсутствует часть аудио")
        }
    } else if (input.maxBytesRead != null && input.cachedBytes > 0L) {
        // Without a reliable container duration (e.g. VBR MP3 without Xing/Info/VBRI and expectedMs == 0),
        // guard against premature extractor/decoder EOF stopping well short of the cached audio payload.
        val trailingAllowance = minOf(65_536L, maxOf(4_096L, input.cachedBytes / 10L))
        val minRequiredRead = (input.cachedBytes - trailingAllowance).coerceAtLeast(1L)
        if (input.maxBytesRead < minRequiredRead) {
            throw SourceFailure("В скачанной записи отсутствует часть аудио")
        }
    }
}

private const val HLS_REVISION = "nedotify.offline.hlsRevision"
private const val HLS_MANIFEST_CONTENT = "nedotify.offline.hlsManifestContent"
private const val HLS_MANIFEST_MIME = "application/x-mpegURL"
private const val MAX_HLS_MANIFEST_BYTES = 2 * 1024 * 1024
private val hlsUriAttribute = Regex("""(?:^|[:,])\s*URI="([^"]+)"""")
private val hlsKeyMethodAttribute = Regex("""(?:^|,)\s*METHOD=([^,\s]+)""", RegexOption.IGNORE_CASE)

/**
 * Resolves the SimpleCache key for an existing offline resource, transparently falling back to
 * legacy YouTube keys that retained the session `id=o-...` query parameter prior to Wave 3 (`[D-10]`).
 */
@UnstableApi
internal fun resolveExistingCacheKey(cache: Cache, prefix: String, url: String): String {
    val primary = downloadCacheKeyWithPrefix(prefix, url)
    if (cache.getCachedSpans(primary).isNotEmpty()) return primary
    val legacyGoogleVideo = prefix + mediaIdentity(url, stripGoogleVideoSessionId = false)
    if (legacyGoogleVideo != primary && cache.getCachedSpans(legacyGoogleVideo).isNotEmpty()) return legacyGoogleVideo
    val legacyUnnormalised = prefix + mediaIdentity(url, normaliseSignedPath = false)
    if (legacyUnnormalised != primary && legacyUnnormalised != legacyGoogleVideo &&
        cache.getCachedSpans(legacyUnnormalised).isNotEmpty()
    ) {
        return legacyUnnormalised
    }
    return primary
}

internal fun validateHlsEncryptionMethods(manifestText: String) {
    for (rawLine in manifestText.lineSequence()) {
        val line = rawLine.trim()
        if (!line.startsWith("#EXT-X-KEY:", ignoreCase = true) &&
            !line.startsWith("#EXT-X-SESSION-KEY:", ignoreCase = true)
        ) continue
        val attributes = line.substringAfter(':')
        val method = hlsKeyMethodAttribute.find(attributes)
            ?.groupValues?.get(1)
            ?.trim()
            ?.trim('"')
            ?.uppercase(Locale.ROOT)
        if (method == null || method !in setOf("NONE", "AES-128")) {
            throw DeterministicAudioDefect(streamVerdictMessage(StreamVerdict.DrmProtected))
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun canonicalHlsManifest(base: String, manifest: String): String {
    fun identity(uri: String) = mediaIdentity(UriUtil.resolveToUri(base, uri).toString())
    return manifest.lineSequence().joinToString("\n") { raw ->
        val line = raw.trim()
        when {
            line.isEmpty() -> line
            !line.startsWith('#') -> identity(line)
            else -> hlsUriAttribute.replace(line) { attribute ->
                val uri = attribute.groupValues[1]
                attribute.value.dropLast(uri.length + 1) + identity(uri) + "\""
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun clearOfflineRestartMetadata(cache: Cache, key: String) {
    cache.applyContentMetadataMutations(
        key,
        ContentMetadataMutations()
            .remove(OFFLINE_RESTART_REQUIRED)
            .remove(OFFLINE_VALIDATOR),
    )
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun prepareProgressiveCache(cache: Cache, key: String) {
    val metadata = cache.getContentMetadata(key)
    val cached = cache.getCachedBytes(key, 0, C.LENGTH_UNSET.toLong())
    if (metadata.contains(OFFLINE_RESTART_REQUIRED) ||
        (cached > 0 && (!cache.isCached(key, 0, cached) ||
            (!metadata.contains(OFFLINE_VALIDATOR) && cached != ContentMetadata.getContentLength(metadata))))
    ) {
        cache.removeResource(key)
        clearOfflineRestartMetadata(cache, key)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun saveCleanStartValidator(cache: Cache, key: String, validator: String?) {
    val changes = ContentMetadataMutations().remove(OFFLINE_RESTART_REQUIRED)
    if (validator == null) changes.remove(OFFLINE_VALIDATOR) else changes.set(OFFLINE_VALIDATOR, validator)
    cache.applyContentMetadataMutations(key, changes)
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun validateHlsMediaPlaylist(
    playlist: HlsPlaylist,
    originSource: String? = null,
    resolveUrl: (String, String) -> String = { base, ref -> UriUtil.resolveToUri(base, ref).toString() },
    manifestText: String? = null,
): List<HlsResource> {
    val media = playlist as? HlsMediaPlaylist
    if (media == null || !media.hasEndTag) throw DeterministicAudioDefect(streamVerdictMessage(StreamVerdict.Live))
    if (media.segments.isEmpty()) throw DeterministicAudioDefect(streamVerdictMessage(StreamVerdict.Empty))
    if (media.protectionSchemes != null || media.segments.any { it.drmInitData != null })
        throw DeterministicAudioDefect(streamVerdictMessage(StreamVerdict.DrmProtected))
    if (manifestText != null) validateHlsEncryptionMethods(manifestText)
    if (media.segments.any { it.hasGapTag }) throw DeterministicAudioDefect("В HLS-плейлисте отсутствуют аудиофрагменты")

    return buildList {
        fun addResource(segment: HlsMediaPlaylist.SegmentBase, role: HlsResourceRole) {
            val url = resolveUrl(media.baseUri, segment.url)
            if (originSource != null && !MediaUrlPolicy.accepts(originSource, url)) {
                throw DeterministicAudioDefect("Источник вернул неподдерживаемый адрес аудио")
            }
            add(HlsResource(url, segment.byteRangeOffset, segment.byteRangeLength, role))
            segment.fullSegmentEncryptionKeyUri?.let { key ->
                val keyUrl = resolveUrl(media.baseUri, key)
                if (originSource != null && !MediaUrlPolicy.accepts(originSource, keyUrl)) {
                    throw DeterministicAudioDefect("Источник вернул неподдерживаемый адрес аудио")
                }
                add(HlsResource(keyUrl, length = 16L, role = HlsResourceRole.ENCRYPTION_KEY))
            }
        }
        for (segment in media.segments) {
            segment.initializationSegment?.let { addResource(it, HlsResourceRole.INITIALIZATION) }
            addResource(segment, HlsResourceRole.MEDIA_SEGMENT)
        }
    }.distinct()
}

private fun hlsRangeBounds(resource: HlsResource): Pair<Long, Long>? {
    val start = resource.offset.coerceAtLeast(0L)
    val end = when {
        resource.length == C.LENGTH_UNSET.toLong() -> Long.MAX_VALUE
        resource.length <= 0L -> return null
        start <= Long.MAX_VALUE - resource.length -> start + resource.length
        else -> Long.MAX_VALUE
    }
    return start to end
}

private fun mergeIntervals(ranges: List<Pair<Long, Long>>): List<Pair<Long, Long>> {
    if (ranges.isEmpty()) return emptyList()
    val sorted = ranges.sortedWith(compareBy({ it.first }, { it.second }))
    val merged = mutableListOf(sorted[0])
    for (index in 1 until sorted.size) {
        val (nextStart, nextEnd) = sorted[index]
        val (curStart, curEnd) = merged.last()
        if (nextStart <= curEnd) {
            if (nextEnd > curEnd) merged[merged.lastIndex] = curStart to nextEnd
        } else {
            merged += nextStart to nextEnd
        }
    }
    return merged
}

private fun subtractIntervals(
    media: List<Pair<Long, Long>>,
    excluded: List<Pair<Long, Long>>,
): List<Pair<Long, Long>> {
    if (excluded.isEmpty()) return media
    val result = mutableListOf<Pair<Long, Long>>()
    for (range in media) {
        var current = listOf(range)
        for ((exStart, exEnd) in excluded) {
            val next = mutableListOf<Pair<Long, Long>>()
            for ((s, e) in current) {
                if (exEnd <= s || exStart >= e) {
                    next += s to e
                } else {
                    if (exStart > s) next += s to exStart
                    if (exEnd < e) next += exEnd to e
                }
            }
            current = next
            if (current.isEmpty()) break
        }
        result += current
    }
    return result
}

internal fun sumHlsMediaBytes(
    resources: List<HlsResource>,
    keyForUrl: (String) -> String,
    cachedRangeBytes: (key: String, offset: Long, length: Long) -> Long,
): Long {
    val mediaByKey = linkedMapOf<String, MutableList<Pair<Long, Long>>>()
    val serviceByKey = linkedMapOf<String, MutableList<Pair<Long, Long>>>()
    for (resource in resources) {
        val bounds = hlsRangeBounds(resource) ?: continue
        val key = keyForUrl(resource.url)
        if (resource.role == HlsResourceRole.MEDIA_SEGMENT) {
            mediaByKey.getOrPut(key) { mutableListOf() }.add(bounds)
        } else {
            serviceByKey.getOrPut(key) { mutableListOf() }.add(bounds)
        }
    }
    var total = 0L
    for ((key, rawMedia) in mediaByKey) {
        val mergedMedia = mergeIntervals(rawMedia)
        val mergedService = mergeIntervals(serviceByKey[key].orEmpty())
        val effective = subtractIntervals(mergedMedia, mergedService)
        for ((start, end) in effective) {
            val length = if (end == Long.MAX_VALUE) C.LENGTH_UNSET.toLong() else end - start
            total += cachedRangeBytes(key, start, length).coerceAtLeast(0L)
        }
    }
    return total
}

internal fun checkHlsUrlAllowed(url: String, originSource: String?) {
    val allowed = if (originSource != null) MediaUrlPolicy.accepts(originSource, url)
        else MediaUrlPolicy.acceptsAnySource(url)
    if (!allowed) throw DeterministicAudioDefect("Источник вернул неподдерживаемый адрес аудио")
}

@UnstableApi
class DownloadStorage(private val context:Context,private val network:MusicNetwork,database:DatabaseProvider) {
    // Permanent app files, no LRU and no overlap with the disposable streaming cache.
    // The packages are the user's music: an evictor would delete them.
    val cache=SimpleCache(File(context.filesDir,"offline-media"),NoOpCacheEvictor(),database)
    /**
     * The data source of a package.
     *
     * The key factory is **pure**: it computes the key of a resource and
     * nothing else. It is called for every segment of an HLS stream, on the
     * loader thread, and a cache read there is a disk read in the middle of
     * a download.
     */
    private fun mediaClient(networkGuard: (() -> Unit)?): OkHttpClient {
        if (networkGuard == null) return network.mediaHttp
        return network.mediaHttp.newBuilder().apply {
            interceptors().add(0) { chain ->
                networkGuard()
                chain.proceed(chain.request())
            }
        }.build()
    }

    fun factory(
        id: String,
        online: Boolean,
        observed: ObservedKeys? = null,
        networkGuard: (() -> Unit)? = null,
    ): CacheDataSource.Factory =
        if (online) cacheFactory(id, observed, OkHttpDataSource.Factory(mediaClient(networkGuard)))
        else cacheFactory(id, observed, null)
            .setUpstreamDataSourceFactory {
                object : BaseDataSource(false) {
                    override fun open(dataSpec: DataSpec): Long =
                        throw DataSourceException(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                        throw DataSourceException(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
                    override fun getUri() = null
                    override fun close() = Unit
                }
            }
            .setCacheWriteDataSinkFactory(null)

    private fun cacheFactory(id: String, observed: ObservedKeys?, upstream: DataSource.Factory?): CacheDataSource.Factory {
        val prefix = downloadPrefix(id)
        val offlineRead = upstream == null
        return CacheDataSource.Factory()
            .setCache(cache).setCacheKeyFactory { spec ->
                val url = spec.uri.toString()
                val key = if (offlineRead) resolveExistingCacheKey(cache, prefix, url)
                else downloadCacheKeyWithPrefix(prefix, url)
                key.also { observed?.keys?.add(it) }
            }
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(if (upstream != null) CacheDataSource.FLAG_BLOCK_ON_CACHE else 0)
    }
    internal fun resolveOfflineKey(id: String, url: String): String =
        resolveExistingCacheKey(cache, downloadPrefix(id), url)
    /** The bytes of one resource of the package. */
    fun cachedBytes(key:String):Long=cache.getCachedBytes(key,0,C.LENGTH_UNSET.toLong())
    fun resourceComplete(key: String, offset: Long = 0, length: Long = C.LENGTH_UNSET.toLong()): Boolean {
        val required = if (length != C.LENGTH_UNSET.toLong()) length
            else ContentMetadata.getContentLength(cache.getContentMetadata(key)) - offset
        return required > 0 && cache.isCached(key, offset, required)
    }
    /**
     * The free space of the volume the packages are stored on.
     *
     * `null` when the volume cannot be read: the probe then **fails closed**
     * — a download that fills the disk takes the whole app down with it, and
     * a probe that pretends there is room is exactly the wrong default.
     */
    fun freeBytes():Long?=runCatching { StatFs(context.filesDir.absolutePath).availableBytes }.getOrNull()
    internal suspend fun verifyVod(
        url: String,
        quality: String = "high",
        rejectedVariants: Set<String> = emptySet(),
        originSource: String? = null,
        networkGuard: (() -> Unit)? = null,
    ): HlsPackage = withContext(Dispatchers.IO) {
        withinBudget(45_000, "Источник не вернул конечный HLS-плейлист вовремя") {
            val root = fetchHls(url, HlsPlaylistParser(), originSource, networkGuard)
            val master = root.playlist as? HlsMultivariantPlaylist
            if (master == null) return@withinBudget hlsPackage(url, root, originSource = originSource)

            val audio = master.audios.sortedByDescending { it.format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0 }
                .mapNotNull { it.url?.toString() }
            val variants = master.variants
                .filter { it.format.codecs == null || Util.getCodecsOfType(it.format.codecs, C.TRACK_TYPE_AUDIO) != null }
                .let { entries ->
                    when (quality) {
                        "high" -> entries.sortedByDescending { it.format.bitrate }
                        "standard" -> entries.sortedBy {
                            kotlin.math.abs((it.format.bitrate.takeIf { b -> b > 0 } ?: 128_000) - 128_000)
                        }
                        else -> entries.sortedBy { if (it.format.bitrate > 0) it.format.bitrate else Int.MAX_VALUE }
                    }
                }.map { it.url.toString() }
            val choices = (audio + variants).distinct()
            if (choices.isEmpty()) throw DeterministicAudioDefect("В записи нет аудиопотоков")
            if (choices.size > 16) throw SourceFailure("Слишком много вариантов HLS для загрузки")

            var failure: IOException? = null
            for (choice in choices) {
                val variant = mediaIdentity(choice)
                if (variant in rejectedVariants) continue
                try {
                    val media = fetchHls(choice, HlsPlaylistParser(master, null), originSource, networkGuard)
                    return@withinBudget hlsPackage(url, media, master.variableDefinitions, originSource).copy(variant = variant)
                } catch (error: IOException) {
                    if (isMeteredDeferredError(error) || mediaOriginRequestsDelay(error)) throw error
                    if (failure == null || downloadRetry(error, 0, mediaResponseStatus(error)) &&
                        !downloadRetry(failure, 0, mediaResponseStatus(failure))) failure = error
                }
            }
            throw (failure ?: SourceFailure("Все варианты HLS недоступны"))
        }
    }

    private data class HlsManifest(val url: String, val text: String, val playlist: HlsPlaylist)

    private suspend fun fetchHls(
        url: String,
        parser: HlsPlaylistParser,
        originSource: String? = null,
        networkGuard: (() -> Unit)? = null,
    ): HlsManifest {
        checkHlsUrlAllowed(url, originSource)
        networkGuard?.invoke()
        val (finalUrl, text) = ProviderHttp(mediaClient(networkGuard))
            .textResponse(okhttp3.Request.Builder().url(url).build(), MAX_HLS_MANIFEST_BYTES)
        return try {
            val playlist = parser.parse(finalUrl.toString().toUri(), text.byteInputStream())
            HlsManifest(finalUrl.toString(), text, playlist)
        } catch (error: androidx.media3.common.ParserException) {
            throw SourceFailure("Источник вернул повреждённый HLS-плейлист").also { it.initCause(error) }
        } catch (error: IllegalArgumentException) {
            throw SourceFailure("Источник вернул повреждённый HLS-плейлист").also { it.initCause(error) }
        }
    }

    private fun hlsPackage(
        rootUrl: String,
        manifest: HlsManifest,
        imported: Map<String, String> = emptyMap(),
        originSource: String? = null,
    ): HlsPackage {
        val resources = validateHlsMediaPlaylist(manifest.playlist, originSource, manifestText = manifest.text)
        val media = manifest.playlist as HlsMediaPlaylist
        // Standalone playback has no master scope for EXT-X-DEFINE IMPORT.
        val definitions = Regex("""(?m)^#EXT-X-DEFINE:IMPORT="([^"]+)"[^\r\n]*""")
        val resolvedText = definitions.replace(manifest.text) { match ->
            val name = match.groupValues[1]
            val value = imported[name] ?: throw SourceFailure("Не удалось разрешить переменную HLS")
            "#EXT-X-DEFINE:NAME=\"$name\",VALUE=\"$value\""
        }
        val bytes = resolvedText.toByteArray()
        val revision = sha256(
            (mediaIdentity(rootUrl) + "\n" + mediaIdentity(manifest.url) + "\n" +
                canonicalHlsManifest(manifest.url, resolvedText)).toByteArray()
        )
        val durations = media.segments.map { it.durationUs }
        return HlsPackage(
            url = manifest.url,
            manifest = bytes,
            revision = revision,
            resources = resources,
            durationUs = media.durationUs,
            shortestSegmentUs = durations.min(),
            medianSegmentUs = hlsMedianSegmentUs(durations),
            segmentCount = media.segments.size,
        )
    }

    internal fun prepareHls(id: String, pack: HlsPackage) {
        val key = downloadCacheKey(id, pack.url)
        val metadata = cache.getContentMetadata(key)
        val savedRevision = metadata.get(HLS_REVISION, null as String?)
        val savedContent = metadata.get(HLS_MANIFEST_CONTENT, null as String?)
        val complete = resourceComplete(key)
        val sameRevision = savedRevision == pack.revision ||
            (savedRevision != null && savedContent == null && complete && matchesLegacyManifest(id, pack, metadata))
        val content = sha256(pack.manifest)
        if (sameRevision && savedContent == content && complete) return
        if (sameRevision) cache.removeResource(key) else remove(id)
        val cached = cacheFactory(id, null, DataSource.Factory { ByteArrayDataSource(pack.manifest) })
        CacheWriter(cached.createDataSource(), DataSpec(pack.url.toUri()), null, null).cache()
        cache.applyContentMetadataMutations(key, ContentMetadataMutations().set(HLS_REVISION, pack.revision)
            .set(HLS_MANIFEST_CONTENT, content))
    }

    private fun matchesLegacyManifest(id: String, pack: HlsPackage, metadata: ContentMetadata): Boolean {
        val length = ContentMetadata.getContentLength(metadata)
        if (length !in 1..MAX_HLS_MANIFEST_BYTES.toLong()) return false
        return try {
            val spec = DataSpec.Builder().setUri(pack.url.toUri()).setLength(length).build()
            val text = DataSourceInputStream(factory(id, false).createDataSource(), spec).use {
                val bytes = ByteArray(length.toInt())
                DataInputStream(it).readFully(bytes)
                bytes.decodeToString()
            }
            canonicalHlsManifest(pack.url, text) == canonicalHlsManifest(pack.url, pack.manifest.decodeToString())
        } catch (_: IOException) {
            false
        }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    internal fun completeHls(id: String, pack: HlsPackage): Boolean {
        val manifest = downloadCacheKey(id, pack.url)
        return cache.getContentMetadata(manifest).get(HLS_REVISION, null as String?) == pack.revision &&
            resourceComplete(manifest) && pack.resources.all { resource ->
                resourceComplete(downloadCacheKey(id, resource.url), resource.offset, resource.length)
            }
    }

    internal fun mediaBytes(id: String, pack: HlsPackage): Long =
        sumHlsMediaBytes(
            resources = pack.resources,
            keyForUrl = { downloadCacheKey(id, it) },
            cachedRangeBytes = { key, offset, length -> cache.getCachedBytes(key, offset, length) },
        )

    internal fun removeHlsPackageResources(id: String, pack: HlsPackage) {
        val prefix = downloadPrefix(id)
        val keys = linkedSetOf(
            downloadCacheKeyWithPrefix(prefix, pack.url),
            prefix + mediaIdentity(pack.url, normaliseSignedPath = false),
        )
        pack.resources.forEach {
            keys += downloadCacheKeyWithPrefix(prefix, it.url)
            keys += prefix + mediaIdentity(it.url, normaliseSignedPath = false)
        }
        keys.forEach(cache::removeResource)
    }

    fun downloader(
        id: String,
        url: String,
        mime: String,
        observed: ObservedKeys,
        networkGuard: (() -> Unit)? = null,
    ): Downloader {
        val item = MediaItem.Builder().setUri(url).setMimeType(mime.ifBlank { null }).build()
        if (mime.equals("application/x-mpegURL", true)) {
            return HlsDownloader.Factory(factory(id, true, observed, networkGuard)).create(item)
        }
        val key = downloadCacheKey(id, url)
        prepareProgressiveCache(cache, key)
        val guardedClient = mediaClient(networkGuard)
        val http = guardedClient.newBuilder().apply {
            // Inspect the final response outside the existing media redirect chain.
            interceptors().add(0, ProgressiveDownloadHttp(
                validator = { cache.getContentMetadata(key).get(OFFLINE_VALIDATOR, null as String?) },
                saveValidator = { saveCleanStartValidator(cache, key, it) },
                requireRestart = {
                    cache.applyContentMetadataMutations(
                        key,
                        ContentMetadataMutations().set(OFFLINE_RESTART_REQUIRED, "1"),
                    )
                },
                continuations = guardedClient,
                // Keep the full logical length for Media3 while reading bounded YouTube ranges.
                rangeChunkBytes = if (url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor) == "youtube")
                    MediaHttp.YOUTUBE_RANGE_BYTES else null,
                expectedContentLength = {
                    ContentMetadata.getContentLength(cache.getContentMetadata(key)).takeIf { it > 0L }
                },
            ))
        }.build()
        val upstream = OkHttpDataSource.Factory(http)
        return ProgressiveDownloader(item, cacheFactory(id, observed, upstream), Runnable::run)
    }

    fun removeProgressive(id:String,url:String) {
        val prefix = downloadPrefix(id)
        val key = downloadCacheKeyWithPrefix(prefix, url)
        cache.removeResource(key)
        clearOfflineRestartMetadata(cache, key)
        val legacyKeys = linkedSetOf(
            prefix + mediaIdentity(url, stripGoogleVideoSessionId = false),
            prefix + mediaIdentity(url, normaliseSignedPath = false),
        )
        for (legacyKey in legacyKeys) {
            if (legacyKey != key) {
                cache.removeResource(legacyKey)
                clearOfflineRestartMetadata(cache, legacyKey)
            }
        }
    }

    private fun inspectMp3Reliability(id: String, url: String, cachedLength: Long): ProgressiveDurationReliability {
        if (cachedLength <= 0L) return ProgressiveDurationReliability.CBR_ESTIMATE_ONLY
        return try {
            val uri = url.toUri()
            val dataSource = factory(id, online = false).createDataSource()
            fun readRange(offset: Long, maxBytes: Int): ByteArray {
                if (offset < 0L || offset >= cachedLength || maxBytes <= 0) return ByteArray(0)
                val toRead = minOf(maxBytes.toLong(), cachedLength - offset).toInt()
                val spec = DataSpec.Builder().setUri(uri).setPosition(offset).setLength(toRead.toLong()).build()
                val out = ByteArray(toRead)
                var read = 0
                try {
                    dataSource.open(spec)
                    while (read < toRead) {
                        val n = dataSource.read(out, read, toRead - read)
                        if (n <= 0) break
                        read += n
                    }
                } finally {
                    dataSource.close()
                }
                return if (read == out.size) out else out.copyOf(read)
            }
            val head = readRange(0L, 10)
            val audioOffset = id3v2AudioStartOffset(head)
            val frameWindow = readRange(audioOffset, 8192)
            if (hasMp3ExactSeekHeader(frameWindow)) ProgressiveDurationReliability.EXACT_CONTAINER
            else ProgressiveDurationReliability.CBR_ESTIMATE_ONLY
        } catch (_: IOException) {
            ProgressiveDurationReliability.CBR_ESTIMATE_ONLY
        }
    }

    private fun trackingDataSourceFactory(
        delegate: DataSource.Factory,
        maxReadPosition: AtomicLong,
    ): DataSource.Factory = DataSource.Factory {
        val wrapped = delegate.createDataSource()
        object : DataSource by wrapped {
            private var cursor = 0L

            override fun open(dataSpec: DataSpec): Long {
                cursor = dataSpec.position.coerceAtLeast(0L)
                return wrapped.open(dataSpec)
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val count = wrapped.read(buffer, offset, length)
                if (count > 0) {
                    cursor += count
                    maxReadPosition.accumulateAndGet(cursor, ::maxOf)
                }
                return count
            }
        }
    }

    internal suspend fun verifyAudio(id: String, url: String, mime: String, expectedMs: Long, hls: HlsPackage? = null) {
        val item = MediaItem.Builder().setUri(url).setMimeType(mime.ifBlank { null }).build()
        val offlineFactory = factory(id, online = false)
        val source = DefaultMediaSourceFactory(offlineFactory)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
        try {
            if (hls != null) {
                audioDurationDefect(expectedMs, hls.durationUs / 1000)?.let { throw DeterministicAudioDefect(it) }
                val decodeBudget = (hls.durationUs / 1000L / 4L).coerceIn(180_000L, 900_000L)
                val toleranceUs = hlsToleranceUs(hls.medianSegmentUs, hls.segmentCount, hls.durationUs)
                val fastDecodedUs = withinBudget(decodeBudget, "Проверка скачанного аудио не завершилась") {
                    verifyHlsAudioFast(hls, offlineFactory)
                }
                val decodedUs = fastDecodedUs ?: withinBudget(decodeBudget, "Проверка скачанного аудио не завершилась") {
                    verifyDecodedAudio(context, item, source)
                }
                validateHlsDecodedAudio(expectedMs, hls.durationUs, decodedUs, toleranceUs)
                return
            }
            val key = downloadCacheKey(id, url)
            val (cachedLength, contentLength, isComplete) = withContext(Dispatchers.IO) {
                val cached = cachedBytes(key)
                val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
                val complete = length <= 0L || resourceComplete(key)
                Triple(cached, length, complete)
            }
            if (cachedLength <= 0L) throw SourceFailure("Источник вернул пустой файл")
            if (contentLength > 0L && (cachedLength != contentLength || !isComplete)) {
                throw SourceFailure("Файл загружен не полностью")
            }
            val fastBudget = (expectedMs / 4L).coerceIn(60_000L, 300_000L)
            val fast = withinBudget(fastBudget, "Проверка скачанного аудио не завершилась") {
                verifyProgressiveAudioFast(url.toUri(), cachedLength, offlineFactory.createDataSource())
            }
            if (fast != null) {
                val isMp3 = mime.equals(MimeTypes.AUDIO_MPEG, ignoreCase = true) ||
                    fast.sampleMime.equals(MimeTypes.AUDIO_MPEG, ignoreCase = true)
                val reliability = if (isMp3) {
                    withContext(Dispatchers.IO) { inspectMp3Reliability(id, url, cachedLength) }
                } else {
                    ProgressiveDurationReliability.EXACT_CONTAINER
                }
                if (reliability == ProgressiveDurationReliability.EXACT_CONTAINER && fast.containerDurationMs > 0L) {
                    audioDurationDefect(expectedMs, fast.containerDurationMs)?.let { throw DeterministicAudioDefect(it) }
                }
                validateProgressiveDecodedAudio(
                    ProgressiveVerificationInput(
                        expectedMs = expectedMs,
                        containerDurationMs = fast.containerDurationMs,
                        decodedUs = fast.decodedUs,
                        reliability = reliability,
                        cachedBytes = cachedLength,
                        contentLength = contentLength,
                        resourceComplete = isComplete,
                        maxBytesRead = fast.maxBytesRead,
                    )
                )
                return
            }
            val (durationMs, checkAacSamples, isMp3) = withinBudget(15_000, "Проверка скачанного аудио не завершилась") {
                MetadataRetriever.Builder(context, item).setMediaSourceFactory(source).build().use { retriever ->
                    val trackGroups = retriever.retrieveTrackGroups().awaitResult()
                    val audio = (0 until trackGroups.length).map(trackGroups::get).filter { it.type == C.TRACK_TYPE_AUDIO }
                    if (audio.isEmpty()) throw DeterministicAudioDefect("Скачанный файл не содержит аудио")
                    val checkAac = audio.any { group ->
                        (0 until group.length).any { index ->
                            val format = group.getFormat(index)
                            format.sampleMimeType == MimeTypes.AUDIO_AAC &&
                                (mime in setOf(MimeTypes.AUDIO_MP4, MimeTypes.VIDEO_MP4) ||
                                    format.containerMimeType in setOf(MimeTypes.AUDIO_MP4, MimeTypes.VIDEO_MP4))
                        }
                    }
                    val mp3Track = mime.equals(MimeTypes.AUDIO_MPEG, ignoreCase = true) || audio.any { group ->
                        (0 until group.length).any { index ->
                            group.getFormat(index).sampleMimeType == MimeTypes.AUDIO_MPEG
                        }
                    }
                    val timeline = retriever.retrieveTimeline().awaitResult()
                    val duration = if (timeline.isEmpty) C.TIME_UNSET else timeline.getWindow(0, Timeline.Window()).durationMs
                    Triple(duration, checkAac, mp3Track)
                }
            }
            val reliability = if (isMp3) {
                withContext(Dispatchers.IO) { inspectMp3Reliability(id, url, cachedLength) }
            } else {
                ProgressiveDurationReliability.EXACT_CONTAINER
            }
            if (reliability == ProgressiveDurationReliability.EXACT_CONTAINER && durationMs > 0L) {
                audioDurationDefect(expectedMs, durationMs)?.let { throw DeterministicAudioDefect(it) }
            }
            val budgetBaseMs = maxOf(expectedMs, if (durationMs > 0L) durationMs else 0L)
            val decodeBudget = (budgetBaseMs / 4L).coerceIn(180_000L, 600_000L)
            val maxReadPosition = AtomicLong(0L)
            val trackingSource = DefaultMediaSourceFactory(trackingDataSourceFactory(offlineFactory, maxReadPosition))
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
            val decodedUs = withinBudget(decodeBudget, "Проверка скачанного аудио не завершилась") {
                if (checkAacSamples) {
                    val uri = url.toUri()
                    verifyAacSamples(uri, cachedLength, offlineFactory.createDataSource())
                }
                verifyDecodedAudio(context, item, trackingSource)
            }
            validateProgressiveDecodedAudio(
                ProgressiveVerificationInput(
                    expectedMs = expectedMs,
                    containerDurationMs = durationMs,
                    decodedUs = decodedUs,
                    reliability = reliability,
                    cachedBytes = cachedLength,
                    contentLength = contentLength,
                    resourceComplete = isComplete,
                    maxBytesRead = maxReadPosition.get(),
                )
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error is SourceFailure) throw error
            throw SourceFailure("Скачанный файл не удалось прочитать как аудио").also { it.initCause(error) }
        }
    }
    fun keys(id:String):List<String> {val prefix=downloadPrefix(id);return cache.keys.filter {it.startsWith(prefix)}}
    fun bytes(id:String)=keys(id).sumOf {key->cache.getCachedSpans(key).sumOf {it.length}}

    /** Search must not count missing backing files as an available offline package. */
    internal fun verifiedSearchBytes(id: String): Long {
        val resources = keys(id)
        if (resources.isEmpty()) return 0
        var total = 0L
        for (resource in resources) {
            val spans = cache.getCachedSpans(resource)
            if (spans.isEmpty() || spans.any { span ->
                    val file = span.file
                    file == null || !file.isFile || file.length() < span.length
                }) return 0
            total += spans.sumOf { it.length }
        }
        return total
    }

    internal fun isCompletePackageIntact(record: OfflineDownload): Boolean =
        isCompletePackageIntactInCache(
            cache = cache,
            record = record,
            readManifestBytes = { manifestLength ->
                val spec = DataSpec.Builder().setUri(record.uri.toUri()).setLength(manifestLength).build()
                DataSourceInputStream(factory(record.trackId, online = false).createDataSource(), spec).use { input ->
                    ByteArray(manifestLength.toInt()).also { DataInputStream(input).readFully(it) }
                }
            },
            parsePlaylist = { uri, bytes ->
                HlsPlaylistParser().parse(uri.toUri(), bytes.inputStream())
            },
        )

    fun remove(id:String) {keys(id).forEach(cache::removeResource)}

    /** Only resources in a recognizable download namespace can be reclaimed. */
    internal fun removeOrphanPackages(retainedPrefixes: Set<String>) {
        val namespace = Regex("^[0-9a-f]{64}\\|")
        cache.keys.forEach { key ->
            val prefix = namespace.find(key)?.value
            if (prefix != null && prefix !in retainedPrefixes) cache.removeResource(key)
        }
    }
    /**
     * Remove the resources of the track that are not part of the package.
     *
     * The keep list is the attempt's own resources **and** the resources the
     * manifest names. A segment that the downloader found already complete is
     * not downloaded again and is therefore not in the attempt's list — it is
     * named by the manifest, and it must survive the prune, or the package
     * loses a segment that the manifest still names.
     */
    fun prune(id:String,keep:Set<String>) {keys(id).filterNot {it in keep}.forEach(cache::removeResource)}
    companion object {
        /**
         * The record of one attempt.
         *
         * A **new** record for every call: the record of an attempt must not
         * be shared with the next one, or the bytes of an earlier package
         * would be counted for the package that is being judged.
         */
        fun observedKeys():ObservedKeys=ObservedKeys()
    }
}

/** Cancellation must stop the downloader before the next generation touches the same namespace. */
@UnstableApi
suspend fun awaitDownload(downloader:Downloader,progress:Downloader.ProgressListener)=supervisorScope {
    val running=async(Dispatchers.IO){runInterruptible {downloader.download(progress)}}
    try {running.await();ensureActive()}
    finally {downloader.cancel();withContext(NonCancellable){running.join()}}
}

data class OfflineAsset(val id:String,val uri:String,val mime:String,val generation:String)

@UnstableApi
private fun verifiedRangeBytesOnDisk(cache: Cache, key: String, offset: Long, requiredEnd: Long): Long? {
    if (requiredEnd <= offset) return null
    val spans = cache.getCachedSpans(key)
    if (spans.isEmpty()) return null
    val covering = spans.filter { span ->
        val spanEnd = if (span.length > Long.MAX_VALUE - span.position) Long.MAX_VALUE else span.position + span.length
        span.length > 0 && span.position < requiredEnd && spanEnd > offset
    }.sortedBy { it.position }
    if (covering.isEmpty()) return null
    var covered = offset
    var totalOnDisk = 0L
    for (span in covering) {
        val file = span.file ?: return null
        if (!file.isFile || file.length() < span.length) return null
        if (span.position > covered) return null
        val spanEnd = if (span.length > Long.MAX_VALUE - span.position) Long.MAX_VALUE else span.position + span.length
        if (spanEnd > covered) covered = spanEnd
        totalOnDisk += span.length
    }
    return if (covered >= requiredEnd) totalOnDisk else null
}

@UnstableApi
private fun resourceCompleteOnDisk(
    cache: Cache,
    key: String,
    offset: Long = 0,
    length: Long = C.LENGTH_UNSET.toLong(),
): Boolean {
    val required = if (length != C.LENGTH_UNSET.toLong()) length
        else ContentMetadata.getContentLength(cache.getContentMetadata(key)) - offset
    if (required <= 0L || offset > Long.MAX_VALUE - required) return false
    if (!cache.isCached(key, offset, required)) return false
    return verifiedRangeBytesOnDisk(cache, key, offset, offset + required) != null
}

@UnstableApi
private fun totalVerifiedBytesOnDisk(cache: Cache, keys: Set<String>): Long? {
    var total = 0L
    for (key in keys) {
        val spans = cache.getCachedSpans(key)
        if (spans.isEmpty()) return null
        for (span in spans) {
            val file = span.file ?: return null
            if (!file.isFile || file.length() < span.length) return null
            total += span.length
        }
    }
    return total
}

/**
 * Verifies that every canonical resource of a completed offline package is intact on disk.
 *
 * Pre-Wave-2 downloads could record an inflated `record.bytes` containing extra keys from
 * `observed.keys`, so once every canonical resource has passed full cached-range and disk-span
 * verification we only require `diskBytes > 0L` instead of failing on `diskBytes < record.bytes`.
 */
@UnstableApi
internal fun isCompletePackageIntactInCache(
    cache: Cache,
    record: OfflineDownload,
    readManifestBytes: (manifestLength: Long) -> ByteArray?,
    parsePlaylist: (uri: String, bytes: ByteArray) -> HlsPlaylist,
    resolveUrl: (String, String) -> String = { base, ref -> UriUtil.resolveToUri(base, ref).toString() },
): Boolean {
    if (record.state != "complete" || record.uri.isBlank() || record.bytes <= 0L) return false
    return try {
        if (record.mimeType.equals(HLS_MANIFEST_MIME, ignoreCase = true)) {
            val prefix = downloadPrefix(record.trackId)
            val manifestKey = resolveExistingCacheKey(cache, prefix, record.uri)
            if (!resourceCompleteOnDisk(cache, manifestKey)) return false
            val manifestLength = ContentMetadata.getContentLength(cache.getContentMetadata(manifestKey))
            if (manifestLength !in 1..MAX_HLS_MANIFEST_BYTES.toLong()) return false
            val manifestBytes = readManifestBytes(manifestLength) ?: return false
            val playlist = parsePlaylist(record.uri, manifestBytes)
            val resources = validateHlsMediaPlaylist(
                playlist = playlist,
                resolveUrl = resolveUrl,
                manifestText = manifestBytes.decodeToString(),
            )
            val allKeys = linkedSetOf(manifestKey)
            for (resource in resources) {
                val resKey = resolveExistingCacheKey(cache, prefix, resource.url)
                if (!resourceCompleteOnDisk(cache, resKey, resource.offset, resource.length)) return false
                allKeys += resKey
            }
            val diskBytes = totalVerifiedBytesOnDisk(cache, allKeys) ?: return false
            diskBytes > 0L
        } else {
            val key = resolveExistingCacheKey(cache, downloadPrefix(record.trackId), record.uri)
            if (!resourceCompleteOnDisk(cache, key)) return false
            val diskBytes = totalVerifiedBytesOnDisk(cache, setOf(key)) ?: return false
            diskBytes > 0L
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        false
    } catch (_: androidx.media3.common.ParserException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: DeterministicAudioDefect) {
        false
    }
}
