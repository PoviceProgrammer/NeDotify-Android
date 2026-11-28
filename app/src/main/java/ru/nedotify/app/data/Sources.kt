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
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

open class SourceFailure(message: String, val httpCode: Int? = null, val retryAfter: String? = null) : IOException(message)
internal class YouTubeGuestAudioUnavailable : SourceFailure("YouTube не предоставил доступное аудио")
internal const val DOWNLOAD_AUDIO_UNAVAILABLE = "Для этой записи нет доступного аудио для скачивания"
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
    private val noRedirects by lazy {http.newBuilder().followRedirects(false).followSslRedirects(false).build()}
    private suspend fun <T> readResponse(request: Request, client: OkHttpClient, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
        val call=client.newCall(request)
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
    suspend fun post(url:String,json:JSONObject):JSONObject=withContext(Dispatchers.IO) {
        // One agent for the whole provider session: the metadata call and the
        // media call must not look like two different clients.
        sourceObject(request(Request.Builder().url(url).header("User-Agent",MediaUrlPolicy.USER_AGENT)
            .post(json.toString().toRequestBody("application/json".toMediaType())).build()))
    }
}

fun JSONArray.objects():List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
private data class SearchCacheEntry(val tracks:List<Track>,val expiresAt:Long)

class SoundCloudClient(private val network:MusicNetwork,private val scope:CoroutineScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)) {
    private val lock=Mutex()
    private val searchCache=LinkedHashMap<String,SearchCacheEntry>(20,.75f,true)
    private var clientId:String?=null
    internal suspend fun needsClientId():Boolean = lock.withLock { clientId == null }
    private data class Pending(val token:Any,val task:Deferred<String>)
    private var pending:Pending?=null
    suspend fun cancelPending() {val old=lock.withLock {pending.also {pending=null}};old?.task?.cancel()}
    private suspend fun id():String {
        val task=lock.withLock {
            clientId?.let {return it}
            pending?.task?:run {
                val token=Any()
                scope.async(start=CoroutineStart.LAZY) {
                    try {
                        val value=withTimeout(12_000){scrapeId()}
                        lock.withLock {if(pending?.token===token)clientId=value}
                        value
                    } catch(_:TimeoutCancellationException){throw SourceFailure("SoundCloud не ответил вовремя. Повторите попытку")}
                    finally {withContext(NonCancellable){lock.withLock {if(pending?.token===token)pending=null}}}
                }.also {pending=Pending(token,it);it.start()}
            }
        }
        return task.await()
    }
    private suspend fun scrapeId():String {
        val html=network.get("https://soundcloud.com/")
        val scripts=Regex("https://[A-Za-z0-9.-]+\\.sndcdn\\.com/assets/[^\"' ]+\\.js").findAll(html).map { it.value }.toList().takeLast(3).reversed()
        for(url in scripts) {
            val body=network.get(url,maxBytes=8*1024*1024)
            val match=Regex("client_id[:=]\\s*\"([A-Za-z0-9]{32})\"").find(body)
            if(match!=null)return match.groupValues[1]
        }
        throw SourceFailure("SoundCloud изменил API. Попробуйте другой источник или локальный файл")
    }
    private suspend fun api(path:String,params:Map<String,String> = emptyMap()):JSONObject =
        apiJson(path,params) as? JSONObject ?: throw SourceFailure("SoundCloud не вернул объект JSON")

