package ru.nedotify.app.data

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject

internal data class HomeShelf(val day: String, val artistSettings: List<String>, val state: DiscoveryState,
    val earlierWave: List<Track> = emptyList(), val edition: Long = 0)

/** Rebuildable display metadata only. Library, playback URLs and playback state live elsewhere. */
internal class HomeShelfCache(private val file: File) {
    fun read(): HomeShelf? = try {
        if (file.length() !in 1..1_048_576) null else {
            val root = JSONObject(file.readText())
            val tracks = decodeTracks(root.getJSONArray("tracks"))
            val mixes = root.getJSONArray("mixes").objects().map { mix ->
                val songs = decodeTracks(mix.getJSONArray("tracks"))
                DailyMix(mix.getString("id"), mix.getString("title"), mix.getString("subtitle"),
                    strings(mix.getJSONArray("artists")), songs, mixCovers(songs))
            }
            HomeShelf(root.getString("day"), strings(root.getJSONArray("settings")), DiscoveryState(
                tracks = tracks, description = root.getString("description"), dailyMixes = mixes,
                basis = RecommendationBasis.valueOf(root.getString("basis")),
            ), earlierWave = root.optJSONArray("earlier")?.let(::decodeTracks).orEmpty(),
                edition = root.optLong("edition")).takeIf { tracks.isNotEmpty() }
        }
    } catch (_: Exception) { null }

    fun write(shelf: HomeShelf) {
        val state = shelf.state
        val root = JSONObject().put("day", shelf.day).put("settings", JSONArray(shelf.artistSettings))
            .put("earlier", encodeTracks(shelf.earlierWave)).put("edition", shelf.edition)
            .put("basis", state.basis.name).put("description", state.description).put("tracks", encodeTracks(state.tracks))
            .put("mixes", JSONArray(state.dailyMixes.map { mix ->
                JSONObject().put("id", mix.id).put("title", mix.title).put("subtitle", mix.subtitle)
                    .put("artists", JSONArray(mix.artists)).put("tracks", encodeTracks(mix.tracks))
            }))
        val pending = File(file.parentFile, "${file.name}.tmp")
        try {
            pending.writeText(root.toString())
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private fun strings(array: JSONArray) = (0 until array.length()).map(array::getString)
    private fun encodeTracks(tracks: List<Track>) = JSONArray(tracks.map { t ->
        JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist).put("album", t.album)
            .put("ms", t.durationMs).put("source", t.source).put("sid", t.sourceId).put("url", t.sourceUrl)
            .put("cover", t.coverUrl).put("mime", t.mimeType).put("added", t.addedAt)
    })
    private fun decodeTracks(array: JSONArray) = array.objects().map { t ->
        Track(t.getString("id"), t.getString("title"), t.getString("artist"), t.getString("album"),
            t.getLong("ms"), t.getString("source"), t.getString("sid"), t.getString("url"),
            coverUrl = t.getString("cover"), mimeType = t.getString("mime"), addedAt = t.getLong("added"))
    }
}

internal fun mixCovers(tracks: List<Track>) = tracks.map { it.coverUrl }.filter(String::isNotBlank).distinct().take(4)
