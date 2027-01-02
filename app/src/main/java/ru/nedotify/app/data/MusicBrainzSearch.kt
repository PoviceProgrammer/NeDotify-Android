package ru.nedotify.app.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Only unambiguous exact artist/alias evidence can yield a reformulation. */
internal class MusicBrainzSearch(private val network: MusicNetwork) {
    private data class Hint(val text: String?, val expires: Long)
    private val cache = LinkedHashMap<String, Hint>(128, .75f, true)
    private val lock = Mutex()

    suspend fun hint(query: String): String? {
        val key = SmartSearchText.normalize(query)
        if (key.length < 3 || key.split(' ').size > 4) return null
        val now = System.currentTimeMillis()
        lock.withLock {
            cache[key]?.takeIf { it.expires > now }?.let { return it.text }
        }
        val literal = query.replace("\\", "\\\\").replace("\"", "\\\"")
        val url = "https://musicbrainz.org/ws/2/artist/".toHttpUrl().newBuilder()
            .addQueryParameter("query", "artist:\"$literal\" OR alias:\"$literal\"")
            .addQueryParameter("fmt", "json").addQueryParameter("limit", "12").build()
        val rows = network.waveCatalogResponse(url.toString()).json.optJSONArray("artists")?.objects().orEmpty()
        val candidates = rows.mapNotNull { item ->
            val title = item.optText("name").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val exactAlias = item.optJSONArray("aliases")?.objects().orEmpty().any {
                SmartSearchText.normalize(it.optText("name")) == key
            }
            title.takeIf { exactAlias }
        }.distinctBy(SmartSearchText::normalize)
        val hint = candidates.singleOrNull()?.takeUnless { SmartSearchText.normalize(it) == key }
        val storeAt = System.currentTimeMillis()
        lock.withLock {
            cache[key] = Hint(hint, storeAt + 86_400_000)
            while (cache.size > 128) cache.remove(cache.keys.first())
        }
        return hint
    }
}
