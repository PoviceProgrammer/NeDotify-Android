package ru.nedotify.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import ru.nedotify.app.downloads.DeterministicAudioDefect
import ru.nedotify.app.downloads.StreamVerdict
import ru.nedotify.app.downloads.streamVerdictMessage
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

open class SourceFailure(message: String, val httpCode: Int? = null, val retryAfter: String? = null) : IOException(message)
internal class YouTubeGuestAudioUnavailable : SourceFailure("YouTube не предоставил доступное аудио")
internal const val DOWNLOAD_AUDIO_UNAVAILABLE = "Для этой записи нет доступного аудио для скачивания"
private const val MAX_MP3_METADATA_SKIP_BYTES = 1024L * 1024
private const val MAX_HLS_LINE_BYTES = 8L * 1024
private const val MAX_HLS_MANIFEST_BYTES = 128L * 1024
private val mp3ContentRange = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
private val hlsMapUriPattern = Regex("""URI="([^"]+)"""")
/**
 * The app's two HTTP clients.
 *
 * `http` is the metadata client: a small document that must arrive quickly,
 * so it carries a 30 s **total** call budget. `mediaHttp` is the media
 * client: the audio itself, which Media3 reads through a blocking
 * `Call.execute()`. A total budget would bound the transfer and cut a track
 * off in the middle, so the media client has none; it is bounded by its read
 * timeout, by the URL policy and by the download's own watchdog instead.
 */
class MusicNetwork(val http:OkHttpClient=OkHttpClient.Builder().connectTimeout(12,TimeUnit.SECONDS)
        .readTimeout(20,TimeUnit.SECONDS).callTimeout(30,TimeUnit.SECONDS).build(),
    val mediaHttp:OkHttpClient=MediaHttp.client(http)) {
    internal val playbackHttp: OkHttpClient by lazy { MediaHttp.playbackClient(mediaHttp) }
    private val noRedirects by lazy {http.newBuilder().followRedirects(false).followSslRedirects(false).build()}
    private suspend fun <T> readResponse(request: Request, client: OkHttpClient, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
        val searching = continuation.context[SearchTransport.Key] != null
        if (searching && SearchSourcePolicy.forbiddenHost(request.url.host)) {
            continuation.resumeWithException(SourceFailure("Источник исключён из глобального поиска"))
            return@suspendCancellableCoroutine
        }
        // Search metadata clients use fixed endpoints. A redirect must never
        // escape the permitted origin into an excluded provider.
        val selected = if (searching && client === http) noRedirects else client
        val call=selected.newCall(request)
        continuation.invokeOnCancellation {call.cancel()}
        call.enqueue(object:Callback {
            override fun onFailure(call:Call,e:IOException) {if(continuation.isActive)continuation.resumeWithException(e)}
            override fun onResponse(call:Call,response:Response) {
                val result=runCatching {response.use {
                    if(!it.isSuccessful)throw SourceFailure("Источник ответил HTTP ${it.code}",it.code,it.retryAfterHeader())
                    read(it)
                }}
                if(continuation.isActive)result.fold(continuation::resume,continuation::resumeWithException)
            }
        })
    }
    private suspend fun request(request: Request, maxBytes: Int = 4 * 1024 * 1024, client: OkHttpClient = http): String =
        readResponse(request, client) { response ->
            val body = response.body ?: throw SourceFailure("Источник вернул пустой ответ")
            if (body.contentLength() > maxBytes) throw SourceFailure("Ответ источника слишком большой")
            val bytes = java.io.ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (bytes.size().toLong() + count > maxBytes) throw SourceFailure("Ответ источника слишком большой")
                    bytes.write(buffer, 0, count)
                }
            }
            bytes.toString(Charsets.UTF_8.name())
        }

    /** Scans a streaming response body in bounded 64 KB chunks with a small overlap window. */
    internal suspend fun findInStream(
        url: String,
        maxBytes: Int = 8 * 1024 * 1024,
        regex: Regex,
        headers: Map<String, String> = emptyMap(),
        chunkBytes: Int = 64 * 1024,
        overlapBytes: Int = 128,
    ): MatchResult? {
        require(chunkBytes > 0 && overlapBytes >= 0 && maxBytes >= 0)
        val request = Request.Builder().url(url)
            .header("User-Agent", MediaUrlPolicy.USER_AGENT)
            .apply { headers.forEach { (key, value) -> header(key, value) } }
            .build()
        return readResponse(request, http) { response ->
            val body = response.body ?: throw SourceFailure("Источник вернул пустой ответ")
            if (body.contentLength() > maxBytes) throw SourceFailure("Ответ источника слишком большой")
            body.byteStream().use { input ->
                val window = ByteArray(overlapBytes + chunkBytes)
                var carry = 0
                var totalBytes = 0L
                while (true) {
                    val remaining = (maxBytes.toLong() - totalBytes + 1L).coerceAtMost(chunkBytes.toLong()).toInt()
                    val count = input.read(window, carry, remaining)
                    if (count < 0) break
                    totalBytes += count
                    if (totalBytes > maxBytes) throw SourceFailure("Ответ источника слишком большой")
                    val available = carry + count
                    val text = String(window, 0, available, Charsets.UTF_8)
                    regex.find(text)?.let { return@readResponse it }
                    if (overlapBytes == 0) {
                        carry = 0
                    } else {
                        var nextStart = (available - overlapBytes).coerceAtLeast(0)
                        while (nextStart < available && (window[nextStart].toInt() and 0xC0) == 0x80) {
                            nextStart++
                        }
                        carry = available - nextStart
                        if (carry > 0) System.arraycopy(window, nextStart, window, 0, carry)
                    }
                }
                null
            }
        }
    }

    private val musicBrainzLock = kotlinx.coroutines.sync.Mutex()
    private var musicBrainzInitialized = false
    private var musicBrainzNext = 0L

    internal suspend fun waveCatalogResponse(url: String): WaveCatalogResponse {
        if (url.toHttpUrlOrNull()?.host == "musicbrainz.org")
            return musicBrainzLock.withLock {
                if (musicBrainzInitialized) {
                    val waitNs = musicBrainzNext - System.nanoTime()
                    if (waitNs > 0L) delay(waitNs / 1_000_000L + 1L)
                }
                musicBrainzInitialized = true
                musicBrainzNext = System.nanoTime() + 1_100_000_000L
                try {
                    readWaveCatalogResponse(url)
                } catch (failure: SourceFailure) {
                    if (failure.requestsDelay()) {
                        val now = System.currentTimeMillis()
                        val until = failure.retryAfter?.let { ru.nedotify.app.downloads.retryAfterTime(it, now) } ?: now + 5_000
                        val backoffNs = (until - now).coerceIn(0L, 86_400_000L) * 1_000_000L
                        val retryTarget = System.nanoTime() + backoffNs
                        if (retryTarget - musicBrainzNext > 0L) {
                            musicBrainzNext = retryTarget
                        }
                    }
                    throw failure
                }
            }
        return readWaveCatalogResponse(url)
    }

    private suspend fun readWaveCatalogResponse(url: String): WaveCatalogResponse {
        val request = Request.Builder().url(url)
            .header("User-Agent", "Soneth/3.2.1 (https://github.com/PoviceProgrammer/NeDotify-Android)")
            .header("Accept", "application/json").build()
        return readResponse(request, http) { response ->
            val source = response.body?.source() ?: throw SourceFailure("Пустой ответ каталога")
            if (source.request(512L * 1024L + 1L)) throw SourceFailure("Ответ каталога слишком большой")
            WaveCatalogResponse(sourceObject(source.readUtf8()), response.header("X-RateLimit-Remaining")?.toIntOrNull(),
                response.header("X-RateLimit-Reset-In")?.toLongOrNull()?.coerceIn(0, 3_600))
        }
    }

    /** Checks the first media request shape and reads at most a playlist or a few audio bytes. */
    internal suspend fun confirmWaveAudio(stream: ResolvedStream, source: String): Boolean {
        var target = stream.url.toHttpUrlOrNull() ?: return false
        var expectEncryptedSegment = false
        repeat(3) { hop ->
            MediaUrlPolicy.requireAccepted(source, target.toString())
            val isManifest = target.encodedPath.endsWith(".m3u8", ignoreCase = true) ||
                (hop == 0 && stream.mimeType.equals("application/x-mpegURL", ignoreCase = true))
            val request = Request.Builder().url(target).tag(MediaSourceTag::class.java, MediaSourceTag(source))
                .apply {
                    if (!isManifest) {
                        header("Range", "bytes=0-4095")
                        header("Accept-Encoding", "identity")
                    }
                }.build()
            var tailCheck: Pair<HttpUrl, Long>? = null
            val result = readResponse(request, mediaHttp) { response ->
                val body = response.body?.source() ?: return@readResponse false to null
                val contentType = response.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
                if (body.request(7) && body.peek().readUtf8(7) == "#EXTM3U") {
                    var hasAes128 = false
                    var mapUri: String? = null
                    var firstSegment: String? = null
                    var lines = 0
                    var totalBytes = 0L
                    while (lines < 256 && totalBytes < MAX_HLS_MANIFEST_BYTES) {
                        val maxLine = minOf(MAX_HLS_LINE_BYTES, MAX_HLS_MANIFEST_BYTES - totalBytes)
                        val newline = body.indexOf('\n'.code.toByte(), 0L, maxLine)
                        val rawLine: String
                        var eof = false
                        if (newline >= 0L) {
                            rawLine = body.readUtf8(newline).removeSuffix("\r")
                            body.skip(1L)
                            totalBytes += newline + 1L
                        } else if (body.request(maxLine)) {
                            if (maxLine == MAX_HLS_LINE_BYTES) return@readResponse false to null
                            break
                        } else {
                            if (body.exhausted()) break
                            rawLine = body.readUtf8().removeSuffix("\r")
                            eof = true
                        }
                        lines++
                        val line = rawLine.trim()
                        if (line.isNotEmpty()) {
                            if (line.startsWith("#EXT-X-KEY", ignoreCase = true) && line.contains("METHOD=AES-128", ignoreCase = true)) {
                                hasAes128 = true
                            } else if (mapUri == null && line.startsWith("#EXT-X-MAP:", ignoreCase = true)) {
                                mapUri = hlsMapUriPattern.find(line)?.groupValues?.get(1)?.takeIf(String::isNotBlank)
                            } else if (firstSegment == null && !line.startsWith("#")) {
                                firstSegment = line
                            }
                        }
                        if (eof) break
                    }
                    val next = mapUri ?: firstSegment
                    expectEncryptedSegment = mapUri == null && hasAes128
                    return@readResponse false to next?.let(response.request.url::resolve)
                }
                if (expectEncryptedSegment) {
                    if (contentType.startsWith("text/") ||
                        contentType in setOf("application/json", "application/xml", "application/xhtml+xml", "application/javascript")
                    ) {
                        return@readResponse false to null
                    }
                    return@readResponse body.request(1) to null
                }
                if (!body.request(8)) return@readResponse false to null
                val prefix = body.readByteArray(8)
                val signature = prefix.decodeToString()
                val boxType = String(prefix, 4, 4, Charsets.ISO_8859_1)
                val audio = contentType.startsWith("audio/") ||
                    boxType in setOf("ftyp", "styp", "moof", "sidx") ||
                    signature.startsWith("ID3") || signature.startsWith("OggS") ||
                    signature.startsWith("fLaC") || prefix[0] == 0x47.toByte() ||
                    (prefix[0] == 0xff.toByte() && prefix[1].toInt() and 0xe0 == 0xe0) ||
                    (prefix[0] == 0x1a.toByte() && prefix[1] == 0x45.toByte() &&
                        prefix[2] == 0xdf.toByte() && prefix[3] == 0xa3.toByte())
                if (audio && source == "youtube" && !isManifest && response.code == 206) {
                    val totalBytes = mp3ProbeLength(response, 0L)
                    if (totalBytes != null && totalBytes > 4096L) {
                        tailCheck = response.request.url to totalBytes
                    }
                }
                audio to null
            }
            if (result.first) {
                val tail = tailCheck ?: return true
                val (tailUrl, totalBytes) = tail
                MediaUrlPolicy.requireAccepted(source, tailUrl.toString())
                val tailStart = maxOf(4096L, totalBytes - 4096L)
                val tailEnd = totalBytes - 1L
                val profile = YouTubeClientProfile.forMediaUrl(target)
                val tailTag = if (profile != null) {
                    MediaSourceTag(
                        source = source,
                        userAgent = profile.userAgent,
                        referer = profile.mediaReferer,
                        stripReferer = profile.mediaReferer == null,
                    )
                } else {
                    MediaSourceTag(source)
                }
                val tailRequest = Request.Builder().url(tailUrl)
                    .tag(MediaSourceTag::class.java, tailTag)
                    .header("Range", "bytes=$tailStart-$tailEnd")
                    .header("Accept-Encoding", "identity")
                    .build()
                return readResponse(tailRequest, mediaHttp) { response ->
                    response.code == 206 && response.body?.source()?.request(1) == true
                }
            }
            target = result.second ?: return false
        }
        return false
    }

    internal suspend fun probeMp3(url: String): Boolean {
        val request = Request.Builder().url(url).header("Range", "bytes=0-4095")
            .header("Accept-Encoding", "identity").build()
        return readResponse(request, mediaHttp) { response ->
            val type = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            if (type !in setOf("audio/mpeg", "audio/mp3", "application/octet-stream")) return@readResponse false
            val body = response.body?.source() ?: return@readResponse false
            if (!body.request(3)) return@readResponse false
            val first = body.readByte().toInt() and 0xff
            val second = body.readByte().toInt() and 0xff
            val third = body.readByte().toInt() and 0xff
            (first == 0x49 && second == 0x44 && third == 0x33) || (first == 0xff && second and 0xe0 == 0xe0)
        }
    }
    internal suspend fun probeYandexMp3Duration(url: String): Long? = probeMp3Duration(url, "yandex")

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal suspend fun probeMp3Duration(url: String, origin: String): Long? =
        probeMp3DurationDetailed(url, origin).durationMs

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal suspend fun probeMp3DurationDetailed(url: String, origin: String): Mp3DurationProbe {
        fun request(start: Long) = Request.Builder().url(url)
            .tag(MediaSourceTag::class.java, MediaSourceTag(origin))
            .header("Range", "bytes=$start-${start + MP3_DURATION_PROBE_BYTES - 1}")
            .header("Accept-Encoding", "identity").build()

        val emptyProbe = Mp3DurationProbe(durationMs = null, hasSeekHeader = false)
        var audioOffset = 0L
        var initialLength = 0L
        val probe = readResponse(request(0), mediaHttp) { response ->
            val body = response.body ?: return@readResponse emptyProbe
            initialLength = mp3ProbeLength(response, 0) ?: return@readResponse emptyProbe
            val unknownLength = initialLength == 0L
            val input = body.source()
            val tagLength = if (input.request(ID3_HEADER_BYTES.toLong())) {
                leadingId3TagLength(input.peek().readByteArray(ID3_HEADER_BYTES.toLong()))
            } else 0L
            if (!unknownLength && tagLength >= initialLength) return@readResponse emptyProbe
            if (response.code == 200 && tagLength in 1..MAX_MP3_METADATA_SKIP_BYTES) {
                try {
                    input.skip(tagLength)
                } catch (_: IOException) {
                    return@readResponse emptyProbe
                }
                val remainingLength = if (unknownLength) -1L else initialLength - tagLength
                return@readResponse mp3StreamDurationProbe(input.inputStream(), remainingLength)
            }
            if (unknownLength && tagLength > MAX_MP3_METADATA_SKIP_BYTES) {
                return@readResponse emptyProbe
            }
            if (!unknownLength && tagLength > MP3_DURATION_PROBE_BYTES - 8_192) {
                audioOffset = tagLength
                return@readResponse emptyProbe
            }
            mp3StreamDurationProbe(input.inputStream(), if (unknownLength) -1L else initialLength)
        }
        if (audioOffset == 0L) return probe
        return readResponse(request(audioOffset), mediaHttp) { response ->
            val body = response.body ?: return@readResponse emptyProbe
            if (response.code != 206 || mp3ProbeLength(response, audioOffset) != initialLength)
                return@readResponse emptyProbe
            mp3StreamDurationProbe(body.byteStream(), initialLength - audioOffset)
        }
    }

    internal fun mp3ProbeLength(response: Response, start: Long): Long? {
        val encoding = response.header("Content-Encoding")
        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) return null
        if (response.code == 200 && start == 0L) {
            val length = response.body?.contentLength() ?: return null
            return when {
                length > 0L -> length
                length == -1L -> 0L
                else -> null
            }
        }
        if (response.code != 206) return null
        val range = mp3ContentRange.matchEntire(response.header("Content-Range").orEmpty()) ?: return null
        val first = range.groupValues[1].toLongOrNull() ?: return null
        val last = range.groupValues[2].toLongOrNull() ?: return null
        val total = range.groupValues[3].toLongOrNull() ?: return null
        return total.takeIf { first == start && last >= start && last < total }
    }

    suspend fun get(url:String,headers:Map<String,String> = emptyMap(),maxBytes:Int=2*1024*1024):String=request(Request.Builder().url(url)
        .header("User-Agent",MediaUrlPolicy.USER_AGENT)
        .apply {headers.forEach {(key,value)->header(key,value)}}.build(),maxBytes)
    /** Used after validating a lyrics page's origin; a redirect must not escape that check. */
    suspend fun getWithoutRedirects(url:String,maxBytes:Int=2*1024*1024):String = request(Request.Builder().url(url)
        .header("User-Agent",MediaUrlPolicy.USER_AGENT).build(),maxBytes,noRedirects)

    internal suspend fun redirectLocation(url: HttpUrl): String? = suspendCancellableCoroutine { continuation ->
        val call = noRedirects.newCall(Request.Builder().url(url).header("User-Agent", MediaUrlPolicy.USER_AGENT).build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                val location = response.use { if (it.isRedirect) it.header("Location") else null }
                if (continuation.isActive) continuation.resume(location)
            }
        })
    }
    suspend fun post(url: String, json: JSONObject, headers: Map<String, String> = emptyMap()): JSONObject = withContext(Dispatchers.IO) {
        // One agent for the whole provider session: the metadata call and the
        // media call must not look like two different clients.
        sourceObject(request(Request.Builder().url(url).header("User-Agent", MediaUrlPolicy.USER_AGENT)
            .apply { headers.forEach { (key, value) -> header(key, value) } }
            .post(json.toString().toRequestBody("application/json".toMediaType())).build()))
    }
}

