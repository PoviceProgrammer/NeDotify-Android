package ru.nedotify.app.data

import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

data class CatalogTrack(val provider:String,val id:String,val title:String,val artists:List<String>,
    val album:String="",val durationMs:Long=0,val coverUrl:String="",val pageUrl:String="", val isrc:String?=null, val mbid:String?=null,
    val availability: TrackAvailability? = null) {
    val key:String get()="$provider:$id"
    val artist:String get()=CatalogParsers.text(artists.joinToString(", "),2048)
}
data class CatalogPlaylist(val provider:String,val id:String,val title:String,val count:Int,
    val coverUrl:String="",val pageUrl:String="",val author:String="") {val key:String get()="$provider:$id"}
data class CatalogCollection<T>(
    val items: List<T>,
    val truncated: Boolean = false,
    val totalCount: Int? = null,
    val omittedCount: Int = 0,
)

object CatalogParsers {
    /** Refuse a truncated account list instead of reporting a successful partial import. */
    internal fun completeIds(root:JSONObject,label:String):List<String> =
        completeIdsResult(root, label, allowPartial = false).items

    internal fun completeIdsResult(
        root: JSONObject,
        label: String,
        allowPartial: Boolean = false,
    ): CatalogCollection<String> {
        val rows=root.optJSONArray("tracks")?:throw SourceFailure("Яндекс Музыка не вернула $label")
        val declared=listOf("trackCount","total","totalCount").mapNotNull {(root.opt(it) as? Number)?.toLong()}.maxOrNull()
        val overflow=rows.length()>1000 || (declared!=null && declared>1000L) || root.optBoolean("hasMore") ||
            root.optText("next").isNotBlank() || root.optText("nextCursor").isNotBlank()
        val incompleteWithinCap=declared!=null && declared<=1000L && declared!=rows.length().toLong()
        if(!allowPartial) {
            if(rows.length()>1000)throw SourceFailure("Список слишком большой: поддерживается до 1000 треков")
            if(overflow || incompleteWithinCap)throw SourceFailure("Яндекс Музыка вернула неполный список. Повторите позже")
        } else if(incompleteWithinCap) {
            throw SourceFailure("Яндекс Музыка вернула неполный список. Повторите позже")
        }
        val slice=if(allowPartial) rows.objects().take(1000) else rows.objects()
        val ids=slice.map {it.optText("id")}
        if(ids.size!=slice.size || ids.any {!it.matches(Regex("[0-9]{1,24}"))})
            throw SourceFailure("Яндекс Музыка вернула неполный список треков")
        return CatalogCollection(ids, truncated = allowPartial && overflow, totalCount = declared?.toInt())
    }
    internal fun isUnsupportedYandexEntity(item: JSONObject): Boolean {
        if (item.optText("type", "music") in setOf("podcast-episode", "podcast")) return true
        if (item.optText("error").isNotBlank()) return true
        val rawTitle = text(item.optText("title"), 500)
        if (rawTitle.isBlank() && item.has("available") && !item.optBoolean("available", true)) return true
        val artists = item.optJSONArray("artists")?.objects().orEmpty()
            .map { text(it.optText("name"), 300) }
            .filter { it.isNotBlank() }
        if (artists.isNotEmpty()) return false
        return rawTitle.isNotBlank() || item.optText("id").isNotBlank()
    }
    internal fun text(raw:String,limit:Int):String = CommonSourceUtils.sanitizeText(raw, limit)
    fun spotifyTrack(item:JSONObject):CatalogTrack? {
        if(item.optBoolean("is_local") || item.optText("type","track")!="track")return null
        val id=item.optText("id").takeIf {it.matches(Regex("[A-Za-z0-9]{22}"))}?:return null
        val title=text(item.optText("name"),500).takeIf {it.isNotBlank()}?:return null
        val artists=item.optJSONArray("artists")?.objects().orEmpty().map {text(it.optText("name"),300)}.filter {it.isNotBlank()}.take(20)
        if(artists.isEmpty())return null
        val album=item.optJSONObject("album")
        return CatalogTrack("spotify",id,title,artists,text(album?.optText("name").orEmpty(),500),item.optLong("duration_ms").coerceIn(0,86_400_000),
            https(album?.optJSONArray("images")?.objects()?.firstOrNull()?.optText("url").orEmpty()),"https://open.spotify.com/track/$id",
            isrc = SearchRecordingIds.from(item.optJSONObject("external_ids")?.optText("isrc")).isrc)
    }
    fun spotifyPlaylist(item:JSONObject):CatalogPlaylist? {
        val id=item.optText("id").takeIf {it.matches(Regex("[A-Za-z0-9]{22}"))}?:return null
        return CatalogPlaylist("spotify",id,text(item.optText("name"),500).ifBlank {"Плейлист Spotify"},
            (item.optJSONObject("items")?:item.optJSONObject("tracks"))?.optInt("total")?.coerceAtLeast(0)?:0,
            https(item.optJSONArray("images")?.objects()?.firstOrNull()?.optText("url").orEmpty()),"https://open.spotify.com/playlist/$id",
            text(item.optJSONObject("owner")?.optText("display_name").orEmpty(),120))
    }
    fun yandexTrack(item:JSONObject):CatalogTrack? {
        if(item.optText("type","music") in setOf("podcast-episode","podcast"))return null
        val id=item.optText("id").takeIf {it.matches(Regex("[0-9]{1,24}"))}?:return null
        val rawTitle=text(item.optText("title"),500).takeIf {it.isNotBlank()}?:return null
        val version=text(item.optText("version"),100)
        val title=if(version.isBlank())rawTitle else "$rawTitle ($version)"
        val artists=item.optJSONArray("artists")?.objects().orEmpty().map {text(it.optText("name"),300)}.filter {it.isNotBlank()}.take(20)
        if(artists.isEmpty())return null
        val album=item.optJSONArray("albums")?.optJSONObject(0)
        val available = if (item.has("available") && !item.optBoolean("available", true)) TrackAvailability.UNAVAILABLE else null
        return CatalogTrack("yandex",id,title,artists,text(album?.optText("title").orEmpty(),500),item.optLong("durationMs").coerceIn(0,86_400_000),
            yandexCover(item.optText("coverUri")),"https://music.yandex.ru/track/$id", availability = available)
    }
    fun yandexPlaylist(item:JSONObject,defaultUid:String):CatalogPlaylist? {
        val kind=item.optText("kind").takeIf {it.matches(Regex("[0-9]{1,24}"))}?:return null
        val uid=item.optJSONObject("owner")?.optText("uid").orEmpty().ifBlank {defaultUid}
        if(!uid.matches(Regex("[0-9]{1,24}")))return null
        return CatalogPlaylist("yandex","$uid:$kind",text(item.optText("title"),500).ifBlank {"Плейлист Яндекс Музыки"},item.optInt("trackCount").coerceAtLeast(0),
            yandexCover(item.optJSONObject("cover")?.optText("uri").orEmpty()),"https://music.yandex.ru/users/$uid/playlists/$kind")
    }
    internal fun yandexCover(raw:String):String=if(raw.isBlank())"" else https("https://"+raw.removePrefix("https://").replace("%%","400x400"))
    private fun https(raw:String):String=try {java.net.URI(raw).takeIf {it.scheme=="https" && it.host!=null && it.userInfo==null && it.rawQuery==null && it.rawFragment==null && raw.length<=2048}?.toASCIIString()?.takeIf {it.length<=2048}.orEmpty()}catch(_:Exception){""}
}

