package ru.nedotify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

/**
 * Conservative artist-name comparison ported from the desktop catalogue
 * (`services/music_matching.py` + `services/artist_identity.py`).
 *
 * Intact credits are compared first, so punctuation-only differences match.
 * Explicit collaboration strings are split on both sides and a solo artist
 * never auto-matches a duo ("Miyagi" vs "Miyagi & Andy Panda").
 */
internal object ArtistNameMatch {
    private val aliases = mapOf("фараон" to "pharaoh", "pharaon" to "pharaoh")
    private val apostrophes = Regex("[’'`´]")
    private val punctuation = Regex("[^\\p{L}\\p{N}_]+")
    private val whitespace = Regex("\\s+")
    private val creditSeparator = Regex(
        """(?i)\s*(?:,|&|\band\b|\bи\b|\bfeaturing\b|\bfeat\.?|\bft\.?|\bx\b)\s*""",
    )
    private val placeholders = setOf(
        "?", "unknown", "unknown artist", "неизвестный исполнитель", "неизвестный артист",
    )

    fun normalize(value: String): String {
        val folded = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .uppercase(Locale.ROOT).lowercase(Locale.ROOT).replace('ё', 'е')
        val bare = apostrophes.replace(folded, "")
        return whitespace.replace(punctuation.replace(bare, " "), " ").trim()
    }

    fun canonical(value: String): String {
        val key = normalize(value)
        return aliases[key] ?: key
    }

    fun credits(value: String): List<String> =
        creditSeparator.split(value.trim())
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.lowercase(Locale.ROOT) !in placeholders }

    fun matches(wanted: String, offered: String): Boolean {
        val left = canonical(wanted)
        val right = canonical(offered)
        if (left.isNotEmpty() && left == right) return true
        val wantedCredits = credits(wanted).map(::canonical).filter(String::isNotEmpty).toSet()
        val offeredCredits = credits(offered).map(::canonical).filter(String::isNotEmpty).toSet()
        if (wantedCredits.size > 1 || offeredCredits.size > 1) {
            return wantedCredits.isNotEmpty() && wantedCredits == offeredCredits
        }
        return wantedCredits.isNotEmpty() && offeredCredits.isNotEmpty() &&
            wantedCredits.intersect(offeredCredits).isNotEmpty()
    }
}

/** Keeps only real HTTPS avatar URLs from allowed hosts. */
internal fun cleanArtistAvatarUrl(value: String): String {
    val raw = value.trim()
    if (raw.isEmpty() || raw.length > 2_000) return ""
    val url = raw.toHttpUrlOrNull() ?: return ""
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return ""
    if (url.host.isBlank() || SearchSourcePolicy.forbiddenHost(url.host)) return ""
    return url.toString()
}

/** The desktop `_itunes_artwork` upscale: `100x100bb` → `600x600bb`. */
internal fun itunesUpscaledArtwork(value: String): String =
    cleanArtistAvatarUrl(value.trim().replace("100x100bb", "600x600bb"))

/**
 * Public-API avatar fallbacks ported from the desktop `ArtistService`:
 * Deezer `search/artist` (up to 1000×1000), Wikipedia REST summary
 * (Russian first, then English) and the iTunes artist search artwork.
 *
 * Each source has its own timeout and failure isolation: a stalled or broken
 * fallback must not prevent the next one from running.
 */
