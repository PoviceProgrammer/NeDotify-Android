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
import ru.nedotify.app.data.*
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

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

internal data class HlsResource(val url: String, val offset: Long = 0, val length: Long = C.LENGTH_UNSET.toLong())

internal data class HlsPackage(
    val url: String,
    val manifest: ByteArray,
    val revision: String,
    val resources: List<HlsResource>,
    val durationUs: Long,
    val shortestSegmentUs: Long,
    val variant: String? = null,
    val medianSegmentUs: Long = shortestSegmentUs,
) {
    val segments get() = resources.map(HlsResource::url).distinct()
}

internal fun hlsMedianSegmentUs(segmentDurationsUs: List<Long>): Long {
    if (segmentDurationsUs.isEmpty()) return 0L
    val body = if (segmentDurationsUs.size > 1) segmentDurationsUs.dropLast(1) else segmentDurationsUs
    val sorted = body.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2L
}

internal fun hlsToleranceUs(medianSegmentUs: Long): Long =
    (medianSegmentUs / 3L).coerceIn(400_000L, 1_000_000L)

private const val HLS_REVISION = "nedotify.offline.hlsRevision"
private const val HLS_MANIFEST_CONTENT = "nedotify.offline.hlsManifestContent"
private const val HLS_MANIFEST_MIME = "application/x-mpegURL"
private const val MAX_HLS_MANIFEST_BYTES = 2 * 1024 * 1024
private val hlsUriAttribute = Regex("""(?:^|[:,])\s*URI="([^"]+)"""")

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
    fun factory(id:String,online:Boolean,observed:ObservedKeys?=null):CacheDataSource.Factory =
        if (online) cacheFactory(id, observed, OkHttpDataSource.Factory(network.mediaHttp))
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
        return CacheDataSource.Factory()
            .setCache(cache).setCacheKeyFactory { spec ->
                val url = spec.uri.toString()
                downloadCacheKeyWithPrefix(prefix, url).also { observed?.keys?.add(it) }
            }
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(if (upstream != null) CacheDataSource.FLAG_BLOCK_ON_CACHE else 0)
    }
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
    ): HlsPackage = withContext(Dispatchers.IO) {
        withinBudget(45_000, "Источник не вернул конечный HLS-плейлист вовремя") {
            val root = fetchHls(url, HlsPlaylistParser(), originSource)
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
            if (choices.isEmpty()) throw SourceFailure("В записи нет аудиопотоков")
            if (choices.size > 16) throw SourceFailure("Слишком много вариантов HLS для загрузки")

            var failure: IOException? = null
            for (choice in choices) {
                val variant = mediaIdentity(choice)
                if (variant in rejectedVariants) continue
                try {
                    val media = fetchHls(choice, HlsPlaylistParser(master, null), originSource)
                    return@withinBudget hlsPackage(url, media, master.variableDefinitions, originSource).copy(variant = variant)
                } catch (error: IOException) {
                    if (mediaOriginRequestsDelay(error)) throw error
                    if (failure == null || downloadRetry(error, 0, mediaResponseStatus(error)) &&
                        !downloadRetry(failure, 0, mediaResponseStatus(failure))) failure = error
                }
            }
            throw (failure ?: SourceFailure("Все варианты HLS недоступны"))
        }
    }

    private data class HlsManifest(val url: String, val text: String, val playlist: HlsPlaylist)

    private suspend fun fetchHls(url: String, parser: HlsPlaylistParser, originSource: String? = null): HlsManifest {
        val allowed = if (originSource != null) MediaUrlPolicy.accepts(originSource, url)
            else MediaUrlPolicy.acceptsAnySource(url)
        if (!allowed)
            throw SourceFailure("Источник вернул неподдерживаемый адрес аудио")
        val (finalUrl, text) = ProviderHttp(network.mediaHttp)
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
        val media = manifest.playlist as? HlsMediaPlaylist
        if (media == null || !media.hasEndTag) throw SourceFailure(streamVerdictMessage(StreamVerdict.Live))
        if (media.segments.isEmpty()) throw SourceFailure(streamVerdictMessage(StreamVerdict.Empty))
        if (media.protectionSchemes != null || media.segments.any { it.drmInitData != null })
            throw SourceFailure(streamVerdictMessage(StreamVerdict.DrmProtected))
        if (media.segments.any { it.hasGapTag }) throw SourceFailure("В HLS-плейлисте отсутствуют аудиофрагменты")

        val resources = buildList {
            fun addResource(segment: HlsMediaPlaylist.SegmentBase) {
                val url = UriUtil.resolveToUri(media.baseUri, segment.url).toString()
                if (originSource != null && !MediaUrlPolicy.accepts(originSource, url)) {
                    throw SourceFailure("Источник вернул неподдерживаемый адрес аудио")
                }
                add(HlsResource(url, segment.byteRangeOffset, segment.byteRangeLength))
                segment.fullSegmentEncryptionKeyUri?.let { key ->
                    val keyUrl = UriUtil.resolveToUri(media.baseUri, key).toString()
                    if (originSource != null && !MediaUrlPolicy.accepts(originSource, keyUrl)) {
                        throw SourceFailure("Источник вернул неподдерживаемый адрес аудио")
                    }
                    add(HlsResource(keyUrl, length = 16L))
                }
            }
            for (segment in media.segments) {
                segment.initializationSegment?.let(::addResource)
                addResource(segment)
            }
        }.distinct()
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
        pack.resources.map { downloadCacheKey(id, it.url) }.distinct().sumOf(::cachedBytes)

    fun downloader(id:String,url:String,mime:String,observed:ObservedKeys):Downloader {
        val item=MediaItem.Builder().setUri(url).setMimeType(mime.ifBlank {null}).build()
        if(mime.equals("application/x-mpegURL",true))return HlsDownloader.Factory(factory(id,true,observed)).create(item)
        val key=downloadCacheKey(id,url)
        val metadata=cache.getContentMetadata(key)
        val cached=cachedBytes(key)
        if (metadata.contains(OFFLINE_RESTART_REQUIRED) ||
            (cached>0 && (!cache.isCached(key,0,cached) ||
                (!metadata.contains(OFFLINE_VALIDATOR) && cached!=ContentMetadata.getContentLength(metadata))))
        ) cache.removeResource(key)
        fun setMetadata(name:String,value:String?) {
            val changes=ContentMetadataMutations()
            if(value==null)changes.remove(name) else changes.set(name,value)
            cache.applyContentMetadataMutations(key,changes)
        }
        val http=network.mediaHttp.newBuilder().apply {
            // Inspect the final response outside the existing media redirect chain.
            interceptors().add(0,ProgressiveDownloadHttp(
                validator={cache.getContentMetadata(key).get(OFFLINE_VALIDATOR,null as String?)},
                saveValidator={setMetadata(OFFLINE_VALIDATOR,it)},
                requireRestart={setMetadata(OFFLINE_RESTART_REQUIRED,"1")},
                continuations=network.mediaHttp,
                // Keep the full logical length for Media3 while reading bounded YouTube ranges.
                rangeChunkBytes=if (url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor) == "youtube")
                    256L * 1024 else null,
            ))
        }.build()
        val upstream=OkHttpDataSource.Factory(http)
        return ProgressiveDownloader(item,cacheFactory(id,observed,upstream),Runnable::run)
    }

    fun removeProgressive(id:String,url:String) = cache.removeResource(downloadCacheKey(id,url))

    internal suspend fun verifyAudio(id: String, url: String, mime: String, expectedMs: Long, hls: HlsPackage? = null) {
        val item = MediaItem.Builder().setUri(url).setMimeType(mime.ifBlank { null }).build()
        val source = DefaultMediaSourceFactory(factory(id, online = false))
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
        try {
            if (hls != null) {
                audioDurationDefect(expectedMs, hls.durationUs / 1000)?.let { throw DeterministicAudioDefect(it) }
                val decodeBudget = (hls.durationUs / 1000L / 4L).coerceIn(180_000L, 900_000L)
                withinBudget(decodeBudget, "Проверка скачанного аудио не завершилась") {
                    val toleranceUs = hlsToleranceUs(hls.medianSegmentUs)
                    verifyDecodedAudio(context, item, source, hls.durationUs, toleranceUs)
                }
                return
            }
            val (durationMs, checkAacSamples) = withinBudget(15_000, "Проверка скачанного аудио не завершилась") {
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
                    val timeline = retriever.retrieveTimeline().awaitResult()
                    val duration = if (timeline.isEmpty) C.TIME_UNSET else timeline.getWindow(0, Timeline.Window()).durationMs
                    audioDurationDefect(expectedMs, duration)?.let { throw DeterministicAudioDefect(it) }
                    duration to checkAac
                }
            }
            val decodeBudget = (durationMs / 4).coerceIn(180_000L, 600_000L)
            withinBudget(decodeBudget, "Проверка скачанного аудио не завершилась") {
                if (checkAacSamples) {
                    val uri = url.toUri()
                    val length = cachedBytes(downloadCacheKey(id, url))
                    verifyAacSamples(uri, length, factory(id, online = false).createDataSource())
                }
                verifyDecodedAudio(context, item, source, durationMs * 1_000, 750_000L)
            }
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
