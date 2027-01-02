package ru.nedotify.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * One row of the search history: either a free-text query the user submitted
 * ([SearchHistoryKind.QUERY]) or an entity the user actually opened/played
 * (a track, an artist, an album or a playlist). Recording only opened
 * entities — never bare search results — keeps the history to selections the
 * user made, exactly like the query rows before it.
 *
 * The fields are the union of what every kind needs to be reopened without a
 * network round-trip; kinds simply leave the fields they do not use empty:
 *  * QUERY: [title] is the query text.
 *  * TRACK: [source]/[sourceId] identify the provider recording, [appId] is
 *    [Track.id], [artist]/[album]/[durationMs]/[sourceUrl]/[localUri]/
 *    [mimeType] rebuild the [Track].
 *  * ARTIST: [source]/[sourceId] are the catalog key, [artist] is unused,
 *    [verified] mirrors the catalog badge.
 *  * ALBUM: [source]/[sourceId] are the catalog key, [artist] is the album's
 *    artist label (rebuilt as name-only album artists, see [toCatalogHit]).
 *  * PLAYLIST: [source]/[sourceId] are the playlist hit's source/id,
 *    [artist] is the owner, [url]/[smart]/[trackCount] mirror the hit.
 *
 * All strings are bounded (see [SearchHistoryCodec]) and free of ISO control
 * characters, so a stored entry can never grow the settings file without
 * limit or smuggle control text into the UI.
 */
enum class SearchHistoryKind { QUERY, TRACK, ARTIST, ALBUM, PLAYLIST }

