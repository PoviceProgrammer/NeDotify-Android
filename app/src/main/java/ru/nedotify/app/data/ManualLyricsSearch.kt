package ru.nedotify.app.data

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject

internal enum class LyricsSyncStatus { SYNCED, PLAIN, INSTRUMENTAL, UNKNOWN }

internal sealed class ManualCandidatePayload {
    data class Lrclib(
        val synced: String,
        val plain: String,
        val instrumental: Boolean,
    ) : ManualCandidatePayload()

    data class Netease(val songId: String) : ManualCandidatePayload()
    data class QqMusic(val songMid: String) : ManualCandidatePayload()
    data class Genius(val url: String) : ManualCandidatePayload()
}

internal data class ManualLyricsCandidate(
    val id: String,
    val source: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val syncStatus: LyricsSyncStatus = LyricsSyncStatus.UNKNOWN,
    val preview: String = "",
    val confidenceScore: Float = 0f,
    val payload: ManualCandidatePayload,
    val resolved: LyricsResult? = null,
)

/**
 * Multi-provider manual lyrics search and candidate resolution.
 * Unlike the Windows prototype:
 * - Never marks NetEase/QQ candidates as synced before fetching their actual lyrics.
 * - Uses Android's depth-counting Genius HTML parser and strict URL guard.
 * - Preserves distinct duration editions during deduplication.
 * - Supports real text preview before applying a candidate.
 */
