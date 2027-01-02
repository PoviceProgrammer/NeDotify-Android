package ru.nedotify.app.data

import java.net.URI
import java.util.Locale

internal val youtubeVideoIdPattern = Regex("[A-Za-z0-9_-]{11}")
internal val yandexTrackIdPattern = Regex("[0-9]{1,24}")
internal val vkAudioIdPattern = Regex("-?[0-9]{1,20}_[0-9]{1,20}")
internal val musicBrainzUuidPattern = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
private val soundCloudTrackPath = Regex("/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+")
private val soundCloudReservedPaths = setOf("/tracks", "/search", "/discover", "/settings")

internal fun canonicalTrackPage(track: Track): String = when (track.source) {
    "deezer", "spotify", "itunes", "lmusic" -> extraTrackPage(track.source, track.sourceId, track.sourceUrl)
    "youtube" -> if (youtubeVideoIdPattern.matches(track.sourceId)) "https://music.youtube.com/watch?v=${track.sourceId}" else ""
    "yandex" -> if (yandexTrackIdPattern.matches(track.sourceId)) "https://music.yandex.ru/track/${track.sourceId}" else ""
    "vk" -> if (vkAudioIdPattern.matches(track.sourceId)) "https://vk.com/audio${track.sourceId}" else ""
    "musicbrainz" -> if (musicBrainzUuidPattern.matches(track.sourceId)) "https://musicbrainz.org/recording/${track.sourceId}" else ""
    "soundcloud" -> runCatching {
        val uri = URI(track.sourceUrl)
        val path = uri.rawPath.orEmpty()
        if (uri.scheme.equals("https", true) && uri.host.equals("soundcloud.com", true) &&
            uri.rawUserInfo == null && uri.port == -1 && path.length <= 2_000 &&
            soundCloudTrackPath.matches(path) &&
            path.substringBeforeLast('/').lowercase(Locale.ROOT) !in soundCloudReservedPaths
        ) "https://soundcloud.com$path" else ""
    }.getOrDefault("")
    else -> ""
}