fun JSONArray.objects():List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
private data class SearchCacheEntry(val tracks:List<Track>,val expiresAt:Long)

private const val SOUNDCLOUD_CLIENT_ID_TTL_MS = 24L * 60 * 60 * 1000
private const val SOUNDCLOUD_SCRAPE_TIMEOUT_MS = 12_000L
private const val SOUNDCLOUD_MAX_SCRIPT_BYTES = 8 * 1024 * 1024
private val soundCloudClientIdPattern = Regex("[A-Za-z0-9]{32}")
private val soundCloudScriptPattern = Regex("https://[A-Za-z0-9.-]+\\.sndcdn\\.com/assets/[^\"' ]+\\.js")
private val soundCloudClientIdExtract = Regex("""client_id\s*[:=]\s*["']?([A-Za-z0-9]{32})["']?""")

class SoundCloudClient(
    private val network: MusicNetwork,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clientIdCacheFile: File? = null,
) {
    private val lock = Mutex()
    private val searchCache = LinkedHashMap<String, SearchCacheEntry>(20, .75f, true)
    private var clientId: String? = null
    private var diskCacheLoaded = false
    private data class Pending(val token: Any, val task: Deferred<String>)
    private var pending: Pending? = null
    @Volatile internal var scrapeTimeoutMs: Long = SOUNDCLOUD_SCRAPE_TIMEOUT_MS
    @Volatile internal var nowMillis: () -> Long = System::currentTimeMillis

    internal suspend fun needsClientId(): Boolean = lock.withLock {
        ensureCachedClientIdLocked()
        clientId == null
    }

    suspend fun cancelPending() {
        val old = lock.withLock { pending.also { pending = null } }
        old?.task?.cancel()
    }

    private suspend fun ensureCachedClientIdLocked() {
        if (clientId != null || diskCacheLoaded) return
        val file = clientIdCacheFile
        if (file == null) {
            diskCacheLoaded = true
            return
        }
        val cached = withContext(Dispatchers.IO) { readCachedClientId(file) }
        diskCacheLoaded = true
        clientId = cached
    }

    private fun readCachedClientId(file: File): String? = runCatching {
        if (!file.isFile) return@runCatching null
        val size = file.length()
        if (size <= 0L || size > 256L) {
            file.delete()
            return@runCatching null
        }
        val lines = file.readText(Charsets.UTF_8).lines()
        val candidate = lines.firstOrNull()?.trim().orEmpty()
        if (!soundCloudClientIdPattern.matches(candidate)) {
            file.delete()
            return@runCatching null
        }
        val recordedAt = lines.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            raw.toLongOrNull() ?: run {
                file.delete()
                return@runCatching null
            }
        }
        val fileModified = file.lastModified()
        val savedAt = when {
            recordedAt != null && fileModified > 0L -> minOf(recordedAt, fileModified)
            recordedAt != null -> recordedAt
            else -> fileModified
        }
        val age = nowMillis() - savedAt
        if (savedAt <= 0L || age < -60_000L || age > SOUNDCLOUD_CLIENT_ID_TTL_MS) {
            file.delete()
            return@runCatching null
        }
        candidate
    }.getOrNull()

    private suspend fun persistCachedClientId(value: String) {
        val file = clientIdCacheFile ?: return
        withContext(Dispatchers.IO + NonCancellable) {
            runCatching {
                val target = file.absoluteFile
                target.parentFile?.mkdirs()
                writeFileAtomically(target, "$value\n${nowMillis()}")
            }
            Unit
        }
    }

    private suspend fun clearCachedClientId() {
        val file = clientIdCacheFile ?: return
        withContext(Dispatchers.IO + NonCancellable) {
            runCatching { file.delete() }
            Unit
        }
    }

    private suspend fun invalidateClientId(requestedId: String) {
        lock.withLock {
            if (clientId == requestedId) {
                clientId = null
                diskCacheLoaded = true
                clearCachedClientId()
            }
        }
    }

    private suspend fun id(): String {
        val task = lock.withLock {
            ensureCachedClientIdLocked()
            clientId?.let { return it }
            pending?.task ?: run {
                val token = Any()
                scope.async(start = CoroutineStart.LAZY) {
                    try {
                        val value = withTimeout(scrapeTimeoutMs) { scrapeId() }
                        lock.withLock {
                            if (pending?.token === token) {
                                clientId = value
                                diskCacheLoaded = true
                                persistCachedClientId(value)
                            }
                        }
                        value
                    } catch (timeout: TimeoutCancellationException) {
                        throw SourceConnectionFailure("SoundCloud не ответил вовремя. Повторите попытку", timeout)
                    } finally {
                        withContext(NonCancellable) {
                            lock.withLock { if (pending?.token === token) pending = null }
                        }
                    }
                }.also {
                    pending = Pending(token, it)
                    it.start()
                }
            }
        }
        return task.await()
    }

    private suspend fun scrapeId(): String {
        val html = network.get("https://soundcloud.com/")
        val scripts = soundCloudScriptPattern.findAll(html).map { it.value }.toList().takeLast(10).reversed()
        var lastFailure: SourceFailure? = null
        var lastIo: IOException? = null
        for (url in scripts) {
            try {
                val match = network.findInStream(url, SOUNDCLOUD_MAX_SCRIPT_BYTES, soundCloudClientIdExtract)
                if (match != null) return match.groupValues[1]
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IOException) {
                if (failure is SourceFailure) lastFailure = failure else lastIo = failure
            }
        }
        lastFailure?.let { throw it }
        lastIo?.let { throw SourceConnectionFailure("Не удалось связаться с SoundCloud. Проверьте подключение и повторите", it) }
        throw SourceFailure("SoundCloud изменил API. Попробуйте другой источник или локальный файл")
    }

    private suspend fun <T> withClientIdRetry(invalidateOn403: Boolean = false, block: suspend (String) -> T): T {
        repeat(2) { attempt ->
            val requestedId = id()
            try {
                return block(requestedId)
            } catch (error: SourceFailure) {
                if (attempt == 0 && (error.httpCode == 401 || (invalidateOn403 && error.httpCode == 403))) {
                    invalidateClientId(requestedId)
                } else {
                    throw error
                }
            }
        }
        throw SourceFailure("SoundCloud недоступен")
    }

    private suspend fun api(path: String, params: Map<String, String> = emptyMap()): JSONObject =
        apiJson(path, params) as? JSONObject ?: throw SourceFailure("SoundCloud не вернул объект JSON")

    private suspend fun apiJson(path: String, params: Map<String, String> = emptyMap()): Any =
        withClientIdRetry(invalidateOn403 = true) { requestedId ->
            val url = ("https://api-v2.soundcloud.com/" + path).toHttpUrl().newBuilder()
                .addQueryParameter("client_id", requestedId)
            params.forEach { (key, value) -> url.addQueryParameter(key, value) }
            sourceJson(network.get(url.build().toString()))
        }

    private fun parseTrack(item: JSONObject): Track? = parseTrack(item, retainUnavailable = false)

    private fun parseTrack(item: JSONObject, retainUnavailable: Boolean): Track? {
        val id = item.optText("id")
        if (id.isBlank()) return null
        val formats = item.optJSONObject("media")?.optJSONArray("transcodings")?.objects()
        val fullAudio = formats?.filter { soundCloudFullAudio(it) && it.optText("url").isNotBlank() }
        val playable = item.optBoolean("streamable", false) && soundCloudPolicyFailure(item) == null &&
            fullAudio?.isEmpty() != true
        if (!playable && !retainUnavailable) return null
        val artist = item.optJSONObject("publisher_metadata")?.optText("artist").orEmpty().ifBlank {
            item.optJSONObject("user")?.optText("username").orEmpty()
        }
        val title = item.optText("title")
        if (retainUnavailable && (title.isBlank() || artist.isBlank())) return null
        val track = Track(
            id = "soundcloud:$id",
            title = title,
            artist = artist.ifBlank { "SoundCloud" },
            durationMs = if (retainUnavailable) maxOf(item.optLong("duration"), item.optLong("full_duration"))
                else item.optLong("duration"),
            source = "soundcloud",
            sourceId = id,
            sourceUrl = item.optText("permalink_url"),
            coverUrl = SoundCloudCatalog.artwork(item.optText("artwork_url")),
            mimeType = if (!playable || fullAudio.orEmpty().any {
                    it.optJSONObject("format")?.optText("protocol")?.lowercase(Locale.ROOT) == "progressive"
                }) "" else SOUND_CLOUD_HLS,
        )
        val genre = item.optText("genre").ifBlank {
            item.optJSONObject("publisher_metadata")?.optText("genre").orEmpty()
        }
        val tags = WaveTrackSignals.parseSoundCloudTagList(item.optText("tag_list"))
        val bpm = item.optDouble("bpm").takeIf { it.isFinite() && it in 30.0..260.0 }
        val parsedDate = WaveReleaseDateParser.parse(item.optText("release_date"))
        if (genre.isNotBlank() || tags.isNotEmpty() || bpm != null || parsedDate != null) {
            WaveMetadataCache.putTrack(
                track.id,
                WaveTrackMetadata(
                    bpm = bpm,
                    genre = genre,
                    tags = tags,
                    releaseDate = parsedDate?.formatted.orEmpty(),
                    releaseTimestampMs = parsedDate?.timestampMs ?: 0L,
                ),
            )
        }
        return track
    }
    internal suspend fun searchCatalog(query: String, kind: CatalogKind): List<CatalogHit> {
        val params = mapOf("q" to query, "limit" to "30")
        return when (kind) {
            CatalogKind.ARTIST -> collection(apiJson("search/users", params)).mapNotNull(SoundCloudCatalog::artist)
            CatalogKind.ALBUM -> {
                val releases = try { apiJson("search/albums", params) }
                catch (error: SourceFailure) {
                    if (error.httpCode !in setOf(404, 405)) throw error
                    apiJson("search/sets", params)
                }
                collection(releases).mapNotNull(SoundCloudCatalog::album)
            }
            CatalogKind.PLAYLIST -> emptyList()
        }
    }

    internal suspend fun searchMusicPage(query: String, kind: CatalogKind?, cursor: String?): SearchPage<MusicSearchHit> {
        val path = when (kind) {
            null -> "search/tracks"
            CatalogKind.ARTIST -> "search/users"
            CatalogKind.ALBUM -> "search/albums"
            CatalogKind.PLAYLIST -> "search/sets"
        }
        val params = mapOf("q" to query, "limit" to "30", "linked_partitioning" to "true")
        val url = cursor?.let(::soundCloudEndpoint)
        val requestPath = url?.encodedPath?.removePrefix("/") ?: path
        val allowedPaths = if (kind == CatalogKind.ALBUM) setOf(path, "search/sets") else setOf(path)
        if (requestPath !in allowedPaths) throw SourceFailure("SoundCloud вернул неизвестную страницу поиска")
        val page = if (url == null) emptyMap() else
            listOf("cursor", "offset").mapNotNull { name -> url.queryParameter(name)?.let { name to it } }.toMap()
        if (url != null && page.isEmpty()) return SearchPage(emptyList())
        val data = try { apiJson(requestPath, params + page) } catch (error: SourceFailure) {
            if (kind != CatalogKind.ALBUM || cursor != null || error.httpCode !in setOf(404, 405)) throw error
            apiJson("search/sets", params)
        }
        val hits = collection(data).mapNotNull { row ->
            when (kind) {
                null -> parseTrack(row)?.let { track ->
                    val confirmed = row.optText("policy") == "ALLOW" &&
                        (row.optJSONObject("media")?.optJSONArray("transcodings")?.length() ?: 0) > 0
                    MusicSearchHit.Recording(track, true.takeIf { confirmed },
                        popularity = row.optLong("playback_count").coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
                }
                CatalogKind.ARTIST -> SoundCloudCatalog.artist(row)?.let { MusicSearchHit.Catalog(it) }
                CatalogKind.ALBUM -> SoundCloudCatalog.album(row)?.let { MusicSearchHit.Catalog(it) }
                CatalogKind.PLAYLIST -> SoundCloudCatalog.playlist(row)
            }
        }
        return SearchPage(hits, (data as? JSONObject)?.optText("next_href")?.takeIf(String::isNotBlank))
    }

    internal suspend fun artistPage(key: CatalogKey): ArtistPage = coroutineScope {
        val profile = async { api("users/${key.id}") }
        val popular = async {
            fun playable(rows: List<JSONObject>) = rows.mapNotNull { row -> parseTrack(row)?.let { it to row } }
            val top = try { playable(collection(apiJson("users/${key.id}/toptracks", mapOf("limit" to "20")))) }
            catch (error: SourceFailure) {
                if (error.httpCode !in setOf(404, 405)) throw error
                emptyList()
            }
            top.ifEmpty {
                playable(collection(apiJson("users/${key.id}/tracks", mapOf("limit" to "50", "linked_partitioning" to "true")))
                    .sortedByDescending { it.optLong("playback_count") })
            }
        }
        val user = profile.await()
        val artist = SoundCloudCatalog.artist(user)?.takeIf { it.key == key }
            ?: throw SourceFailure("SoundCloud не вернул выбранного исполнителя")
        val banners = user.optJSONObject("visuals")?.optJSONArray("visuals")?.objects().orEmpty()
            .map { SoundCloudCatalog.artwork(it.optText("visual_url")) } + artist.artwork
        val audience = user.optLong("followers_count").takeIf { it > 0 }?.let {
            "${java.text.NumberFormat.getIntegerInstance(java.util.Locale.forLanguageTag("ru")).format(it)} подписчиков"
        }.orEmpty()
        val rows = popular.await()
        val explicit = rows.filter { (_, row) -> row.optBoolean("explicit") ||
            row.optJSONObject("publisher_metadata")?.optBoolean("explicit") == true }.map { it.first.id }.toSet()
        ArtistPage(artist, artistBio(user.optText("description")), rows.map { it.first }.distinctBy { it.id },
            banners.filter(String::isNotBlank).distinct().take(8), audience, explicit)
    }

    internal suspend fun probeArtist(key: CatalogKey): ArtistCatalogProbeResult {
        return try {
            val user = api("users/${key.id}")
            val artist = SoundCloudCatalog.artist(user)?.takeIf { it.key == key }
                ?: return ArtistCatalogProbeResult.InvalidPage(key, "SoundCloud не вернул выбранного исполнителя")
            val rawDescription = user.optText("description")
            val description = artistBio(rawDescription)
            val permalink = user.optText("permalink").trim()
            val fullName = user.optText("full_name").trim()
            val aliases = buildSet {
                if (fullName.isNotBlank()) add(fullName)
                if (permalink.length >= 2) add(permalink.replace('-', ' ').replace('_', ' ').trim())
            }
            val refs = ArtistIdentityMatcher.extractCrossPlatformRefs(
                text = rawDescription,
                key = key,
                soundCloudPermalink = permalink,
            )
            val reportedTracks = if (user.has("track_count") && !user.isNull("track_count")) {
                user.optInt("track_count", -1)
            } else -1
            if (reportedTracks == 0) {
                return ArtistCatalogProbeResult.ConfirmedEmpty(
                    key = key,
                    artist = artist,
                    description = description,
                    aliases = aliases,
                    crossPlatformRefs = refs,
                )
            }
            val topRows = try {
                collection(apiJson("users/${key.id}/toptracks", mapOf("limit" to "8"))).mapNotNull(::parseTrack)
            } catch (error: SourceFailure) {
                if (error.httpCode !in setOf(404, 405)) throw error
                emptyList()
            }
            val playable = topRows.ifEmpty {
                collection(apiJson("users/${key.id}/tracks", mapOf("limit" to "8", "linked_partitioning" to "true")))
                    .mapNotNull(::parseTrack)
            }.distinctBy { it.id }
            if (playable.isEmpty()) {
                ArtistCatalogProbeResult.ConfirmedEmpty(
                    key = key,
                    artist = artist,
                    description = description,
                    aliases = aliases,
                    crossPlatformRefs = refs,
                )
            } else {
                ArtistCatalogProbeResult.Available(
                    key = key,
                    artist = artist,
                    trackCount = maxOf(playable.size, reportedTracks),
                    sampleTracks = playable.take(12).map { ArtistTrackSignature(it.title, it.album, it.artist) },
                    sampleReleases = playable.mapNotNull { it.album.takeIf(String::isNotBlank) }.distinct(),
                    description = description,
                    aliases = aliases,
                    crossPlatformRefs = refs,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            classifyArtistProbeFailure(key, error)
        }
    }

    internal suspend fun artistTracks(key: CatalogKey): List<Track> = collectionAt("users/${key.id}/tracks")
        .sortedByDescending { it.optLong("playback_count") }.mapNotNull(::parseTrack).distinctBy { it.id }

    internal suspend fun artistReleases(key: CatalogKey): List<CatalogAlbum> {
        val rows = try { collectionAt("users/${key.id}/albums") }
        catch (error: SourceFailure) {
            if (error.httpCode !in setOf(404, 405)) throw error
            collectionAt("users/${key.id}/playlists")
        }
        return rows.filter { it.optText("user_id").ifBlank { it.optJSONObject("user")?.optText("id").orEmpty() } == key.id }
            .mapNotNull(SoundCloudCatalog::album).distinctBy { it.key }
    }

    private suspend fun collectionAt(path: String, limit: Int = Int.MAX_VALUE): List<JSONObject> {
        val result = mutableListOf<JSONObject>()
        val seen = mutableSetOf<Pair<String, String>>()
        var pagination = emptyMap<String, String>()
        do {
            val response = apiJson(path, mapOf("limit" to "50", "linked_partitioning" to "true") + pagination)
            result += collection(response)
            if (result.size >= limit) break
            val next = (response as? JSONObject)?.optText("next_href").orEmpty()
            if (next.isEmpty()) break
            val url = soundCloudEndpoint(next)
            val parameter = listOf("cursor", "offset").firstNotNullOfOrNull { name -> url.queryParameter(name)?.let { name to it } }
            if (url.encodedPath != "/$path" || parameter == null || !seen.add(parameter))
                throw SourceFailure("SoundCloud не вернул продолжение списка")
            if (seen.size > 30) break
            pagination = mapOf(parameter)
        } while (true)
        return result
    }

    internal suspend fun albumPage(key: CatalogKey): AlbumPage {
        val release = api("playlists/${key.id}", mapOf("show_tracks" to "true"))
        val album = SoundCloudCatalog.album(release)?.takeIf { it.key == key }
            ?: throw SourceFailure("SoundCloud не подтвердил выбранный релиз")
        return AlbumPage(album, playlistTracks(release, key.id, album.trackCount, album.title, album.artwork).tracks)
    }

    internal suspend fun playlist(url: String, onExtracted: (Int) -> Unit = {}): ParsedPlaylistPreview {
        val release = try {
            api("resolve", mapOf("url" to url, "show_tracks" to "true"))
        } catch (error: SourceFailure) {
            if (error.httpCode != 404) throw error
            // SoundCloud also returns 404 for playlists unavailable to a guest.
            throw SourceFailure(
                "Плейлист SoundCloud не найден или закрыт. Проверьте, что он общедоступен, и скопируйте новую ссылку.",
                error.httpCode,
            ).also { it.initCause(error) }
        }
        val id = release.optText("id")
        if (release.optText("kind") != "playlist" || !id.matches(Regex("[0-9]{1,24}")))
            throw SourceFailure("Ссылка SoundCloud не ведёт на плейлист")
        val title = release.optText("title").ifBlank { "Плейлист SoundCloud" }
        val count = release.optInt("track_count").takeIf { it > 0 }
        val artwork = SoundCloudCatalog.artwork(release.optText("artwork_url"))
        val tracks = playlistTracks(release, id, count, "", artwork, CatalogImportController.MAX_ITEMS,
            onExtracted, retainUnavailable = true)
        val preview = playlistPreview("soundcloud", title, tracks.tracks.map(Track::asCatalogTrack), count,
            coverUrl = artwork, author = release.optJSONObject("user")?.optText("username").orEmpty())
        val unavailable = tracks.unavailable
        if (unavailable == 0) return preview
        val availability = "Для части плейлиста ($unavailable из ${preview.tracks.size}) нет полной записи SoundCloud. При воспроизведении Soneth попробует подобрать доступную версию."
        return preview.copy(warning = listOfNotNull(preview.warning, availability).joinToString("\n"))
    }

    private data class PlaylistTracks(val tracks: List<Track>, val unavailable: Int)

    private suspend fun playlistTracks(release: JSONObject, id: String, count: Int?, title: String, artwork: String,
        limit: Int = Int.MAX_VALUE, onExtracted: (Int) -> Unit = {}, retainUnavailable: Boolean = false): PlaylistTracks {
        val embedded = release.optJSONArray("tracks")?.objects()
        val rows = embedded.orEmpty().take(limit)
        val missing = rows.filterNot { it.has("streamable") }.map { it.optText("id") }
            .filter { CatalogKey("soundcloud", it).isValid(CatalogKind.ALBUM) }.distinct()
        val resolved = missing.chunked(50).flatMap { ids ->
            try {
                collection(apiJson("tracks", mapOf("ids" to ids.joinToString(","))))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        }.associateBy { it.optText("id") }
        val seen = hashSetOf<String>()
        var unavailable = 0
        val tracks = buildList {
            for (row in rows) {
                val metadata = resolved[row.optText("id")] ?: row
                val direct = parseTrack(metadata)
                val candidate = direct ?: if (retainUnavailable) parseTrack(metadata, retainUnavailable = true) else null
                val track = candidate ?: continue
                val imported = if (retainUnavailable) {
                    publicPlaylistTrack(track, metadata) ?: continue
                } else track
                if (!seen.add(imported.id)) continue
                if (direct == null) unavailable++
                add(imported.copy(album = title, coverUrl = imported.coverUrl.ifBlank { artwork }))
                onExtracted(seen.size)
            }
        }
        return PlaylistTracks(tracks, unavailable)
    }

    // Playlist import preserves public metadata even if this provider has no full playable recording.
    // Only canonical public track pages are stored; sharing credentials never enter the library.
    private fun publicPlaylistTrack(track: Track, metadata: JSONObject): Track? {
        val link = track.sourceUrl.toHttpUrlOrNull() ?: return null
        if (metadata.optText("sharing").equals("private", ignoreCase = true) ||
            !track.sourceId.matches(Regex("[0-9]{1,24}")) || track.title.isBlank() ||
            !link.isHttps || link.port != 443 || link.username.isNotEmpty() || link.password.isNotEmpty() ||
            link.host !in setOf("soundcloud.com", "www.soundcloud.com") ||
            link.pathSegments.count { it.isNotBlank() } != 2 || link.queryParameter("secret_token") != null
        ) return null
        return track.copy(sourceUrl = link.newBuilder().query(null).fragment(null).build().toString())
    }

    private fun collection(value: Any?): List<JSONObject> = when (value) {
        is JSONArray -> value.objects()
        is JSONObject -> value.optJSONArray("collection")?.objects()
            ?: throw SourceFailure("SoundCloud не вернул список результатов")
        else -> throw SourceFailure("SoundCloud вернул неизвестный формат данных")
    }
    suspend fun search(query:String):List<Track> = withContext(Dispatchers.IO) {
        val key=query.trim().take(200).lowercase(Locale.ROOT)
        lock.withLock {searchCache[key]?.takeIf {it.expiresAt>System.currentTimeMillis()}?.tracks}?.let {return@withContext it}
        val tracks=collection(apiJson("search/tracks",mapOf("q" to query.trim().take(200),"limit" to "25")))
            .mapNotNull(::parseTrack).distinctBy {it.id}
        lock.withLock {
            searchCache[key]=SearchCacheEntry(tracks,System.currentTimeMillis()+300_000)
            while(searchCache.size>300)searchCache.remove(searchCache.keys.first())
        }
        tracks
    }
    suspend fun related(trackId:String):List<Track> = withContext(Dispatchers.IO) {
        val cleanId=trackId.trim()
        if(!cleanId.matches(Regex("[0-9]{1,24}")))return@withContext emptyList()
        val key="related:$cleanId"
        lock.withLock {searchCache[key]?.takeIf {it.expiresAt>System.currentTimeMillis()}?.tracks}?.let {return@withContext it}
        val tracks=collection(apiJson("tracks/$cleanId/related",mapOf("limit" to "25")))
            .mapNotNull(::parseTrack).distinctBy {it.id}
        lock.withLock {
            searchCache[key]=SearchCacheEntry(tracks,System.currentTimeMillis()+300_000)
            while(searchCache.size>300)searchCache.remove(searchCache.keys.first())
        }
        tracks
    }
    internal suspend fun renditions(track: Track, quality: String, preferHls: Boolean = false): List<SoundCloudRendition> {
        val requestedId = track.sourceId.trim()
        val data = api("tracks/$requestedId")
        val returnedId = data.optText("id").trim()
        if (returnedId.isNotEmpty() && returnedId != requestedId) {
            throw DeterministicAudioDefect("SoundCloud вернул метаданные другой записи")
        }
        soundCloudPolicyFailure(data)?.let { throw SourceFailure(it) }
        if (!data.optBoolean("streamable", true)) {
            throw SourceFailure("SoundCloud отключил стриминг для этой записи")
        }
        val transcodings = data.optJSONObject("media")?.optJSONArray("transcodings")?.objects().orEmpty()
        val trackAuthorization = data.optText("track_authorization").takeIf(String::isNotBlank)
        val renditions = soundCloudRenditionCandidates(transcodings, quality, preferHls, trackAuthorization)
        if (renditions.isEmpty()) throw SourceFailure(soundCloudFormatFailure(transcodings))
        return renditions
    }

    internal suspend fun resolve(rendition: SoundCloudRendition): ResolvedStream {
        val baseEndpoint = soundCloudEndpoint(rendition.endpoint)
        return withClientIdRetry { requestedId ->
            val endpoint = baseEndpoint.newBuilder()
                .setQueryParameter("client_id", requestedId)
                .apply {
                    if (!rendition.trackAuthorization.isNullOrBlank()) {
                        setQueryParameter("track_authorization", rendition.trackAuthorization)
                    }
                }
                .build()
            val url = sourceObject(network.getWithoutRedirects(endpoint.toString())).optText("url")
            MediaUrlPolicy.requireAccepted("soundcloud", url)
            ResolvedStream(url, rendition.mimeType, streamExpiry(url))
        }
    }

    /** Re-resolves the same rendition on transient 401/403/404/410 failures during long transfers. */
    internal suspend fun reResolve(
        track: Track,
        rendition: SoundCloudRendition,
        quality: String = "high",
        preferHls: Boolean = false,
    ): ResolvedStream {
        return try {
            resolve(rendition)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SourceFailure) {
            if (error.httpCode !in setOf(401, 403, 404, 410)) throw error
            val refreshed = renditions(track, quality, preferHls).firstOrNull { it.matches(rendition) }
                ?: throw error
            resolve(refreshed)
        }
    }

    suspend fun resolve(track: Track, quality: String = "high", forDownload: Boolean = false): ResolvedStream {
        val renditions = renditions(track, quality, !forDownload && track.mimeType.equals(SOUND_CLOUD_HLS, true))
        return resolveProviderVariants(renditions, ::resolve)
    }
}

private const val SOUND_CLOUD_HLS = "application/x-mpegURL"
internal data class SoundCloudRendition(
    val endpoint: String,
    val mimeType: String?,
    val protocol: String = if (mimeType.equals(SOUND_CLOUD_HLS, true)) "hls" else "progressive",
    val quality: String = "sq",
    val preset: String = "",
    val trackAuthorization: String? = null,
) {
    internal fun matches(other: SoundCloudRendition): Boolean =
        endpoint == other.endpoint ||
            (protocol == other.protocol && quality == other.quality &&
                (preset.isBlank() || other.preset.isBlank() || preset == other.preset))
}

internal fun soundCloudEndpoint(raw:String):HttpUrl {
    val url=raw.toHttpUrlOrNull()
    if(url==null || !url.isHttps || url.port!=443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.host !in setOf("api.soundcloud.com","api-v2.soundcloud.com"))
        throw SourceFailure("SoundCloud вернул неподдерживаемый адрес потока")
    return url
}

internal fun soundCloudTranscoding(items:List<JSONObject>,mimeType:String,quality:String="high"):JSONObject {
    val protocol=if(mimeType.equals(SOUND_CLOUD_HLS,true))"hls" else "progressive"
    return soundCloudFormats(items, protocol, quality).firstOrNull()
        ?: if (items.isNotEmpty() && items.all(::soundCloudDrmFormat))
            throw SourceFailure(soundCloudFormatFailure(items))
        else throw SoundCloudFormatUnavailable(soundCloudFormatFailure(items))
}

private fun soundCloudDesiredQuality(quality: String): String =
    if (quality == "high") "hq" else "sq"

private fun soundCloudQualityMismatch(item: JSONObject, quality: String): Int =
    if (item.optText("quality", "sq").equals(soundCloudDesiredQuality(quality), ignoreCase = true)) 0 else 1

private fun soundCloudFormats(items: List<JSONObject>, protocol: String, quality: String): List<JSONObject> =
    items.filter {
        it.optJSONObject("format")?.optText("protocol").equals(protocol, ignoreCase = true) && soundCloudFullAudio(it)
    }.sortedBy { soundCloudQualityMismatch(it, quality) }

private fun soundCloudPresetRank(preset: String, quality: String): Int {
    val normalized = preset.lowercase(Locale.ROOT)
    val rank = when {
        "aac_256" in normalized -> 0
        "aac_160" in normalized -> 1
        "mp3" in normalized -> 2
        "opus" in normalized -> 3
        else -> 4
    }
    return if (quality == "dataSaver") when {
        "opus" in normalized -> 0
        "mp3" in normalized -> 1
        "aac_160" in normalized -> 2
        "aac_256" in normalized -> 3
        else -> 4
    } else rank
}

private fun soundCloudRenditionCandidates(
    items: List<JSONObject>,
    quality: String,
    preferHls: Boolean,
    trackAuthorization: String? = null,
): List<SoundCloudRendition> {
    val ordered = items.filter { soundCloudFullAudio(it) && it.optText("url").isNotBlank() }
        .sortedWith(
            compareBy<JSONObject>(
                { soundCloudQualityMismatch(it, quality) },
                {
                    val protocol = it.optJSONObject("format")?.optText("protocol").orEmpty().lowercase(Locale.ROOT)
                    if (preferHls) (if (protocol == "hls") 0 else 1) else (if (protocol == "progressive") 0 else 1)
                },
                { soundCloudPresetRank(it.optText("preset"), quality) },
            )
        )
    val perProtocol = mutableMapOf<String, Int>()
    val seenEndpoints = hashSetOf<String>()
    val result = mutableListOf<SoundCloudRendition>()
    for (item in ordered) {
        val url = item.optText("url")
        val protocol = item.optJSONObject("format")?.optText("protocol").orEmpty().lowercase(Locale.ROOT)
        val count = perProtocol[protocol] ?: 0
        if (count >= 2 || !seenEndpoints.add(url)) continue
        perProtocol[protocol] = count + 1
        result += SoundCloudRendition(
            endpoint = url,
            mimeType = if (protocol == "hls") SOUND_CLOUD_HLS else null,
            protocol = protocol,
            quality = item.optText("quality", "sq").lowercase(Locale.ROOT).ifBlank { "sq" },
            preset = item.optText("preset").lowercase(Locale.ROOT),
            trackAuthorization = trackAuthorization,
        )
    }
    return result
}

private const val SOUND_CLOUD_PREVIEW = "SoundCloud предоставляет только превью этой записи"

private fun soundCloudPolicyFailure(item: JSONObject): String? = when {
    item.optText("policy").equals("SNIP", ignoreCase = true) || item.optBoolean("snipped") -> SOUND_CLOUD_PREVIEW
    item.optText("policy").equals("BLOCK", ignoreCase = true) -> "SoundCloud ограничил доступ к этой записи"
    else -> null
}

private fun soundCloudPreviewFormat(item: JSONObject): Boolean =
    item.optBoolean("snipped") || "snip" in item.optText("preset").lowercase(Locale.ROOT)

private fun soundCloudFullAudio(item: JSONObject): Boolean =
    !soundCloudPreviewFormat(item) && !soundCloudDrmFormat(item) &&
        item.optJSONObject("format")?.optText("protocol")?.lowercase(Locale.ROOT) in setOf("progressive", "hls")

internal class SoundCloudFormatUnavailable(message: String) : SourceFailure(message)

/**
 * Why no format of the track can be played.
 *
 * A track whose only formats are common-encryption ones is not a "changed
 * format": it is protected, and the app cannot decode it. The message says
 * so instead of sending the user back to the search.
 */
internal fun soundCloudFormatFailure(items:List<JSONObject>):String {
    val drm=items.isNotEmpty() && items.all {soundCloudDrmFormat(it)}
    return when {
        drm -> "Трек защищён DRM и не может быть воспроизведён"
        items.isNotEmpty() && items.all { soundCloudPreviewFormat(it) || soundCloudDrmFormat(it) } -> SOUND_CLOUD_PREVIEW
        else -> "SoundCloud изменил формат записи. Найдите трек в поиске заново"
    }
}

/** A `ctr-`, `cbc-`, `encrypt`, or `drm` protocol or preset indicates protected media. */
internal fun soundCloudDrmFormat(item: JSONObject): Boolean {
    val protocol = item.optJSONObject("format")?.optText("protocol")?.lowercase(Locale.ROOT).orEmpty()
    val preset = item.optText("preset").lowercase(Locale.ROOT)
    return listOf(protocol, preset).any { value ->
        value.startsWith("ctr-") || value.startsWith("cbc-") || "encrypt" in value || "drm" in value
    }
}

/** Experimental internal API: playability is checked; no anonymous playback guarantee. */
class InnerTubeClient(private val network:MusicNetwork) {
    private val lock=Mutex()
    private val searchCache=LinkedHashMap<String,SearchCacheEntry>(20,.75f,true)
    private val mediaResolver = YouTubeMediaResolver(network)
    private fun webContext(visitorData: String? = null) = JSONObject().put(
        "client",
        JSONObject()
            .put("clientName", "WEB_REMIX")
            .put("clientVersion", "1.20261014.01.00")
            .put("hl", "ru")
            .put("gl", "US")
            .apply { if (!visitorData.isNullOrBlank()) put("visitorData", visitorData) },
    )

    private suspend fun musicRequest(endpoint: String, body: JSONObject, continuation: String? = null): JSONObject {
        val url = "https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false"
        val visitorData = mediaResolver.currentVisitorData()
        val payload = if (continuation != null) {
            JSONObject()
                .put("context", webContext(visitorData))
                .put("continuation", continuation)
        } else {
            body.put("context", webContext(visitorData))
        }
        val headers = buildMap {
            put("User-Agent", YouTubeClientProfile.WEB_REMIX.userAgent)
            put("X-YouTube-Client-Name", "67")
            put("X-YouTube-Client-Version", "1.20261014.01.00")
            put("Origin", "https://music.youtube.com")
            put("Referer", "https://music.youtube.com/")
            if (!visitorData.isNullOrBlank()) put("X-Goog-Visitor-Id", visitorData)
        }
        return network.post(url, payload, headers).also { response ->
            mediaResolver.recordVisitorData(response)
        }
    }

    internal suspend fun searchCatalog(query: String, kind: CatalogKind): List<CatalogHit> {
        val data = musicRequest("search", JSONObject().put("query", query).put("params", YouTubeCatalog.searchParams(kind)))
        return YouTubeCatalog.search(data, kind)
    }

    internal suspend fun searchMusicPage(query: String, kind: CatalogKind?, cursor: String?): SearchPage<MusicSearchHit> {
        val params = kind?.let(YouTubeCatalog::searchParams) ?: "EgWKAQIIAWoMEA4QChADEAQQCRAF"
        val body = JSONObject().put("query", query).put("params", params)
        return YouTubeCatalog.searchPage(musicRequest("search", body, cursor), kind, continuing = cursor != null)
    }

    internal suspend fun artistPage(key: CatalogKey): YouTubeArtistPage {
        val artist = YouTubeCatalog.artist(musicRequest("browse", JSONObject().put("browseId", key.id)), key)
        val browse = artist.topSongs ?: return artist
        // The short shelf often omits durations; the associated top-songs playlist
        // includes them. A slow or unavailable supplement leaves the shelf usable.
        val more = try {
            withTimeoutOrNull(5_000) {
                val body = JSONObject().put("browseId", browse.id)
                if (browse.params.isNotBlank()) body.put("params", browse.params)
                YouTubeCatalog.artistSongs(musicRequest("browse", body), artist.profile.artist)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        }
        val extra = more?.rows.orEmpty()
        val byId = extra.associateBy { it.id }
        val tracks = artist.profile.tracks.map { track ->
            val detail = byId[track.id]
            if (track.durationMs == 0L && detail != null) track.copy(durationMs = detail.durationMs) else track
        }
        return artist.copy(profile = artist.profile.copy(tracks = (tracks + extra.take(25)).distinctBy { it.id }), songsPage = more)
    }

    internal suspend fun probeArtist(key: CatalogKey): ArtistCatalogProbeResult = try {
        val parsed = YouTubeCatalog.artist(musicRequest("browse", JSONObject().put("browseId", key.id)), key)
        val releases = parsed.releases.map { it.title }.filter(String::isNotBlank).distinct()
        val description = parsed.profile.description
        val refs = ArtistIdentityMatcher.extractCrossPlatformRefs(description, key = key)
        var tracks = parsed.profile.tracks
        if (tracks.isEmpty() && parsed.topSongs != null) {
            val browse = parsed.topSongs
            val body = JSONObject().put("browseId", browse.id)
            if (browse.params.isNotBlank()) body.put("params", browse.params)
            tracks = try {
                YouTubeCatalog.artistSongs(musicRequest("browse", body), parsed.profile.artist).rows
            } catch (error: SourceFailure) {
                if (error.httpCode in setOf(404, 410)) emptyList() else throw error
            }
        }
        if (tracks.isEmpty()) {
            ArtistCatalogProbeResult.ConfirmedEmpty(
                key = key,
                artist = parsed.profile.artist,
                sampleReleases = releases,
                description = description,
                crossPlatformRefs = refs,
            )
        } else {
            ArtistCatalogProbeResult.Available(
                key = key,
                artist = parsed.profile.artist,
                trackCount = tracks.size,
                sampleTracks = tracks.take(12).map { ArtistTrackSignature(it.title, it.album, it.artist) },
                sampleReleases = releases,
                description = description,
                crossPlatformRefs = refs,
            )
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        classifyArtistProbeFailure(key, error)
    }

    internal suspend fun artistTracks(artist: YouTubeArtistPage): List<Track> {
        val browse = artist.topSongs ?: return artist.profile.tracks
        val body = JSONObject().put("browseId", browse.id)
        if (browse.params.isNotBlank()) body.put("params", browse.params)
        val first = artist.songsPage ?: YouTubeCatalog.artistSongs(musicRequest("browse", body), artist.profile.artist)
        val tracks = collectPages(first) { token ->
            YouTubeCatalog.artistSongs(musicRequest("browse", body, token), artist.profile.artist, continuing = true)
        }
        return (tracks + artist.profile.tracks).distinctBy { it.id }
    }

    internal suspend fun artistReleases(artist: YouTubeArtistPage): List<CatalogAlbum> {
        val releases = artist.releases.toMutableList()
        var failure: Exception? = null
        for ((id, params) in artist.discography) {
            try {
                withTimeoutOrNull(5_000) {
                    val body = JSONObject().put("browseId", id).put("params", params)
                    val first = YouTubeCatalog.discography(musicRequest("browse", body), artist.profile.artist, false)
                    collectPages(first) { token ->
                        YouTubeCatalog.discography(musicRequest("browse", body, token), artist.profile.artist, true)
                    }
                }?.let(releases::addAll) ?: run { failure = SourceFailure("YouTube Music не ответил вовремя") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error
            }
        }
        if (releases.isEmpty()) failure?.let { throw it }
        return releases.distinctBy { it.key }
    }

    internal suspend fun albumPage(key: CatalogKey): AlbumPage {
        val body = JSONObject().put("browseId", key.id)
        val (album, first) = YouTubeCatalog.album(musicRequest("browse", body), key)
        val tracks = collectPages(first) { token ->
            YouTubeCatalog.albumContinuation(musicRequest("browse", body, token), album)
        }.distinctBy { it.id }
        return AlbumPage(album.copy(trackCount = album.trackCount ?: tracks.size), tracks)
    }

    internal suspend fun playlist(id: String, onExtracted: (Int) -> Unit = {}): ParsedPlaylistPreview {
        val body = JSONObject().put("browseId", "VL${id.removePrefix("VL")}")
        val (title, count, first, cover, author) = YouTubeCatalog.playlist(musicRequest("browse", body))
        val limit = CatalogImportController.MAX_ITEMS
        val extracted = hashSetOf<String>()
        fun report(page: YouTubePage<Track>): YouTubePage<Track> = page.also {
            it.rows.forEach { track -> if (extracted.add(track.id)) onExtracted(extracted.size) }
        }
        val tracks = collectPages(report(first), limit + 1) { token ->
            report(YouTubeCatalog.playlistContinuation(musicRequest("browse", body, token)))
        }.distinctBy { it.id }
        return playlistPreview("youtube", title, tracks.map(Track::asCatalogTrack), count, coverUrl = cover, author = author)
    }

    private suspend fun <T> collectPages(first: YouTubePage<T>, limit: Int = Int.MAX_VALUE, load: suspend (String) -> YouTubePage<T>): List<T> {
        val rows = first.rows.toMutableList()
        val seen = mutableSetOf<String>()
        var next = first.next
        while (next != null && rows.size < limit) {
            if (!seen.add(next) || seen.size > 30) break
            val page = load(next)
            rows += page.rows
            next = page.next
        }
        return rows
    }
    suspend fun search(query:String):List<Track> = withContext(Dispatchers.IO) {
        val key=query.trim().take(200).lowercase(Locale.ROOT)
        lock.withLock {searchCache[key]?.takeIf {it.expiresAt>System.currentTimeMillis()}?.tracks}?.let {return@withContext it}
        val searchContext=webContext()
        val data=network.post("https://music.youtube.com/youtubei/v1/search",JSONObject().put("context",searchContext).put("query",query))
        val tracks=linkedMapOf<String,Track>()
        var visited=0
        fun visit(value:Any?,depth:Int=0) {
            if(depth>40 || visited++>50_000)return
            when(value) {
                is JSONObject -> {
                    YouTubeCatalog.searchTrack(value)?.let { track ->
                        val previous = tracks[track.id]
                        if (previous == null || (previous.durationMs == 0L && track.durationMs > 0L)) {
                            tracks[track.id] = track
                        }
                    }
                    value.keys().forEach { visit(value.opt(it),depth+1) }
                }
                is JSONArray -> (0 until value.length()).forEach { visit(value.opt(it),depth+1) }
            }
        }
        visit(data)
        tracks.values.take(30).also {result->lock.withLock {
            searchCache[key]=SearchCacheEntry(result,System.currentTimeMillis()+300_000)
            while(searchCache.size>300)searchCache.remove(searchCache.keys.first())
        }}
    }
    /** Riff ytMixTracks: query YouTube Music radio queue (`RDAMVM<videoId>`) for related recordings. */
    suspend fun related(videoId:String):List<Track> = withContext(Dispatchers.IO) {
        val cleanId=videoId.trim()
        if(!cleanId.matches(Regex("[A-Za-z0-9_-]{11}")))return@withContext emptyList()
        val key="related:$cleanId"
        lock.withLock {searchCache[key]?.takeIf {it.expiresAt>System.currentTimeMillis()}?.tracks}?.let {return@withContext it}
        val nextContext=webContext()
        val body=JSONObject().put("context",nextContext).put("videoId",cleanId)
            .put("playlistId","RDAMVM$cleanId").put("isAudioOnly",true)
        val data=network.post("https://music.youtube.com/youtubei/v1/next?prettyPrint=false",body)
        val contents=data.optJSONObject("contents")
            ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
            ?.optJSONObject("tabbedRenderer")
            ?.optJSONObject("watchNextTabbedResultsRenderer")
            ?.optJSONArray("tabs")?.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("musicQueueRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("playlistPanelRenderer")
            ?.optJSONArray("contents")?.objects().orEmpty()
        val tracks=linkedMapOf<String,Track>()
        for(wrap in contents) {
            val panel=wrap.optJSONObject("playlistPanelVideoRenderer") ?: continue
            val id=panel.optText("videoId")
            if(id==cleanId || !id.matches(Regex("[A-Za-z0-9_-]{11}")))continue
            val title=panel.optJSONObject("title")?.optJSONArray("runs")?.objects().orEmpty()
                .joinToString("") {it.optText("text")}.trim()
            if(title.isBlank())continue
            val artistRuns=(panel.optJSONObject("longBylineText") ?: panel.optJSONObject("shortBylineText"))
                ?.optJSONArray("runs")?.objects().orEmpty()
            val artist=RiffTrackIdentity.stripYoutubeTopic(youtubeArtist(artistRuns)).ifBlank {"Неизвестный исполнитель"}
            val durationMs=parseYouTubeDurationMs(panel.optJSONObject("lengthText")?.optJSONArray("runs")?.objects().orEmpty()
                .joinToString("") {it.optText("text")})
            val thumb=panel.optJSONObject("thumbnail")?.optJSONArray("thumbnails")?.objects()
                ?.lastOrNull()?.optText("url")?.takeIf {it.startsWith("https://")}
                ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
            tracks[id]=Track("youtube:$id",title,artist,durationMs=durationMs,source="youtube",sourceId=id,
                sourceUrl="https://music.youtube.com/watch?v=$id",coverUrl=thumb)
        }
        tracks.values.take(30).also {result->lock.withLock {
            searchCache[key]=SearchCacheEntry(result,System.currentTimeMillis()+300_000)
            while(searchCache.size>300)searchCache.remove(searchCache.keys.first())
        }}
    }
    internal suspend fun singleVideoPlaylist(id: String): ParsedPlaylistPreview {
        val url = "https://www.youtube.com/oembed".toHttpUrl().newBuilder()
            .addQueryParameter("url", "https://www.youtube.com/watch?v=$id")
            .addQueryParameter("format", "json").build()
        val details = try {
            sourceObject(network.getWithoutRedirects(url.toString(), 64 * 1024))
        } catch (error: SourceFailure) {
            if (error.httpCode in setOf(401, 403, 404)) throw SourceFailure("Видео YouTube недоступно для импорта", error.httpCode)
            throw error
        }
        val title = details.optText("title").ifBlank { throw SourceFailure("YouTube не вернул название видео") }
        val meta = mediaResolver.resolveVideoMetadata(id)
        if (meta.isLiveOrUpcoming) throw SourceFailure(streamVerdictMessage(StreamVerdict.Live))
        val cover = details.optText("thumbnail_url").takeIf { it.startsWith("https://") }
            ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
        val track = CatalogTrack("youtube", id, title,
            listOf(RiffTrackIdentity.stripYoutubeTopic(details.optText("author_name")).ifBlank { "Неизвестный исполнитель" }),
            durationMs = meta.durationMs,
            coverUrl = cover, pageUrl = "https://music.youtube.com/watch?v=$id")
        return playlistPreview("youtube", title, listOf(track))
    }

    suspend fun resolve(track:Track,quality:String="high"):ResolvedStream =
        mediaResolver.resolve(track, quality)

    internal suspend fun resolveCandidates(
        track: Track,
        quality: String = "high",
        excludedIdentities: Set<String> = emptySet(),
    ): List<ResolvedStream> = mediaResolver.resolveCandidates(track, quality, excludedIdentities)
}

internal fun youtubeArtist(runs:List<JSONObject>):String = YouTubeCatalog.artistFromRuns(runs)

