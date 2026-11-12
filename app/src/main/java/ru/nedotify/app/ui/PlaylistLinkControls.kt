package ru.nedotify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.nedotify.app.data.ParsedPlaylistPreview
import ru.nedotify.app.data.SourceFailure
import ru.nedotify.app.ui.state.ConnectionsViewModel
import ru.nedotify.app.ui.state.TransfersViewModel

@Composable
internal fun PlaylistLinkFields(
    link: String, onLink: (String) -> Unit, onCheck: () -> Unit, checking: Boolean,
    preview: ParsedPlaylistPreview?, error: String?, enabled: Boolean = true,
) {
    val focus = LocalFocusManager.current
    OutlinedTextField(link, onLink, Modifier.fillMaxWidth(), label = { Text("Ссылка на плейлист или видео YouTube") },
        singleLine = true, isError = error != null, enabled = enabled)
    OutlinedButton({ focus.clearFocus(); onCheck() }, enabled = enabled && !checking && link.isNotBlank()) {
        if (checking) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(if (checking) "Проверяем" else "Проверить")
    }
    preview?.let {
        Text(it.title, style = MaterialTheme.typography.titleMedium)
        Text(trackCountLabel(it.tracks.size))
        it.warning?.let { warning -> Text(warning, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if ((error != null || preview?.warning != null) && "spotify" in link.lowercase() &&
        !(error ?: preview?.warning).orEmpty().contains("подключите", ignoreCase = true)) {
        Text("Аккаунт Spotify можно подключить в Настройках.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun PlaylistLinkDialog(model: ConnectionsViewModel, onDismiss: () -> Unit) {
    var link by rememberSaveable { mutableStateOf("") }
    var preview by remember { mutableStateOf<ParsedPlaylistPreview?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var check by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    LiquidAlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { Text("Импорт по ссылке") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("YouTube, YouTube Music, SoundCloud или Spotify")
                PlaylistLinkFields(link, {
                    check?.cancel()
                    checking = false
                    link = it.take(1_000)
                    preview = null
                    error = null
                }, {
                    checking = true
                    error = null
                    preview = null
                    check = scope.launch {
                        try { preview = model.previewPlaylistLink(link) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) {
                            error = (failure as? SourceFailure)?.message ?: "Не удалось проверить ссылку"
                        } finally { checking = false }
                    }
                }, checking, preview, error, !submitting)
            }
        },
        confirmButton = {
            TextButton({
                val selected = preview ?: return@TextButton
                if (submitting) return@TextButton
                submitting = true
                scope.launch {
                    try {
                        model.importPlaylistLink(selected)
                        onDismiss()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        error = (failure as? SourceFailure)?.message ?: "Не удалось поставить импорт в очередь. Повторите попытку."
                    } finally { submitting = false }
                }
            }, enabled = preview != null && !checking && !submitting) { Text("Импортировать") }
        },
        dismissButton = { TextButton(onDismiss, enabled = !submitting) { Text("Закрыть") } },
    )
}

@Composable
internal fun LibrarySetupProgress(transfers: TransfersViewModel, connections: ConnectionsViewModel) {
    val scanned by transfers.localScanState.collectAsStateWithLifecycle()
    scanned?.let { count ->
        Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Поиск музыки на устройстве", style = MaterialTheme.typography.titleMedium)
            Text("Обработано треков: $count", style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    CatalogImportSummary(connections)
}
