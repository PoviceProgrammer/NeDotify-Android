package ru.nedotify.app.data

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class CatalogImportState(val provider:String="",val title:String="",val importing:Boolean=false,
    val paused:Boolean=false,val completed:Int=0,val total:Int=0,val unavailable:Int=0,
    val error:String?=null,val message:String?=null,val errorCode:Int?=null,val playlistId:String="",val processed:Int=0,
    val duplicates:Int=0,val missing:List<CatalogTrack> = emptyList(),val currentTrack:String="",
    val destinationPlaylistId:String?=null,val cancelled:Boolean=false,val linkTransfer:Boolean=false)

internal enum class PlaylistTransferTarget { NewPlaylist, Favorites, ExistingPlaylist }

internal data class PlaylistTransferOptions(
    val target: PlaylistTransferTarget = PlaylistTransferTarget.NewPlaylist,
    val playlistId: String? = null,
    val skipDuplicates: Boolean = true,
    val preserveOrder: Boolean = true,
)

/**
 * The import cannot go on: the service is unreachable, the account is gone or the
 * app is offline. It is a [SourceFailure], so every caller that already handles a
 * provider failure keeps working, but the import controller can tell it apart
 * from a single track that has no playable recording.
 */
class CatalogImportBlocked(message:String,code:Int?=null):SourceFailure(message,code)

internal data class CatalogImportCheckpoint(val playlistId:String,val provider:String,val title:String,
    val items:List<CatalogTrack>,val next:Int=0,val accepted:Set<String> = emptySet(),val unavailable:Int=0,
    val createdAt:Long=System.currentTimeMillis(),val options:PlaylistTransferOptions?=null,
    val duplicates:Int=0,val missing:Set<Int> = emptySet(),val handled:Set<Int> = emptySet(),val cancelled:Boolean=false,
    val pending:PendingPlaylistCommit?=null) {
    val destinationPlaylistId: String? get() = when (options?.target) {
        PlaylistTransferTarget.Favorites -> null
        PlaylistTransferTarget.ExistingPlaylist -> options.playlistId
        else -> playlistId
    }

    fun state(importing:Boolean=false,error:String?=null,message:String?=null,errorCode:Int?=null)=CatalogImportState(provider,title,
        importing,!importing,accepted.size,items.size,unavailable,error,message,errorCode,playlistId,next,
        duplicates,missing.sorted().map(items::get),destinationPlaylistId=destinationPlaylistId,cancelled=cancelled,
        linkTransfer=options!=null)
}

// The decision is durable before Room is touched, so resuming after commit counts a track once.
internal data class PendingPlaylistCommit(val index: Int, val track: Track)

internal interface CatalogImportJournal {
    fun read():CatalogImportCheckpoint?
    fun write(checkpoint:CatalogImportCheckpoint)
    fun clear()
}

/**
 * Application-owned work with an idempotent Room commit before each durable checkpoint.
 *
 * The request outlives the screen that started it: the journal keeps the position
 * of the import, so a new process continues where the previous one stopped.
 * The items are resolved with a **bounded** concurrency and are committed in the
 * order of the list, one durable checkpoint per committed item.
 */