data class SearchHistoryEntry(
    val kind: SearchHistoryKind,
    /** Provider key: track source, catalog key source, or playlist source. Empty for queries. */
    val source: String = "",
    /** Track provider id, catalog key id, or playlist hit id, depending on [kind]. */
    val sourceId: String = "",
    /** The app's own track id ([Track.id]); only set for tracks. */
    val appId: String = "",
    val title: String,
    /** Track artist, album artist label, or playlist owner, depending on [kind]. */
    val artist: String = "",
    val artwork: String = "",
    /** Track album title; tracks only. */
    val album: String = "",
    /** Track duration in milliseconds; tracks only. */
    val durationMs: Long = 0,
    /** Public page of a track; tracks only. */
    val sourceUrl: String = "",
    /** Local file grant of a local track, so a reopened entry can play offline; tracks only. */
    val localUri: String = "",
    val mimeType: String = "",
    /** External playlist URL; playlists only, null when the playlist has none. */
    val url: String? = null,
    /** Smart (rule-based) playlist flag; playlists only. */
    val smart: Boolean = false,
    val trackCount: Int? = null,
    /** Verified badge; artists only. */
    val verified: Boolean = false,
    /**
     * The selected recording was an external-only search hit (no in-app
     * playback; the result opened the provider page). Reopening such an
     * entry must repeat that, not attempt playback — [Track] cannot carry
     * this, it lives on the search hit. Tracks only.
     */
    val externalOnly: Boolean = false,
    val lastUsedAt: Long = 0,
) {
    /**
     * The identity two entries are deduplicated by. Queries are their
     * normalised text; entities are `(kind, source, sourceId-or-appId)`, so
     * re-opening the same track/artist/album/playlist refreshes its row
     * instead of adding a second one. Smart playlists carry their flag in
     * the key so a smart playlist can never shadow a plain one that happens
     * to share a source and id.
     */
    fun dedupKey(): String = when (kind) {
        SearchHistoryKind.QUERY -> "query:" + title.trim().lowercase(Locale.ROOT)
        SearchHistoryKind.TRACK -> "track:$source:${sourceId.ifBlank { appId }}"
        SearchHistoryKind.ARTIST -> "artist:$source:$sourceId"
        SearchHistoryKind.ALBUM -> "album:$source:$sourceId"
        SearchHistoryKind.PLAYLIST -> "playlist:$source:$sourceId:${if (smart) "smart" else "plain"}"
    }

    /** True when the entry has a title and, for entities, a stable identity to reopen by. */
    fun isValid(): Boolean {
        if (title.isBlank()) return false
        return when (kind) {
            SearchHistoryKind.QUERY -> true
            SearchHistoryKind.TRACK -> sourceId.isNotBlank() || appId.isNotBlank()
            SearchHistoryKind.ARTIST, SearchHistoryKind.ALBUM, SearchHistoryKind.PLAYLIST ->
                sourceId.isNotBlank()
        }
    }

    /** The entry with every field bounded and stripped of ISO control characters. */
    fun sanitizedEntry(): SearchHistoryEntry = copy(
        source = CommonSourceUtils.sanitizeText(source, SearchHistoryCodec.MAX_ID),
        sourceId = CommonSourceUtils.sanitizeText(sourceId, SearchHistoryCodec.MAX_ID),
        appId = CommonSourceUtils.sanitizeText(appId, SearchHistoryCodec.MAX_ID),
        title = CommonSourceUtils.sanitizeText(title, SearchHistoryCodec.MAX_TITLE),
        artist = CommonSourceUtils.sanitizeText(artist, SearchHistoryCodec.MAX_TITLE),
        artwork = CommonSourceUtils.sanitizeText(artwork, SearchHistoryCodec.MAX_URL),
        album = CommonSourceUtils.sanitizeText(album, SearchHistoryCodec.MAX_TITLE),
        durationMs = durationMs.coerceIn(0L, MAX_DURATION_MS),
        sourceUrl = CommonSourceUtils.sanitizeText(sourceUrl, SearchHistoryCodec.MAX_URL),
        localUri = CommonSourceUtils.sanitizeText(localUri, SearchHistoryCodec.MAX_URL),
        mimeType = CommonSourceUtils.sanitizeText(mimeType, SearchHistoryCodec.MAX_ID),
        url = url?.let { CommonSourceUtils.sanitizeText(it, SearchHistoryCodec.MAX_URL) }
            ?.takeIf(String::isNotBlank),
        trackCount = trackCount?.takeIf { it >= 0 },
        lastUsedAt = lastUsedAt.coerceAtLeast(0L),
    )

    /**
     * Rebuilds the [Track] to play, or null when the entry does not carry
     * enough identity. The track keeps its original app id/source ids, so the
     * normal playback path (`PlaybackConnection.play(track, listOf(track))`,
     * the same call a library row makes) resolves it like any other track;
     * unverified-audio semantics belonged to the search hit that produced
     * the entry, not to the entry itself.
     */
    fun toTrack(): Track? {
        if (kind != SearchHistoryKind.TRACK) return null
        val clean = sanitizedEntry()
        val trackSource = clean.source.ifBlank {
            clean.appId.substringBefore(':', "").takeIf { it.isNotBlank() } ?: return null
        }
        val trackId = clean.appId.ifBlank {
            if (clean.sourceId.isBlank()) return null else "$trackSource:${clean.sourceId}"
        }
        if (clean.title.isBlank()) return null
        return Track(
            id = trackId,
            title = clean.title,
            artist = clean.artist.ifBlank { "Неизвестный исполнитель" },
            album = clean.album,
            durationMs = clean.durationMs,
            source = trackSource,
            sourceId = clean.sourceId,
            sourceUrl = clean.sourceUrl,
            localUri = clean.localUri,
            coverUrl = clean.artwork,
            mimeType = clean.mimeType,
        )
    }

    /**
     * Rebuilds the [CatalogHit] to open, or null when the entry does not
     * carry a catalog key. The key is reconstructed exactly as stored —
     * including sources [CatalogKey.isValid] rejects (e.g. deezer): validity
     * is checked downstream by the catalog screens, the history must not
     * silently drop a selection the user already made. Album artists are
     * rebuilt from the stored artist label as name-only [AlbumArtist]s (no
     * keys): the album page itself is fetched by the album key.
     */
    fun toCatalogHit(): CatalogHit? {
        val clean = sanitizedEntry()
        if (clean.source.isBlank() || clean.sourceId.isBlank() || clean.title.isBlank()) return null
        val key = CatalogKey(clean.source, clean.sourceId)
        return when (kind) {
            SearchHistoryKind.ARTIST -> CatalogArtist(key, clean.title, clean.artwork, clean.verified)
            SearchHistoryKind.ALBUM -> CatalogAlbum(
                key = key,
                title = clean.title,
                artwork = clean.artwork,
                artists = clean.artist.split(", ").map(String::trim).filter(String::isNotBlank)
                    .map { AlbumArtist(it) },
            )
            else -> null
        }
    }

    /** Rebuilds the [MusicSearchHit.Playlist] to open, or null without a source/id. */
    fun toPlaylistHit(): MusicSearchHit.Playlist? {
        if (kind != SearchHistoryKind.PLAYLIST) return null
        val clean = sanitizedEntry()
        if (clean.source.isBlank() || clean.sourceId.isBlank() || clean.title.isBlank()) return null
        return MusicSearchHit.Playlist(
            source = clean.source,
            id = clean.sourceId,
            title = clean.title,
            artwork = clean.artwork,
            owner = clean.artist,
            trackCount = clean.trackCount,
            url = clean.url,
            smart = clean.smart,
        )
    }

    companion object {
        private const val MAX_DURATION_MS = 86_400_000L

        /**
         * The query entry for [text], or null when the text is not a query the
         * legacy history would have kept: blank after trimming, or containing
         * an ISO control character. The 200-char bound drops a dangling high
         * surrogate instead of persisting half a code point.
         */
        fun query(text: String, now: Long = System.currentTimeMillis()): SearchHistoryEntry? {
            val clean = text.trim().take(SearchHistoryCodec.MAX_TITLE)
                .let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
            if (clean.isBlank() || clean.any { it.isISOControl() }) return null
            return SearchHistoryEntry(SearchHistoryKind.QUERY, title = clean, lastUsedAt = now)
        }

        fun fromTrack(
            track: Track,
            now: Long = System.currentTimeMillis(),
            externalOnly: Boolean = track.source == "hitmos",
        ): SearchHistoryEntry =
            SearchHistoryEntry(
                kind = SearchHistoryKind.TRACK,
                source = track.source,
                sourceId = track.sourceId,
                appId = track.id,
                title = track.title,
                artist = track.artist,
                artwork = track.coverUrl,
                album = track.album,
                durationMs = track.durationMs,
                sourceUrl = track.sourceUrl,
                localUri = track.localUri,
                mimeType = track.mimeType,
                externalOnly = externalOnly || track.source == "hitmos",
                lastUsedAt = now,
            ).sanitizedEntry()

        fun fromArtist(artist: CatalogArtist, now: Long = System.currentTimeMillis()): SearchHistoryEntry =
            SearchHistoryEntry(
                kind = SearchHistoryKind.ARTIST,
                source = artist.key.source,
                sourceId = artist.key.id,
                title = artist.title,
                artwork = artist.artwork,
                verified = artist.verified,
                lastUsedAt = now,
            ).sanitizedEntry()

        fun fromAlbum(album: CatalogAlbum, now: Long = System.currentTimeMillis()): SearchHistoryEntry =
            SearchHistoryEntry(
                kind = SearchHistoryKind.ALBUM,
                source = album.key.source,
                sourceId = album.key.id,
                title = album.title,
                artist = album.artistLabel,
                artwork = album.artwork,
                lastUsedAt = now,
            ).sanitizedEntry()

        fun fromCatalog(hit: CatalogHit, now: Long = System.currentTimeMillis()): SearchHistoryEntry = when (hit) {
            is CatalogArtist -> fromArtist(hit, now)
            is CatalogAlbum -> fromAlbum(hit, now)
        }

        fun fromPlaylist(hit: MusicSearchHit.Playlist, now: Long = System.currentTimeMillis()): SearchHistoryEntry =
            SearchHistoryEntry(
                kind = SearchHistoryKind.PLAYLIST,
                source = hit.source,
                sourceId = hit.id,
                title = hit.title,
                artist = hit.owner,
                artwork = hit.artwork,
                url = hit.url,
                smart = hit.smart,
                trackCount = hit.trackCount,
                lastUsedAt = now,
            ).sanitizedEntry()

        fun fromHit(hit: MusicSearchHit, now: Long = System.currentTimeMillis()): SearchHistoryEntry = when (hit) {
            is MusicSearchHit.Recording -> fromTrack(hit.track, now).copy(externalOnly = hit.externalOnly)
            is MusicSearchHit.Catalog -> fromCatalog(hit.entry, now)
            is MusicSearchHit.Playlist -> fromPlaylist(hit, now)
        }
    }
}

