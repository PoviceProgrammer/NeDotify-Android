package ru.nedotify.app.data

import android.content.Context
import java.io.File

internal fun playlistTransferResultJournal(context: Context): CatalogImportJournal =
    FileCatalogImportJournal(File(context.filesDir, "playlist-transfer-result.json"))

internal suspend fun LibraryDao.commitTransferredTrack(
    request: CatalogImportCheckpoint,
    track: Track,
    availability: String? = null,
) {
    val options = request.options
    val destination = request.destinationPlaylistId
    val playlist = Playlist(request.playlistId, request.title, request.createdAt)
    when {
        options == null -> {
            importPlaylist(playlist, listOf(track))
            if (availability != null) setPlaylistTrackAvailability(playlist.id, track.id, availability)
        }
        destination == null -> addTransferredFavorite(
            if (options.preserveOrder) track.copy(addedAt = request.createdAt - request.next) else track,
        )
        else -> appendTransferredTrack(destination, track, playlist.takeIf { options.target == PlaylistTransferTarget.NewPlaylist }, availability)
    }
}

internal suspend fun LibraryDao.isTransferDuplicate(request: CatalogImportCheckpoint, track: Track): Boolean {
    val destination = request.destinationPlaylistId
    if (destination == null && this.track(track.id)?.favorite == true ||
        destination != null && hasPlaylistTrack(destination, track.id)) return true
    if (request.options?.skipDuplicates != true || track.durationMs <= 0) return false
    val title = searchText(track.title)
    val artist = searchText(track.artist)
    if (title.isBlank() || artist in setOf("", "неизвестный исполнитель", "unknown artist")) return false
    val minimum = (track.durationMs - 2_000).coerceAtLeast(1)
    val maximum = (track.durationMs.coerceAtMost(Long.MAX_VALUE - 2_000)) + 2_000
    val items = if (destination == null) transferFavorites(minimum, maximum) else transferPlaylistCandidates(destination, minimum, maximum)
    return items.any { searchText(it.title) == title && searchText(it.artist) == artist }
}
