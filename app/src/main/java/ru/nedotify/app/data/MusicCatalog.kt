package ru.nedotify.app.data

enum class CatalogKind { ARTIST, ALBUM, PLAYLIST }

data class CatalogKey(val source: String, val id: String) {
    override fun toString() = "$source:$id"

    fun isValid(kind: CatalogKind): Boolean = when (source) {
        "youtube" -> when (kind) {
            CatalogKind.ARTIST -> youtubeArtistId(id) == id
            CatalogKind.ALBUM -> id.startsWith("MPRE") && providerId.matches(id)
            CatalogKind.PLAYLIST -> providerId.matches(id)
        }
        "soundcloud" -> numericId.matches(id)
        "local" -> id.matches(Regex("[0-9a-f]{64}"))
        else -> false
    }

    companion object {
        private val providerId = Regex("[A-Za-z0-9_-]{4,128}")
        private val numericId = Regex("[1-9][0-9]{0,23}")

        fun parse(value: String, kind: CatalogKind): CatalogKey? {
            val parts = value.split(':', limit = 2)
            if (parts.size != 2) return null
            return CatalogKey(parts[0], parts[1]).takeIf { it.isValid(kind) }
        }
    }
}

internal fun youtubeArtistId(value: String): String? = value.removePrefix("MPLA")
    .takeIf { it.matches(Regex("UC[A-Za-z0-9_-]{22}")) }

sealed interface CatalogHit {
    val key: CatalogKey
    val title: String
    val artwork: String
}

data class CatalogArtist(
    override val key: CatalogKey,
    override val title: String,
    override val artwork: String = "",
    val verified: Boolean = false,
) : CatalogHit

data class AlbumArtist(val name: String, val key: CatalogKey? = null)

enum class ReleaseType { ALBUM, SINGLE, EP }

data class CatalogAlbum(
    override val key: CatalogKey,
    override val title: String,
    override val artwork: String = "",
    val artists: List<AlbumArtist> = emptyList(),
    val year: Int? = null,
    val trackCount: Int? = null,
    val type: ReleaseType? = null,
    val availableTrackCount: Int? = null,
    val unavailableTrackCount: Int = 0,
    val availability: TrackAvailability? = null,
) : CatalogHit {
    val artistLabel: String get() = artists.joinToString(", ") { it.name }
}

data class ArtistPage(
    val artist: CatalogArtist,
    val description: String,
    val tracks: List<Track>,
    val banners: List<String> = emptyList(),
    val audience: String = "",
    val explicitTracks: Set<String> = emptySet(),
    val trackAvailability: Map<String, TrackAvailability> = emptyMap(),
    val albumAvailability: Map<CatalogKey, TrackAvailability> = emptyMap(),
)

private val artistContactLine = Regex(
    """(?i)(?:(?:e-?mail|contact|bookings?|management|inquiries|почта|контакты?|букинг)\s*[:–—-]\s*)?(?:mailto:)?[\w.%+!-]+@[\w-]+(?:\.[\w-]+)+""",
)

internal fun artistBio(raw: String): String = raw.take(12_000).lineSequence()
    .filterNot { artistContactLine.matches(it.trim()) }.joinToString("\n").trim()

data class AlbumPage(
    val album: CatalogAlbum,
    val tracks: List<Track>,
    val trackAvailability: Map<String, TrackAvailability> = emptyMap(),
)
