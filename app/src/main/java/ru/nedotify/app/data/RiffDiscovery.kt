package ru.nedotify.app.data

import java.text.Normalizer
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

data class DailyMix(
    val id: String,
    val title: String,
    val subtitle: String,
    val artists: List<String>,
    val tracks: List<Track>,
    val coverUrls: List<String>,
)

data class RiffTasteSeed(
    val trackId: String,
    val title: String,
    val artist: String,
    val source: String,
    val sourceId: String,
    val weight: Double,
    val favorite: Boolean,
    val durationMs: Long = 0,
)

data class RiffTasteProfile(
    val topArtists: List<String>,
    val dominantCyrillic: Boolean,
    val seeds: List<RiffTasteSeed>,
    val trackCount: Int,
)

data class DiscoveryHint(
    val title: String,
    val artist: String,
    val durationMs: Long = 0,
    val sourceTag: String = "related",
    val matchScore: Double = 0.7,
    val seedArtist: String = "",
    val seedWeight: Double = 1.0,
)

data class ScoredDiscoveryTrack(
    val track: Track,
    val score: Double,
    val sourceTag: String,
)

/** Track identity normalization, duplicate/variant detection and spam filtering ported from Riff. */
object RiffTrackIdentity {
    private val topicSuffix = Regex("\\s*-\\s*topic\\b", RegexOption.IGNORE_CASE)
    private val artistNoise = Regex("\\b(vevo|official|records|topic)\\b", RegexOption.IGNORE_CASE)
    private val artistSplit = Regex("[,;&/]|\\s+(?:feat\\.?|ft\\.?|featuring|with|x|×)\\s+", RegexOption.IGNORE_CASE)
    private val titleParenOfficial = Regex("\\s*\\([^)]*official[^)]*\\)", RegexOption.IGNORE_CASE)
    private val titleBracket = Regex("\\s*\\[[^\\]]*\\]")
    private val titleParenMedia = Regex("\\s*\\([^)]*(?:video|audio|remaster(?:ed)?|lyrics?|visualizer)[^)]*\\)", RegexOption.IGNORE_CASE)
    private val titleFeatTrailing = Regex("\\s*(?:feat\\.?|ft\\.)\\s+[^(\\[-]+", RegexOption.IGNORE_CASE)
    private val titleParenFeat = Regex("\\s*\\((?:feat\\.?|ft\\.)[^)]*\\)", RegexOption.IGNORE_CASE)
    private val allParens = Regex("\\([^)]*\\)|\\[[^\\]]*\\]")
    private val variantWords = Regex("\\b(slowed|reverb|sped\\s+up|speed\\s+up|nightcore|remix|edit|version|prod|feat|ft|official|audio|video|lyrics)\\b", RegexOption.IGNORE_CASE)
    private val nonAlphaNum = Regex("[^\\p{L}\\p{N}\\s]")
    private val spaces = Regex("\\s+")
    private val cyrillic = Regex("[\\u0400-\\u04FF]")
    private val spamTitle = Regex("\\b(karaoke|instrumental\\s+cover|ringtone|8d\\s+audio|1\\s*hour|10\\s*hours?|loop(?:ed)?|earrape|nightcore|bass\\s+boosted|sped\\s+up|slowed\\s*(?:\\+|and)?\\s*reverb)\\b", RegexOption.IGNORE_CASE)

    fun stripYoutubeTopic(artist: String): String =
        topicSuffix.replace(artist, "").trim()

    fun splitDisplayArtists(raw: String): List<String> =
        artistSplit.split(raw)
            .map { stripYoutubeTopic(it).trim().replace(Regex("^\\.+\\s*|^[-–—]\\s*"), "") }
            .filter { it.isNotBlank() && it.lowercase(Locale.ROOT) !in setOf("various artists", "unknown artist", "неизвестный исполнитель") }

