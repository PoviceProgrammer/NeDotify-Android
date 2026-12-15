package ru.nedotify.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.canonicalTrackPage
import ru.nedotify.app.data.youtubeWatchPage

internal fun trackShareText(now: NowPlaying, track: Track?): String? {
    if (now.id.isBlank()) return null
    val title = now.title.ifBlank { track?.title.orEmpty() }
    val artist = now.artist.ifBlank { track?.artist.orEmpty() }
    val name = listOf(title, artist).map(String::trim).filter(String::isNotEmpty).joinToString(" — ")
    val page = track?.let(::canonicalTrackPage).orEmpty().ifBlank { youtubeWatchPage(now.id).orEmpty() }
    return listOf(name, page).filter(String::isNotEmpty).joinToString("\n").takeIf(String::isNotEmpty)
}

@Composable
internal fun rememberTrackSharer(now: NowPlaying, track: Track?): (() -> Unit)? {
    val context = LocalContext.current
    val text = remember(now.id, now.title, now.artist, track) { trackShareText(now, track) } ?: return null
    return remember(context, text) {
        {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            try {
                context.startActivity(Intent.createChooser(send, null))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "Не удалось поделиться треком", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