/**
 * The pure codec and list logic of the typed search history.
 *
 * Storage format (the same DataStore key `search_history_v1` the legacy
 * string history used, so no second key and no migration write is needed):
 * a JSON array where
 *  * a plain JSON string is a legacy query — decoded as a QUERY entry, and
 *    still what QUERY entries are encoded as, so an older build reading the
 *    file sees exactly the queries it used to see;
 *  * a JSON object with `"v":2` is a typed entry (queries included, when
 *    written by a build that chose objects — the decoder accepts both).
 *
 * Decoding never throws: corrupt elements are skipped one by one. The
 * encoded-size and decoded-size bounds match the legacy ones (32k chars in,
 * entries bounded) except that an over-long array is truncated to the newest
 * [MAX_ENTRIES] instead of being discarded whole — the old decoder dropped a
 * >20-string array entirely, which would have thrown away a migrated
 * history; truncating keeps the newest selections and loses nothing the old
 * writer could have produced (it capped queries at 20).
 */
object SearchHistoryCodec {
    /**
     * Total entries kept across all kinds. The legacy history held 20 query
     * strings, and its decoder discarded the whole array above 20 elements;
     * keeping the mixed total at 20 means an older build reading this file
     * still sees the queries (it filters the v2 objects out) instead of
     * losing the entire history on a downgrade. The 32k encoded cap below
     * is the other hard limit.
     */
    const val MAX_ENTRIES = 20
    const val MAX_ENCODED_CHARS = 32_000
    const val MAX_TITLE = 200
    const val MAX_ID = 128
    const val MAX_URL = 2048