/** Only metadata and account library operations. Preview URLs are intentionally never consumed. */
class SpotifyCatalog(private val connections:ProviderConnections) {
    internal suspend fun playlist(id: String): CatalogPlaylist? = withContext(Dispatchers.IO) {
        require(id.matches(Regex("[A-Za-z0-9]{22}")))
        CatalogParsers.spotifyPlaylist(connections.get("spotify", "playlists/$id"))
    }
    suspend fun search(query:String):List<CatalogTrack> = withContext(Dispatchers.IO) {
        if(query.isBlank())return@withContext emptyList()
        val root=connections.get("spotify","search",mapOf("q" to query.trim().take(200),"type" to "track","limit" to "10"))
        val items=root.optJSONObject("tracks")?.optJSONArray("items")
            ?:throw SourceFailure("Источник вернул некорректный ответ поиска")
        return@withContext items.objects().mapNotNull(CatalogParsers::spotifyTrack)
    }
    suspend fun playlists():List<CatalogPlaylist> = playlistsCollection(allowPartial = false).items
    suspend fun playlistsCollection(allowPartial: Boolean = false): CatalogCollection<CatalogPlaylist> = withContext(Dispatchers.IO) {
        val pages = pagesCollection("me/playlists", 500, allowPartial)
        CatalogCollection(pages.items.mapNotNull(CatalogParsers::spotifyPlaylist), pages.truncated, pages.totalCount)
    }
    suspend fun playlistTracks(id:String):List<CatalogTrack> = playlistTracksCollection(id, allowPartial = false).items
    suspend fun playlistTracksCollection(id: String, allowPartial: Boolean = false): CatalogCollection<CatalogTrack> = withContext(Dispatchers.IO) {
        if(!id.matches(Regex("[A-Za-z0-9]{22}")))throw SourceFailure("Неверный плейлист Spotify")
        val pages = pagesCollection("playlists/$id/items", 1000, allowPartial)
        CatalogCollection(
            pages.items.mapNotNull { row -> (row.optJSONObject("item") ?: row.optJSONObject("track"))?.let(CatalogParsers::spotifyTrack) },
            pages.truncated,
            pages.totalCount,
        )
    }
    internal suspend fun playlistPreviewTracks(id: String, onExtracted: (Int) -> Unit = {}): List<CatalogTrack> {
        require(id.matches(Regex("[A-Za-z0-9]{22}")))
        val tracks = linkedMapOf<String, CatalogTrack>()
        pagesCollection("playlists/$id/items", CatalogImportController.MAX_ITEMS + 50, allowPartial = true) { rows ->
            for (row in rows) {
                val track = (row.optJSONObject("item") ?: row.optJSONObject("track"))?.let(CatalogParsers::spotifyTrack) ?: continue
                if (tracks.putIfAbsent(track.id, track) == null) onExtracted(tracks.size)
            }
        }
        return tracks.values.toList()
    }
    suspend fun likedTracks():List<CatalogTrack> = likedTracksCollection(allowPartial = false).items
    suspend fun likedTracksCollection(allowPartial: Boolean = false): CatalogCollection<CatalogTrack> = withContext(Dispatchers.IO) {
        val pages = pagesCollection("me/tracks", 1000, allowPartial)
        CatalogCollection(
            pages.items.mapNotNull { it.optJSONObject("track")?.let(CatalogParsers::spotifyTrack) },
            pages.truncated,
            pages.totalCount,
        )
    }
    private suspend fun pagesCollection(
        path: String,
        maxItems: Int,
        allowPartial: Boolean = false,
        onPage: (List<JSONObject>) -> Unit = {},
    ): CatalogCollection<JSONObject> = withContext(Dispatchers.IO) {
        val generation=connections.catalogScope("spotify")
        val result=mutableListOf<JSONObject>();var offset=0;var totalCount:Int?=null
        repeat((maxItems+49)/50) {
            coroutineContext.ensureActive()
            val page=connections.get("spotify",path,mapOf("offset" to offset.toString(),"limit" to "50"),generation)
            if(totalCount==null && page.has("total"))totalCount=(page.opt("total") as? Number)?.toInt()
            val items=page.optJSONArray("items")?:throw SourceFailure("Spotify не вернул список коллекции")
            val rows=items.objects()
            if(items.length()>50 || (!allowPartial && offset+items.length()>maxItems))throw SourceFailure("Spotify вернул слишком большую страницу коллекции")
            val remaining=maxItems-result.size
            val accepted=if(rows.size>remaining)rows.take(remaining) else rows
            result.addAll(accepted)
            onPage(accepted)
            val hasNext=!page.isNull("next") && page.has("next")
            if(accepted.size<rows.size)return@withContext CatalogCollection(result, truncated = true, totalCount = totalCount)
            if(!hasNext)return@withContext CatalogCollection(result, truncated = false, totalCount = totalCount)
            if(items.length()==0)throw SourceFailure("Spotify вернул пустую страницу коллекции")
            offset+=items.length()
        }
        if (allowPartial) CatalogCollection(result, truncated = true, totalCount = totalCount)
        else throw SourceFailure("Коллекция Spotify превышает лимит $maxItems записей. Разделите её на несколько плейлистов")
    }
}

