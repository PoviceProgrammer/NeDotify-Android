package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

internal enum class HomeRelation { RADIO, RELEASE_OR_CREDIT, ARTIST_RADIO, ARTIST }

internal data class HomeCandidate(
    val track: Track,
    val seed: RiffTasteSeed,
    val providerRank: Int,
    val relation: HomeRelation,
)

internal suspend fun <T> homeSourceCall(block: suspend () -> List<T>): List<T> = try {
    withTimeoutOrNull(5_000) { block() }.orEmpty()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    emptyList()
}

/** Search identifies an anchor on a second catalog. Only its related queue enters the pool. */
internal suspend fun collectHomeCandidates(
    gateway: RiffDiscoveryGateway,
    seeds: List<RiffTasteSeed>,
): List<HomeCandidate> = coroutineScope {
    val slots = Semaphore(4)
    suspend fun request(block: suspend () -> List<Track>) = slots.withPermit { homeSourceCall(block) }
    val anchors = seeds.take(6)
    // Expand one native catalog record using its actual album and contributor IDs.
    val catalogSeed = anchors.firstOrNull { it.source == "deezer" && it.sourceId.isNotBlank() }
    val credits = async {
        if (catalogSeed == null) emptyList() else request { gateway.releaseAndCredits(catalogSeed.sourceId) }
            .mapIndexed { rank, track -> HomeCandidate(track, catalogSeed, rank, HomeRelation.RELEASE_OR_CREDIT) }
    }
    val radios = anchors.distinctBy { artistKey(it.artist) }.associate { seed ->
        artistKey(seed.artist) to async { request { gateway.artistRadio(seed.artist) } }
    }
    anchors.map { seed ->
        async {
            val directSources = if (seed.title.isBlank()) emptyList() else listOf("youtube", "soundcloud")
            val direct = directSources.map { source ->
                async {
                    val id = if (source == seed.source && seed.sourceId.isNotBlank()) seed.sourceId else {
                        val hits = request { gateway.search(source, "${seed.artist} ${seed.title}".take(200)) }
                        val target = CatalogTrack("home", seed.trackId, seed.title, listOf(seed.artist), durationMs = seed.durationMs)
                        CatalogMatcher.match(target, hits.filter { it.source == source })?.track?.sourceId
                    }
                    if (id.isNullOrBlank()) emptyList() else request {
                        if (source == "youtube") gateway.relatedYouTube(id) else gateway.relatedSoundCloud(id)
                    }.take(30).mapIndexed { rank, track -> HomeCandidate(track, seed, rank, HomeRelation.RADIO) }
                }
            }.awaitAll().flatten()
            val radio = radios.getValue(artistKey(seed.artist)).await().mapIndexed { rank, track ->
                HomeCandidate(track, seed, rank, HomeRelation.ARTIST_RADIO)
            }
            direct + radio
        }
    }.awaitAll().flatten() + credits.await()
}

/** Deezer rows carry native catalog IDs. The existing playback resolver matches audio on play. */
internal class HomeDeezerCatalog(
    private val network: MusicNetwork,
    private val budget: SearchProviderBudget = SearchProviderBudget(),
) {
    private val catalogId = Regex("[1-9][0-9]{0,19}")
    suspend fun popular() = tracks("https://api.deezer.com/chart/0/tracks?limit=50")

    suspend fun artistRadio(name: String): List<Track> {
        val url = "https://api.deezer.com/search/artist".toHttpUrl().newBuilder()
            .addQueryParameter("q", name).addQueryParameter("limit", "3").build()
        val artist = rows(url.toString()).firstOrNull { artistKey(it.optText("name")) == artistKey(name) }
        val id = artist?.optText("id")?.takeIf(catalogId::matches) ?: return emptyList()
        return tracks("https://api.deezer.com/artist/$id/radio?limit=25")
    }

    suspend fun releaseAndCredits(id: String): List<Track> {
        if (!catalogId.matches(id)) return emptyList()
        val entry = deezerJson("https://api.deezer.com/track/$id", maxBytes = 256 * 1024)
        if (entry.optText("id") != id) return emptyList()
        val bpm = entry.optDouble("bpm").takeIf { it.isFinite() && it in 30.0..260.0 }
        val gain = entry.optDouble("gain").takeIf { it.isFinite() }
        val release = entry.optJSONObject("album")
        val parsedDate = WaveReleaseDateParser.parse(
            entry.optText("release_date").ifBlank { release?.optText("release_date").orEmpty() },
        )
        if (bpm != null || gain != null || parsedDate != null) {
            WaveMetadataCache.putTrack(
                "deezer:$id",
                WaveTrackMetadata(
                    bpm = bpm,
                    gainDb = gain,
                    releaseDate = parsedDate?.formatted.orEmpty(),
                    releaseTimestampMs = parsedDate?.timestampMs ?: 0L,
                ),
            )
        }
        val albumId = release?.optText("id")?.takeIf(catalogId::matches)
        val main = entry.optJSONObject("artist")?.optText("id")
        val guest = entry.optJSONArray("contributors")?.objects().orEmpty()
            .firstOrNull { it.optText("role") in setOf("Main", "Featured") && it.optText("id") != main }
            ?.optText("id")?.takeIf(catalogId::matches)
        val siblings = if (albumId == null) emptyList() else homeSourceCall {
            rows("https://api.deezer.com/album/$albumId/tracks?limit=10").mapNotNull { row ->
                deezerTrack(row.put("album", release))?.takeUnless { it.sourceId == id }
            }.take(4)
        }
        val collaborations = if (guest == null) emptyList() else homeSourceCall {
            tracks("https://api.deezer.com/artist/$guest/top?limit=5").filterNot { it.sourceId == id }.take(4)
        }
        return (siblings + collaborations).distinctBy { it.id }
    }

    private suspend fun tracks(url: String) = rows(url).mapNotNull(::deezerTrack).distinctBy { it.id }
    private suspend fun rows(url: String) = deezerJson(url, maxBytes = 512 * 1024)
        .optJSONArray("data")?.objects().orEmpty()

    private suspend fun deezerJson(url: String, maxBytes: Int = 512 * 1024): JSONObject =
        budget.request("deezer", timeoutMs = 6_000L, background = true) {
            val root = sourceObject(network.get(url, maxBytes = maxBytes))
            root.optJSONObject("error")?.let { throw deezerFailureFor(it) }
            root
        }
}
