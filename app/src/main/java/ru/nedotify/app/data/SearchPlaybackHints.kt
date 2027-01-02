package ru.nedotify.app.data

/**
 * Short-lived, in-process audio alternatives discovered by the search for a
 * recording. A search result never becomes a durable provider mapping by itself.
 * The matching gate is checked again on read, since the user's tags may change.
 */
internal class SearchPlaybackHints(
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val capacity: Int = 256,
    private val ttlMs: Long = 120_000L,
) {
    private data class Entry(
        val candidates: List<Track>,
        val verified: Track?,
        val until: Long,
    )

    private val entries = LinkedHashMap<String, Entry>(16, .75f, true)

    @Synchronized fun remember(track: Track, candidates: List<Track>) {
        if (track.source in yandexSources) return
        val admitted = ResolutionIdentity.admittedInOrder(
            track, candidates.filter { it.source in audioSources },
        ).distinctBy(Track::id).take(12)
        val verified = entry(track.id)?.verified?.takeIf {
            ResolutionIdentity.admitted(track, listOf(it)) != null
        }
        if (admitted.isEmpty() && verified == null) return
        put(track.id, Entry(admitted, verified, now() + ttlMs))
    }

    @Synchronized fun candidates(track: Track): List<Track> {
        if (track.source in yandexSources) return emptyList()
        val value = entry(track.id) ?: return emptyList()
        return ResolutionIdentity.admittedInOrder(
            track, (listOfNotNull(value.verified) + value.candidates).distinctBy(Track::id),
        )
    }

    @Synchronized fun confirm(track: Track, candidate: Track) {
        if (track.source in yandexSources || candidate.source !in audioSources ||
            ResolutionIdentity.admitted(track, listOf(candidate)) == null) return
        put(track.id, Entry(entry(track.id)?.candidates.orEmpty(), candidate, now() + ttlMs))
    }

    @Synchronized fun verifiedFallback(track: Track): Track? =
        entry(track.id)?.verified?.let { ResolutionIdentity.admitted(track, listOf(it)) }

    @Synchronized fun clear() = entries.clear()

    private fun entry(id: String): Entry? {
        val entry = entries[id] ?: return null
        if (entry.until <= now()) {
            entries.remove(id)
            return null
        }
        return entry
    }

    private fun put(id: String, entry: Entry) {
        entries[id] = entry
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }

    companion object {
        val audioSources = setOf("youtube", "soundcloud", "lmusic", "vk")
        val yandexSources = setOf("yandex", "yandex-public")
    }
}
