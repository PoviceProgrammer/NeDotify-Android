package ru.nedotify.app.data

enum class HomeCollectionKind { DAILY_MIX, FAVORITE_ARTIST, TASTE_PICK, THEMATIC }

data class HomeCollection(
    val id: String,
    val title: String,
    val subtitle: String,
    val coverUrl: String,
    val secondaryCoverUrl: String = "",
    val tracks: List<Track> = emptyList(),
    val kind: HomeCollectionKind = HomeCollectionKind.TASTE_PICK,
    val mixId: String? = null,
    val artistKey: CatalogKey? = null,
    val availability: TrackAvailability? = null,
)

data class HomeDiscoveryItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val coverUrl: String,
    val track: Track? = null,
    val artistKey: CatalogKey? = null,
    val tracks: List<Track> = emptyList(),
    val isNewArtist: Boolean = false,
    val availability: TrackAvailability? = null,
)

data class HomeReleaseItem(
    val id: String,
    val title: String,
    val artist: String,
    val coverUrl: String,
    val releaseDate: String,
    val releaseTimestampMs: Long = 0L,
    val releaseType: ReleaseType? = null,
    val albumKey: CatalogKey? = null,
    val sampleTrack: Track? = null,
    val reason: String = "",
    val availability: TrackAvailability? = null,
)
