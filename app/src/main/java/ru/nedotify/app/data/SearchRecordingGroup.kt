package ru.nedotify.app.data

/** Search-session recording identity. No member is written to Room by grouping. */
internal data class SearchRecordingGroup(
    val representative: MusicSearchHit.Recording,
    val members: List<MusicSearchHit.Recording>,
) {
    /** The matching gate still controls whether a different source can supply audio. */
    fun alternatives(track: Track = representative.track): List<Track> =
        ResolutionIdentity.admittedInOrder(track, members.map { it.track })
}

/** Optional provider evidence stays in memory; no Room schema changes. */
data class SearchRecordingIds(val isrc: String? = null, val mbid: String? = null) {
    internal fun conflicts(other: SearchRecordingIds): Boolean =
        isrc != null && other.isrc != null && isrc != other.isrc ||
            mbid != null && other.mbid != null && mbid != other.mbid

    companion object {
        internal fun from(isrc: String?, mbid: String? = null): SearchRecordingIds =
            SearchRecordingIds(
                isrc?.uppercase(java.util.Locale.ROOT)?.takeIf { it.matches(Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")) },
                mbid?.lowercase(java.util.Locale.ROOT)?.takeIf {
                    it.matches(Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
                },
            )
    }
}

internal object SearchRecordingIdentityCache {
    private data class Entry(val ids: SearchRecordingIds, val at: Long)
    private val cache = LinkedHashMap<String, Entry>(64, .75f, true)
    @Synchronized fun put(id: String, evidence: SearchRecordingIds) {
        if (evidence.isrc == null && evidence.mbid == null) return
        cache[id] = Entry(evidence, System.nanoTime() / 1_000_000L)
        while (cache.size > 512) cache.remove(cache.keys.first())
    }
    @Synchronized fun get(id: String): SearchRecordingIds {
        val entry = cache[id] ?: return SearchRecordingIds()
        if (System.nanoTime() / 1_000_000L - entry.at > 600_000L) {
            cache.remove(id)
            return SearchRecordingIds()
        }
        return entry.ids
    }
}