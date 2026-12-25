package ru.nedotify.app.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import ru.nedotify.app.downloads.retryAfterTime

internal data class WaveCatalogTrack(val track: Track, val affinity: Double, val mbid: String? = null,
    val isrc: String? = null, val origin: String = track.source, val anchor: String? = null, val indirect: Boolean = false)

/** Independent cursors for each mode's fixed tag list, scoped to a single Wave session. */
internal class WaveTagRotation {
    private val offsets = mutableMapOf<List<String>, Int>()

    @Synchronized fun next(tags: List<String>, count: Int): List<String> {
        val choices = tags.filter(String::isNotBlank).distinct()
        if (choices.isEmpty()) return emptyList()
        val offset = offsets[choices] ?: 0
        val batch = List(minOf(count, choices.size)) { choices[(offset + it) % choices.size] }
        offsets[choices] = (offset + batch.size) % choices.size
        return batch
    }
}

/** Anonymous lookups use only the seed's public metadata. */
internal class WaveCatalog(
    private val network: MusicNetwork,
    private val config: WaveRankingConfig,
    private val budget: SearchProviderBudget = SearchProviderBudget(),
) {
    private val artistIds = HashMap<String, String?>()
    private val moodTags = WaveTagRotation()
    private val playlistOffsets = mutableMapOf<String, Int>()
    private val brainz = Mutex()
    private val brainzNext = mutableMapOf<String, Long>()
    private val numericId = Regex("[1-9][0-9]{0,19}")
    private val mbidPattern = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    private val isrcPattern = Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")
    private val featuredArtist = Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s+""")

    private fun cleanArtistName(raw: String): String =
        RiffTrackIdentity.stripYoutubeTopic(raw).split(featuredArtist, limit = 2).first().trim()

    private fun catalogArtistKey(raw: String): String =
        HomeRecordingIdentity.artistKey(raw).ifBlank { artistKey(raw) }

    suspend fun listenBrainz(artist: String, secondHop: Boolean = false): List<WaveCatalogTrack> {
        val cleaned = cleanArtistName(artist)
        if (cleaned.isBlank()) return emptyList()
        val seedId = brainz.withLock {
            val name = catalogArtistKey(cleaned)
            if (artistIds.containsKey(name)) return@withLock artistIds[name]
            val literal = cleaned.replace("\\", "\\\\").replace("\"", "\\\"")
            val result = brainzGet("https://musicbrainz.org/ws/2/artist/", mapOf(
                "query" to "artist:\"$literal\" OR alias:\"$literal\"", "fmt" to "json", "limit" to "30",
            ))
            val rows = result.optJSONArray("artists")?.objects().orEmpty()
            val id = rows.mapNotNull { row ->
                val rowId = row.optText("id").takeIf(mbidPattern::matches) ?: return@mapNotNull null
                val exactName = catalogArtistKey(row.optText("name")) == name
                val exactAlias = !exactName &&
                    row.optJSONArray("aliases")?.objects().orEmpty().any { catalogArtistKey(it.optText("name")) == name }
                if (!exactName && !exactAlias) return@mapNotNull null
                val score = row.optInt("score", 0)
                Triple(rowId, exactName, score)
            }.sortedWith(
                compareByDescending<Triple<String, Boolean, Int>> { it.second }
                    .thenByDescending { it.third },
            ).firstOrNull()?.first
            if (artistIds.size >= 100) artistIds.clear()
            artistIds[name] = id
            id
        } ?: return emptyList()

        suspend fun radio(id: String): List<JSONObject> = brainz.withLock {
            val row = brainzGet("https://api.listenbrainz.org/1/lb-radio/artist/$id", mapOf(
                "mode" to "easy", "max_similar_artists" to "6", "max_recordings_per_artist" to "4",
                "pop_begin" to "0", "pop_end" to "100",
            ))
            row.keys().asSequence().flatMap { row.optJSONArray(it)?.objects().orEmpty().asSequence() }
                .filter { it.optText("similar_artist_mbid") != id }.toList()
        }
        val firstHop = radio(seedId)
        val records = if (secondHop) {
            val bridge = firstHop.map { it.optText("similar_artist_mbid") }.firstOrNull(mbidPattern::matches)
                ?: return emptyList()
            radio(bridge).filterNot { it.optText("similar_artist_mbid") == seedId }
        } else firstHop
        val ids = records.map { it.optText("recording_mbid") }.filter(mbidPattern::matches).distinct().take(24)
        if (ids.isEmpty()) return emptyList()
        val metadata = brainz.withLock {
            brainzGet("https://api.listenbrainz.org/1/metadata/recording/", mapOf(
                "recording_mbids" to ids.joinToString(","), "inc" to "artist",
            ))
        }
        return ids.mapNotNull { id ->
            val item = metadata.optJSONObject(id) ?: return@mapNotNull null
            val recording = item.optJSONObject("recording") ?: return@mapNotNull null
            val title = recording.optText("name").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val credit = item.optJSONObject("artist")?.optText("name")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val isrc = recording.optJSONArray("isrcs")?.let { codes ->
                (0 until codes.length()).map { codes.optString(it) }.filter(isrcPattern::matches).distinct().singleOrNull()
            }
            WaveCatalogTrack(Track("musicbrainz:$id", title, credit, source = "musicbrainz", sourceId = id,
                durationMs = recording.optLong("length").coerceAtLeast(0)),
                if (secondHop) config.secondHopAffinity else config.listenBrainzAffinity, id, isrc,
                if (secondHop) "ListenBrainz · второй переход" else "ListenBrainz")
        }
    }

    suspend fun deezerRelated(artist: String): List<WaveCatalogTrack> = coroutineScope {
        val cleaned = cleanArtistName(artist)
        if (cleaned.isBlank()) return@coroutineScope emptyList()
        val targetKey = catalogArtistKey(cleaned)
        suspend fun rows(path: String, params: Map<String, String>): List<JSONObject> =
            deezerJson(url("https://api.deezer.com/$path", params), maxBytes = 512 * 1024)
                .optJSONArray("data")?.objects().orEmpty()
        val id = rows("search/artist", mapOf("q" to cleaned, "limit" to "25"))
            .filter { catalogArtistKey(it.optText("name")) == targetKey && numericId.matches(it.optText("id")) }
            .sortedByDescending { it.optLong("nb_fan", 0L) }
            .firstOrNull()?.optText("id") ?: return@coroutineScope emptyList()
        rows("artist/$id/related", mapOf("limit" to "4")).map { it.optText("id") }
            .filter { it != id && numericId.matches(it) }.distinct().map { related ->
                async { homeSourceCall {
                    rows("artist/$related/top", mapOf("limit" to "5")).mapNotNull { row ->
                        deezerTrack(row)?.let { track -> WaveCatalogTrack(track, config.deezerAffinity,
                            isrc = row.optText("isrc").takeIf(isrcPattern::matches), origin = "Deezer") }
                    }
                } }
            }.awaitAll().flatten()
    }

    // Two requests per refill: one playlist search and one page of its tracks.
    suspend fun deezerMoodTracks(tags: List<String>): List<WaveCatalogTrack> = homeSourceCall {
        val tag = moodTags.next(tags, 1).firstOrNull() ?: return@homeSourceCall emptyList()
        val limit = config.moodCatalogLimit
        suspend fun page(path: String, params: Map<String, String> = emptyMap()): List<JSONObject> {
            val endpoint = url("https://api.deezer.com/$path", params + ("limit" to limit.toString()))
            return deezerJson(endpoint, maxBytes = 512 * 1024)
                .optJSONArray("data")?.objects().orEmpty().take(limit)
        }
        val playlists = page("search/playlist", mapOf("q" to tag))
            .filterNot { it.optInt("nb_tracks", -1) == 0 }
            .mapNotNull(::parseDeezerPlaylistRow).distinctBy { it.id }
        if (playlists.isEmpty()) return@homeSourceCall emptyList()
        val playlist = synchronized(playlistOffsets) {
            val index = (playlistOffsets[tag] ?: 0) % playlists.size
            playlistOffsets[tag] = (index + 1) % playlists.size
            playlists[index]
        }
        // A search term describes the request, never a provider-supplied track tag.
        page("playlist/${playlist.id}/tracks").mapNotNull { row ->
            deezerTrack(row)?.let { track ->
                WaveCatalogTrack(track, config.deezerAffinity, isrc = row.optText("isrc").takeIf(isrcPattern::matches),
                    origin = "Deezer · ${playlist.title}")
            }
        }.distinctBy { it.track.id }
    }

    suspend fun deezerChartTracks(limit: Int = 20): List<WaveCatalogTrack> = homeSourceCall {
        deezerJson(url("https://api.deezer.com/chart/0/tracks", mapOf("limit" to limit.coerceIn(5, 40).toString())), maxBytes = 512 * 1024)
            .optJSONArray("data")?.objects().orEmpty().mapNotNull { row ->
                deezerTrack(row)?.let { track ->
                    WaveCatalogTrack(
                        track,
                        config.secondHopAffinity,
                        isrc = row.optText("isrc").takeIf(isrcPattern::matches),
                        origin = "Deezer · обзор",
                    )
                }
            }.distinctBy { it.track.id }
    }

    private suspend fun deezerJson(url: String, maxBytes: Int = 512 * 1024): JSONObject =
        budget.request("deezer", timeoutMs = 6_000L, background = true) {
            val root = sourceObject(network.get(url, maxBytes = maxBytes))
            root.optJSONObject("error")?.let { throw deezerFailureFor(it) }
            root
        }

    private suspend fun brainzGet(base: String, params: Map<String, String>): JSONObject {
        val host = base.toHttpUrl().host
        delay(((brainzNext[host] ?: 0L) - System.currentTimeMillis()).coerceAtLeast(0))
        brainzNext[host] = System.currentTimeMillis() + 1_100
        return try {
            val response = network.waveCatalogResponse(url(base, params))
            if (response.remaining == 0 && response.resetInSeconds != null) {
                brainzNext[host] = maxOf(brainzNext.getValue(host), System.currentTimeMillis() + response.resetInSeconds * 1_000)
            }
            response.json
        } catch (failure: SourceFailure) {
            if (failure.requestsDelay()) {
                val now = System.currentTimeMillis()
                brainzNext[host] = failure.retryAfter?.let { retryAfterTime(it, now) } ?: (now + 5_000)
            }
            throw failure
        }
    }

    private fun url(base: String, params: Map<String, String>): String =
        base.toHttpUrl().newBuilder().apply { params.forEach { (key, value) -> addQueryParameter(key, value) } }.build().toString()
}

internal data class WaveCatalogResponse(val json: JSONObject, val remaining: Int?, val resetInSeconds: Long?)