    private suspend fun apiJson(path:String,params:Map<String,String> = emptyMap()):Any {
        repeat(2) { attempt ->
            val requestedId=id()
            val url=("https://api-v2.soundcloud.com/"+path).toHttpUrl().newBuilder().addQueryParameter("client_id",requestedId)
            params.forEach { (key,value)->url.addQueryParameter(key,value) }
            try { return sourceJson(network.get(url.build().toString())) }
            catch(error:SourceFailure) { if(attempt==0 && error.httpCode in setOf(401,403)) lock.withLock { if(clientId==requestedId)clientId=null } else throw error }
        }
        throw SourceFailure("SoundCloud недоступен")
    }
    private fun parseTrack(item:JSONObject):Track? {
        val id=item.optText("id")
        if (id.isBlank() || !item.optBoolean("streamable", false) || soundCloudPolicyFailure(item) != null) return null
        val formats = item.optJSONObject("media")?.optJSONArray("transcodings")?.objects()
        val fullAudio = formats?.filter { soundCloudFullAudio(it) && it.optText("url").isNotBlank() }
        if (fullAudio?.isEmpty() == true) return null
        val artist = item.optJSONObject("publisher_metadata")?.optText("artist").orEmpty().ifBlank {
            item.optJSONObject("user")?.optText("username").orEmpty().ifBlank { "SoundCloud" }
        }
        return Track("soundcloud:$id",item.optText("title"),artist,
            durationMs=item.optLong("duration"),source="soundcloud",sourceId=id,
            sourceUrl=item.optText("permalink_url"),coverUrl=item.optText("artwork_url").takeUnless { it=="null" }.orEmpty(),
            mimeType=if(fullAudio.orEmpty().any { it.optJSONObject("format")?.optText("protocol")=="progressive" }) "" else SOUND_CLOUD_HLS)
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
        }
    }

    internal suspend fun searchMusicPage(query: String, kind: CatalogKind?, cursor: String?): SearchPage<MusicSearchHit> {
        val path = when (kind) {
            null -> "search/tracks"
            CatalogKind.ARTIST -> "search/users"
            CatalogKind.ALBUM -> "search/albums"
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
                        row.optJSONObject("media")?.optJSONArray("transcodings") != null
                    MusicSearchHit.Recording(track, true.takeIf { confirmed },
                        popularity = row.optLong("playback_count").coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
                }
                CatalogKind.ARTIST -> SoundCloudCatalog.artist(row)?.let { MusicSearchHit.Catalog(it) }
                CatalogKind.ALBUM -> SoundCloudCatalog.album(row)?.let { MusicSearchHit.Catalog(it) }
            }
        }
        return SearchPage(hits, (data as? JSONObject)?.optText("next_href")?.takeIf(String::isNotBlank))
    }

    internal suspend fun artistPage(key: CatalogKey): ArtistPage = coroutineScope {
        val profile = async { api("users/${key.id}") }
        val popular = async {
            val data = try { apiJson("users/${key.id}/toptracks", mapOf("limit" to "20")) }
            catch (error: SourceFailure) {
                if (error.httpCode !in setOf(404, 405)) throw error
                val own = collection(apiJson("users/${key.id}/tracks", mapOf("limit" to "50", "linked_partitioning" to "true")))
                return@async own.sortedByDescending { it.optLong("playback_count") }.mapNotNull(::parseTrack)
            }
            collection(data).mapNotNull(::parseTrack)
        }
        val user = profile.await()
        val artist = SoundCloudCatalog.artist(user)?.takeIf { it.key == key }
            ?: throw SourceFailure("SoundCloud не вернул выбранного исполнителя")
        ArtistPage(artist, user.optText("description").take(12_000), popular.await().distinctBy { it.id })
    }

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
            if (url.encodedPath != "/$path" || parameter == null || !seen.add(parameter) || seen.size > 30)
                throw SourceFailure("SoundCloud не вернул продолжение списка")
            pagination = mapOf(parameter)
        } while (true)
        return result
    }

    internal suspend fun albumPage(key: CatalogKey): AlbumPage {
        val release = api("playlists/${key.id}", mapOf("show_tracks" to "true"))
        val album = SoundCloudCatalog.album(release)?.takeIf { it.key == key }
            ?: throw SourceFailure("SoundCloud не подтвердил выбранный релиз")
        return AlbumPage(album, playlistTracks(release, key.id, album.trackCount, album.title, album.artwork))
    }

    internal suspend fun playlist(url: String, onExtracted: (Int) -> Unit = {}): ParsedPlaylistPreview {
        val release = api("resolve", mapOf("url" to url, "show_tracks" to "true"))
        val id = release.optText("id")
        if (release.optText("kind") != "playlist" || !id.matches(Regex("[0-9]{1,24}")))
            throw SourceFailure("Ссылка SoundCloud не ведёт на плейлист")
        val title = release.optText("title").ifBlank { "Плейлист SoundCloud" }
        val count = release.optInt("track_count").takeIf { it > 0 }
        val tracks = playlistTracks(release, id, count, "", release.optText("artwork_url"), CatalogImportController.MAX_ITEMS, onExtracted)
        return playlistPreview("soundcloud", title, tracks.map(Track::asCatalogTrack), count)
    }

    private suspend fun playlistTracks(release: JSONObject, id: String, count: Int?, title: String, artwork: String,
        limit: Int = Int.MAX_VALUE, onExtracted: (Int) -> Unit = {}): List<Track> {
        val embedded = release.optJSONArray("tracks")?.objects()
        val rows = (if (embedded == null || minOf(count ?: 0, limit) > embedded.size)
            collectionAt("playlists/$id/tracks", limit) else embedded).take(limit)
        val missing = rows.filterNot { it.has("streamable") }.map { it.optText("id") }
            .filter { CatalogKey("soundcloud", it).isValid(CatalogKind.ALBUM) }.distinct()
        val resolved = missing.chunked(50).flatMap { ids ->
            collection(apiJson("tracks", mapOf("ids" to ids.joinToString(","))))
        }.associateBy { it.optText("id") }
        val seen = hashSetOf<String>()
        val tracks = rows.mapNotNull { row ->
            parseTrack(resolved[row.optText("id")] ?: row)?.let {
                it.copy(album = title, coverUrl = it.coverUrl.ifBlank { artwork })
            }
        }.filter { if (seen.add(it.id)) { onExtracted(seen.size); true } else false }
        return tracks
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
        val tracks=api("tracks/$cleanId/related",mapOf("limit" to "25"))
            .optJSONArray("collection")?.objects().orEmpty().mapNotNull(::parseTrack).distinctBy {it.id}
        lock.withLock {
            searchCache[key]=SearchCacheEntry(tracks,System.currentTimeMillis()+300_000)
            while(searchCache.size>300)searchCache.remove(searchCache.keys.first())
        }
        tracks
    }
    internal suspend fun renditions(track: Track, quality: String, preferHls: Boolean = false): List<SoundCloudRendition> {
        val data=api("tracks/${track.sourceId}")
        soundCloudPolicyFailure(data)?.let { throw SourceFailure(it) }
        val transcodings=data.optJSONObject("media")?.optJSONArray("transcodings")?.objects().orEmpty()
        val protocols = if (preferHls) listOf("hls", "progressive") else listOf("progressive", "hls")
        val renditions = protocols.flatMap { protocol ->
            soundCloudFormats(transcodings, protocol, quality)
                .map { SoundCloudRendition(it.optText("url"), if (protocol == "hls") SOUND_CLOUD_HLS else null) }
                .filter { it.endpoint.isNotBlank() }.distinct().take(2)
        }
        if (renditions.isEmpty()) throw SourceFailure(soundCloudFormatFailure(transcodings))
        return renditions
    }

    internal suspend fun resolve(rendition: SoundCloudRendition): ResolvedStream {
        val endpoint=soundCloudEndpoint(rendition.endpoint).newBuilder().setQueryParameter("client_id",id()).build()
        val url=sourceObject(network.getWithoutRedirects(endpoint.toString())).optText("url")
        MediaUrlPolicy.requireAccepted("soundcloud", url)
        return ResolvedStream(url, rendition.mimeType, streamExpiry(url))
    }

    suspend fun resolve(track: Track, quality: String = "high", forDownload: Boolean = false): ResolvedStream {
        val renditions = renditions(track, quality, !forDownload && track.mimeType.equals(SOUND_CLOUD_HLS, true))
        return resolveProviderVariants(renditions, ::resolve)
    }
}