    private const val VERSION = 2

    /** Moves [entry] to the front, refreshing its mutable fields and timestamp; oldest entries fall off at [MAX_ENTRIES]. */
    fun upsert(current: List<SearchHistoryEntry>, entry: SearchHistoryEntry, now: Long): List<SearchHistoryEntry> {
        val base = normalized(current)
        val refreshed = entry.sanitizedEntry().copy(lastUsedAt = now.coerceAtLeast(0L))
        // An invalid incoming entry leaves the stored list untouched (beyond
        // the normalisation every write already performs).
        if (!refreshed.isValid()) return base
        return (listOf(refreshed) + base.filterNot { it.dedupKey() == refreshed.dedupKey() }).take(MAX_ENTRIES)
    }

    /** Removes the entry with the same identity as [entry]; queries and entities are removed by the same key. */
    fun remove(current: List<SearchHistoryEntry>, entry: SearchHistoryEntry): List<SearchHistoryEntry> {
        val key = entry.sanitizedEntry().dedupKey()
        return normalized(current).filterNot { it.dedupKey() == key }
    }

    /** Removes by [SearchHistoryEntry.dedupKey], for callers that only kept the key. */
    fun removeByKey(current: List<SearchHistoryEntry>, key: String): List<SearchHistoryEntry> =
        if (key.isBlank()) normalized(current) else normalized(current).filterNot { it.dedupKey() == key }

    /** Removes only QUERY entries with [query]'s text (case-insensitive); entities titled alike survive. */
    fun removeQuery(current: List<SearchHistoryEntry>, query: String): List<SearchHistoryEntry> =
        normalized(current).filterNot { entry ->
            entry.kind == SearchHistoryKind.QUERY && entry.title.equals(query, ignoreCase = true)
        }

    /** The query texts of [entries], newest first — what the legacy `searchHistory` flow exposes. */
    fun queryTexts(entries: List<SearchHistoryEntry>): List<String> =
        normalized(entries).filter { it.kind == SearchHistoryKind.QUERY }.map { it.title }

    /** Migrates legacy query strings to QUERY entries, applying the legacy validity rules. */
    fun migrateLegacy(queries: List<String>): List<SearchHistoryEntry> {
        val migrated = mutableListOf<SearchHistoryEntry>()
        val seen = mutableSetOf<String>()
        for (raw in queries) {
            if (raw.isBlank() || raw.length > MAX_TITLE || raw.any { it.isISOControl() }) continue
            val entry = SearchHistoryEntry(SearchHistoryKind.QUERY, title = raw.trim())
            if (!seen.add(entry.dedupKey())) continue
            migrated += entry
            if (migrated.size >= MAX_ENTRIES) break
        }
        return migrated
    }

    fun encode(entries: List<SearchHistoryEntry>): String {
        var kept = normalized(entries)
        while (true) {
            val encoded = encodeArray(kept).toString()
            if (encoded.length <= MAX_ENCODED_CHARS || kept.isEmpty()) return encoded
            kept = kept.dropLast(1)
        }
    }

    fun decode(json: String): List<SearchHistoryEntry> {
        if (json.length > MAX_ENCODED_CHARS) return emptyList()
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val decoded = mutableListOf<SearchHistoryEntry>()
        val seen = mutableSetOf<String>()
        for (index in 0 until array.length()) {
            val entry = decodeElement(array.opt(index)) ?: continue
            if (!seen.add(entry.dedupKey())) continue
            decoded += entry
            if (decoded.size >= MAX_ENTRIES) break
        }
        return decoded
    }

