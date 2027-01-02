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
        if (file.length() !in 1..2_097_152) null else {
            val root = JSONObject(file.readText())
            val tracks = decodeTracks(root.getJSONArray("tracks"))
            val mixes = root.getJSONArray("mixes").objects().map { mix ->
                val songs = decodeTracks(mix.getJSONArray("tracks"))
                DailyMix(mix.getString("id"), mix.getString("title"), mix.getString("subtitle"),
                    strings(mix.getJSONArray("artists")), songs, mixCovers(songs))
            }
            val forYouCollections = root.optJSONArray("forYouCollections")?.objects()?.mapNotNull { col ->
                val kind = runCatching { HomeCollectionKind.valueOf(col.optString("kind")) }
                    .getOrDefault(HomeCollectionKind.TASTE_PICK)
                val artistKey = decodeCatalogKey(col.optJSONObject("artistKey"))
                HomeCollection(
                    id = col.optString("id"),
                    title = col.optString("title"),
                    subtitle = col.optString("subtitle"),
                    coverUrl = col.optString("coverUrl"),
                    secondaryCoverUrl = col.optString("secondaryCoverUrl"),
                    tracks = col.optJSONArray("tracks")?.let(::decodeTracks).orEmpty(),
                    kind = kind,
                    mixId = col.optString("mixId").takeIf(String::isNotBlank),
                    artistKey = artistKey,
                ).takeIf { it.id.isNotBlank() && it.title.isNotBlank() }
            }.orEmpty()
            val discoveries = root.optJSONArray("discoveries")?.objects()?.mapNotNull { item ->
                HomeDiscoveryItem(
                    id = item.optString("id"),
                    title = item.optString("title"),
                    subtitle = item.optString("subtitle"),
                    coverUrl = item.optString("coverUrl"),
                    track = item.optJSONObject("track")?.let(::decodeTrack),
                    artistKey = decodeCatalogKey(item.optJSONObject("artistKey")),
                    tracks = item.optJSONArray("tracks")?.let(::decodeTracks).orEmpty(),
                    isNewArtist = item.optBoolean("isNewArtist", false),
                ).takeIf { it.id.isNotBlank() && it.title.isNotBlank() }
            }.orEmpty()
            val newReleases = root.optJSONArray("newReleases")?.objects()?.mapNotNull { rel ->
                val type = rel.optString("releaseType").takeIf(String::isNotBlank)?.let { raw ->
                    runCatching { ReleaseType.valueOf(raw) }.getOrNull()
                }
                HomeReleaseItem(
                    id = rel.optString("id"),
                    title = rel.optString("title"),
                    artist = rel.optString("artist"),
                    coverUrl = rel.optString("coverUrl"),
                    releaseDate = rel.optString("releaseDate"),
                    releaseTimestampMs = rel.optLong("releaseTimestampMs", 0L),
                    releaseType = type,
                    albumKey = decodeCatalogKey(rel.optJSONObject("albumKey")),
                    sampleTrack = rel.optJSONObject("sampleTrack")?.let(::decodeTrack),
                    reason = rel.optString("reason"),
                ).takeIf { it.id.isNotBlank() && it.title.isNotBlank() }
            }.orEmpty()
            val basis = RecommendationBasis.valueOf(root.getString("basis"))
            val defaultHasPersonalization = basis == RecommendationBasis.LISTENING || basis == RecommendationBasis.CHOSEN_ARTISTS
            HomeShelf(
                root.getString("day"),
                strings(root.getJSONArray("settings")),
                DiscoveryState(
                    tracks = tracks,
                    description = root.getString("description"),
                    dailyMixes = mixes,
                    basis = basis,
                    forYouCollections = forYouCollections,
                    discoveries = discoveries,
                    newReleases = newReleases,
                    isColdStart = root.optBoolean("isColdStart", !defaultHasPersonalization),
                    hasPersonalizationData = root.optBoolean("hasPersonalizationData", defaultHasPersonalization),
                ),
                earlierWave = root.optJSONArray("earlier")?.let(::decodeTracks).orEmpty(),
                edition = root.optLong("edition"),
            ).takeIf { tracks.isNotEmpty() || forYouCollections.isNotEmpty() }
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
            .put("forYouCollections", JSONArray(state.forYouCollections.map { col ->
                JSONObject().put("id", col.id).put("title", col.title).put("subtitle", col.subtitle)
                    .put("coverUrl", col.coverUrl).put("secondaryCoverUrl", col.secondaryCoverUrl)
                    .put("tracks", encodeTracks(col.tracks)).put("kind", col.kind.name)
                    .put("mixId", col.mixId.orEmpty())
                    .apply { col.artistKey?.let { put("artistKey", encodeCatalogKey(it)) } }
            }))
            .put("discoveries", JSONArray(state.discoveries.map { item ->
                JSONObject().put("id", item.id).put("title", item.title).put("subtitle", item.subtitle)
                    .put("coverUrl", item.coverUrl).put("tracks", encodeTracks(item.tracks))
                    .put("isNewArtist", item.isNewArtist)
                    .apply {
                        item.track?.let { put("track", encodeTrack(it)) }
                        item.artistKey?.let { put("artistKey", encodeCatalogKey(it)) }
                    }
            }))
            .put("newReleases", JSONArray(state.newReleases.map { rel ->
                JSONObject().put("id", rel.id).put("title", rel.title).put("artist", rel.artist)
                    .put("coverUrl", rel.coverUrl).put("releaseDate", rel.releaseDate)
                    .put("releaseTimestampMs", rel.releaseTimestampMs)
                    .put("releaseType", rel.releaseType?.name.orEmpty())
                    .put("reason", rel.reason)
                    .apply {
                        rel.albumKey?.let { put("albumKey", encodeCatalogKey(it)) }
                        rel.sampleTrack?.let { put("sampleTrack", encodeTrack(it)) }
                    }
            }))
            .put("isColdStart", state.isColdStart)
            .put("hasPersonalizationData", state.hasPersonalizationData)
        file.parentFile?.mkdirs()
        val pending = File(file.parentFile, "${file.name}.tmp")
        try {
            pending.writeText(root.toString())
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private fun strings(array: JSONArray) = (0 until array.length()).map(array::getString)
    private fun encodeCatalogKey(key: CatalogKey) = JSONObject().put("source", key.source).put("id", key.id)
    private fun decodeCatalogKey(obj: JSONObject?): CatalogKey? {
        if (obj == null) return null
        val source = obj.optString("source")
        val id = obj.optString("id")
        return if (source.isNotBlank() && id.isNotBlank()) CatalogKey(source, id) else null
    }
    private fun encodeTrack(t: Track) = JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist).put("album", t.album)
        .put("ms", t.durationMs).put("source", t.source).put("sid", t.sourceId).put("url", t.sourceUrl)
        .put("cover", t.coverUrl).put("mime", t.mimeType).put("added", t.addedAt)
    private fun encodeTracks(tracks: List<Track>) = JSONArray(tracks.map(::encodeTrack))
    private fun decodeTrack(t: JSONObject) = Track(t.getString("id"), t.getString("title"), t.getString("artist"), t.getString("album"),
        t.getLong("ms"), t.getString("source"), t.getString("sid"), t.getString("url"),
        coverUrl = t.getString("cover"), mimeType = t.getString("mime"), addedAt = t.getLong("added"))
    private fun decodeTracks(array: JSONArray) = array.objects().map(::decodeTrack)
}

internal fun mixCovers(tracks: List<Track>) = tracks.map { it.coverUrl }.filter(String::isNotBlank).distinct().take(4)
