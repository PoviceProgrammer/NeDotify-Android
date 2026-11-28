package ru.nedotify.app.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Single writer, with atomic replacement so reverse search can read independently on IO. */
class LyricsDiskCache(private val folder:File,private val replace:(File,File)->Unit={temporary,target->
    Files.move(temporary.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
}) {
    private fun file(key: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return File(folder, buildString(69) {
            for (byte in digest) {
                append(hex[(byte.toInt() shr 4) and 15]); append(hex[byte.toInt() and 15])
            }
            append(".json")
        })
    }
    fun read(key:String,now:Long):Pair<LyricsResult,Long>?=runCatching {
        val value=readCurrent(file(key),now) ?: return null
        val expiry=value.getLong("expiresAt")
        val plain=value.getString("plain");if(plain.length>256_000)return null
        val array=value.getJSONArray("lines");if(array.length()>20_000)return null
        val lines=(0 until array.length()).map {index->array.getJSONObject(index).let {line->
            val time=line.getLong("timeMs");val text=line.getString("text")
            val endTime=line.optLong("endTimeMs",-1L)
            if(time !in 0..604_800_000 || endTime !in -1L..604_800_000L || text.length>256_000)throw IllegalArgumentException()
            val wordsJson=line.optJSONArray("words")
            val words=if(wordsJson==null) emptyList() else {
                if(wordsJson.length()>20_000)throw IllegalArgumentException()
                (0 until wordsJson.length()).map {wIdx->wordsJson.getJSONObject(wIdx).let {word->
                    val wTime=word.getLong("timeMs")
                    val wEnd=word.optLong("endTimeMs",-1L)
                    val wText=word.getString("text")
                    if(wTime !in 0..604_800_000 || wEnd !in -1L..604_800_000L || wText.length>256_000)throw IllegalArgumentException()
                    LyricWord(wTime,wEnd,wText)
                }}
            }
            LrcLine(time,text,endTime,words)
        }}
        if(lines.zipWithNext().any {it.first.timeMs>it.second.timeMs})return null
        LyricsResult(plain,lines,value.getBoolean("instrumental"),value.optText("source").take(40)) to expiry
    }.getOrNull()
    private fun readCurrent(file: File, now: Long): JSONObject? {
        if (!file.isFile || file.length() > 1_200_000) return null
        val text = file.readText(Charsets.UTF_8)
        BackupCodec.requireStrictJson(text)
        return JSONObject(text).takeIf { value ->
            value.optInt("schemaVersion") == 2 && value.optLong("expiresAt") in (now + 1)..(now + 86_400_000L)
        }
    }

    internal suspend fun searchDocuments(now: Long, legacyTracks: suspend () -> List<Track>): List<LyricsSearchDocument> {
        val files = folder.listFiles()?.filter { it.isFile && cacheName.matches(it.name) }
            ?.sortedByDescending(File::lastModified).orEmpty().take(100)
        if (files.isEmpty()) return emptyList()
        var legacyFiles: Map<String, Track>? = null
        var remainingBytes = 8L * 1024 * 1024
        val context = currentCoroutineContext()
        return files.mapNotNull { path ->
            context.ensureActive()
            val size = path.length()
            if (size !in 1..minOf(remainingBytes, 1_200_000L)) return@mapNotNull null
            remainingBytes -= size
            val value = runCatching { readCurrent(path, now) }.getOrNull() ?: return@mapNotNull null
            if (value.optBoolean("instrumental")) return@mapNotNull null
            val text = runCatching {
                val plain = value.getString("plain").takeIf { it.length <= 256_000 } ?: return@runCatching null
                boundedLyricsSearchText(plain) {
                    val lines = value.getJSONArray("lines")
                    if (lines.length() > 20_000) return@runCatching null
                    (0 until lines.length()).asSequence().map { lines.getJSONObject(it).getString("text") }
                }
            }.getOrNull()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val storedTrack = value.optJSONObject("searchTrack")?.let(::decodeSearchTrack)
                ?.takeIf { file(lyricsCacheKey(it)).name == path.name }
            val track = storedTrack ?: (legacyFiles ?: legacyTracks().take(500).associateBy { file(lyricsCacheKey(it)).name }
                .also { legacyFiles = it })[path.name] ?: return@mapNotNull null
            LyricsSearchDocument(track, text, value.getLong("expiresAt"))
        }
    }

    fun write(key:String,result:LyricsResult,expiresAt:Long,track: Track? = null) {
        runCatching {
            if(!folder.exists() && !folder.mkdirs())return
            // A killed process can leave its one atomic-write staging file behind.
            folder.listFiles()?.filter {it.name.matches(Regex("[0-9a-f]{64}\\.json\\.tmp"))}?.forEach {it.delete()}
            val target=file(key);val temporary=File(folder,target.name+".tmp")
            try {
                val json=JSONObject().put("schemaVersion",2).put("expiresAt",expiresAt).put("plain",result.plain).put("instrumental",result.instrumental).put("source",result.source)
                    .put("lines",JSONArray().also {rows->result.lines.forEach {line->
                        val row=JSONObject().put("timeMs",line.timeMs).put("text",line.text)
                        if(line.endTimeMs>=0L)row.put("endTimeMs",line.endTimeMs)
                        if(line.words.isNotEmpty())row.put("words",JSONArray().also {wordRows->line.words.forEach {word->
                            wordRows.put(JSONObject().put("timeMs",word.timeMs).put("endTimeMs",word.endTimeMs).put("text",word.text))
                        }})
                        rows.put(row)
                    }}).apply {
                        if (track != null && !result.instrumental && result.hasContent()) put("searchTrack", encodeSearchTrack(track))
                    }.toString()
                if(json.toByteArray(Charsets.UTF_8).size>1_200_000)return
                temporary.writeText(json,Charsets.UTF_8)
                // Never delete the previous offline lyrics before a replacement
                // succeeds. API 26+ supports atomic rename within this directory.
                replace(temporary,target)
                folder.listFiles()?.filter {it.name.matches(Regex("[0-9a-f]{64}\\.json"))}
                    ?.sortedByDescending {it.lastModified()}?.drop(100)?.forEach {it.delete()}
            } finally {temporary.delete()}
        }
    }

    private fun encodeSearchTrack(track: Track) = JSONObject()
        .put("id", track.id).put("title", track.title).put("artist", track.artist).put("album", track.album)
        .put("durationMs", track.durationMs).put("source", track.source).put("sourceId", track.sourceId)

    private fun decodeSearchTrack(value: JSONObject): Track? {
        val id = value.optText("id").takeIf { it.isNotBlank() && it.length <= 512 } ?: return null
        val title = value.optText("title").takeIf { it.isNotBlank() && it.length <= 1_000 } ?: return null
        val source = value.optText("source").takeIf { it.isNotBlank() && it.length <= 40 } ?: return null
        val duration = value.optLong("durationMs").takeIf { it in 0..604_800_000 } ?: 0
        return Track(id, title, value.optText("artist").take(1_000), value.optText("album").take(1_000), duration,
            source, value.optText("sourceId").take(256), addedAt = 0)
    }

    private companion object {
        const val hex = "0123456789abcdef"
        val cacheName = Regex("[0-9a-f]{64}\\.json")
    }
}
