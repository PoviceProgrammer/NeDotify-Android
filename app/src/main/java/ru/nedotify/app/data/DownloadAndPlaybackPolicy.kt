package ru.nedotify.app.data

/**
 * Single declarative cross-provider routing matrix for playback, download,
 * playlist/catalog import, and provider catalog browsing (`AUD-060`).
 */
internal object DownloadAndPlaybackPolicy {
    enum class Scenario {
        PLAYBACK,
        DOWNLOAD,
        CATALOG_IMPORT,
        CONNECTIONS,
    }

    data class SourceRoute(
        val directSource: String?,
        val fallbackSources: List<String>,
        val catalogueOnly: Boolean = directSource == null,
    ) {
        val orderedSources: List<String>
            get() = listOfNotNull(directSource) + fallbackSources
    }

    private val routes: Map<String, SourceRoute> = mapOf(
        "spotify" to SourceRoute(directSource = null, fallbackSources = listOf("youtube", "soundcloud", "lmusic")),
        "deezer" to SourceRoute(directSource = null, fallbackSources = listOf("youtube", "soundcloud", "lmusic")),
        "itunes" to SourceRoute(directSource = null, fallbackSources = listOf("youtube", "soundcloud", "lmusic")),
        "musicbrainz" to SourceRoute(directSource = null, fallbackSources = listOf("youtube", "soundcloud", "lmusic")),
        "yandex" to SourceRoute(directSource = "yandex", fallbackSources = listOf("soundcloud", "youtube", "lmusic")),
        "yandex-public" to SourceRoute(directSource = "yandex", fallbackSources = listOf("soundcloud", "youtube", "lmusic")),
        "vk" to SourceRoute(directSource = "vk", fallbackSources = listOf("soundcloud", "youtube", "lmusic")),
        "youtube" to SourceRoute(directSource = "youtube", fallbackSources = listOf("soundcloud", "lmusic")),
        "soundcloud" to SourceRoute(directSource = "soundcloud", fallbackSources = listOf("youtube")),
        "lmusic" to SourceRoute(directSource = "lmusic", fallbackSources = listOf("soundcloud", "youtube")),
        "hitmos" to SourceRoute(directSource = null, fallbackSources = emptyList(), catalogueOnly = false),
        "local" to SourceRoute(directSource = "local", fallbackSources = emptyList(), catalogueOnly = false),
    )

    /** Resolves the normalized provider key, treating `spotify` + `itunes_*` as `"itunes"`. */
    fun canonicalSource(source: String, sourceId: String = ""): String = when {
        source == "spotify" && sourceId.startsWith("itunes_") -> "itunes"
        source == "yandex-public" -> "yandex"
        else -> source
    }

    fun isKnownSource(source: String, sourceId: String = ""): Boolean =
        canonicalSource(source, sourceId) in routes

    /** Returns the unified source chain for [source] under [scenario]. */
    fun route(
        source: String,
        scenario: Scenario = Scenario.PLAYBACK,
        sourceId: String = "",
        preferSoundCloudForCatalogueDownloads: Boolean = true,
    ): SourceRoute {
        val key = canonicalSource(source, sourceId)
        val base = routes[key] ?: SourceRoute(directSource = key.takeIf { it.isNotBlank() }, fallbackSources = emptyList())
        if (scenario == Scenario.DOWNLOAD && base.catalogueOnly && preferSoundCloudForCatalogueDownloads) {
            // SoundCloud remains primary for catalogue downloads when available, with YouTube as active fallback.
            val downloadOrder = base.fallbackSources.sortedBy { if (it == "soundcloud") 0 else 1 }
            return base.copy(fallbackSources = downloadOrder)
        }
        return base
    }

    fun orderedSources(
        source: String,
        scenario: Scenario = Scenario.PLAYBACK,
        sourceId: String = "",
        preferSoundCloudForCatalogueDownloads: Boolean = true,
    ): List<String> = route(source, scenario, sourceId, preferSoundCloudForCatalogueDownloads).orderedSources

    fun fallbackSources(
        source: String,
        scenario: Scenario = Scenario.PLAYBACK,
        sourceId: String = "",
        preferSoundCloudForCatalogueDownloads: Boolean = true,
    ): List<String> = route(source, scenario, sourceId, preferSoundCloudForCatalogueDownloads).fallbackSources

    /** Returns fallback audio sources for catalogue-only providers (`spotify`, `deezer`, `itunes`). */
    fun catalogueFallbackSources(source: String, sourceId: String = ""): List<String> {
        val route = route(source, Scenario.PLAYBACK, sourceId)
        return if (route.catalogueOnly) route.fallbackSources else emptyList()
    }

    /** Builds ordered searcher lambdas from a policy's fallback list. */
    fun searchers(
        sources: List<String>,
        youtube: suspend (String) -> List<Track>,
        soundCloud: suspend (String) -> List<Track>,
        lmusic: (suspend (String) -> List<Track>)? = null,
    ): List<suspend (String) -> List<Track>> = sources.mapNotNull { source ->
        when (source) {
            "youtube" -> youtube
            "soundcloud" -> soundCloud
            "lmusic" -> lmusic
            else -> null
        }
    }
}