internal class ManualLyricsClient(
    private val network: MusicNetwork,
    private val endpoints: LyricsEndpoints = LyricsEndpoints(),
    private val searchTimeoutMs: Long = 6_000L,
    private val resolveTimeoutMs: Long = 6_000L,
) {
    suspend fun search(
        query: String,
        hintTitle: String = "",
        hintArtist: String = "",
        hintDurationMs: Long = 0L,
        limit: Int = 30,
    ): List<ManualLyricsCandidate> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim().take(300)
        if (cleanQuery.isBlank()) return@withContext emptyList()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(searchTimeoutMs.coerceIn(500, 10_000))
        val collected = mutableListOf<ManualLyricsCandidate>()
        var failure: Exception? = null
        data class ProviderOutcome(val items: List<ManualLyricsCandidate> = emptyList(), val error: Exception? = null)

        supervisorScope {
            val channel = Channel<ProviderOutcome>(Channel.UNLIMITED)
            val providers: List<suspend (String) -> List<ManualLyricsCandidate>> = listOf(
                ::searchLrclib,
                ::searchNetease,
                ::searchQq,
                ::searchGenius,
            )
            providers.forEach { provider ->
                launch {
                    try {
                        val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                        if (remainingMs <= 0L) throw SourceFailure("Источник текста не ответил вовремя")
                        val items = withTimeout(remainingMs) { provider(cleanQuery) }
                        channel.trySend(ProviderOutcome(items = items))
                    } catch (_: TimeoutCancellationException) {
                        currentCoroutineContext().ensureActive()
                        channel.trySend(ProviderOutcome(error = SourceFailure("Источник текста не ответил вовремя")))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        channel.trySend(ProviderOutcome(error = error))
                    }
                }
            }
            repeat(providers.size) {
                val outcome = channel.receive()
                collected += outcome.items
                if (outcome.error != null) failure = failure ?: outcome.error
            }
            channel.close()
        }

        if (collected.isEmpty() && failure != null) {
            throw SourceFailure("Не удалось выполнить поиск текста. Проверьте подключение и повторите попытку")
        }

        val scored = collected.map { candidate ->
            candidate.copy(confidenceScore = score(candidate, cleanQuery, hintTitle, hintArtist, hintDurationMs))
        }.sortedWith(
            compareByDescending<ManualLyricsCandidate> { it.confidenceScore }
                .thenByDescending { it.syncStatus == LyricsSyncStatus.SYNCED }
                .thenBy {
                    if (hintDurationMs > 0L && it.durationMs > 0L) abs(it.durationMs - hintDurationMs) else Long.MAX_VALUE
                },
        )

        val seen = HashSet<String>()
        buildList(minOf(limit, scored.size)) {
            for (item in scored) {
                val durBucket = if (item.durationMs > 0L) item.durationMs / 5_000L else -1L
                val key = "${LyricsIdentity.normalize(item.title)}|${LyricsIdentity.normalize(item.artist)}|${item.source}|${item.syncStatus}|$durBucket"
                if (seen.add(key)) {
                    add(item)
                    if (size >= limit) break
                }
            }
        }
    }

    suspend fun resolve(candidate: ManualLyricsCandidate): LyricsResult = withContext(Dispatchers.IO) {
        candidate.resolved?.let { return@withContext it.copy(manual = true) }
        val result = try {
            withTimeout(resolveTimeoutMs) {
                when (val payload = candidate.payload) {
                    is ManualCandidatePayload.Lrclib -> resolveLrclib(payload)
                    is ManualCandidatePayload.Netease -> resolveNetease(payload)
                    is ManualCandidatePayload.QqMusic -> resolveQq(payload)
                    is ManualCandidatePayload.Genius -> resolveGenius(payload)
                }
            }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw SourceFailure("Источник текста не ответил вовремя")
        }
        if (!result.hasContent()) throw SourceFailure("В этом варианте текст отсутствует")
        result.copy(source = candidate.source, manual = true)
    }

    private fun resolveLrclib(payload: ManualCandidatePayload.Lrclib): LyricsResult {
        if (payload.instrumental) return LyricsResult(instrumental = true, source = "LRCLIB", manual = true)
        val lines = runCatching { parseLrc(payload.synced) }.getOrDefault(emptyList())
        val plain = payload.plain.trim().ifBlank { LyricsIdentity.stripLrc(payload.synced) }
        return LyricsResult(plain = plain, lines = lines, instrumental = false, source = "LRCLIB", manual = true)
    }

    private suspend fun resolveNetease(payload: ManualCandidatePayload.Netease): LyricsResult {
        val url = buildUrl(endpoints.neteaseLyrics, "id" to payload.songId, "lv" to "1", "kv" to "1", "tv" to "-1", "yv" to "1")
        val root = sourceObject(read(url, "https://music.163.com/"))
        val synced = root.optJSONObject("lrc")?.let { text(it, "lyric") }.orEmpty()
        val yrc = root.optJSONObject("yrc")?.let { text(it, "lyric") }.orEmpty()
        val yrcLines = if (yrc.isNotBlank()) runCatching { parseYrc(yrc) }.getOrDefault(emptyList()) else emptyList()
        val lrcLines = if (yrcLines.isEmpty() && synced.isNotBlank()) runCatching { parseLrc(synced) }.getOrDefault(emptyList()) else emptyList()
        val lines = yrcLines.ifEmpty { lrcLines }
        val plain = LyricsIdentity.stripLrc(synced).ifBlank { lines.joinToString("\n") { it.text } }.trim()
        return LyricsResult(plain = plain, lines = lines, instrumental = false, source = "NetEase", manual = true)
    }

    private suspend fun resolveQq(payload: ManualCandidatePayload.QqMusic): LyricsResult {
        val url = buildUrl(endpoints.qqLyrics, "songmid" to payload.songMid, "format" to "json", "nobase64" to "1")
        val root = sourceObject(read(url, "https://y.qq.com/"))
        val synced = LyricsCascade.decodeEntities(text(root, "lyric"))
        val lines = if (synced.isNotBlank()) runCatching { parseLrc(synced) }.getOrDefault(emptyList()) else emptyList()
        val plain = LyricsIdentity.stripLrc(synced).trim()
        return LyricsResult(plain = plain, lines = lines, instrumental = false, source = "QQ Music", manual = true)
    }

    private suspend fun resolveGenius(payload: ManualCandidatePayload.Genius): LyricsResult {
        val safeUrl = safeGeniusPage(payload.url) ?: throw SourceFailure("Некорректная ссылка Genius")
        val page = network.getWithoutRedirects(safeUrl)
        val plain = LyricsCascade.geniusText(page)
        return LyricsResult(plain = plain, lines = emptyList(), instrumental = false, source = "Genius", manual = true)
    }

    private suspend fun searchLrclib(query: String): List<ManualLyricsCandidate> {
        val array = sourceArray(read(buildUrl(endpoints.lrclibSearch, "q" to query)))
        return array.objects().take(25).mapNotNull { item ->
            val synced = text(item, "syncedLyrics").takeIf { it.length <= 256_000 }.orEmpty()
            val plain = text(item, "plainLyrics").takeIf { it.length <= 256_000 }.orEmpty()
            val instrumental = item.opt("instrumental") == true
            if (!instrumental && synced.isBlank() && plain.isBlank()) return@mapNotNull null
            val payload = ManualCandidatePayload.Lrclib(synced, plain, instrumental)
            val resolved = resolveLrclib(payload)
            if (!resolved.hasContent()) return@mapNotNull null
            val status = when {
                resolved.instrumental -> LyricsSyncStatus.INSTRUMENTAL
                resolved.lines.isNotEmpty() -> LyricsSyncStatus.SYNCED
                else -> LyricsSyncStatus.PLAIN
            }
            val snippet = when {
                resolved.instrumental -> "Инструментальный трек"
                resolved.lines.isNotEmpty() -> resolved.lines.map { it.text }.filter { it.isNotBlank() }.take(3).joinToString("\n")
                else -> resolved.plain.lineSequence().map(String::trim).filter(String::isNotBlank).take(3).joinToString("\n")
            }
            ManualLyricsCandidate(
                id = "lrclib:${item.opt("id") ?: "${text(item, "trackName")}:${text(item, "artistName")}"}",
                source = "LRCLIB",
                title = text(item, "trackName"),
                artist = text(item, "artistName"),
                album = text(item, "albumName"),
                durationMs = seconds(item.opt("duration")),
                syncStatus = status,
                preview = snippet,
                payload = payload,
                resolved = resolved,
            )
        }
    }

    private suspend fun searchNetease(query: String): List<ManualLyricsCandidate> {
        val root = sourceObject(
            read(buildUrl(endpoints.neteaseSearch, "type" to "1", "offset" to "0", "limit" to "12", "s" to query), "https://music.163.com/"),
        )
        if (root.optInt("code", 200) != 200) return emptyList()
        val songs = root.optJSONObject("result")?.optJSONArray("songs")?.objects().orEmpty().take(12)
        return songs.mapNotNull { song ->
            val id = song.opt("id")?.toString().orEmpty()
            if (!id.matches(Regex("[1-9][0-9]{0,19}"))) return@mapNotNull null
            val artists = people(song.optJSONArray("ar") ?: song.optJSONArray("artists"))
            val album = song.optJSONObject("al")?.optText("name").orEmpty()
            ManualLyricsCandidate(
                id = "netease:$id",
                source = "NetEase",
                title = song.optText("name"),
                artist = artists,
                album = album,
                durationMs = millis(song.opt("dt") ?: song.opt("duration")),
                syncStatus = LyricsSyncStatus.UNKNOWN,
                preview = "",
                payload = ManualCandidatePayload.Netease(id),
            )
        }
    }

    private suspend fun searchQq(query: String): List<ManualLyricsCandidate> {
        val root = sourceObject(
            read(buildUrl(endpoints.qqSearch, "w" to query, "format" to "json", "p" to "1", "n" to "10"), "https://y.qq.com/"),
        )
        val songs = root.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list")?.objects().orEmpty().take(10)
        return songs.mapNotNull { song ->
            val mid = song.optText("songmid")
            if (!mid.matches(Regex("[A-Za-z0-9]{1,64}"))) return@mapNotNull null
            ManualLyricsCandidate(
                id = "qq:$mid",
                source = "QQ Music",
                title = song.optText("songname"),
                artist = people(song.optJSONArray("singer")),
                album = song.optText("albumname"),
                durationMs = seconds(song.opt("interval")),
                syncStatus = LyricsSyncStatus.UNKNOWN,
                preview = "",
                payload = ManualCandidatePayload.QqMusic(mid),
            )
        }
    }

    private suspend fun searchGenius(query: String): List<ManualLyricsCandidate> {
        val root = sourceObject(
            read(buildUrl(endpoints.geniusBase.trimEnd('/') + "/api/search/multi", "per_page" to "5", "q" to query)),
        )
        val sections = root.optJSONObject("response")?.optJSONArray("sections")?.objects().orEmpty().take(8)
        val out = mutableListOf<ManualLyricsCandidate>()
        for (section in sections) {
            for (hit in section.optJSONArray("hits")?.objects().orEmpty().take(6)) {
                val song = hit.optJSONObject("result") ?: continue
                val safeUrl = safeGeniusPage(song.optText("url")) ?: continue
                val artists = listOfNotNull(song.optJSONObject("primary_artist"))
                    .plus(song.optJSONArray("featured_artists")?.objects().orEmpty())
                    .joinToString(", ") { it.optText("name") }
                out += ManualLyricsCandidate(
                    id = "genius:${song.opt("id") ?: safeUrl}",
                    source = "Genius",
                    title = song.optText("title"),
                    artist = artists,
                    album = "",
                    durationMs = 0L,
                    syncStatus = LyricsSyncStatus.PLAIN,
                    preview = "",
                    payload = ManualCandidatePayload.Genius(safeUrl),
                )
            }
        }
        return out
    }

    private fun score(
        candidate: ManualLyricsCandidate,
        query: String,
        hintTitle: String,
        hintArtist: String,
        hintDurationMs: Long,
    ): Float {
        var result = 0.4f
        val normTitle = LyricsIdentity.normalize(candidate.title)
        val normArtist = LyricsIdentity.normalize(candidate.artist)
        val normQuery = LyricsIdentity.normalize(query)

        if (hintTitle.isNotBlank() && normTitle.isNotBlank()) {
            result = max(result, tokenSimilarity(LyricsIdentity.normalize(hintTitle), normTitle))
        } else if (normQuery.isNotBlank()) {
            val combined = "$normArtist $normTitle".trim()
            val qSim = maxOf(
                tokenSimilarity(normQuery, normTitle),
                tokenSimilarity(normQuery, normArtist),
                tokenSimilarity(normQuery, combined),
            )
            result = max(result, qSim * 0.92f)
        }
        if (hintArtist.isNotBlank() && normArtist.isNotBlank()) {
            val artistSim = tokenSimilarity(LyricsIdentity.normalize(hintArtist), normArtist)
            result = result * 0.65f + artistSim * 0.35f
        }
        if (hintDurationMs > 0L && candidate.durationMs > 0L) {
            val diffSec = abs(candidate.durationMs - hintDurationMs) / 1000f
            when {
                diffSec <= 2.5f -> result += 0.12f
                diffSec <= 6f -> result += 0.05f
                diffSec > 20f -> result -= ((diffSec - 20f) / 80f).coerceAtMost(0.25f)
            }
        }
        if (candidate.syncStatus == LyricsSyncStatus.SYNCED) result += 0.14f
        return result.coerceIn(0f, 1.3f)
    }

    private fun tokenSimilarity(left: String, right: String): Float {
        if (left.isBlank() || right.isBlank()) return 0f
        if (left == right) return 1f
        if (right.contains(left) || left.contains(right)) return 0.85f
        val leftTokens = left.split(' ').filter(String::isNotBlank).toSet()
        val rightTokens = right.split(' ').filter(String::isNotBlank).toSet()
        if (leftTokens.isEmpty() || rightTokens.isEmpty()) return 0f
        val overlap = leftTokens.intersect(rightTokens).size.toFloat()
        val union = (leftTokens.size + rightTokens.size - overlap).coerceAtLeast(1f)
        return overlap / union
    }

    private fun safeGeniusPage(value: String): String? = runCatching {
        val uri = URI(value)
        val base = URI(endpoints.geniusBase)
        val official = base.scheme == "https" && base.host == "genius.com" && base.port == -1
        val allowed = if (official) uri.scheme == "https" && uri.host in setOf("genius.com", "www.genius.com") && uri.port == -1
        else uri.scheme == base.scheme && uri.host == base.host && uri.port == base.port
        if (allowed && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath.matches(Regex("/[A-Za-z0-9%_-]{1,500}-lyrics"))
        ) value else null
    }.getOrNull()

    private fun buildUrl(endpoint: String, vararg parameters: Pair<String, String>): String =
        endpoint.toHttpUrl().newBuilder().apply {
            parameters.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build().toString()

    private suspend fun read(url: String, referer: String? = null): String = network.get(
        url,
        if (referer == null) emptyMap() else mapOf("Referer" to referer),
        2 * 1024 * 1024,
    )

    private fun people(array: JSONArray?): String = array?.objects()?.take(20)?.joinToString(", ") { it.optText("name") }.orEmpty()
    private fun text(value: JSONObject, key: String): String = (value.opt(key) as? String).orEmpty()
    private fun seconds(value: Any?): Long = (value as? Number)?.toDouble()?.takeIf { it.isFinite() && it in 0.0..604_800.0 }?.times(1000)?.toLong() ?: 0L
    private fun millis(value: Any?): Long = (value as? Number)?.toLong()?.takeIf { it in 0..604_800_000L } ?: 0L
}