    fun normalizedPrimaryArtist(artist: String): String {
        var value = Normalizer.normalize(artist, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё', 'е')
        value = topicSuffix.replace(value, "")
        value = artistNoise.replace(value, "")
        val first = artistSplit.split(value).firstOrNull { it.trim().isNotEmpty() }.orEmpty()
        return spaces.replace(nonAlphaNum.replace(first, " "), " ").trim()
    }

    fun titleOnlyKey(title: String): String {
        var value = Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё', 'е')
        value = titleParenOfficial.replace(value, "")
        value = titleBracket.replace(value, "")
        value = titleParenMedia.replace(value, "")
        value = titleFeatTrailing.replace(value, "")
        value = titleParenFeat.replace(value, "")
        return spaces.replace(nonAlphaNum.replace(value, " "), " ").trim()
    }

    fun normalizedKey(artist: String, title: String): String =
        "${normalizedPrimaryArtist(artist)}::${titleOnlyKey(title)}"

    fun coreTitleRoot(title: String): String {
        var value = Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё', 'е')
        value = titleFeatTrailing.replace(value, " ")
        value = allParens.replace(value, " ")
        value = variantWords.replace(value, " ")
        return spaces.replace(nonAlphaNum.replace(value, " "), " ").trim()
    }

    fun isDuplicateOrVariant(a: Track, b: Track): Boolean {
        val artistA = normalizedPrimaryArtist(a.artist)
        val artistB = normalizedPrimaryArtist(b.artist)
        if (artistA.isEmpty() || artistB.isEmpty() || artistA != artistB) return false
        val rootA = coreTitleRoot(a.title)
        val rootB = coreTitleRoot(b.title)
        if (rootA.isEmpty() || rootB.isEmpty()) return false
        if (rootA == rootB) return true
        val minLen = minOf(rootA.length, rootB.length)
        if (minLen >= 6 && (rootA.contains(rootB) || rootB.contains(rootA))) return true
        val tokensA = rootA.split(' ').filter { it.isNotEmpty() }.toSet()
        val tokensB = rootB.split(' ').filter { it.isNotEmpty() }.toSet()
        if (tokensA.isEmpty() || tokensB.isEmpty()) return false
        val common = tokensA.intersect(tokensB).size
        val maxSize = maxOf(tokensA.size, tokensB.size)
        if (maxSize > 0 && common.toDouble() / maxSize >= 0.65) return true
        val dice = (2.0 * common) / (tokensA.size + tokensB.size)
        return dice >= 0.65
    }

    fun isSpamOrUnofficial(title: String, durationMs: Long, artist: String): Boolean {
        if (durationMs > 720_000L) return true
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return true
        if (spamTitle.containsMatchIn(cleanTitle)) return true
        val cleanArtist = artist.trim().lowercase(Locale.ROOT)
        if ("karaoke" in cleanArtist) return true
        return false
    }

    fun containsCyrillic(text: String): Boolean = cyrillic.containsMatchIn(text)
}

internal fun parseYouTubeDurationMs(text: String): Long {
    val parts = text.trim().split(':').mapNotNull { it.toLongOrNull() }
    if (parts.isEmpty() || parts.size > 3 || parts.any { it < 0 }) return 0L
    val seconds = parts.fold(0L) { acc, part -> acc * 60 + part }
    return (seconds * 1_000L).coerceIn(0L, 604_800_000L)
}

/** Provider abstraction so Riff discovery & Smart Playlist online expansion are fully JVM-testable. */
interface RiffDiscoveryGateway {
    suspend fun popular(): List<Track> = emptyList()
    suspend fun appleChart(): List<Track> = emptyList()
    suspend fun artistRadio(artist: String): List<Track> = emptyList()
    suspend fun releaseAndCredits(trackId: String): List<Track> = emptyList()
    suspend fun search(source: String, query: String): List<Track>
    suspend fun relatedSoundCloud(sourceId: String): List<Track>
    suspend fun relatedYouTube(videoId: String): List<Track>
    suspend fun lastFmSimilar(artist: String, title: String): List<DiscoveryHint>
    suspend fun deezerRelatedAndRadio(artist: String): List<DiscoveryHint>
    suspend fun artistReleases(artist: String): List<HomeReleaseItem> = emptyList()
    suspend fun moodTagTracks(tag: String): List<Track> = emptyList()
    suspend fun enrichArtistTags(artist: String): Set<String> = emptySet()
}

class RepositoryDiscoveryGateway internal constructor(
    private val repository: LibraryRepository,
    private val deezerBudget: SearchProviderBudget,
) : RiffDiscoveryGateway {
    constructor(repository: LibraryRepository) : this(repository, SearchProviderBudget())

    private val catalog = HomeDeezerCatalog(repository.network, deezerBudget)

    private suspend fun deezerJson(url: String, maxBytes: Int = 256 * 1024): JSONObject =
        deezerBudget.request("deezer", timeoutMs = 6_000L, background = true) {
            val root = sourceObject(repository.network.get(url, maxBytes = maxBytes))
            root.optJSONObject("error")?.let { throw deezerFailureFor(it) }
            root
        }
    override suspend fun popular() = catalog.popular()
    override suspend fun appleChart(): List<Track> {
        val url = "https://itunes.apple.com/us/rss/topsongs/limit=25/json"
        val feed = sourceObject(repository.network.get(url, maxBytes = 512 * 1024)).optJSONObject("feed")
        val tracks = feed?.optJSONArray("entry")?.objects().orEmpty().mapNotNull { song ->
            val id = song.optJSONObject("id")?.optJSONObject("attributes")?.optText("im:id").orEmpty()
            val title = song.optJSONObject("im:name")?.optText("label").orEmpty()
            val artist = song.optJSONObject("im:artist")?.optText("label").orEmpty()
            val cover = song.optJSONArray("im:image")?.objects()?.lastOrNull()?.optText("label").orEmpty()
            appleCatalogTrack(id, title, artist, cover)
        }
        return enrichAppleChartTracks(tracks, repository.network)
    }
    override suspend fun artistRadio(artist: String) = catalog.artistRadio(artist)
    override suspend fun releaseAndCredits(trackId: String) = catalog.releaseAndCredits(trackId)
    override suspend fun search(source: String, query: String): List<Track> = when (source) {
        "soundcloud" -> repository.soundCloud.search(query)
        "youtube" -> repository.youtube.search(query)
        "yandex" -> repository.providers.yandex.search(query).map(repository.providers.yandex::playable)
        "deezer" -> deezerBudget.request("deezer", timeoutMs = 6_000L, background = true) {
            repository.search(query, "deezer")
        }
        "spotify", "lmusic" -> repository.search(query, source)
        else -> emptyList()
    }

    override suspend fun relatedSoundCloud(sourceId: String): List<Track> =
        repository.soundCloud.related(sourceId)

    override suspend fun relatedYouTube(videoId: String): List<Track> =
        repository.youtube.related(videoId)

    override suspend fun lastFmSimilar(artist: String, title: String): List<DiscoveryHint> {
        val cleanArtist = RiffTrackIdentity.stripYoutubeTopic(artist).trim()
        val cleanTitle = title.trim()
        if (cleanArtist.isBlank() || cleanTitle.isBlank()) return emptyList()
        val apiKey = repository.providers.lastFmApiKey() ?: return emptyList()
        val url = "https://ws.audioscrobbler.com/2.0/".toHttpUrl().newBuilder()
            .addQueryParameter("method", "track.getsimilar")
            .addQueryParameter("artist", cleanArtist)
            .addQueryParameter("track", cleanTitle)
            .addQueryParameter("api_key", apiKey)
            .addQueryParameter("format", "json")
            .addQueryParameter("limit", "12")
            .build().toString()
        val root = sourceObject(repository.network.get(url, maxBytes = 512 * 1024))
        val similar = root.optJSONObject("similartracks") ?: return emptyList()
        val rawTracks = similar.optJSONArray("track")?.objects()
            ?: listOfNotNull(similar.optJSONObject("track"))
        return rawTracks.mapNotNull { item ->
            val trackTitle = item.optText("name").ifBlank { item.optText("title") }
            val artistObj = item.optJSONObject("artist")
            val trackArtist = artistObj?.optText("name").orEmpty().ifBlank { item.optText("artist") }
            if (trackTitle.isBlank() || trackArtist.isBlank()) null
            else {
                val durationMs = item.optLong("duration").let { if (it in 1..20_000) it * 1_000L else it }.coerceAtLeast(0L)
                if (RiffTrackIdentity.isSpamOrUnofficial(trackTitle, durationMs, trackArtist)) null
                else DiscoveryHint(
                    title = trackTitle,
                    artist = trackArtist,
                    durationMs = durationMs,
                    sourceTag = "ytmix",
                    matchScore = item.optDouble("match").takeIf { it.isFinite() && it > 0.0 } ?: 0.7,
                )
            }
        }
    }

    override suspend fun deezerRelatedAndRadio(artist: String): List<DiscoveryHint> {
        val cleanArtist = RiffTrackIdentity.stripYoutubeTopic(artist).trim()
        if (cleanArtist.isBlank()) return emptyList()
        val searchUrl = "https://api.deezer.com/search/artist".toHttpUrl().newBuilder()
            .addQueryParameter("q", cleanArtist)
            .addQueryParameter("limit", "3")
            .build().toString()
        val searchData = deezerJson(searchUrl, maxBytes = 256 * 1024)
        val artistId = searchData.optJSONArray("data")?.objects().orEmpty()
            .firstOrNull()?.optText("id")?.takeIf { it.matches(Regex("[0-9]{1,20}")) }
            ?: return emptyList()
        return coroutineScope {
            val relatedJob = async {
                try {
                    val relUrl = "https://api.deezer.com/artist/$artistId/related?limit=6"
                    val relJson = deezerJson(relUrl, maxBytes = 256 * 1024)
                    val relArtists = relJson.optJSONArray("data")?.objects().orEmpty().take(5)
                    relArtists.mapIndexed { idx, rel ->
                        async {
                            try {
                                val relId = rel.optText("id").takeIf { it.matches(Regex("[0-9]{1,20}")) } ?: return@async emptyList()
                                val relName = rel.optText("name")
                                val topUrl = "https://api.deezer.com/artist/$relId/top?limit=5"
                                val topJson = deezerJson(topUrl, maxBytes = 256 * 1024)
                                val match = (0.95 - idx * 0.08).coerceAtLeast(0.45)
                                topJson.optJSONArray("data")?.objects().orEmpty().mapNotNull { item ->
                                    val title = item.optText("title")
                                    val itemArtist = item.optJSONObject("artist")?.optText("name").orEmpty().ifBlank { relName }
                                    val durationMs = item.optLong("duration").coerceAtLeast(0L) * 1_000L
                                    if (title.isBlank() || itemArtist.isBlank() || RiffTrackIdentity.isSpamOrUnofficial(title, durationMs, itemArtist)) null
                                    else DiscoveryHint(title, itemArtist, durationMs, "related", match)
                                }
                            } catch (_: TimeoutCancellationException) {
                                currentCoroutineContext().ensureActive()
                                emptyList()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                    }.awaitAll().flatten()
                } catch (_: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    emptyList()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            }
            val radioJob = async {
                try {
                    val radioUrl = "https://api.deezer.com/artist/$artistId/radio?limit=25"
                    val radioJson = deezerJson(radioUrl, maxBytes = 256 * 1024)
                    radioJson.optJSONArray("data")?.objects().orEmpty().mapNotNull { item ->
                        val title = item.optText("title")
                        val itemArtist = item.optJSONObject("artist")?.optText("name").orEmpty()
                        val durationMs = item.optLong("duration").coerceAtLeast(0L) * 1_000L
                        if (title.isBlank() || itemArtist.isBlank() || RiffTrackIdentity.isSpamOrUnofficial(title, durationMs, itemArtist)) null
                        else DiscoveryHint(title, itemArtist, durationMs, "dzradio", 0.7)
                    }
                } catch (_: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    emptyList()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            }
            relatedJob.await() + radioJob.await()
        }
    }

    override suspend fun artistReleases(artist: String): List<HomeReleaseItem> {
        val cleanArtist = RiffTrackIdentity.stripYoutubeTopic(artist).trim()
        if (cleanArtist.isBlank()) return emptyList()
        val expectedNorm = RiffTrackIdentity.normalizedPrimaryArtist(cleanArtist)
        return coroutineScope {
            val deezerJob = async {
                try {
                    val searchUrl = "https://api.deezer.com/search/artist".toHttpUrl().newBuilder()
                        .addQueryParameter("q", cleanArtist)
                        .addQueryParameter("limit", "4")
                        .build().toString()
                    val artistRows = deezerJson(searchUrl, maxBytes = 256 * 1024)
                        .optJSONArray("data")?.objects().orEmpty()
                    val artistId = artistRows.firstOrNull {
                        RiffTrackIdentity.normalizedPrimaryArtist(it.optText("name")) == expectedNorm
                    }?.optText("id")?.takeIf { it.matches(Regex("[1-9][0-9]{0,19}")) } ?: return@async emptyList()
                    val albumsUrl = "https://api.deezer.com/artist/$artistId/albums?limit=10"
                    val albums = deezerJson(albumsUrl, maxBytes = 256 * 1024)
                        .optJSONArray("data")?.objects().orEmpty()
                    albums.mapNotNull { row ->
                        val albumId = row.optText("id").takeIf { it.matches(Regex("[1-9][0-9]{0,19}")) } ?: return@mapNotNull null
                        val title = row.optText("title").takeIf(String::isNotBlank) ?: return@mapNotNull null
                        val parsedDate = WaveReleaseDateParser.parse(row.optText("release_date")) ?: return@mapNotNull null
                        val cover = row.optText("cover_big").ifBlank { row.optText("cover_medium") }
                        val type = when (row.optText("record_type").lowercase(Locale.ROOT)) {
                            "single" -> ReleaseType.SINGLE
                            "ep" -> ReleaseType.EP
                            "album" -> ReleaseType.ALBUM
                            else -> null
                        }
                        HomeReleaseItem(
                            id = "deezer-album:$albumId",
                            title = title,
                            artist = cleanArtist,
                            coverUrl = extraTrackCover("deezer", cover),
                            releaseDate = parsedDate.formatted,
                            releaseTimestampMs = parsedDate.timestampMs,
                            releaseType = type,
                        )
                    }
                } catch (_: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    emptyList()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            }
            val itunesJob = async {
                try {
                    val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
                        .addQueryParameter("term", cleanArtist)
                        .addQueryParameter("entity", "album")
                        .addQueryParameter("limit", "8")
                        .build().toString()
                    val results = sourceObject(repository.network.getWithoutRedirects(url, maxBytes = 256 * 1024))
                        .optJSONArray("results")?.objects().orEmpty()
                    results.mapNotNull { row ->
                        val albumArtist = row.optText("artistName")
                        if (RiffTrackIdentity.normalizedPrimaryArtist(albumArtist) != expectedNorm) return@mapNotNull null
                        val collectionId = row.optText("collectionId").takeIf(String::isNotBlank) ?: return@mapNotNull null
                        val title = row.optText("collectionName").takeIf(String::isNotBlank) ?: return@mapNotNull null
                        val parsedDate = WaveReleaseDateParser.parse(row.optText("releaseDate")) ?: return@mapNotNull null
                        val cover = row.optText("artworkUrl100").replace("100x100bb", "600x600bb")
                        val count = row.optInt("trackCount", 0)
                        val type = when {
                            count in 1..2 -> ReleaseType.SINGLE
                            count in 3..6 -> ReleaseType.EP
                            count > 6 -> ReleaseType.ALBUM
                            else -> null
                        }
                        HomeReleaseItem(
                            id = "itunes-album:$collectionId",
                            title = title,
                            artist = albumArtist.ifBlank { cleanArtist },
                            coverUrl = extraTrackCover("spotify", cover),
                            releaseDate = parsedDate.formatted,
                            releaseTimestampMs = parsedDate.timestampMs,
                            releaseType = type,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            }
            val soundCloudJob = async {
                try {
                    repository.soundCloud.searchCatalog(cleanArtist, CatalogKind.ALBUM)
                        .filterIsInstance<CatalogAlbum>()
                        .mapNotNull { album ->
                            val albumArtist = album.artistLabel.ifBlank { cleanArtist }
                            if (RiffTrackIdentity.normalizedPrimaryArtist(albumArtist) != expectedNorm) return@mapNotNull null
                            val meta = WaveMetadataCache.getTrack("album:${album.key}")
                            val parsed = if (meta != null && meta.releaseDate.isNotBlank()) {
                                WaveReleaseDateParser.ParsedDate(meta.releaseDate, meta.releaseTimestampMs, album.year ?: 0)
                            } else {
                                WaveReleaseDateParser.parse(null, album.year)
                            } ?: return@mapNotNull null
                            HomeReleaseItem(
                                id = "sc-album:${album.key}",
                                title = album.title,
                                artist = albumArtist,
                                coverUrl = album.artwork,
                                releaseDate = parsed.formatted,
                                releaseTimestampMs = parsed.timestampMs,
                                releaseType = album.type,
                                albumKey = album.key,
                            )
                        }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            }
            (deezerJob.await() + itunesJob.await() + soundCloudJob.await())
                .sortedByDescending { it.releaseTimestampMs }
        }
    }

    override suspend fun moodTagTracks(tag: String): List<Track> {
        val cleanTag = tag.trim()
        if (cleanTag.isBlank()) return emptyList()
        return coroutineScope {
            val lfmJob = async {
                val apiKey = repository.providers.lastFmApiKey() ?: return@async emptyList()
                runCatching {
                    val url = "https://ws.audioscrobbler.com/2.0/".toHttpUrl().newBuilder()
                        .addQueryParameter("method", "tag.gettoptracks")
                        .addQueryParameter("tag", cleanTag)
                        .addQueryParameter("api_key", apiKey)
                        .addQueryParameter("format", "json")
                        .addQueryParameter("limit", "10")
                        .build().toString()
                    val root = sourceObject(repository.network.get(url, maxBytes = 512 * 1024))
                    val rawTracks = root.optJSONObject("tracks")?.optJSONArray("track")?.objects().orEmpty()
                    rawTracks.take(5).mapNotNull { item ->
                        val title = item.optText("name")
                        val artist = item.optJSONObject("artist")?.optText("name").orEmpty()
                        if (title.isBlank() || artist.isBlank()) return@mapNotNull null
                        val hits = homeSourceCall { repository.soundCloud.search("$artist $title") }
                        val resolved = ResolutionIdentity.admitted(
                            Track("lfm", title, artist, source = "lastfm"),
                            hits,
                        )
                        resolved?.also {
                            WaveMetadataCache.putTrack(
                                it.id,
                                WaveTrackMetadata(tags = setOf(WaveTrackSignals.normalizeTerm(cleanTag))),
                            )
                        }
                    }
                }.getOrDefault(emptyList())
            }
            val scJob = async {
                homeSourceCall { repository.soundCloud.search(cleanTag) }.take(10)
            }
            val dzJob = async {
                homeSourceCall {
                    deezerBudget.request("deezer", timeoutMs = 6_000L, background = true) {
                        repository.search(cleanTag, "deezer")
                    }
                }.take(10)
            }
            (lfmJob.await() + scJob.await() + dzJob.await()).distinctBy { it.id }
        }
    }

    override suspend fun enrichArtistTags(artist: String): Set<String> {
        val cleanArtist = RiffTrackIdentity.stripYoutubeTopic(artist).trim()
        if (cleanArtist.isBlank()) return emptySet()
        val existing = WaveMetadataCache.getArtistTags(cleanArtist)
        if (existing.isNotEmpty()) return existing
        val apiKey = repository.providers.lastFmApiKey() ?: return emptySet()
        return runCatching {
            val url = "https://ws.audioscrobbler.com/2.0/".toHttpUrl().newBuilder()
                .addQueryParameter("method", "artist.gettoptags")
                .addQueryParameter("artist", cleanArtist)
                .addQueryParameter("api_key", apiKey)
                .addQueryParameter("format", "json")
                .build().toString()
            val root = sourceObject(repository.network.get(url, maxBytes = 256 * 1024))
            val tags = root.optJSONObject("toptags")?.optJSONArray("tag")?.objects().orEmpty()
                .take(8)
                .mapNotNull { WaveTrackSignals.normalizeTerm(it.optText("name")).takeIf(String::isNotBlank) }
                .toSet()
            WaveMetadataCache.putArtistTags(cleanArtist, tags)
            tags
        }.getOrDefault(emptySet())
    }

}

private val APPLE_NUMERIC_ID = Regex("[1-9][0-9]{0,23}")

internal suspend fun enrichAppleChartTracks(tracks: List<Track>, network: MusicNetwork): List<Track> {
    if (tracks.isEmpty()) return tracks
    val ids = tracks.mapNotNull { track ->
        if (track.durationMs > 0L && track.album.isNotBlank()) return@mapNotNull null
        track.sourceId.removePrefix("itunes_").takeIf { APPLE_NUMERIC_ID.matches(it) }
    }.distinct()
    if (ids.isEmpty()) return tracks
    val url = "https://itunes.apple.com/lookup?id=${ids.joinToString(",")}"
    val results = try {
        val body = withTimeoutOrNull(4_000L) {
            network.get(url, maxBytes = 512 * 1024)
        } ?: return tracks
        sourceObject(body).optJSONArray("results")?.objects().orEmpty()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return tracks
    }
    if (results.isEmpty()) return tracks
    val durations = HashMap<String, Long>(results.size)
    val albums = HashMap<String, String>(results.size)
    for (item in results) {
        val id = item.optText("trackId")
        if (!APPLE_NUMERIC_ID.matches(id)) continue
        val durationMs = item.optLong("trackTimeMillis").coerceIn(0L, 86_400_000L)
        if (durationMs > 0L) durations[id] = durationMs
        val album = CommonSourceUtils.sanitizeText(item.optText("collectionName"), 500)
        if (album.isNotBlank()) albums[id] = album
    }
    if (durations.isEmpty() && albums.isEmpty()) return tracks
    return tracks.map { track ->
        val id = track.sourceId.removePrefix("itunes_")
        val newDuration = if (track.durationMs <= 0L) durations[id] ?: track.durationMs else track.durationMs
        val newAlbum = if (track.album.isBlank()) albums[id] ?: track.album else track.album
        if (newDuration == track.durationMs && newAlbum == track.album) track
        else track.copy(durationMs = newDuration, album = newAlbum)
    }
}

/**
 * Riff v0.6.0 / v0.7.0 "For you" + Daily Mix + Smart Playlist online expansion engine.
 */
class RiffDiscoveryEngine(
    private val gateway: RiffDiscoveryGateway,
    private val random: Random = Random.Default,
) {
    fun computeTasteProfile(candidates: List<DiscoveryCandidate>, now: Long, maxSeeds: Int = 40): RiffTasteProfile {
        val dayMs = 86_400_000.0
        val entries = linkedMapOf<String, MutableSeed>()
        var cyrillicCount = 0
        var engagedTracks = 0

        for (row in candidates) {
            val track = row.track
            val engaged = track.favorite || row.listenedMs > 0 || row.playCount > 0
            if (!engaged) continue
            engagedTracks++
            if (RiffTrackIdentity.containsCyrillic(track.title) || RiffTrackIdentity.containsCyrillic(track.artist)) {
                cyrillicCount++
            }
            val cleanArtist = RiffTrackIdentity.stripYoutubeTopic(track.artist).trim()
            val cleanTitle = track.title.trim()
            if (cleanArtist.isBlank() || cleanTitle.isBlank()) continue
            if (RiffTrackIdentity.normalizedPrimaryArtist(cleanArtist) in UNKNOWN_ARTISTS) continue
            val key = RiffTrackIdentity.normalizedKey(cleanArtist, cleanTitle)
            if (key == "::") continue

            val entry = entries.getOrPut(key) {
                MutableSeed(track.id, cleanTitle, cleanArtist, track.source, track.sourceId)
            }
            if (track.sourceId.isNotBlank() && entry.sourceId.isBlank()) {
                entry.trackId = track.id
                entry.source = track.source
                entry.sourceId = track.sourceId
            }
            if (track.favorite) {
                entry.favorite = true
                val ageDays = ((now - track.addedAt).coerceAtLeast(0L) / dayMs)
                val favRecency = 0.5.pow(ageDays / 21.0)
                entry.weight += 3.0 + 2.5 * favRecency
            }
            if (row.playCount > 0 || row.listenedMs > 0) {
                val referenceTime = if (row.lastPlayed > 0L) row.lastPlayed else track.addedAt
                val ageDays = ((now - referenceTime).coerceAtLeast(0L) / dayMs)
                val recency = 0.5.pow(ageDays / 10.0)
                val repeatBonus = ((row.playCount - 1).coerceAtLeast(0) * 0.5).coerceAtMost(2.0)
                val durationBonus = (row.listenedMs.coerceAtLeast(0L) / 180_000.0).coerceAtMost(2.0)
                entry.weight += recency + repeatBonus + durationBonus
            }
        }

        val artistWeights = mutableMapOf<String, Double>()
        val artistDisplay = mutableMapOf<String, String>()
        for (seed in entries.values) {
            val normArtist = RiffTrackIdentity.normalizedPrimaryArtist(seed.artist)
            if (normArtist.isEmpty()) continue
            artistWeights[normArtist] = (artistWeights[normArtist] ?: 0.0) + seed.weight
            artistDisplay.putIfAbsent(normArtist, seed.artist)
        }
        val topArtists = artistWeights.entries
            .sortedByDescending { it.value }
            .mapNotNull { artistDisplay[it.key] }
            .take(10)

        val seeds = entries.values
            .sortedByDescending { it.weight }
            .take(maxSeeds)
            .map {
                RiffTasteSeed(
                    trackId = it.trackId,
                    title = it.title,
                    artist = it.artist,
                    source = it.source,
                    sourceId = it.sourceId,
                    weight = it.weight.coerceAtLeast(0.1),
                    favorite = it.favorite,
                )
            }

        return RiffTasteProfile(
            topArtists = topArtists,
            dominantCyrillic = engagedTracks > 0 && cyrillicCount > engagedTracks * 0.35,
            seeds = seeds,
            trackCount = engagedTracks,
        )
    }

    fun pickWeightedSeeds(seeds: List<RiffTasteSeed>, count: Int): List<RiffTasteSeed> {
        val pool = seeds.toMutableList()
        val picked = mutableListOf<RiffTasteSeed>()
        while (picked.size < count && pool.isNotEmpty()) {
            val total = pool.sumOf { it.weight.coerceAtLeast(0.1) }
            var cursor = random.nextDouble() * total
            var chosenIdx = 0
            for (i in pool.indices) {
                cursor -= pool[i].weight.coerceAtLeast(0.1)
                if (cursor <= 0.0) {
                    chosenIdx = i
                    break
                }
            }
            picked += pool.removeAt(chosenIdx)
        }
        return picked
    }

    suspend fun recommendVibeTracks(
        candidates: List<DiscoveryCandidate>,
        profile: RiffTasteProfile,
        chosenSeeds: List<RiffTasteSeed>,
        avoidIds: Set<String> = emptySet(),
        avoidKeys: Set<String> = emptySet(),
        limit: Int = 12,
        allowedSources: Set<String> = setOf("soundcloud", "youtube"),
    ): List<Track> {
        if (profile.seeds.isEmpty() && chosenSeeds.isEmpty()) return emptyList()
        val known = KnownRecordings(candidates)
        val seeds = chosenSeeds.ifEmpty { pickWeightedSeeds(profile.seeds, 4) }.take(4)

        val rawPlayable = mutableListOf<Pair<Track, Double>>()
        val hints = mutableListOf<DiscoveryHint>()
        val sem = Semaphore(4)

        coroutineScope {
            val seedJobs = seeds.map { seed ->
                async {
                    val localPlayable = mutableListOf<Pair<Track, Double>>()
                    val w = seed.weight
                    val ytJob = if ("youtube" in allowedSources && seed.source == "youtube" && seed.sourceId.isNotBlank()) {
                        async {
                            boundedCall(5_000) { gateway.relatedYouTube(seed.sourceId) }.forEachIndexed { idx, t ->
                                val match = (1.0 - (idx / 40.0) * 0.4) * 1.3
                                localPlayable += t to (8.0 + match) * w
                            }
                        }
                    } else null
                    val scJob = if ("soundcloud" in allowedSources && seed.source == "soundcloud" && seed.sourceId.isNotBlank()) {
                        async {
                            boundedCall(5_000) { gateway.relatedSoundCloud(seed.sourceId) }.forEachIndexed { idx, t ->
                                val match = (1.0 - (idx / 40.0) * 0.4) * 1.25
                                localPlayable += t to (7.5 + match) * w
                            }
                        }
                    } else null
                    val lfmJob = async {
                        boundedCall(4_500) { gateway.lastFmSimilar(seed.artist, seed.title) }.map { h ->
                            h.copy(seedArtist = seed.artist, seedWeight = w)
                        }
                    }
                    val dzJob = async {
                        boundedCall(5_000) { gateway.deezerRelatedAndRadio(seed.artist) }.map { h ->
                            h.copy(seedArtist = seed.artist, seedWeight = w)
                        }
                    }
                    ytJob?.await(); scJob?.await()
                    localPlayable to (lfmJob.await() + dzJob.await())
                }
            }
            for ((playable, hintList) in seedJobs.awaitAll()) {
                rawPlayable += playable
                hints += hintList
            }
        }

        val accepted = mutableListOf<ScoredDiscoveryTrack>()
        val topArtistNorms = profile.topArtists.map { RiffTrackIdentity.normalizedPrimaryArtist(it) }.filter { it.isNotEmpty() }.toSet()
        val seedArtistNorms = seeds.map { RiffTrackIdentity.normalizedPrimaryArtist(it.artist) }.filter { it.isNotEmpty() }.toSet()

        fun isExcluded(track: Track): Boolean {
            if (track.id in avoidIds || known.contains(track)) return true
            val key = RiffTrackIdentity.normalizedKey(track.artist, track.title)
            if (key == "::" || key in avoidKeys) return true
            if (RiffTrackIdentity.isSpamOrUnofficial(track.title, track.durationMs, track.artist)) return true
            return false
        }

        fun scorePlayable(track: Track, baseScore: Double, sourceTag: String): ScoredDiscoveryTrack? {
            val clean = track.copy(artist = RiffTrackIdentity.stripYoutubeTopic(track.artist).ifBlank { "Неизвестный исполнитель" })
            if (clean.source !in allowedSources || isExcluded(clean)) return null
            val normArtist = RiffTrackIdentity.normalizedPrimaryArtist(clean.artist)
            var score = baseScore
            if (normArtist in topArtistNorms || topArtistNorms.any { it in normArtist || normArtist in it }) score += 3.0
            if (normArtist in seedArtistNorms || seedArtistNorms.any { it in normArtist || normArtist in it }) score += 2.5
            if (profile.dominantCyrillic && RiffTrackIdentity.containsCyrillic(clean.title)) score += 0.3
            score += random.nextDouble() * 0.15
            return ScoredDiscoveryTrack(clean, score, sourceTag)
        }

        for ((track, baseScore) in rawPlayable) {
            scorePlayable(track, baseScore, track.source)?.let { accepted += it }
        }

        // Resolve top metadata hints to playable SoundCloud/YouTube tracks if we need more items.
        if (accepted.size < limit * 2 && hints.isNotEmpty()) {
            val filteredHints = hints
                .filter { h ->
                    val key = RiffTrackIdentity.normalizedKey(h.artist, h.title)
                    key != "::" && key !in avoidKeys &&
                        !known.contains(Track("hint", h.title, h.artist, source = "soundcloud"))
                }
                .distinctBy { RiffTrackIdentity.normalizedKey(it.artist, it.title) }
                .sortedByDescending {
                    val base = when (it.sourceTag) { "ytmix" -> 8.0; "related" -> 6.0; else -> 4.0 }
                    (base + it.matchScore) * it.seedWeight
                }
                .take(14)

            val resolved = coroutineScope {
                filteredHints.map { hint ->
                    async {
                        sem.withPermit {
                            resolveHint(hint, allowedSources)?.let { track ->
                                val base = when (hint.sourceTag) { "ytmix" -> 7.0; "related" -> 5.5; else -> 3.5 } + hint.matchScore
                                scorePlayable(track, base * hint.seedWeight, hint.sourceTag)
                            }
                        }
                    }
                }.awaitAll().filterNotNull()
            }
            accepted += resolved
        }

        // Riff artist search fallback (buildDiscoveryQueries) if pool is still smaller than limit.
        if (accepted.size < limit) {
            val queries = (seeds.map { it.artist } + profile.topArtists).distinctBy { RiffTrackIdentity.normalizedPrimaryArtist(it) }.take(4)
            val searched = coroutineScope {
                queries.flatMap { artistName ->
                    allowedSources.map { src ->
                        async {
                            sem.withPermit {
                                val expectedNorm = RiffTrackIdentity.normalizedPrimaryArtist(artistName)
                                boundedCall(6_000) { gateway.search(src, artistName) }
                                    .filter { tr ->
                                        val trNorm = RiffTrackIdentity.normalizedPrimaryArtist(tr.artist)
                                        expectedNorm.isEmpty() || trNorm == expectedNorm || trNorm.contains(expectedNorm) || expectedNorm.contains(trNorm)
                                    }
                                    .mapNotNull { scorePlayable(it, 4.0, "artist_search") }
                            }
                        }
                    }
                }.awaitAll().flatten()
            }
            accepted += searched
        }

        return pickDiverseTop(accepted, limit)
    }

    private fun pickDiverseTop(scored: List<ScoredDiscoveryTrack>, limit: Int): List<Track> {
        val sorted = scored.sortedByDescending { it.score }
        val result = mutableListOf<Track>()
        val artistCounts = mutableMapOf<String, Int>()
        val seenKeys = hashSetOf<String>()
        val seenIds = hashSetOf<String>()
        for (entry in sorted) {
            if (result.size >= limit) break
            val t = entry.track
            if (t.id in seenIds) continue
            val key = RiffTrackIdentity.normalizedKey(t.artist, t.title)
            if (key in seenKeys) continue
            if (result.any { RiffTrackIdentity.isDuplicateOrVariant(it, t) }) continue
            val artistKey = RiffTrackIdentity.normalizedPrimaryArtist(t.artist).ifBlank { "unknown" }
            val count = artistCounts[artistKey] ?: 0
            if (count >= 2) continue
            artistCounts[artistKey] = count + 1
            seenIds += t.id
            seenKeys += key
            result += t
        }
        return result
    }

    /** Port of Riff planMixes + generateDailyMixes + v0.7.0 frequency-ranked artist subtitles. */
    suspend fun generateDailyMixes(
        candidates: List<DiscoveryCandidate>,
        profile: RiffTasteProfile,
        waveTracks: List<Track>,
        dayKey: String,
    ): List<DailyMix> {
        if (profile.seeds.isEmpty()) return emptyList()

        data class ArtistBucketSeed(val norm: String, val name: String, val tracks: List<RiffTasteSeed>, val weight: Double)

        val artistMap = linkedMapOf<String, Pair<String, MutableList<RiffTasteSeed>>>()
        for (seed in profile.seeds) {
            val norm = RiffTrackIdentity.normalizedPrimaryArtist(seed.artist)
            if (norm.isEmpty()) continue
            val pair = artistMap.getOrPut(norm) { seed.artist to mutableListOf() }
            pair.second += seed
        }
        if (artistMap.isEmpty()) return emptyList()

        val artists = artistMap.entries.map { (norm, entry) ->
            val topTracks = entry.second.shuffled(random).take(2)
            ArtistBucketSeed(norm, entry.first, topTracks, topTracks.sumOf { it.weight })
        }.sortedByDescending { it.weight }
            .take(28)
            .sortedByDescending { it.weight * (0.65 + random.nextDouble() * 0.7) }

        val bucketCount = if (artists.size >= 4) minOf(5, artists.size / 2) else artists.size
        if (bucketCount <= 0) return emptyList()

        val bucketArtists = List(bucketCount) { mutableListOf<String>() }
        val bucketSeeds = List(bucketCount) { mutableListOf<RiffTasteSeed>() }
        artists.forEachIndexed { rank, art ->
            val idx = rank % bucketCount
            bucketArtists[idx] += art.name
            bucketSeeds[idx] += art.tracks
        }

        val usedIds = waveTracks.mapTo(HashSet()) { it.id }
        val usedKeys = waveTracks.mapNotNullTo(HashSet()) {
            RiffTrackIdentity.normalizedKey(it.artist, it.title).takeIf { k -> k != "::" }
        }

        val mixes = mutableListOf<DailyMix>()
        for (i in 0 until bucketCount) {
            val seedsForBucket = bucketSeeds[i].take(6)
            val generated = recommendVibeTracks(
                candidates = candidates,
                profile = profile,
                chosenSeeds = seedsForBucket,
                avoidIds = usedIds,
                avoidKeys = usedKeys,
                limit = 16,
            )
            val uniqueMixTracks = mutableListOf<Track>()
            for (tr in generated) {
                val key = RiffTrackIdentity.normalizedKey(tr.artist, tr.title)
                if (tr.id in usedIds || key in usedKeys) continue
                if (uniqueMixTracks.any { RiffTrackIdentity.isDuplicateOrVariant(tr, it) }) continue
                usedIds += tr.id
                if (key != "::") usedKeys += key
                uniqueMixTracks += tr
            }
            if (uniqueMixTracks.size >= 3) {
                val subtitle = formatMixArtistSubtitle(uniqueMixTracks, bucketArtists[i])
                val covers = uniqueMixTracks.map { it.coverUrl }.filter { it.isNotBlank() }.distinct().take(4)
                mixes += DailyMix(
                    id = "daily-mix-$dayKey-${i + 1}",
                    title = "Микс дня ${i + 1}",
                    subtitle = subtitle,
                    artists = bucketArtists[i],
                    tracks = uniqueMixTracks,
                    coverUrls = covers,
                )
            }
        }
        return mixes
    }

    /** Port of Riff v0.7.0 Daily Mix artist subtitle: ranked by frequency across mix tracks. */
    fun formatMixArtistSubtitle(tracks: List<Track>, fallbackArtists: List<String>): String {
        val counts = linkedMapOf<String, Int>()
        for (track in tracks) {
            for (name in RiffTrackIdentity.splitDisplayArtists(track.artist)) {
                counts[name] = (counts[name] ?: 0) + 1
            }
        }
        val ordered = counts.entries.sortedByDescending { it.value }.map { it.key }
            .ifEmpty { fallbackArtists.map { RiffTrackIdentity.stripYoutubeTopic(it).trim() }.filter { it.isNotBlank() }.distinct() }
        return when {
            ordered.isEmpty() -> "Подборка на день"
            ordered.size <= 3 -> ordered.joinToString(", ")
            else -> ordered.take(3).joinToString(", ") + "…"
        }
    }

    /**
     * Expand Smart Playlist candidates from online providers when rules allow discovering new tracks,
     * fixing the bug where smart playlists only recycled already-listened local tracks.
     */
    suspend fun expandSmartCandidates(
        rules: SmartRules,
        localCandidates: List<DiscoveryCandidate>,
        evaluatedAt: Long,
        offline: Boolean,
    ): List<DiscoveryCandidate> {
        if (offline || !rules.supportsOnlineDiscovery()) return localCandidates
        val allowedSources = if (rules.source != null) setOf(rules.source) else setOf("soundcloud", "youtube")
        val existingIds = localCandidates.mapTo(HashSet()) { it.track.id }
        val heardTracks = localCandidates.filter { it.playCount > 0 || it.listenedMs > 0 || it.track.favorite }.map { it.track }
        val heardKeys = heardTracks.mapNotNullTo(HashSet()) {
            RiffTrackIdentity.normalizedKey(it.artist, it.title).takeIf { k -> k != "::" }
        }

        val fetched = mutableListOf<Track>()
        val hasExplicitText = rules.artist.isNotBlank() || rules.query.isNotBlank()

        if (hasExplicitText) {
            val queries = buildList {
                val combined = listOf(rules.artist.trim(), rules.query.trim()).filter { it.isNotBlank() }.joinToString(" ")
                if (combined.isNotBlank()) add(combined)
                if (rules.artist.isNotBlank() && rules.query.isNotBlank()) add(rules.artist.trim())
            }.distinct()
            val sem = Semaphore(4)
            coroutineScope {
                val results = queries.flatMap { q ->
                    allowedSources.map { src ->
                        async { sem.withPermit { boundedCall(8_000) { gateway.search(src, q) } } }
                    }
                }.awaitAll().flatten()
                fetched += results
            }
        } else {
            val profile = computeTasteProfile(localCandidates, evaluatedAt, maxSeeds = 24)
            if (profile.seeds.isNotEmpty()) {
                val chosen = pickWeightedSeeds(profile.seeds, 4)
                fetched += recommendVibeTracks(
                    candidates = localCandidates,
                    profile = profile,
                    chosenSeeds = chosen,
                    limit = rules.limit.coerceAtMost(40),
                    allowedSources = allowedSources,
                )
            } else {
                val coldQueries = listOf("New Music", "Electronic Chill")
                val sem = Semaphore(4)
                coroutineScope {
                    fetched += coldQueries.flatMap { q ->
                        allowedSources.map { src ->
                            async { sem.withPermit { boundedCall(8_000) { gateway.search(src, q) } } }
                        }
                    }.awaitAll().flatten()
                }
            }
        }

        val freshCandidates = mutableListOf<DiscoveryCandidate>()
        val seenNewKeys = hashSetOf<String>()
        val seenNewTracks = mutableListOf<Track>()
        for (raw in fetched) {
            val track = raw.copy(
                artist = RiffTrackIdentity.stripYoutubeTopic(raw.artist).ifBlank { "Неизвестный исполнитель" },
                addedAt = evaluatedAt,
            )
            if (track.source !in allowedSources) continue
            if (track.id in existingIds) continue
            val key = RiffTrackIdentity.normalizedKey(track.artist, track.title)
            if (key == "::" || key in heardKeys || key in seenNewKeys) continue
            if (heardTracks.any { RiffTrackIdentity.isDuplicateOrVariant(it, track) }) continue
            if (seenNewTracks.any { RiffTrackIdentity.isDuplicateOrVariant(it, track) }) continue
            if (RiffTrackIdentity.isSpamOrUnofficial(track.title, track.durationMs, track.artist)) continue
            existingIds += track.id
            seenNewKeys += key
            seenNewTracks += track
            freshCandidates += DiscoveryCandidate(
                track = track,
                listenedMs = 0L,
                playCount = 0,
                lastPlayed = 0L,
                downloaded = false,
            )
        }
        return localCandidates + freshCandidates
    }

    private suspend fun resolveHint(hint: DiscoveryHint, allowedSources: Set<String>): Track? {
        val target = CatalogTrack(
            provider = "discovery",
            id = "hint",
            title = hint.title,
            artists = listOf(hint.artist),
            durationMs = hint.durationMs,
        )
        val query = "${hint.artist} ${hint.title}".trim().take(200)
        if (query.isBlank()) return null
        val order = listOf("soundcloud", "youtube").filter { it in allowedSources }
        for (src in order) {
            val hits = boundedCall(5_000) { gateway.search(src, query) }
            val match = CatalogMatcher.match(target, hits)
            if (match != null) return match.track
        }
        return null
    }

    private suspend fun <T> boundedCall(timeoutMs: Long, block: suspend () -> List<T>): List<T> =
        try {
            withTimeout(timeoutMs) { block() }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            emptyList()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }

    private data class MutableSeed(
        var trackId: String,
        val title: String,
        val artist: String,
        var source: String,
        var sourceId: String,
        var weight: Double = 0.0,
        var favorite: Boolean = false,
    )

    companion object {
        private val UNKNOWN_ARTISTS = setOf("", "неизвестный исполнитель", "unknown artist", "various artists")
    }
}