class CatalogImportController internal constructor(private val scope:CoroutineScope,private val journal:CatalogImportJournal,
    private val resolve:suspend(CatalogTrack)->Track,
    private val commit:suspend(CatalogImportCheckpoint,Track)->Unit,
    private val itemTimeoutMs:Long=20_000,private val runBudgetMs:Long=DEFAULT_RUN_BUDGET_MS,
    private val concurrency:Int=DEFAULT_CONCURRENCY,
    private val blocker:suspend(String)->String? = { null },
    private val isDuplicate:suspend(CatalogImportCheckpoint,Track)->Boolean = { _, _ -> false },
    private val resultJournal:CatalogImportJournal?=null) {
    private val output=MutableStateFlow(CatalogImportState())
    val state:StateFlow<CatalogImportState> = output.asStateFlow()
    fun clearMessage(message:String?=null) {
        output.update { if(message==null || it.message==message)it.copy(message=null) else it }
    }
    private val lock=Mutex()
    @Volatile private var checkpoint:CatalogImportCheckpoint?=null
    private var job:Job?=null
    private var discarding:Job?=null
    private val initialized=scope.async {
        try {
            checkpoint=journal.read()
            checkpoint?.let {output.value=it.state(message="Незавершённый импорт сохранён. Можно продолжить.")}
        } catch(error:Exception) {output.value=CatalogImportState(error="Не удалось прочитать сохранённый импорт. Начните новый список")}
    }

    /**
     * Start a new request. A refusal is reported in the state instead of thrown:
     * the caller is a button handler, and an exception there is a crash.
     */
    @Synchronized fun start(provider:String,title:String,items:List<CatalogTrack>) {
        if(job?.isActive==true){output.value=output.value.copy(error="Импорт уже выполняется. Приостановите или завершите его перед новым списком",errorCode=null);return}
        if(discarding?.isActive!=true && checkpoint!=null){output.value=output.value.copy(error="Сначала продолжите или завершите сохранённый импорт",errorCode=null);return}
        if(provider !in setOf("spotify","yandex","youtube","soundcloud","vk") || items.isEmpty() || items.any {it.provider!=provider}){
            output.value=output.value.copy(provider=provider,error="Выберите список треков одного сервиса",errorCode=null);return}
        // The cap is 500 items: 1000 is the worst-case number of provider *searches*
        // (500 items times two searchers), not a number of items.
        val bounded=items.take(MAX_ITEMS)
        val notice=if(items.size>MAX_ITEMS)"Обработаны первые $MAX_ITEMS записей" else null
        enqueue({
            // A new process can receive this start before the journal read has
            // completed. Recheck after recovery, under enqueue's lock: the
            // saved request must not be overwritten by that early new start.
            if(checkpoint!=null)throw SourceFailure("Сначала продолжите или завершите сохранённый импорт")
            CatalogImportCheckpoint(UUID.randomUUID().toString(),provider,title.trim().take(120).ifBlank {"Импорт"},bounded)
                .also {journal.write(it);checkpoint=it}
        },notice)
    }

    @Synchronized fun resume() {
        enqueue({checkpoint ?: throw SourceFailure("Нет сохранённого импорта")})
    }

    @Synchronized internal fun startLink(request: CatalogImportCheckpoint): Job? =
        enqueue({
            val current = checkpoint
            when {
                current?.playlistId == request.playlistId -> current
                current != null -> throw SourceFailure("Сначала продолжите или завершите сохранённый импорт")
                else -> request.also { journal.write(it); checkpoint = it }
            }
        })

    @Synchronized fun pause() {job?.cancel()}

    @Synchronized internal fun cancelLink(id:String) {
        if(checkpoint?.playlistId==id)discard()
    }

    @Synchronized fun discard() {
        job?.cancel()
        val previous=discarding
        discarding=scope.launch {
            previous?.join()
            initialized.await()
            lock.withLock {
                try {
                    val finished=checkpoint
                    val cancelled=finished?.takeIf { it.options!=null }?.copy(cancelled=true)
                    if(cancelled!=null)resultJournal?.write(cancelled)
                    journal.clear();checkpoint=null
                    val notice="Импорт остановлен. Уже добавленные треки сохранены."
                    output.value=cancelled?.state(message=notice)?.copy(paused=false)
                        ?:CatalogImportState(provider=finished?.provider.orEmpty(),title=finished?.title.orEmpty(),message=notice)
                }
                catch(error:Exception) {output.value=output.value.copy(error="Не удалось завершить импорт. Повторите действие")}
            }
        }
    }

    private fun enqueue(select:()->CatalogImportCheckpoint,notice:String?=null): Job? {
        if(job?.isActive==true) {output.value=output.value.copy(error="Импорт уже выполняется. Приостановите или завершите его перед новым списком",errorCode=null);return null}
        val pendingDiscard=discarding
        job=scope.launch(start=CoroutineStart.LAZY) {
            initialized.await()
            pendingDiscard?.join()
            lock.withLock {
                try {
                    val current=select()
                    output.value=current.state(importing=true,message=notice)
                    val run=withTimeout(runBudgetMs){importItems(current)}
                    if(run.blockedReason!=null) {
                        // The environment blocks the request; it stays resumable.
                        output.value=run.checkpoint.state(error=run.blockedReason)
                    } else {
                        val done=run.checkpoint
                        if(done.options!=null)resultJournal?.write(done)
                        journal.clear();checkpoint=null
                        val summary = when {
                            done.unavailable > 0 -> "Добавлено ${done.accepted.size} из ${done.items.size} · ${done.unavailable} не удалось найти"
                            else -> "Добавлено ${done.accepted.size} из ${done.items.size}"
                        } + (notice?.let { "; $it" } ?: "")
                        output.value=done.state(message=summary).copy(paused=false,error=null,errorCode=null)
                    }
                } catch(error:TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    output.value=checkpoint?.state(message="Импорт приостановлен по лимиту времени. Можно продолжить.")?:output.value
                } catch(error:CancellationException) {
                    // The run budget arrives as a cancellation of the inner scope.
                    if(error.cause is TimeoutCancellationException) {
                        output.value=checkpoint?.state(message="Импорт приостановлен по лимиту времени. Можно продолжить.")?:output.value
                    } else {
                        output.value=checkpoint?.state(message="Импорт приостановлен. Уже добавленные треки сохранены.")?:output.value
                        throw error
                    }
                } catch(error:Exception) {
                    val code=(error as? SourceFailure)?.httpCode
                    output.value=checkpoint?.state(error=error.message?:"Не удалось продолжить импорт",errorCode=code)
                        ?:output.value.copy(importing=false,error=error.message?:"Не удалось начать импорт",errorCode=code)
                }
            }
        }.also {it.start()}
        return job
    }

    /**
     * The items are resolved with a bounded concurrency and committed in the order
     * of the list. A commit is durable before the checkpoint advances, so an
     * interrupted import never adds the same recording twice.
     */
    private suspend fun importItems(start:CatalogImportCheckpoint):ImportRun = coroutineScope {
        var current=start
        val ordered=start.options?.preserveOrder!=false
        var launched=if(ordered)start.next else 0
        var blockedReason:String?=null
        val inFlight=LinkedHashMap<Int,Deferred<Track?>>()
        // The environment is checked before the first item as well: an offline
        // import must not add anything before it pauses.
        val initial=blocker(start.provider)
        if(initial!=null)return@coroutineScope ImportRun(start,initial)
        if(!ordered)start.pending?.let { pending -> inFlight[pending.index]=async {pending.track} }
        while(current.next<start.items.size) {
            while(inFlight.size<concurrency.coerceIn(1,MAX_CONCURRENCY) && launched<start.items.size) {
                val index=launched++
                if(index !in current.handled && index !in inFlight)inFlight[index]=async {
                    if(start.pending?.index==index)start.pending.track else resolveItem(start.items[index])
                }
            }
            val first = inFlight.keys.firstOrNull() ?: break
            output.value=current.state(importing=true).copy(currentTrack=start.items[first].title)
            val (index, ready) = if (ordered || current.pending!=null) first to inFlight.getValue(first).await()
            else select { inFlight.forEach { (item, task) -> task.onAwait { item to it } } }
            inFlight.remove(index)
            val duplicate=ready!=null && current.options!=null && current.pending?.index!=index &&
                (ready.id in current.accepted || isDuplicate(current,ready))
            withContext(NonCancellable) {
                if(ready!=null && !duplicate) {
                    if(current.options!=null) {
                        current=current.copy(pending=PendingPlaylistCommit(index,ready))
                        journal.write(current);checkpoint=current
                    }
                    commit(current,ready)
                }
                current=current.copy(next=current.next+1,accepted=if(ready==null || duplicate)current.accepted else current.accepted+ready.id,
                    unavailable=current.unavailable+if(ready==null)1 else 0,
                    duplicates=current.duplicates+if(duplicate)1 else 0,
                    missing=if(ready==null)current.missing+index else current.missing,
                    handled=if(ordered)current.handled else current.handled+index,pending=null)
                journal.write(current);checkpoint=current
            }
            output.value=current.state(importing=true)
            // The environment can change while the request runs: offline mode or a
            // closed session pauses it instead of burning the rest of the list.
            val reason=blocker(start.provider)
            if(reason!=null){blockedReason=reason;inFlight.values.forEach {it.cancel()};break}
        }
        ImportRun(current,blockedReason)
    }

    /**
     * One item. A classified provider failure (an expired session, a rate limit)
     * stops the whole request and keeps its reason; every other failure marks
     * this single item as unavailable.
     */
    private suspend fun resolveItem(item:CatalogTrack):Track?=try {
        withTimeout(itemTimeoutMs){resolve(item)}
    } catch(error:TimeoutCancellationException) {
        currentCoroutineContext().ensureActive();null
    } catch(error:CancellationException) {throw error}
    catch(error:CatalogImportBlocked) {throw error}
    catch(_:ProviderRequestRejectedFailure) {null}
    catch(error:SourceFailure) {if(error.httpCode in setOf(401,403,429))throw error;null}
    catch(_:Exception) {null}

    private data class ImportRun(val checkpoint:CatalogImportCheckpoint,val blockedReason:String?=null)

    companion object {
        /** 500 items: 1000 is the worst-case number of provider searches, not items. */
        const val MAX_ITEMS=500
        /** The provider work of one import is bounded, like the aggregate search. */
        const val DEFAULT_CONCURRENCY=4
        private const val MAX_CONCURRENCY=8
        /** 500 items at four at a time and 20 s each is at most 41 min 40 s. */
        const val DEFAULT_RUN_BUDGET_MS=2_700_000L
        fun forRepository(repository:LibraryRepository):CatalogImportController = repository.catalogImport
        internal fun create(repository:LibraryRepository):CatalogImportController = run {
            CatalogImportController(CoroutineScope(SupervisorJob()+Dispatchers.IO),
                FileCatalogImportJournal(File(repository.context.filesDir,"catalog-import-v1.json")),
                resolve={item->
                    if(repository.preferences.appearance.first().offline)throw CatalogImportBlocked("Включён офлайн-режим. Импорт приостановлен")
                    val route = DownloadAndPlaybackPolicy.route(item.provider, DownloadAndPlaybackPolicy.Scenario.CATALOG_IMPORT)
                    val searchers = DownloadAndPlaybackPolicy.searchers(
                        route.fallbackSources,
                        youtube = repository.youtube::search,
                        soundCloud = repository.soundCloud::search,
                        lmusic = { q -> repository.searchExtra("lmusic", q) },
                    )
                    val resolved = try {
                        when (route.directSource) {
                            "yandex" -> repository.prepareYandexCatalogTrack(item)
                            "youtube", "soundcloud" -> item.directPlaylistTrack()
                            "vk" -> repository.vk.playableOrNull(item) ?: CatalogMatcher.resolve(
                                item,
                                searchers,
                            ) { repository.probePlaylistTrack(it) }
                            else -> CatalogMatcher.resolve(item, searchers) { repository.probePlaylistTrack(it) }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: CatalogImportBlocked) {
                        throw error
                    } catch (error: Exception) {
                        val availabilityKey = catalogAvailabilityTrackId(item)
                        if (availabilityKey != null &&
                            classifyAvailabilityFailure(error, offline = false) == TrackAvailability.UNAVAILABLE
                        ) {
                            repository.availability.recordPlaybackOutcome(
                                availabilityKey,
                                TrackAvailability.UNAVAILABLE,
                                "Не найден при переносе",
                            )
                        }
                        throw error
                    }
                    if (route.directSource != "youtube" && route.directSource != "soundcloud") {
                        repository.availability.recordPlaybackOutcome(resolved.id, TrackAvailability.AVAILABLE)
                    }
                    resolved
                },commit={request,track->
                    val status = repository.availability.currentStatus(track.id)?.status
                        ?.takeIf { it == TrackAvailability.AVAILABLE || it == TrackAvailability.UNAVAILABLE }?.wire
                    repository.dao.commitTransferredTrack(request, track, status)
                },
                blocker={provider->
                    if(repository.preferences.appearance.first().offline)"Включён офлайн-режим. Импорт приостановлен"
                    else if(provider=="yandex" && !repository.providers.status.value.yandexConnected)"Подключите Яндекс Музыку в настройках. Импорт приостановлен"
                    else null
                },isDuplicate=repository.dao::isTransferDuplicate,
                resultJournal=playlistTransferResultJournal(repository.context))
        }
    }
}

internal fun catalogAvailabilityTrackId(item: CatalogTrack): String? {
    val canonical = DownloadAndPlaybackPolicy.canonicalSource(item.provider, item.id)
    if (canonical !in setOf("youtube", "soundcloud", "yandex", "vk")) return null
    return if (item.provider == "yandex-public") "yandex:${item.id}" else item.key
}

internal fun CatalogTrack.directPlaylistTrack(): Track {
    val link = pageUrl.toHttpUrlOrNull()
    val valid = link != null && link.isHttps && link.port == 443 && link.username.isEmpty() && link.password.isEmpty() &&
        when (provider) {
            "youtube" -> id.matches(Regex("[A-Za-z0-9_-]{11}")) && link.host == "music.youtube.com" &&
                link.encodedPath == "/watch" && link.queryParameter("v") == id
            "soundcloud" -> id.matches(Regex("[0-9]{1,24}")) && link.host in setOf("soundcloud.com", "www.soundcloud.com")
            else -> false
        }
    if (!valid || title.isBlank()) throw SourceFailure("У трека отсутствует корректная ссылка")
    return Track(key, title, artist.ifBlank { "Неизвестный исполнитель" }, album, durationMs, provider, id, pageUrl, coverUrl = coverUrl)
}

internal class FileCatalogImportJournal(private val file:File):CatalogImportJournal {
    override fun read():CatalogImportCheckpoint? {
        if(!file.exists())return null
        if(file.length()>4*1024*1024)throw SourceFailure("Сохранённый импорт слишком большой")
        val root=sourceObject(file.readText(Charsets.UTF_8))
        if(root.getInt("version")!=1)throw SourceFailure("Версия сохранённого импорта не поддерживается")
        val items=root.getJSONArray("items").objects().map {row->CatalogTrack(row.optText("provider"),row.optText("id"),row.optText("title"),
            row.getJSONArray("artists").let {values->(0 until values.length()).map {values.getString(it)}},row.optText("album"),
            row.getLong("durationMs"),row.optText("coverUrl"),row.optText("pageUrl"))}
        val next=root.getInt("next")
        if(items.isEmpty() || items.size>CatalogImportController.MAX_ITEMS || next !in 0..items.size)throw SourceFailure("Повреждён сохранённый импорт")
        val accepted=root.getJSONArray("accepted").let {values->(0 until values.length()).map {values.getString(it)}.toSet()}
        fun indexes(key:String):Set<Int> = root.optJSONArray(key)?.let { rows ->
            (0 until rows.length()).map(rows::getInt).filter { it in items.indices }.toSet()
        }.orEmpty()
        val options=root.optJSONObject("options")?.let {
            PlaylistTransferOptions(PlaylistTransferTarget.valueOf(it.getString("target")),
                it.optText("playlist").takeIf(String::isNotBlank),it.optBoolean("deduplicate",true),it.optBoolean("ordered",true))
        }
        val pending=root.optJSONObject("pending")?.let {
            val index=it.getInt("index")
            if(index !in items.indices)throw SourceFailure("Повреждён сохранённый импорт")
            PendingPlaylistCommit(index, Track(it.getString("id"),it.getString("title"),it.getString("artist"),
                it.optText("album"),it.optLong("durationMs"),it.getString("source"),it.optText("sourceId"),
                it.optText("page"),it.optText("localUri"),it.optText("cover"),addedAt=it.optLong("addedAt"),
                mimeType=it.optText("mime")))
        }
        return CatalogImportCheckpoint(root.getString("playlistId"),root.getString("provider"),root.getString("title"),items,next,accepted,
            root.getInt("unavailable"),root.getLong("createdAt"),options,root.optInt("duplicates"),indexes("missing"),
            indexes("handled"),root.optBoolean("cancelled"),pending)
    }
    override fun write(checkpoint:CatalogImportCheckpoint) {
        val root=JSONObject().put("version",1).put("playlistId",checkpoint.playlistId).put("provider",checkpoint.provider)
            .put("title",checkpoint.title).put("next",checkpoint.next).put("accepted",JSONArray(checkpoint.accepted.toList()))
            .put("unavailable",checkpoint.unavailable).put("createdAt",checkpoint.createdAt).put("items",JSONArray().also {rows->
                checkpoint.items.forEach {item->rows.put(JSONObject().put("provider",item.provider).put("id",item.id).put("title",item.title)
                    .put("artists",JSONArray(item.artists)).put("album",item.album).put("durationMs",item.durationMs)
                    .put("coverUrl",item.coverUrl).put("pageUrl",item.pageUrl))}
            })
        checkpoint.options?.let {
            root.put("options",JSONObject().put("target",it.target.name).put("playlist",it.playlistId)
                .put("deduplicate",it.skipDuplicates).put("ordered",it.preserveOrder))
        }
        root.put("duplicates",checkpoint.duplicates).put("missing",JSONArray(checkpoint.missing.toList()))
            .put("handled",JSONArray(checkpoint.handled.toList())).put("cancelled",checkpoint.cancelled)
        checkpoint.pending?.let { (index, track) ->
            root.put("pending",JSONObject().put("index",index).put("id",track.id).put("title",track.title)
                .put("artist",track.artist).put("album",track.album).put("durationMs",track.durationMs)
                .put("source",track.source).put("sourceId",track.sourceId).put("page",track.sourceUrl)
                .put("localUri",track.localUri).put("cover",track.coverUrl).put("addedAt",track.addedAt).put("mime",track.mimeType))
        }
        val bytes=root.toString().toByteArray(Charsets.UTF_8)
        if(bytes.size>4*1024*1024)throw SourceFailure("Список слишком большой для сохранения")
        val temporary=File(file.parentFile,file.name+".tmp")
        try {
            FileOutputStream(temporary).use {it.write(bytes);it.channel.force(true)}
            Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally {temporary.delete()}
    }
    override fun clear() {if(file.exists() && !file.delete())throw SourceFailure("Не удалось завершить сохранённый импорт")}
}