/** Ports the API used by desktop's installed yandex_music client; not an official public Music SDK. */
class YandexCatalog(private val connections:ProviderConnections) {
    internal data class ResolutionPlan(val expectedDurationMs: Long, val variants: List<YandexDownloadVariant>)
    private data class FetchedTracks(val tracks: List<CatalogTrack>, val rawIds: Set<String>)

    fun playable(track:CatalogTrack):Track {
        if(track.provider !in setOf("yandex", "yandex-public") || !track.id.matches(Regex("[0-9]{1,24}")))
            throw SourceFailure("Неверный трек Яндекс Музыки")
        return Track("yandex:${track.id}",track.title,track.artist,track.album,track.durationMs,"yandex",track.id,track.pageUrl,coverUrl=track.coverUrl)
    }

    internal suspend fun resolutionPlan(track: Track): ResolutionPlan {
        val id = track.sourceId
        if (!id.matches(Regex("[0-9]{1,24}"))) throw SourceFailure("Неверный трек Яндекс Музыки")
        connections.yandexScope(allowGuest = true)
        val connected = connections.status.value.yandexConnected
        val expectedDuration = track.durationMs.takeIf { it > 0 } ?: run {
            val path = "tracks/$id"
            val details = if (connected) connections.get("yandex", path) else connections.getGuestYandexTrack(path)
            val item = details.optJSONArray("result")?.optJSONObject(0)
            item?.takeIf { it.optText("id") == id }?.optLong("durationMs")?.takeIf { it > 0 }
                ?: throw SourceFailure("Не удалось подтвердить длительность записи Яндекс Музыки")
        }
        val downloadInfo = "tracks/$id/download-info"
        val params = YandexDownloadInfo.parameters(id, System.currentTimeMillis())
        val info = if (connected) {
            connections.get("yandex", downloadInfo, params)
        } else {
            connections.getGuestYandexTrack(downloadInfo, params)
        }
        val variants = YandexDownloadInfo.fullVariants(info.optJSONArray("result")?.objects().orEmpty())
        return ResolutionPlan(expectedDuration, variants)
    }