/**
 * Persistent storage for manually selected lyrics overrides.
 * Stored separately from the TTL auto-lyrics cache so manual overrides never expire
 * and are never overwritten by automatic lookup or prefetch.
 */
class ManualLyricsStore(
    private val folder: File,
    private val replace: (File, File) -> Unit = { temporary, target ->
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    },
) {
    private fun file(trackId: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest("manual-lyrics-v1\u0000$trackId".toByteArray(Charsets.UTF_8))
        return File(folder, digest.joinToString("") { "%02x".format(Locale.ROOT, it) } + ".json")
    }

    fun read(trackId: String): LyricsResult? = runCatching {
        if (trackId.isBlank()) return null
        val path = file(trackId)
        if (!path.isFile || path.length() > 1_200_000L) return null
        val text = path.readText(Charsets.UTF_8)
        BackupCodec.requireStrictJson(text)
        val value = JSONObject(text)
        if (value.optInt("schemaVersion") != 1) return null
        val plain = value.getString("plain")
        if (plain.length > 256_000) return null
        val array = value.getJSONArray("lines")
        if (array.length() > 20_000) return null
        val lines = (0 until array.length()).map { index ->
            val line = array.getJSONObject(index)
            val time = line.getLong("timeMs")
            val lineText = line.getString("text")
            val endTime = line.optLong("endTimeMs", -1L)
            if (time !in 0..604_800_000 || endTime !in -1L..604_800_000L || lineText.length > 256_000) {
                throw IllegalArgumentException()
            }
            val wordsJson = line.optJSONArray("words")
            val words = if (wordsJson == null) emptyList() else {
                if (wordsJson.length() > 20_000) throw IllegalArgumentException()
                (0 until wordsJson.length()).map { wIdx ->
                    val word = wordsJson.getJSONObject(wIdx)
                    val wTime = word.getLong("timeMs")
                    val wEnd = word.optLong("endTimeMs", -1L)
                    val wText = word.getString("text")
                    if (wTime !in 0..604_800_000 || wEnd !in -1L..604_800_000L || wText.length > 256_000) {
                        throw IllegalArgumentException()
                    }
                    LyricWord(wTime, wEnd, wText)
                }
            }
            LrcLine(time, lineText, endTime, words)
        }
        if (lines.zipWithNext().any { it.first.timeMs > it.second.timeMs }) return null
        LyricsResult(
            plain = plain,
            lines = lines,
            instrumental = value.getBoolean("instrumental"),
            source = value.optText("source").take(40),
            manual = true,
        )
    }.getOrNull()

    fun write(trackId: String, result: LyricsResult) {
        if (trackId.isBlank()) return
        runCatching {
            if (!folder.exists() && !folder.mkdirs()) return
            folder.listFiles()?.filter { it.name.matches(tempName) }?.forEach { it.delete() }
            val target = file(trackId)
            val temporary = File(folder, target.name + ".tmp")
            try {
                val json = JSONObject()
                    .put("schemaVersion", 1)
                    .put("plain", result.plain)
                    .put("instrumental", result.instrumental)
                    .put("source", result.source)
                    .put("lines", JSONArray().also { rows ->
                        result.lines.forEach { line ->
                            val row = JSONObject().put("timeMs", line.timeMs).put("text", line.text)
                            if (line.endTimeMs >= 0L) row.put("endTimeMs", line.endTimeMs)
                            if (line.words.isNotEmpty()) row.put("words", JSONArray().also { wordRows ->
                                line.words.forEach { word ->
                                    wordRows.put(JSONObject().put("timeMs", word.timeMs).put("endTimeMs", word.endTimeMs).put("text", word.text))
                                }
                            })
                            rows.put(row)
                        }
                    }).toString()
                if (json.toByteArray(Charsets.UTF_8).size > 1_200_000) return
                temporary.writeText(json, Charsets.UTF_8)
                replace(temporary, target)
                folder.listFiles()?.filter { it.name.matches(cacheName) }
                    ?.sortedByDescending(File::lastModified)?.drop(MAX_FILES)?.forEach { it.delete() }
            } finally {
                temporary.delete()
            }
        }
    }

    fun clear(trackId: String) {
        if (trackId.isBlank()) return
        runCatching { file(trackId).delete() }
    }

    private companion object {
        const val MAX_FILES = 500
        val cacheName = Regex("[0-9a-f]{64}\\.json")
        val tempName = Regex("[0-9a-f]{64}\\.json\\.tmp")
    }
}