internal class ArtistAvatarFallbacks(
    private val fetchJson: suspend (url: String) -> JSONObject,
    private val deezerBaseUrl: String = "https://api.deezer.com",
    private val itunesBaseUrl: String = "https://itunes.apple.com",
    private val wikipediaBaseUrl: (String) -> String = { lang -> "https://$lang.wikipedia.org" },
    private val timeoutMs: Long = 4_000L,
) {
    suspend fun resolve(artistName: String): String {
        val name = artistName.trim()
        if (name.isEmpty()) return ""
        val sources: List<suspend (String) -> String> = listOf(
            { deezerAvatar(it) },
            { wikipediaAvatar(it) },
            { itunesArtwork(it) },
        )
        for (source in sources) {
            val found = try {
                withTimeoutOrNull(timeoutMs) { source(name) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (!found.isNullOrBlank()) return found
        }
        return ""
    }

    suspend fun deezerAvatar(artistName: String): String {
        val url = endpoint("$deezerBaseUrl/search/artist")
            .addQueryParameter("q", artistName)
            .addQueryParameter("limit", "10")
            .build().toString()
        val root = fetchJson(url)
        root.optJSONObject("error")?.let { error ->
            throw SourceFailure("Deezer вернул ошибку поиска: ${error.optText("message")}")
        }
        val items = root.optJSONArray("data") ?: return ""
        for (item in items.objects()) {
            if (!ArtistNameMatch.matches(artistName, item.optText("name"))) continue
            val picture = sequenceOf("picture_xl", "picture_big", "picture_medium", "picture")
                .map { cleanArtistAvatarUrl(item.optText(it)) }
                .firstOrNull(String::isNotBlank)
            if (picture != null) return picture
        }
        return ""
    }

    suspend fun wikipediaAvatar(artistName: String): String {
        val encoded = URLEncoder.encode(artistName, Charsets.UTF_8.name()).replace("+", "%20")
        for (language in listOf("ru", "en")) {
            val base = wikipediaBaseUrl(language).trimEnd('/')
            val root = try {
                fetchJson("$base/api/rest_v1/page/summary/$encoded")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }
            if (root.optText("type").equals("disambiguation", ignoreCase = true)) continue
            val original = cleanArtistAvatarUrl(root.optJSONObject("originalimage")?.optText("source").orEmpty())
            val thumbnail = cleanArtistAvatarUrl(root.optJSONObject("thumbnail")?.optText("source").orEmpty())
            val avatar = original.ifBlank { thumbnail }
            if (avatar.isNotBlank()) return avatar
        }
        return ""
    }

    suspend fun itunesArtwork(artistName: String): String {
        val url = endpoint("$itunesBaseUrl/search")
            .addQueryParameter("term", artistName)
            .addQueryParameter("entity", "musicArtist")
            .addQueryParameter("media", "music")
            .addQueryParameter("limit", "8")
            .build().toString()
        val root = fetchJson(url)
        val results = root.optJSONArray("results") ?: return ""
        for (item in results.objects()) {
            if (!ArtistNameMatch.matches(artistName, item.optText("artistName"))) continue
            val artwork = itunesUpscaledArtwork(item.optText("artworkUrl100"))
            if (artwork.isNotBlank()) return artwork
        }
        return ""
    }

    private fun endpoint(base: String) = (base.toHttpUrlOrNull()
        ?: throw SourceFailure("Некорректный адрес источника аватарок")).newBuilder()
}

/**
 * Resolves an artist card's photo and playable catalog key:
 * YouTube Music → SoundCloud → artist page artwork → public fallbacks
 * (Deezer → Wikipedia → iTunes). Also retries the first collaborator credit
 * when the full collaboration name has no catalog entity.
 */
internal class ArtistAvatarCascade(
    private val searchArtists: suspend (source: String, query: String) -> List<CatalogArtist>,
    private val artistArtwork: suspend (CatalogKey) -> String,
    private val fallbacks: ArtistAvatarFallbacks,
    private val searchTimeoutMs: Long = 6_000L,
    private val pageTimeoutMs: Long = 4_500L,
) {
    private data class Lookup(
        val avatarUrl: String,
        val catalogKey: CatalogKey?,
        val resolvedName: String,
    )

    suspend fun resolve(artistName: String): ResolvedArtistAvatar {
        val term = artistName.trim()
        if (term.isEmpty()) return ResolvedArtistAvatar()
        val termKey = MusicCatalogRepository.normalizeTagKey(term)
        val primary = MusicCatalogRepository.primaryArtistName(term)
            .takeIf { it.isNotBlank() && MusicCatalogRepository.normalizeTagKey(it) != termKey }
        var lookup = lookupName(term)
        if (lookup.avatarUrl.isBlank() && lookup.catalogKey == null && primary != null) {
            lookup = lookupName(primary)
        }
        val avatar = if (lookup.avatarUrl.isNotBlank()) lookup.avatarUrl
        else fallbacks.resolve(lookup.resolvedName)
        return ResolvedArtistAvatar(avatar, lookup.catalogKey)
    }

    private suspend fun lookupName(term: String): Lookup {
        val nameKey = MusicCatalogRepository.normalizeTagKey(term)
        fun pickBest(hits: List<CatalogArtist>): CatalogArtist? {
            val exact = hits.filter { MusicCatalogRepository.normalizeTagKey(it.title) == nameKey }
            val candidates = exact.ifEmpty {
                hits.filter {
                    val normalized = MusicCatalogRepository.normalizeTagKey(it.title)
                    normalized.startsWith(nameKey) || nameKey.startsWith(normalized) || normalized.contains(nameKey)
                }
            }.ifEmpty { hits.take(2) }
            return candidates.firstOrNull { it.artwork.isNotBlank() && it.verified }
                ?: candidates.firstOrNull { it.artwork.isNotBlank() }
                ?: exact.firstOrNull()
                ?: candidates.firstOrNull()
        }
        suspend fun queryProvider(source: String): CatalogArtist? =
            within(searchTimeoutMs) { pickBest(searchArtists(source, term)) }

        val ytHit = queryProvider("youtube")
        var catalogKey = ytHit?.key
        var artwork = cleanArtistAvatarUrl(ytHit?.artwork.orEmpty())
        var resolvedName = ytHit?.title?.takeIf { ArtistNameMatch.matches(term, it) }.orEmpty()

        if (artwork.isEmpty()) {
            val scHit = queryProvider("soundcloud")
            if (scHit != null) {
                if (catalogKey == null) catalogKey = scHit.key
                if (resolvedName.isEmpty()) {
                    resolvedName = scHit.title.takeIf { ArtistNameMatch.matches(term, it) }.orEmpty()
                }
                artwork = cleanArtistAvatarUrl(scHit.artwork)
            }
        }
        if (artwork.isEmpty() && catalogKey != null) {
            artwork = cleanArtistAvatarUrl(within(pageTimeoutMs) { artistArtwork(catalogKey) }.orEmpty())
        }
        return Lookup(artwork, catalogKey, resolvedName.ifEmpty { term })
    }

    private suspend fun <T> within(ms: Long, block: suspend () -> T): T? = try {
        withTimeoutOrNull(ms) { block() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
