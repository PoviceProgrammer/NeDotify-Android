package ru.nedotify.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nedotify.app.data.CatalogPlaylist
import ru.nedotify.app.data.CatalogTrack
import ru.nedotify.app.data.DownloadAndPlaybackPolicy
import ru.nedotify.app.data.TrackAvailability
import ru.nedotify.app.ui.style.controls.*

data class CatalogBrowserState(val provider:String="",val title:String="Коллекция",val query:String="",
    val tracks:List<CatalogTrack> = emptyList(),val playlists:List<CatalogPlaylist> = emptyList(),
    val busy:Boolean=false,val error:String?=null,val importing:Boolean=false,val progress:String="",
    val importPaused:Boolean=false,val hasSearched:Boolean=false,
    val trackAvailability:Map<String,TrackAvailability> = emptyMap())

internal fun isCatalogTrackBlocked(state: CatalogBrowserState, track: CatalogTrack): Boolean {
    if (state.trackAvailability[track.key] == TrackAvailability.AVAILABLE) return false
    if (state.trackAvailability[track.key] == TrackAvailability.UNAVAILABLE) return true
    val effectiveProvider = state.provider.ifBlank { track.provider }
    val hasFallback = DownloadAndPlaybackPolicy.fallbackSources(
        effectiveProvider,
        DownloadAndPlaybackPolicy.Scenario.CONNECTIONS,
        track.id,
    ).isNotEmpty()
    return !hasFallback && track.availability == TrackAvailability.UNAVAILABLE
}

internal fun importableCatalogTracks(state: CatalogBrowserState): List<CatalogTrack> =
    state.tracks.filterNot { isCatalogTrackBlocked(state, it) }

