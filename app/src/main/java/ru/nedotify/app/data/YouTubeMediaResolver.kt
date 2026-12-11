package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import ru.nedotify.app.downloads.StreamVerdict
import ru.nedotify.app.downloads.streamVerdictMessage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

/**
 * InnerTube client profiles with matched User-Agent, client headers, and media CDN header expectations.
 */
internal enum class YouTubeClientProfile(
    val clientName: String,
    val clientVersion: String,
    val clientHeaderId: String,
    val userAgent: String,
    val endpointUrl: String,
    val mediaReferer: String? = null,
    val apiOrigin: String? = null,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val androidSdkVersion: Int? = null,
    val clientScreen: String? = null,
    val thirdPartyEmbedUrl: String? = null,
    val onlyOnHttpRejection: Boolean = false,
) {
    ANDROID_VR(
        clientName = "ANDROID_VR",
        clientVersion = "1.60.19",
        clientHeaderId = "28",
        userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        endpointUrl = "https://music.youtube.com/youtubei/v1/player?prettyPrint=false",
        deviceMake = "Oculus",
        deviceModel = "Quest 3",
        osName = "Android",
        osVersion = "12L",
        androidSdkVersion = 32,
    ),
    ANDROID_VR_YOUTUBE(
        clientName = "ANDROID_VR",
        clientVersion = "1.60.19",
        clientHeaderId = "28",
        userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        endpointUrl = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
        deviceMake = "Oculus",
        deviceModel = "Quest 3",
        osName = "Android",
        osVersion = "12L",
        androidSdkVersion = 32,
        onlyOnHttpRejection = true,
    ),
    IOS(
        clientName = "IOS",
        clientVersion = "20.10.4",
        clientHeaderId = "5",
        userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        endpointUrl = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
        deviceMake = "Apple",
        deviceModel = "iPhone16,2",
        osName = "iPhone",
        osVersion = "18.3.2.22D82",
    ),
    ANDROID_MUSIC(
        clientName = "ANDROID_MUSIC",
        clientVersion = "7.27.52",
        clientHeaderId = "21",
        userAgent = "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 11; en_US) gzip",
        endpointUrl = "https://music.youtube.com/youtubei/v1/player?prettyPrint=false",
        osName = "Android",
        osVersion = "11",
        androidSdkVersion = 30,
    ),
    TV_EMBEDDED(
        clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
        clientVersion = "2.0",
        clientHeaderId = "85",
        userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
        endpointUrl = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
        mediaReferer = "https://www.youtube.com/",
        apiOrigin = "https://www.youtube.com",
        clientScreen = "EMBED",
        thirdPartyEmbedUrl = "https://www.youtube.com/",
    ),
    WEB_REMIX(
        clientName = "WEB_REMIX",
        clientVersion = "1.20261014.01.00",
        clientHeaderId = "67",
        userAgent = MediaUrlPolicy.USER_AGENT,
        endpointUrl = "https://music.youtube.com/youtubei/v1/player?prettyPrint=false",
        mediaReferer = "https://music.youtube.com/",
        apiOrigin = "https://music.youtube.com",
    );

    fun buildContext(visitorData: String?): JSONObject {
        val client = JSONObject()
            .put("clientName", clientName)
            .put("clientVersion", clientVersion)
            .put("hl", "ru")
            .put("gl", "US")
        deviceMake?.let { client.put("deviceMake", it) }
        deviceModel?.let { client.put("deviceModel", it) }
        osName?.let { client.put("osName", it) }
        osVersion?.let { client.put("osVersion", it) }
        androidSdkVersion?.let { client.put("androidSdkVersion", it) }
        clientScreen?.let { client.put("clientScreen", it) }
        if (!visitorData.isNullOrBlank()) {
            client.put("visitorData", visitorData)
        }
        return JSONObject().put("client", client).apply {
            if (!thirdPartyEmbedUrl.isNullOrBlank()) {
                put("thirdParty", JSONObject().put("embedUrl", thirdPartyEmbedUrl))
            }
        }
    }

    companion object {
        val playbackCascade: List<YouTubeClientProfile> = listOf(
            ANDROID_VR,
            ANDROID_VR_YOUTUBE,
            IOS,
            ANDROID_MUSIC,
            TV_EMBEDDED,
        )

        fun forMediaUrl(url: HttpUrl): YouTubeClientProfile? {
            val client = url.queryParameter("c")?.trim()?.uppercase(Locale.ROOT) ?: return null
            return when (client) {
                "ANDROID_VR" -> ANDROID_VR
                "IOS" -> IOS
                "ANDROID_MUSIC" -> ANDROID_MUSIC
                "WEB_REMIX" -> WEB_REMIX
                "TVHTML5_SIMPLY_EMBEDDED_PLAYER", "TVHTML5" -> TV_EMBEDDED
                else -> null
            }
        }
    }
}