    internal suspend fun resolveVariant(
        variant: YandexDownloadVariant,
        expectedDurationMs: Long,
        probeDuration: suspend (String) -> Long?,
    ): ResolvedStream {
        // The public download-info document and the CDN never receive OAuth headers.
        val document = YandexDownloadInfo.fetchDownloadInfoXml(connections.network, variant.url)
        val url = YandexDownloadInfo.directLink(document)
        val expiresAt = System.currentTimeMillis() + 45_000L
        val actualDurationMs = probeDuration(url)
        if (!YandexDownloadInfo.matchesTrackDuration(expectedDurationMs, actualDurationMs)) {
            throw SourceFailure("Яндекс Музыка вернула неполную или непроверенную запись")
        }
        return ResolvedStream(url, "audio/mpeg", expiresAt)
    }

    internal suspend fun resolve(track: Track, probeDuration: suspend (String) -> Long?): ResolvedStream {
        val plan = resolutionPlan(track)
        return resolveProviderVariants(plan.variants) { variant ->
            resolveVariant(variant, plan.expectedDurationMs, probeDuration)
        }
    }
    suspend fun search(query:String):List<CatalogTrack> = withContext(Dispatchers.IO) {
        if(query.isBlank())return@withContext emptyList()
        val result=connections.get("yandex","search",mapOf("text" to query.trim().take(200),"type" to "track","page" to "0","nocorrect" to "false")).optJSONObject("result")
            ?:throw SourceFailure("Яндекс Музыка не вернула результаты поиска")
        return@withContext result.optJSONObject("tracks")?.optJSONArray("results")?.objects().orEmpty().take(30).mapNotNull(CatalogParsers::yandexTrack)
    }
    suspend fun playlists():List<CatalogPlaylist> = playlistsCollection(allowPartial = false).items
    suspend fun playlistsCollection(allowPartial: Boolean = false): CatalogCollection<CatalogPlaylist> = withContext(Dispatchers.IO) {
        val generation=connections.catalogScope("yandex")
        val uid=connections.userId()
        val rows=connections.get("yandex","users/$uid/playlists/list",expectedGeneration=generation).optJSONArray("result")?.objects()?:throw SourceFailure("Яндекс Музыка не вернула плейлисты")
        if(!allowPartial && rows.size>500)throw SourceFailure("Слишком много плейлистов Яндекс Музыки: поддерживается до 500")
        val slice=if(allowPartial && rows.size>500)rows.take(500) else rows
        CatalogCollection(slice.mapNotNull {CatalogParsers.yandexPlaylist(it,uid)}, truncated = allowPartial && rows.size>500, totalCount = rows.size)
    }
    suspend fun playlistTracks(id:String):List<CatalogTrack> = playlistTracksCollection(id, allowPartial = false).items
    suspend fun playlistTracksCollection(id: String, allowPartial: Boolean = false): CatalogCollection<CatalogTrack> = withContext(Dispatchers.IO) {
        if(!id.matches(Regex("[0-9]{1,24}:[0-9]{1,24}")))throw SourceFailure("Неверный плейлист Яндекс Музыки")
        val (uid,kind)=id.split(':')
        readPlaylist("users/$uid/playlists/$kind", allowPartial = allowPartial).second
    }
    internal suspend fun playlistLinkPreview(path: String, onExtracted: (Int) -> Unit): ParsedPlaylistPreview = withContext(Dispatchers.IO) {
        val (result, tracks) = readPlaylist(path, onExtracted = onExtracted, allowPartial = false)
        val preview = playlistPreview("yandex", result.optText("title").ifBlank { "Плейлист Яндекс Музыки" }, tracks.items,
            result.optInt("trackCount").takeIf { it > 0 },
            coverUrl = CatalogParsers.yandexCover(result.optJSONObject("cover")?.optText("uri").orEmpty()),
            author = result.optJSONObject("owner")?.optText("name").orEmpty())
        if (tracks.omittedCount <= 0) return@withContext preview
        val omittedNotice = "Часть треков (${tracks.omittedCount}) удалена или недоступна в Яндекс Музыке и была пропущена."
        val warning = listOfNotNull(preview.warning?.takeIf(String::isNotBlank), omittedNotice).joinToString(" ")
        preview.copy(warning = warning)
    }
    private suspend fun readPlaylist(
        path: String,
        onExtracted: (Int) -> Unit = {},
        allowPartial: Boolean = false,
    ): Pair<JSONObject, CatalogCollection<CatalogTrack>> {
        val generation=connections.catalogScope("yandex")
        val result=connections.get("yandex",path,expectedGeneration=generation).optJSONObject("result")?:throw SourceFailure("Яндекс Музыка не вернула плейлист")
        val declaredCount=result.optInt("trackCount")
        if(!allowPartial && declaredCount>1000)throw SourceFailure("Плейлист слишком большой: поддерживается до 1000 треков")
        val rows=result.optJSONArray("tracks")?.objects()?:throw SourceFailure("Яндекс Музыка не вернула список треков")
        if(!allowPartial && rows.size>1000)throw SourceFailure("Плейлист слишком большой: поддерживается до 1000 треков")
        val slice=if(allowPartial) rows.take(1000) else rows
        val existing=mutableMapOf<String, CatalogTrack>()
        val unsupportedEmbeddedIds=mutableSetOf<String>()
        for (row in slice) {
            val embedded=row.optJSONObject("track") ?: continue
            val parsed=CatalogParsers.yandexTrack(embedded)
            if(parsed!=null) {
                existing[parsed.id]=parsed
            } else if (CatalogParsers.isUnsupportedYandexEntity(embedded)) {
                val rawId=embedded.optText("id").ifBlank { row.optText("id") }
                if(rawId.matches(Regex("[0-9]{1,24}"))) unsupportedEmbeddedIds += rawId
            }
        }
        onExtracted(existing.size)
        val ids=slice.mapNotNull {it.optText("id").takeIf {id->id.matches(Regex("[0-9]{1,24}"))} }
        if(ids.size!=slice.size)throw SourceFailure("Яндекс Музыка вернула неполный список треков")
        val truncated = allowPartial && (rows.size > 1000 || declaredCount > 1000)
        if(!truncated && declaredCount > slice.size)throw SourceFailure("Яндекс Музыка вернула неполный плейлист. Повторите позже")
        val missing=ids.filter {it !in existing && it !in unsupportedEmbeddedIds}
        val fetched=fetchTracksDetailed(missing,generation) { onExtracted(existing.size + it) }
        val resolved=existing + fetched.tracks.associateBy {it.id}
        val accountedIds=resolved.keys + unsupportedEmbeddedIds + fetched.rawIds
        val omittedCount=ids.count { it !in accountedIds }
        return result to CatalogCollection(
            items = ids.mapNotNull(resolved::get),
            truncated = truncated,
            totalCount = declaredCount.takeIf { it > 0 } ?: rows.size,
            omittedCount = omittedCount,
        )
    }
    suspend fun likedTracks():List<CatalogTrack> = likedTracksCollection(allowPartial = false).items
    suspend fun likedTracksCollection(allowPartial: Boolean = false): CatalogCollection<CatalogTrack> = withContext(Dispatchers.IO) {
        val generation=connections.catalogScope("yandex")
        val uid=connections.userId()
        val root=connections.get("yandex","users/$uid/likes/tracks",expectedGeneration=generation).optJSONObject("result")?.optJSONObject("library")?:throw SourceFailure("Яндекс Музыка не вернула избранное")
        val idResult=CatalogParsers.completeIdsResult(root,"избранное",allowPartial)
        val fetched=fetchTracksDetailed(idResult.items,generation)
        val omittedCount=idResult.items.count { it !in fetched.rawIds }
        val byId=fetched.tracks.associateBy {it.id}
        return@withContext CatalogCollection(
            items = idResult.items.mapNotNull(byId::get),
            truncated = idResult.truncated,
            totalCount = idResult.totalCount,
            omittedCount = omittedCount,
        )
    }
    private suspend fun fetchTracksDetailed(
        ids: List<String>,
        generation: Long,
        onExtracted: (Int) -> Unit = {},
    ): FetchedTracks = withContext(Dispatchers.IO) {
        val output = mutableListOf<CatalogTrack>()
        val rawIds = mutableSetOf<String>()
        ids.distinct().chunked(50).forEach { batch ->
            coroutineContext.ensureActive()
            val rows = connections.postYandex("tracks", mapOf("track-ids" to batch.joinToString(","), "with-positions" to "false"), generation)
                .optJSONArray("result") ?: throw SourceFailure("Яндекс Музыка не вернула данные треков")
            for (index in 0 until rows.length()) {
                if (!rows.isNull(index) && rows.optJSONObject(index) == null) {
                    throw SourceFailure("Яндекс Музыка вернула некорректные данные треков")
                }
            }
            val objects = rows.objects()
            val batchRawIds = mutableSetOf<String>()
            objects.forEach { row ->
                val rawId = row.optText("id")
                if (rawId.matches(Regex("[0-9]{1,24}"))) batchRawIds += rawId
            }
            if (objects.isNotEmpty() && batchRawIds.isEmpty()) {
                throw SourceFailure("Яндекс Музыка вернула некорректные данные треков")
            }
            rawIds += batchRawIds
            output += objects.mapNotNull(CatalogParsers::yandexTrack)
            onExtracted(output.size)
        }
        return@withContext FetchedTracks(output, rawIds)
    }
}