private const val SOUND_CLOUD_HLS = "application/x-mpegURL"
internal data class SoundCloudRendition(val endpoint: String, val mimeType: String?)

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

private fun soundCloudFormats(items: List<JSONObject>, protocol: String, quality: String): List<JSONObject> =
    items.filter {
        it.optJSONObject("format")?.optText("protocol") == protocol && soundCloudFullAudio(it)
    }.sortedBy { it.optText("quality", "sq") != if (quality == "high") "hq" else "sq" }

private const val SOUND_CLOUD_PREVIEW = "SoundCloud предоставляет только превью этой записи"

private fun soundCloudPolicyFailure(item: JSONObject): String? = when {
    item.optText("policy").equals("SNIP", ignoreCase = true) || item.optBoolean("snipped") -> SOUND_CLOUD_PREVIEW
    item.optText("policy").equals("BLOCK", ignoreCase = true) -> "SoundCloud ограничил доступ к этой записи"
    else -> null
}

private fun soundCloudPreviewFormat(item: JSONObject): Boolean =
    item.optBoolean("snipped") || "snip" in item.optText("preset").lowercase(Locale.ROOT)

private fun soundCloudFullAudio(item: JSONObject): Boolean {
    val preset = item.optText("preset").lowercase(Locale.ROOT)
    return !soundCloudPreviewFormat(item) && !soundCloudDrmFormat(item) &&
        !preset.startsWith("ctr-") && !preset.startsWith("cbc-") &&
        item.optJSONObject("format")?.optText("protocol") in setOf("progressive", "hls")
}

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

