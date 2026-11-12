package ru.nedotify.app.data

internal const val MAX_FAVORITE_ARTISTS = 20
internal const val MIN_FAVORITE_ARTISTS = 3

internal fun normalizeFavoriteArtists(names: List<String>): List<String> = names.asSequence()
    .map { CatalogParsers.text(it, 200) }
    .filter(String::isNotBlank)
    .distinctBy(::artistKey)
    .take(MAX_FAVORITE_ARTISTS)
    .toList()