    /** Sanitises, drops invalid rows and later duplicates, and caps at [MAX_ENTRIES], keeping order. */
    fun normalized(entries: List<SearchHistoryEntry>): List<SearchHistoryEntry> {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<SearchHistoryEntry>()
        for (raw in entries) {
            val entry = raw.sanitizedEntry()
            if (!entry.isValid() || !seen.add(entry.dedupKey())) continue
            result += entry
            if (result.size >= MAX_ENTRIES) break
        }
        return result
    }

    private fun encodeArray(entries: List<SearchHistoryEntry>): JSONArray {
        val array = JSONArray()
        for (entry in entries) {
            if (entry.kind == SearchHistoryKind.QUERY) {
                // Plain strings: the legacy representation. An older build
                // reading this file filters non-strings out, so queries stay
                // visible to it and entities are simply ignored.
                array.put(entry.title)
            } else {
                array.put(JSONObject().apply {
                    put("v", VERSION)
                    put("kind", entry.kind.name)
                    put("source", entry.source)
                    put("sourceId", entry.sourceId)
                    if (entry.appId.isNotBlank()) put("appId", entry.appId)
                    put("title", entry.title)
                    if (entry.artist.isNotBlank()) put("artist", entry.artist)
                    if (entry.artwork.isNotBlank()) put("artwork", entry.artwork)
                    if (entry.album.isNotBlank()) put("album", entry.album)
                    if (entry.durationMs > 0) put("durationMs", entry.durationMs)
                    if (entry.sourceUrl.isNotBlank()) put("sourceUrl", entry.sourceUrl)
                    if (entry.localUri.isNotBlank()) put("localUri", entry.localUri)
                    if (entry.mimeType.isNotBlank()) put("mimeType", entry.mimeType)
                    entry.url?.takeIf(String::isNotBlank)?.let { put("url", it) }
                    if (entry.smart) put("smart", true)
                    if (entry.verified) put("verified", true)
                    if (entry.externalOnly) put("externalOnly", true)
                    entry.trackCount?.let { put("trackCount", it) }
                    if (entry.lastUsedAt > 0) put("lastUsedAt", entry.lastUsedAt)
                })
            }
        }
        return array
    }

    private fun decodeElement(value: Any?): SearchHistoryEntry? = when (value) {
        // Legacy plain strings keep the legacy validity rules exactly: a
        // string with a control character or over the bound is skipped, not
        // repaired, so a migrated file decodes to the queries it held.
        is String -> if (value.isBlank() || value.length > MAX_TITLE ||
            value.any { it.isISOControl() }
        ) null else SearchHistoryEntry(SearchHistoryKind.QUERY, title = value)

        is JSONObject -> decodeObject(value)
        else -> null
    }

    private fun decodeObject(node: JSONObject): SearchHistoryEntry? {
        if (node.optInt("v", 0) != VERSION) return null
        val kind = runCatching { SearchHistoryKind.valueOf(node.optStr("kind")) }.getOrNull() ?: return null
        if (node.optStr("title").any { it.isISOControl() }) return null
        val entry = SearchHistoryEntry(
            kind = kind,
            source = node.optStr("source"),
            sourceId = node.optStr("sourceId"),
            appId = node.optStr("appId"),
            title = node.optStr("title"),
            artist = node.optStr("artist"),
            artwork = node.optStr("artwork"),
            album = node.optStr("album"),
            durationMs = node.optLong("durationMs", 0L),
            sourceUrl = node.optStr("sourceUrl"),
            localUri = node.optStr("localUri"),
            mimeType = node.optStr("mimeType"),
            url = node.optStr("url").takeIf(String::isNotBlank),
            smart = node.optBoolean("smart", false),
            verified = node.optBoolean("verified", false),
            externalOnly = node.optBoolean("externalOnly", false),
            trackCount = if (node.has("trackCount") && !node.isNull("trackCount")) {
                node.optInt("trackCount", -1).takeIf { it >= 0 }
            } else null,
            lastUsedAt = node.optLong("lastUsedAt", 0L),
        ).sanitizedEntry()
        return entry.takeIf { it.isValid() }
    }

    private fun JSONObject.optStr(name: String): String {
        if (!has(name) || isNull(name)) return ""
        return runCatching { getString(name) }.getOrDefault("")
    }
}