/** The desktop's rule: a `ctr-`/`cbc-` protocol means common-encryption media. */
internal fun soundCloudDrmFormat(item:JSONObject):Boolean {
    val protocol=item.optJSONObject("format")?.optText("protocol")?.lowercase(Locale.ROOT).orEmpty()
    return protocol.startsWith("ctr-") || protocol.startsWith("cbc-")
}

/** Experimental internal API: playability is checked; no anonymous playback guarantee. */
class InnerTubeClient(private val network:MusicNetwork) {
    private val lock=Mutex()
    private val searchCache=LinkedHashMap<String,SearchCacheEntry>(20,.75f,true)
    private fun context()=JSONObject().put("client",JSONObject().put("clientName","ANDROID_MUSIC")
        .put("clientVersion","7.27.52").put("androidSdkVersion",30).put("hl","ru").put("gl","US"))
    private fun webContext() = JSONObject().put("client", JSONObject().put("clientName", "WEB_REMIX")
        .put("clientVersion", "1.20261014.01.00").put("hl", "ru").put("gl", "US"))

    private suspend fun musicRequest(endpoint: String, body: JSONObject, continuation: String? = null): JSONObject {
        val url = "https://music.youtube.com/youtubei/v1/$endpoint".toHttpUrl().newBuilder()
            .addQueryParameter("prettyPrint", "false")
        if (continuation != null) {
            url.addQueryParameter("ctoken", continuation)
            url.addQueryParameter("continuation", continuation)
        }
        return network.post(url.build().toString(), body.put("context", webContext()))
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
                YouTubeCatalog.topSongs(musicRequest("browse", body), artist.profile.artist)
            }.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            emptyList()
        }
        val byId = more.associateBy { it.id }
        val tracks = artist.profile.tracks.map { track ->
            val detail = byId[track.id]
            if (track.durationMs == 0L && detail != null) track.copy(durationMs = detail.durationMs) else track
        }
        return artist.copy(profile = artist.profile.copy(tracks = (tracks + more).distinctBy { it.id }))
    }

    internal suspend fun artistReleases(artist: YouTubeArtistPage): List<CatalogAlbum> {
        val releases = artist.releases.toMutableList()
        for ((id, params) in artist.discography) {
            val body = JSONObject().put("browseId", id).put("params", params)
            val first = YouTubeCatalog.discography(musicRequest("browse", body), artist.profile.artist, false)
            releases += collectPages(first) { token ->
                YouTubeCatalog.discography(musicRequest("browse", body, token), artist.profile.artist, true)
            }
        }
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
        val body = JSONObject().put("browseId", "VL$id")
        val (title, count, first) = YouTubeCatalog.playlist(musicRequest("browse", body))
        val limit = CatalogImportController.MAX_ITEMS
        val extracted = hashSetOf<String>()
        fun report(page: YouTubePage<Track>): YouTubePage<Track> = page.also {
            it.rows.forEach { track -> if (extracted.add(track.id)) onExtracted(extracted.size) }
        }
        val tracks = collectPages(report(first), limit + 1) { token ->
            report(YouTubeCatalog.playlistContinuation(musicRequest("browse", body, token)))
        }.distinctBy { it.id }
        return playlistPreview("youtube", title, tracks.map(Track::asCatalogTrack), count)
    }

    private suspend fun <T> collectPages(first: YouTubePage<T>, limit: Int = Int.MAX_VALUE, load: suspend (String) -> YouTubePage<T>): List<T> {
        val rows = first.rows.toMutableList()
        val seen = mutableSetOf<String>()
        var next = first.next
        while (next != null && rows.size < limit) {
            if (!seen.add(next) || seen.size > 30) throw SourceFailure("YouTube Music не вернул продолжение списка")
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
        val track = CatalogTrack("youtube", id, title,
            listOf(RiffTrackIdentity.stripYoutubeTopic(details.optText("author_name")).ifBlank { "Неизвестный исполнитель" }),
            coverUrl = details.optText("thumbnail_url"), pageUrl = "https://music.youtube.com/watch?v=$id")
        return playlistPreview("youtube", title, listOf(track))
    }

    suspend fun resolve(track:Track,quality:String="high"):ResolvedStream = withContext(Dispatchers.IO) {
        val data=network.post("https://music.youtube.com/youtubei/v1/player",JSONObject().put("context",context()).put("videoId",track.sourceId))
        val status=data.optJSONObject("playabilityStatus")
        when (status?.optText("status")) {
            "OK" -> Unit
            "LOGIN_REQUIRED", "AGE_CHECK_REQUIRED", "CONTENT_CHECK_REQUIRED" -> throw YouTubeGuestAudioUnavailable()
            else -> throw SourceFailure("YouTube: запись недоступна")
        }
        val formats=data.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")?.objects().orEmpty()
            .filter { it.optText("mimeType").startsWith("audio/") && it.optText("url").startsWith("https://") &&
                it.optJSONArray("drmFamilies")?.length().let {count->count==null || count==0} }
        fun bitrate(value:JSONObject)=value.optInt("averageBitrate",value.optInt("bitrate",128_000)).coerceAtLeast(1)
        val format=when(quality) {
            "dataSaver"->formats.minByOrNull(::bitrate)
            "standard"->formats.minByOrNull {kotlin.math.abs(bitrate(it)-128_000)}
            else->formats.maxByOrNull(::bitrate)
        }?:throw YouTubeGuestAudioUnavailable()
        val url=format.getString("url")
        ResolvedStream(url,format.optText("mimeType").substringBefore(';'),streamExpiry(url))
    }
}

internal fun youtubeArtist(runs:List<JSONObject>):String {
    val artists=runs.indices.filter {index->
        val browse=runs[index].optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
        browse?.optText("browseId")?.startsWith("UC")==true || browse?.optJSONObject("browseEndpointContextSupportedConfigs")
            ?.optJSONObject("browseEndpointContextMusicConfig")?.optText("pageType")=="MUSIC_PAGE_TYPE_ARTIST"
    }
    val selected=if(artists.isNotEmpty())runs.subList(artists.first(),artists.last()+1) else {
        val divider=runs.indexOfFirst {it.optText("text").trim() in setOf("•","·")}
        if(divider==1 && runs.first().optText("text").lowercase(Locale.ROOT) in setOf("композиция","песня","видео","song","video"))runs.drop(2) else runs
    }
    return selected.joinToString("") {it.optText("text")}.substringBefore(" • ").trim().ifBlank {"Неизвестный исполнитель"}
}