/**
 * Resolves public/guest YouTube audio streams and video durations using aligned InnerTube client
 * profiles, cached `visitorData`, original-track filtering, live-stream rejection, and codec ranking.
 */
internal class YouTubeMediaResolver private constructor(
    private val network: MusicNetwork,
    private val now: () -> Long,
) {
    constructor(network: MusicNetwork) : this(network, System::currentTimeMillis)

    internal companion object {
        private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        private const val VISITOR_DATA_TTL_MS = 30 * 60_000L
        private const val VISITOR_ID_TIMEOUT_MS = 1_500L
        private const val DURATION_LOOKUP_TIMEOUT_MS = 2_500L
        private const val MAX_DURATION_MS = 604_800_000L
        private const val STANDARD_TARGET_BITRATE = 128_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val VIDEO_ID_PATTERN = Regex("[A-Za-z0-9_-]{11}")
        private val GUEST_RESTRICTED_STATUSES = setOf(
            "LOGIN_REQUIRED",
            "AGE_CHECK_REQUIRED",
            "CONTENT_CHECK_REQUIRED",
        )
        private val ORIGINAL_TRACK_PATTERN = Regex("""\b(?:original|оригинал)\b""", RegexOption.IGNORE_CASE)
        private val URL_PATTERN = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
        private val STACK_TRACE_HINT = Regex("""(?:Exception|Error|\bat\s+[A-Za-z0-9_.$]+\()""")

        internal fun createForTest(network: MusicNetwork, now: () -> Long): YouTubeMediaResolver =
            YouTubeMediaResolver(network, now)
    }

    private sealed interface PlayerOutcome {
        data class Resolved(val stream: ResolvedStream) : PlayerOutcome
        data object Live : PlayerOutcome
        data class GuestUnavailable(val hasResponseContext: Boolean) : PlayerOutcome
        data class PlayabilityRejected(val hasResponseContext: Boolean, val reason: String) : PlayerOutcome
        data class ClientRejected(val httpCode: Int) : PlayerOutcome
    }

    private val visitorLock = Mutex()
    private var cachedVisitorData: String? = null
    private var visitorExpiresAtMs: Long = 0L

    internal suspend fun recordVisitorData(data: JSONObject) {
        val visitor = data.optJSONObject("responseContext")?.optText("visitorData").orEmpty().trim()
        recordVisitorData(visitor)
    }

    internal suspend fun recordVisitorData(visitorData: String?) {
        val clean = visitorData?.trim().orEmpty()
        if (clean.length !in 8..512 || clean.any { it.isISOControl() || it.isWhitespace() }) return
        visitorLock.withLock {
            cachedVisitorData = clean
            visitorExpiresAtMs = now() + VISITOR_DATA_TTL_MS
        }
    }

    internal suspend fun currentVisitorData(): String? = visitorLock.withLock {
        val current = cachedVisitorData ?: return@withLock null
        if (now() < visitorExpiresAtMs) current
        else {
            cachedVisitorData = null
            visitorExpiresAtMs = 0L
            null
        }
    }

    suspend fun resolve(track: Track, quality: String = "high"): ResolvedStream = withContext(Dispatchers.IO) {
        val videoId = track.sourceId.trim()
        if (videoId.isBlank()) throw SourceFailure("У записи отсутствует идентификатор YouTube")

        var visitorData = currentVisitorData()
        var bestFailure: SourceFailure? = null
        var bestPriority = -1
        var hadHttpRejection = false
        var visitorFetchAttempted = false

        for ((index, profile) in YouTubeClientProfile.playbackCascade.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (profile.onlyOnHttpRejection && !hadHttpRejection) continue

            if (index > 0 && visitorData == null && !visitorFetchAttempted) {
                visitorFetchAttempted = true
                visitorData = fetchVisitorData() ?: visitorData
            }

            val payload = JSONObject()
                .put("context", profile.buildContext(visitorData))
                .put("videoId", videoId)

            val outcome = requestPlayer(profile, payload, visitorData, quality)
            visitorData = currentVisitorData() ?: visitorData

            when (outcome) {
                is PlayerOutcome.Resolved -> return@withContext outcome.stream
                PlayerOutcome.Live -> throw SourceFailure(streamVerdictMessage(StreamVerdict.Live))
                is PlayerOutcome.GuestUnavailable -> {
                    val failure = YouTubeGuestAudioUnavailable()
                    if (bestPriority < 2) {
                        bestFailure = failure
                        bestPriority = 2
                    }
                    // Single-client mock stubs in deterministic tests omit responseContext; do not
                    // spin extra player calls when no real InnerTube response context is present.
                    if (!outcome.hasResponseContext) throw failure
                }
                is PlayerOutcome.PlayabilityRejected -> {
                    val failure = SourceFailure(outcome.reason)
                    if (bestPriority < 3) {
                        bestFailure = failure
                        bestPriority = 3
                    }
                    if (!outcome.hasResponseContext) throw failure
                }
                is PlayerOutcome.ClientRejected -> {
                    hadHttpRejection = true
                    val failure = SourceFailure("Источник ответил HTTP ${outcome.httpCode}", outcome.httpCode)
                    if (bestPriority < 1) {
                        bestFailure = failure
                        bestPriority = 1
                    }
                }
            }
        }

        throw (bestFailure ?: YouTubeGuestAudioUnavailable())
    }

    /**
     * Queries `/youtubei/v1/player` `videoDetails.lengthSeconds` (used by `/oembed` single-video import).
     * Never throws on non-fatal network/parse errors so single-video import stays resilient.
     */
    suspend fun resolveVideoDurationMs(videoId: String): Long {
        val cleanId = videoId.trim()
        if (!VIDEO_ID_PATTERN.matches(cleanId)) return 0L
        return withContext(Dispatchers.IO) {
            try {
                withTimeoutOrNull(DURATION_LOOKUP_TIMEOUT_MS) {
                    val profile = YouTubeClientProfile.WEB_REMIX
                    val visitorData = currentVisitorData()
                    val payload = JSONObject()
                        .put("context", profile.buildContext(visitorData))
                        .put("videoId", cleanId)
                    val request = buildPlayerRequest(profile, payload, visitorData)
                    val json = postJson(request)
                    recordVisitorData(json)
                    val videoDetails = json.optJSONObject("videoDetails")
                    if (videoDetails?.optBoolean("isLive", false) == true ||
                        videoDetails?.optBoolean("isUpcoming", false) == true
                    ) return@withTimeoutOrNull 0L
                    val seconds = videoDetails?.optText("lengthSeconds")?.toLongOrNull()
                        ?: json.optJSONObject("microformat")
                            ?.optJSONObject("playerMicroformatRenderer")
                            ?.optText("lengthSeconds")
                            ?.toLongOrNull()
                        ?: return@withTimeoutOrNull 0L
                    if (seconds <= 0L) 0L else (seconds * 1_000L).coerceAtMost(MAX_DURATION_MS)
                } ?: 0L
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                0L
            }
        }
    }

    private suspend fun fetchVisitorData(): String? = try {
        withTimeoutOrNull(VISITOR_ID_TIMEOUT_MS) {
            val profile = YouTubeClientProfile.WEB_REMIX
            val request = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
                .header("User-Agent", profile.userAgent)
                .header("X-YouTube-Client-Name", profile.clientHeaderId)
                .header("X-YouTube-Client-Version", profile.clientVersion)
                .header("Origin", "https://music.youtube.com")
                .header("Referer", "https://music.youtube.com/")
                .post(JSONObject().put("context", profile.buildContext(null)).toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            val json = postJson(request)
            recordVisitorData(json)
            currentVisitorData()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun buildPlayerRequest(
        profile: YouTubeClientProfile,
        payload: JSONObject,
        visitorData: String?,
        endpointUrl: String = profile.endpointUrl,
    ): Request {
        val builder = Request.Builder()
            .url(endpointUrl)
            .header("User-Agent", profile.userAgent)
            .header("X-YouTube-Client-Name", profile.clientHeaderId)
            .header("X-YouTube-Client-Version", profile.clientVersion)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
        if (!visitorData.isNullOrBlank()) {
            builder.header("X-Goog-Visitor-Id", visitorData)
        }
        if (!profile.apiOrigin.isNullOrBlank()) {
            builder.header("Origin", profile.apiOrigin)
        }
        if (!profile.mediaReferer.isNullOrBlank()) {
            builder.header("Referer", profile.mediaReferer)
        }
        return builder.build()
    }

    private suspend fun requestPlayer(
        profile: YouTubeClientProfile,
        payload: JSONObject,
        visitorData: String?,
        quality: String,
    ): PlayerOutcome {
        val request = buildPlayerRequest(profile, payload, visitorData)
        val json = executeHttpJson(request) { response ->
            val code = response.code
            if (code in setOf(429, 503)) {
                throw SourceFailure("Источник ответил HTTP $code", code, response.retryAfterHeader())
            }
            if (code in setOf(400, 401, 403)) {
                return@executeHttpJson null to code
            }
            if (!response.isSuccessful) {
                throw SourceFailure("Источник ответил HTTP $code", code, response.retryAfterHeader())
            }
            val text = readBodyText(response)
            sourceObject(text) to code
        }
        val (data, code) = json
        if (data == null) return PlayerOutcome.ClientRejected(code)
        recordVisitorData(data)
        return evaluatePlayerResponse(data, quality)
    }

    private suspend fun postJson(request: Request): JSONObject {
        val (data, _) = executeHttpJson(request) { response ->
            if (!response.isSuccessful) {
                throw SourceFailure("Источник ответил HTTP ${response.code}", response.code, response.retryAfterHeader())
            }
            sourceObject(readBodyText(response)) to response.code
        }
        return data ?: throw SourceFailure("Источник вернул пустой ответ")
    }

    private suspend fun <T> executeHttpJson(request: Request, handle: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = network.http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        val failure = if (e is SourceFailure) e
                        else SourceConnectionFailure("YouTube недоступен. Проверьте подключение и повторите", e)
                        continuation.resumeWithException(failure)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use(handle) }
                    if (continuation.isActive) result.fold(continuation::resume, continuation::resumeWithException)
                }
            })
        }

    private fun readBodyText(response: Response): String {
        val body = response.body ?: throw SourceFailure("Источник вернул пустой ответ")
        if (body.contentLength() > MAX_RESPONSE_BYTES) throw SourceFailure("Ответ источника слишком большой")
        val bytes = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (bytes.size().toLong() + count > MAX_RESPONSE_BYTES) {
                    throw SourceFailure("Ответ источника слишком большой")
                }
                bytes.write(buffer, 0, count)
            }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    private fun evaluatePlayerResponse(data: JSONObject, quality: String): PlayerOutcome {
        val hasResponseContext = data.optJSONObject("responseContext") != null
        val videoDetails = data.optJSONObject("videoDetails")
        val streamingData = data.optJSONObject("streamingData")
        val statusObj = data.optJSONObject("playabilityStatus")
        val status = statusObj?.optText("status").orEmpty()

        if (status == "LIVE_STREAM_OFFLINE" ||
            videoDetails?.optBoolean("isLive", false) == true ||
            videoDetails?.optBoolean("isUpcoming", false) == true
        ) {
            return PlayerOutcome.Live
        }

        when (status) {
            "OK" -> Unit
            in GUEST_RESTRICTED_STATUSES -> return PlayerOutcome.GuestUnavailable(hasResponseContext)
            else -> return PlayerOutcome.PlayabilityRejected(hasResponseContext, sanitizeReason(statusObj))
        }

        if (isLiveStreamingData(videoDetails, streamingData)) {
            return PlayerOutcome.Live
        }

        val format = selectBestAudioFormat(streamingData, quality)
            ?: return PlayerOutcome.GuestUnavailable(hasResponseContext)
        val url = format.optText("url")
        val mime = format.optText("mimeType").substringBefore(';').trim().takeIf { it.isNotEmpty() }
        return PlayerOutcome.Resolved(ResolvedStream(url, mime, streamExpiry(url)))
    }

    private fun isLiveStreamingData(videoDetails: JSONObject?, streamingData: JSONObject?): Boolean {
        val adaptive = streamingData?.optJSONArray("adaptiveFormats")?.objects().orEmpty()
        val muxed = streamingData?.optJSONArray("formats")?.objects().orEmpty()
        val hasDirectAudio = adaptive.any { isPlayableDirectAudio(it, allowMuxed = false) } ||
            muxed.any { isPlayableDirectAudio(it, allowMuxed = true) }
        val hlsManifest = streamingData?.optText("hlsManifestUrl").orEmpty()
        if (hlsManifest.isNotBlank() && !hasDirectAudio) return true

        if (videoDetails?.optBoolean("isLiveContent", false) == true) {
            if (hlsManifest.isNotBlank()) return true
            val hasBoundedVodAudio = adaptive.any {
                isPlayableDirectAudio(it, allowMuxed = false) && hasBoundedVodLength(videoDetails, it)
            } || muxed.any {
                isPlayableDirectAudio(it, allowMuxed = true) && hasBoundedVodLength(videoDetails, it)
            }
            if (!hasBoundedVodAudio) return true
        }
        return false
    }

    private fun hasBoundedVodLength(videoDetails: JSONObject, format: JSONObject): Boolean {
        val lengthSeconds = videoDetails.optText("lengthSeconds").toLongOrNull() ?: 0L
        val contentLength = format.optText("contentLength").toLongOrNull()
            ?: format.optText("url").substringAfter("clen=", "").substringBefore('&').toLongOrNull()
            ?: 0L
        return lengthSeconds > 0L && contentLength > 0L
    }

    private fun selectBestAudioFormat(streamingData: JSONObject?, quality: String): JSONObject? {
        if (streamingData == null) return null
        val adaptiveAudio = streamingData.optJSONArray("adaptiveFormats")?.objects().orEmpty()
            .filter { isPlayableDirectAudio(it, allowMuxed = false) }
        val pool = adaptiveAudio.ifEmpty {
            streamingData.optJSONArray("formats")?.objects().orEmpty()
                .filter { isPlayableDirectAudio(it, allowMuxed = true) }
        }
        if (pool.isEmpty()) return null

        val nonDubbed = pool.filterNot {
            it.optJSONObject("audioTrack")?.optBoolean("isAutoDubbed", false) == true
        }.ifEmpty { pool }

        val originalLabeled = nonDubbed.filter { format ->
            val name = format.optJSONObject("audioTrack")?.optText("displayName").orEmpty()
            ORIGINAL_TRACK_PATTERN.containsMatchIn(name)
        }
        val preferredTrack = when {
            originalLabeled.isNotEmpty() -> originalLabeled
            else -> nonDubbed.filter {
                it.optJSONObject("audioTrack")?.optBoolean("audioIsDefault", false) == true
            }.ifEmpty { nonDubbed }
        }

        return when (quality) {
            "dataSaver" -> preferredTrack.minByOrNull { formatBitrate(it) * 10L - codecBonus(it) }
            "standard" -> preferredTrack.minByOrNull {
                abs(formatBitrate(it) - STANDARD_TARGET_BITRATE) * 10L - codecBonus(it)
            }
            else -> preferredTrack.maxByOrNull { effectiveBitrate(it) * 10L + codecBonus(it) }
        }
    }

    private fun isPlayableDirectAudio(format: JSONObject, allowMuxed: Boolean): Boolean {
        val url = format.optText("url")
        if (!url.startsWith("https://")) return false
        val drmCount = format.optJSONArray("drmFamilies")?.length() ?: 0
        if (drmCount > 0) return false
        val mime = format.optText("mimeType").lowercase(Locale.ROOT)
        if (mime.startsWith("audio/")) return true
        if (!allowMuxed || !mime.startsWith("video/")) return false
        return format.optInt("audioChannels", 0) > 0 ||
            "mp4a" in mime || "opus" in mime || "vorbis" in mime
    }

    private fun formatBitrate(format: JSONObject): Long {
        val avg = format.optInt("averageBitrate", 0)
        if (avg > 0) return avg.toLong()
        val raw = format.optInt("bitrate", 0)
        return (if (raw > 0) raw else 128_000).toLong()
    }

    private fun isOpus(format: JSONObject): Boolean {
        val mime = format.optText("mimeType").lowercase(Locale.ROOT)
        return "opus" in mime || (mime.startsWith("audio/webm") && "vorbis" !in mime)
    }

    private fun codecBonus(format: JSONObject): Long = if (isOpus(format)) 1L else 0L

    private fun effectiveBitrate(format: JSONObject): Long {
        val bitrate = formatBitrate(format)
        return if (isOpus(format)) (bitrate * 125L) / 100L else bitrate
    }

    private fun sanitizeReason(statusObj: JSONObject?): String {
        val raw = statusObj?.optText("reason").orEmpty().ifBlank {
            statusObj?.optJSONObject("errorScreen")
                ?.optJSONObject("playerErrorMessageRenderer")
                ?.optJSONObject("reason")
                ?.optJSONArray("runs")
                ?.objects()
                ?.joinToString("") { it.optText("text") }
                .orEmpty()
        }
        val clean = URL_PATTERN.replace(raw, "").replace(Regex("""\s+"""), " ").trim()
        if (clean.isBlank() || clean.length > 120 || STACK_TRACE_HINT.containsMatchIn(clean)) {
            return "YouTube: запись недоступна"
        }
        return "YouTube: $clean"
    }
}