@Composable
fun CatalogBrowser(state:CatalogBrowserState,onQuery:(String)->Unit,onSearch:()->Unit,onPlaylists:()->Unit,
    onLiked:()->Unit,onPlaylist:(CatalogPlaylist)->Unit,onPlay:(CatalogTrack)->Unit,onImport:()->Unit,onDismiss:()->Unit,
    onPauseImport:()->Unit = {},onResumeImport:()->Unit = {},onDiscardImport:()->Unit = {}) {
    if(state.provider.isBlank())return
    val working=state.busy || state.importing
    val focus = LocalFocusManager.current
    val isVk = state.provider == "vk"
    val providerLabel = when (state.provider) {
        "spotify" -> "Spotify"
        "yandex" -> "Яндекс Музыка"
        "vk" -> "VK Музыка"
        else -> state.provider
    }
    NeDotifyDialog(onDismiss) {
        WindowPanel(Modifier.widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight(.94f)) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    val exit = LocalWindowExit.current
                    BrandedIconButton({ if (exit != null) exit(onDismiss) else onDismiss() },contentDescription="Закрыть коллекцию"){AnimatedIcon(AppIcons.Back,null)}
                    Column(Modifier.weight(1f)) {
                        Text(providerLabel,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
                        LiquidSwap(state.title,label="catalog-title") { title ->
                    WindowTitle { Text(title,maxLines=1,overflow=TextOverflow.Ellipsis) }
                        }
                    }
                }
                BrandedField(
                    state.query,
                    onQuery,
                    enabled = !working,
                    singleLine = true,
                    label = { Text(if (isVk) "Ссылка на плейлист или профиль VK" else "Трек или исполнитель") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        if (!working && state.query.isNotBlank()) {
                            focus.clearFocus()
                            onSearch()
                        }
                    }),
                    trailingIcon = {
                        BrandedIconButton(
                            { focus.clearFocus(); onSearch() },
                            enabled = !working && state.query.isNotBlank(),
                            contentDescription = if (isVk) "Загрузить по ссылке VK" else "Искать в сервисе",
                        ) { AnimatedIcon(AppIcons.Search, null) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!isVk) {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        BrandedOutlinedButton(onPlaylists,enabled=!working){Text("Плейлисты")}
                        BrandedOutlinedButton(onLiked,enabled=!working){Text("Избранное")}
                    }
                }
                if(state.provider=="spotify")Text("При запуске будет найдено совпадение в SoundCloud или YouTube. Версия записи может отличаться; неточные совпадения не добавляются.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(isVk)Text("Публичные плейлисты и аудио без входа в аккаунт. При воспроизведении используется доступный поток VK или совпадение в SoundCloud / YouTube / LMusic.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                LiquidReveal(working) {BrandedLinearProgress(null,Modifier.fillMaxWidth())}
                LiquidReveal(state.progress.isNotBlank()) {Text(state.progress,style=MaterialTheme.typography.bodySmall,
                    modifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite})}
                LiquidReveal(state.importing) {
                    Text("Импорт продолжится после закрытия окна. Добавленные треки сохраняются по мере обработки.",style=MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        BrandedOutlinedButton(onPauseImport) {Text("Приостановить импорт")}
                        BrandedTextButton(onDiscardImport) {Text("Отменить импорт")}
                    }
                }
                LiquidReveal(state.importPaused) {Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    BrandedButton(onResumeImport) {Text("Продолжить импорт")}
                    BrandedOutlinedButton(onDiscardImport) {Text("Отменить импорт")}
                }}
                LiquidReveal(state.error!=null) {Text(state.error.orEmpty(),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall,
                    modifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite})}
                val importableTracks = importableCatalogTracks(state)
                val availableCount = importableTracks.size
                val unavailableCount = (state.tracks.size - availableCount).coerceAtLeast(0)
                LiquidSwap(state.tracks.size, label = "catalog-import-action",
                    contentKey = { it > 0 }, motion = { _, _ -> LiquidTransition.Fade }, resize = true) { count ->
                    val importLabel = if (unavailableCount > 0) "Импортировать список · $availableCount из $count" else "Импортировать список · $count"
                    if (count > 0) WindowAction(onImport, enabled = availableCount > 0 && !working && !state.importPaused,
                        primary = true) { Text(importLabel) }
                }
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    items(state.playlists.distinctBy {it.key},key={"playlist:${it.key}"}) {playlist->
                        ListItem(headlineContent={Text(playlist.title,maxLines=2,overflow=TextOverflow.Ellipsis)},supportingContent={Text("${playlist.count} треков")},
                            modifier=liquidItemMotion().clickable(enabled=!working){onPlaylist(playlist)})
                    }
                    items(state.tracks.distinctBy {it.key},key={"track:${it.key}"}) {track->
                        val blocked = isCatalogTrackBlocked(state, track)
                        val needsFallback = !blocked &&
                            state.trackAvailability[track.key] != TrackAvailability.AVAILABLE &&
                            track.availability == TrackAvailability.UNAVAILABLE
                        val supporting = when {
                            blocked -> "${track.artist} · Недоступен"
                            needsFallback -> "${track.artist} · Поиск замены"
                            else -> track.artist
                        }
                        ListItem(
                            headlineContent={Text(track.title,maxLines=2,overflow=TextOverflow.Ellipsis)},
                            supportingContent={Text(supporting,maxLines=1,overflow=TextOverflow.Ellipsis,color=if(blocked)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)},
                            trailingContent={BrandedIconButton({onPlay(track)},enabled=!working && !blocked,contentDescription=if(state.provider=="spotify" || needsFallback)"Найти и воспроизвести" else "Воспроизвести"){AnimatedIcon(AppIcons.Play,null)}},
                            modifier=liquidItemMotion().alpha(if(blocked)0.52f else 1f),
                        )
                    }
                    if(!working && state.tracks.isEmpty() && state.playlists.isEmpty() && state.error==null)item {
                        val emptyHint = when {
                            isVk -> "Вставьте публичную ссылку на плейлист, альбом или аудио профиля VK."
                            state.hasSearched -> "В этом списке треки не найдены. Попробуйте поиск или откройте другой список."
                            else -> "Откройте плейлисты, избранное или найдите музыку."
                        }
                        Text(emptyHint,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(16.dp))
                    }
                }
            }
        }
    }
}
