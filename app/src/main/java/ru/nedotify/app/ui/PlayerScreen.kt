package ru.nedotify.app.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import ru.nedotify.app.data.*
import ru.nedotify.app.downloads.canScheduleDownload
import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.controls.BrandedSpinner

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag

@Composable
fun PlayerScreen(playback:PlaybackConnection,library:LibraryViewModel,lyricsModel:LyricsViewModel,settings:SettingsViewModel,
    tab:Int,onTab:(Int)->Unit,onClose:()->Unit={},handleBack:Boolean=true,
    findArtist: suspend (String, String) -> CatalogKey?, onOpenArtist: (CatalogKey) -> Unit,
    contentInsets: PaddingValues = PaddingValues(0.dp), downloads: DownloadsViewModel? = null,
    onOpenPlayerSettings: (() -> Unit)? = null) {
    val now by playback.playback.collectAsStateWithLifecycle()
    val waveActive by playback.waveActive.collectAsStateWithLifecycle()
    val waveSettings by playback.waveSettings.collectAsStateWithLifecycle()
    val waveStatus by playback.waveStatus.collectAsStateWithLifecycle()
    val waveStatusMessage by playback.waveStatusMessage.collectAsStateWithLifecycle()
    var waveSettingsSheetOpen by rememberSaveable { mutableStateOf(false) }
    val matchedCurrent by remember(library, now.id) {
        library.trackIndex.map { it[now.id] }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(null)
    val current = matchedCurrent?.takeIf { it.id == now.id }
    val customization by settings.playerCustomization.collectAsStateWithLifecycle()
    val names = remember(now.artist) {
        playerArtistSeparator.split(now.artist)
            .map(RiffTrackIdentity::stripYoutubeTopic)
            .filter { MusicCatalogRepository.normalizeTagKey(it) !in unknownPlayerArtists }
            .distinctBy { MusicCatalogRepository.normalizeTagKey(it) }
    }
    var artistDialog by remember(now.id, now.artist, tab, handleBack) { mutableStateOf(false) }
    var selectedArtist by remember(now.id, now.artist, tab, handleBack) { mutableStateOf<String?>(null) }
    var artistMissing by remember(selectedArtist) { mutableStateOf(false) }
    var choosePlaylist by remember(now.id, tab, handleBack) { mutableStateOf(false) }
    var showAudioTools by remember(tab, handleBack) { mutableStateOf(false) }
    val downloadState by remember(downloads, now.id) {
        downloads?.downloadStates?.map { it[now.id] }?.distinctUntilChanged()
            ?: kotlinx.coroutines.flow.flowOf(null)
    }.collectAsStateWithLifecycle(null)
    val currentAvailabilityRecord by remember(library, now.id) {
        library.availabilityStates.map { it[now.id] }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(null)
    val offline = LocalOffline.current
    val currentAvailability = current?.let { track ->
        resolveEffectiveTrackAvailability(track, offline, downloadState, currentAvailabilityRecord).first
    }
    val addToPlaylist: (() -> Unit)? = current?.let { { choosePlaylist = true } }
    val dislike: (() -> Unit)? = current?.let { track -> { library.dislikeForWave(track) } }
    val downloadBlocked = isDownloadActionBlocked(currentAvailability, offline)
    val download: (() -> Unit)? = if (
        downloads != null &&
        current != null &&
        !downloadBlocked &&
        canScheduleDownload(current, downloadState)
    ) {
        { downloads.download(current) }
    } else null
    fun openArtistPicker() {
        selectedArtist = names.singleOrNull()
        artistDialog = true
    }
    val trackActions = TrackActions(
        favorite = current?.favorite == true,
        onFavorite = current?.let { track -> { library.favorite(track) } },
        onAddToPlaylist = addToPlaylist,
        onDislike = dislike,
        onArtist = if (now.id.isNotBlank() && names.isNotEmpty()) ::openArtistPicker else null,
        onDownload = download,
        onShare = rememberTrackSharer(now, current),
        availability = currentAvailability,
        onRecheckAvailability = current
            ?.takeIf { !offline || it.source == "local" }
            ?.let { track -> { library.recheckTrackAvailability(track) } },
    )
    fun dismissArtistDialog() {
        artistDialog = false
        selectedArtist = null
    }
    if (artistDialog && handleBack && (tab == 0 || tab == 2)) {
        val name = selectedArtist
        if (name != null) {
            LaunchedEffect(now.id, now.artist, name) {
                val key = findArtist(now.id, name)
                val playing = playback.playback.value
                if (playing.id != now.id || playing.artist != now.artist) return@LaunchedEffect
                if (key == null) artistMissing = true
                else {
                    dismissArtistDialog()
                    onOpenArtist(key)
                }
            }
        }
        LiquidAlertDialog(
            onDismissRequest = ::dismissArtistDialog,
            title = { Text(name ?: "Выберите исполнителя") },
            text = {
                when {
                    name == null -> Column {
                        names.forEach { artist ->
                            TextButton(onClick = { selectedArtist = artist }, modifier = Modifier.fillMaxWidth()) {
                                Text(artist)
                            }
                        }
                    }
                    artistMissing -> Text("Профиль исполнителя не найден")
                    else -> Text("Загружаем профиль…")
                }
            },
            confirmButton = {
                WindowAction(::dismissArtistDialog, closeOnClick = true) {
                    Text(if (artistMissing) "Закрыть" else "Отмена")
                }
            },
        )
    }
    if (choosePlaylist && handleBack && (tab == 0 || tab == 2) && current != null) {
        val playlists by library.playlists.collectAsStateWithLifecycle()
        TrackPlaylistPicker(playlists, onDismiss = { choosePlaylist = false }) { playlist ->
            library.addToPlaylist(playlist, current)
        }
    }
    if (showAudioTools && handleBack && tab == 0) {
        PlayerAudioToolsDialog(settings, lyricsModel, now.id, onDismiss = { showAudioTools = false })
    }
    if (waveSettingsSheetOpen && handleBack) {
        WaveSettingsBottomSheet(
            waveSettings = waveSettings,
            hasPersonalizationData = true,
            isColdStart = false,
            offline = LocalOffline.current,
            onDismiss = { waveSettingsSheetOpen = false },
            onSelectMode = { mode -> playback.setWaveSettings(waveSettings.copy(mode = mode)) },
            onSelectMood = { mood -> playback.setWaveSettings(WaveSettings(WaveMode.MOOD, mood)) },
            onResetWaveSettings = playback::resetWaveSettings,
            onOpenYourSound = null,
            onOpenBlocked = null,
        )
    }
    val tabState=rememberSaveableStateHolder()
    val motion = rememberLiquidBackTransition(tab, 0, handleBack, "player-section", onBack = { onTab(0) })
    motion.LiquidSwap(tab, Modifier.fillMaxSize(), direction = { from, to -> to.compareTo(from) },
        motion = { from, to -> if (from == 2 || to == 2) LiquidTransition.Lyrics else LiquidTransition.Slide },
    ) { page ->
        tabState.SaveableStateProvider(page) {
            if(page==0) {
                Box(Modifier.fillMaxSize()) {
                LiquidPlayerContent(now, current?.favorite, trackActions.onFavorite,
                    playback::shuffle,playback::previous,playback::toggle,playback::next,playback::repeat,
                    onQueue={onTab(1)},onLyrics={onTab(2)},onClose=onClose,
                    timeline={PlayerTimeline(playback,now,customization.seekBarStyle,active=handleBack && tab==page)},
                    source=current?.source,
                    resolveSourceLabel = true,
                    onSwipePrevious=playback::previousTrack,
                    trackActions = trackActions, downloaded = downloadState == "complete",
                    onSound = { showAudioTools = true }, active = handleBack && tab == page,
                    customization = customization,
                    contentInsets = contentInsets,
                    onSelectQueueIndex = playback::queueIndex,
                    onOpenPlayerSettings = onOpenPlayerSettings,
                    waveActive = waveActive,
                    waveSettings = waveSettings,
                    waveStatus = waveStatus,
                    waveStatusMessage = waveStatusMessage,
                    onOpenWaveSettings = { waveSettingsSheetOpen = true },
                    onRetryWave = playback::retryWave,
                    availability = currentAvailability)
                }
            } else if(page==2) {
                PlayerLyricsTab(playback, lyricsModel, settings, now, contentInsets,
                    active = handleBack && tab == page,
                    externalDialogOpen = artistDialog || choosePlaylist,
                    trackActions = trackActions, onTab = onTab, onClose = onClose)
            } else {
                PlayerQueueTab(playback, library, now, handleBack && tab == page, contentInsets, onTab, onClose,
                    onOpenWaveSettings = { waveSettingsSheetOpen = true },
                    downloads = downloads)
            }
        }
    }
}

@Composable
private fun PlayerAudioToolsDialog(
    settings: SettingsViewModel,
    lyricsModel: LyricsViewModel,
    trackId: String,
    onDismiss: () -> Unit,
) {
    val appearance by settings.appearance.collectAsStateWithLifecycle()
    NeDotifyDialog(onDismiss = onDismiss, animateInClassic = true) {
        BoxWithConstraints(Modifier.widthIn(max = 512.dp).fillMaxWidth()) {
            val exit = LocalWindowExit.current
            LyricsAudioTools(settings, appearance.lyricsAutoScroll, trackId.isNotBlank(),
                Modifier.fillMaxWidth().heightIn(max = maxHeight.coerceAtMost(620.dp)),
                onClose = { if (exit == null) onDismiss() else exit(onDismiss) },
                lyricsModel = lyricsModel)
        }
    }
}

@Composable
private fun PlayerLyricsTab(
    playback: PlaybackConnection,
    lyricsModel: LyricsViewModel,
    settings: SettingsViewModel,
    now: NowPlaying,
    contentInsets: PaddingValues,
    active: Boolean,
    externalDialogOpen: Boolean,
    trackActions: TrackActions,
    onTab: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val lyrics by lyricsModel.lyricsState.collectAsStateWithLifecycle()
    val appearance by settings.appearance.collectAsStateWithLifecycle()
    LaunchedEffect(now.id) { if (now.id.isNotBlank()) lyricsModel.loadLyrics() }
    val position=playback.positionMs.collectAsStateWithLifecycle()
    val atmosphere=rememberCoverAtmosphere(now.artwork,appearance.offline,retainWhileLoading=true)
    LyricsPanel(now,lyrics.takeIf {it.trackId==now.id} ?: LyricsState(trackId=now.id,loading=now.id.isNotBlank()),position,appearance.lyricsAutoScroll,atmosphere?.accent,
        onBack={onTab(0)},onQueue={onTab(1)},onClose=onClose,onRetry=lyricsModel::retryLyrics,
        onSeek=playback::seek,onPrevious=playback::previousTrack,onToggle=playback::toggle,onNext=playback::next,
        onShuffle=playback::shuffle,onRepeat=playback::repeat,onAutoScroll=settings::lyricsAutoScroll,
        insets=contentInsets,soundSettings=settings,lyricsModel=lyricsModel,active=active,
        externalDialogOpen = externalDialogOpen,
        trackActions = trackActions)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerQueueTab(
    playback: PlaybackConnection,
    library: LibraryViewModel,
    now: NowPlaying,
    restoreScroll: Boolean,
    contentInsets: PaddingValues,
    onTab: (Int) -> Unit,
    onClose: () -> Unit,
    onOpenWaveSettings: () -> Unit = {},
    downloads: DownloadsViewModel? = null,
) {
    val trackIndex by library.trackIndex.collectAsStateWithLifecycle()
    val availabilityStates by library.availabilityStates.collectAsStateWithLifecycle()
    val downloadStates = downloads?.downloadStates?.collectAsStateWithLifecycle(initialValue = emptyMap())?.value.orEmpty()
    val offline = LocalOffline.current
    val waveActive by playback.waveActive.collectAsStateWithLifecycle()
    val waveStatus by playback.waveStatus.collectAsStateWithLifecycle()
    val waveStatusMessage by playback.waveStatusMessage.collectAsStateWithLifecycle()
    val waveSettings by playback.waveSettings.collectAsStateWithLifecycle()
    var showWaveDetails by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(contentInsets).padding(horizontal=18.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min=62.dp),horizontalArrangement=Arrangement.spacedBy(9.dp),verticalAlignment=Alignment.CenterVertically) {
            PlayerIconButton({onTab(0)}){AnimatedIcon(AppIcons.Back,"К плееру")}
            val heading = if (LocalUiStyle.current == UiStyle.Branded) MaterialTheme.typography.headlineSmall
            else MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
            Column(Modifier.weight(1f)) {
                Text(if (waveActive) "Моя волна" else "Очередь", style = heading,
                    autoSize = sonethHeadingAutoSize(heading.fontSize, 16.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (waveActive) {
                    val modeCaption = waveModeCaption(waveSettings)
                    Row(
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .testTag("queue-wave-mode-pill")
                            .heightIn(min = 32.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Настроить «Мою волну»",
                                onClick = onOpenWaveSettings,
                            )
                            .semantics { contentDescription = "Режим волны: $modeCaption" }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = modeCaption,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        AnimatedIcon(
                            imageVector = LiquidIcons.Chevron,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            PlayerIconButton({onTab(2)},enabled=now.id.isNotBlank()) {
                AnimatedIcon(AppIcons.Lyrics,"Открыть текст")
            }
            PlayerIconButton(onClose){AnimatedIcon(AppIcons.Close,"Свернуть плеер")}
        }
        val reducedQueue = LocalReduceMotion.current
        val atQueueEnd = waveActive && now.queue.isNotEmpty() && now.activeIndex == now.queue.lastIndex
        val showWaveStatusBanner = waveStatus == WaveStatus.PREPARING ||
            waveStatus == WaveStatus.TEMPORARY_ERROR ||
            waveStatus == WaveStatus.EXHAUSTED ||
            (waveStatus == WaveStatus.REPLENISHING && atQueueEnd) ||
            atQueueEnd
        AnimatedVisibility(
            visible = showWaveStatusBanner,
            enter = if (reducedQueue) EnterTransition.None else expandVertically(tween(220, easing = LiquidEase)) + fadeIn(tween(180, easing = LiquidEase)),
            exit = if (reducedQueue) ExitTransition.None else shrinkVertically(tween(180, easing = LiquidEase)) + fadeOut(tween(140)),
        ) {
            val isBusy = waveStatus == WaveStatus.PREPARING || waveStatus == WaveStatus.REPLENISHING
            val isError = waveStatus == WaveStatus.TEMPORARY_ERROR || waveStatus == WaveStatus.EXHAUSTED
            val bannerText = when (waveStatus) {
                WaveStatus.PREPARING -> "Подготовка «Моей волны»…"
                WaveStatus.REPLENISHING -> "Подбираем следующие треки…"
                WaveStatus.TEMPORARY_ERROR -> waveStatusMessage ?: "Временная ошибка при подборе следующих треков"
                WaveStatus.EXHAUSTED -> waveStatusMessage ?: "Нет доступных треков для продолжения волны"
                else -> if (now.playWhenReady) "Подбираем следующие треки…" else "Следующие треки подготовятся при продолжении"
            }
            if (isError) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp).testTag("wave-queue-status"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        bannerText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                    ) {
                        if (!waveSettings.isDefault) {
                            TextButton(onClick = playback::resetWaveSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Сбросить", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        TextButton(onClick = playback::retryWave, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Повторить", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp).testTag("wave-queue-status"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isBusy) {
                        BrandedSpinner(size = 14.dp, strokeWidth = 2.dp)
                    }
                    Text(
                        bannerText,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!isBusy && atQueueEnd) {
                        TextButton(onClick = playback::retryWave, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Повторить", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        if (waveActive || now.queue.any { it.waveTrace != null }) Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Почему выбран трек", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Switch(showWaveDetails, { showWaveDetails = it }, Modifier.semantics { contentDescription = "Отладка волны" })
        }
        val queueStamp = remember(now.queue) { now.queue.map(QueueRow::id).hashCode() }
        PlaybackQueueList(now, Modifier.weight(1f), restoreScroll,
            playback::snapshotForScroll, playback::clearQueue) { index, item, itemKey ->
                val active=index==now.activeIndex
                var menu by remember {mutableStateOf(false)}
                val reduced = LocalReduceMotion.current
                var everActive by remember(itemKey) { mutableStateOf(active) }
                if (active && !everActive) everActive = true
                val highlight = if (everActive) {
                    animateColorAsState(MaterialTheme.colorScheme.primary.copy(alpha=if(active).09f else 0f),
                        if (reduced) snap() else tween(260, easing = LiquidEase), label = "queue-highlight").value
                } else {
                    Color.Transparent
                }
                val trackRecord = trackIndex[item.id]
                val remove = remember(index, item.id, queueStamp) {
                    { playback.removeQueueRow(index, item.id, queueStamp); Unit }
                }
                val queueActions = remember(now.id, now.canSkipPrevious, now.canSkipNext, remove, trackRecord) {
                    playerGestureActions(now, playback::previousTrack, playback::next,
                        playback::toggle, trackRecord?.let { track -> { library.favorite(track) } }) +
                        (GestureAction.REMOVE to remove)
                }
                GestureSwipeRow(itemKey, GestureSlot.QUEUE_LEFT, GestureSlot.QUEUE_RIGHT, queueActions) {
                val itemAvailability = resolveQueueItemAvailability(
                    itemId = item.id,
                    trackRecord = trackRecord,
                    offline = offline,
                    downloadState = downloadStates[item.id],
                    stored = availabilityStates[item.id],
                )
                val itemUnavailable = itemAvailability == TrackAvailability.UNAVAILABLE ||
                    itemAvailability == TrackAvailability.OFFLINE_UNAVAILABLE ||
                    itemAvailability == TrackAvailability.EXTERNAL_ONLY
                Row(liquidItemMotion().fillMaxWidth().heightIn(min=76.dp).alpha(if (itemUnavailable) 0.52f else 1f).semantics {selected=active}
                    .background(highlight,
                        androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(start=6.dp),verticalAlignment=Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable(onClickLabel="Слушать "+item.title){playback.queueIndex(index)}.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.width(26.dp),contentAlignment=Alignment.Center) {
                            if(active)AnimatedIcon(AppIcons.Wave,"Текущий трек",tint=Blue,modifier=Modifier.size(18.dp))
                            else Text((index+1).toString(),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Cover(item.artwork,Modifier.size(44.dp))
                        Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                            Text(item.title.ifBlank {"Без названия"},maxLines=2,overflow=TextOverflow.Ellipsis,
                                color=if(active)Blue else MaterialTheme.colorScheme.onSurface,style=MaterialTheme.typography.bodyMedium)
                            Text(item.artist,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            if (itemUnavailable) {
                                Text(
                                    availabilityDisplayLabel(itemAvailability) ?: "Недоступен",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (itemAvailability == TrackAvailability.UNAVAILABLE) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            (item.durationMs.takeIf {it>0}?:trackIndex[item.id]?.durationMs)?.takeIf {it>0}?.let {
                                Text(clock(it),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            AnimatedVisibility(
                                visible = showWaveDetails && item.waveTrace != null,
                                enter = if (reduced) EnterTransition.None else expandVertically(tween(200, easing = LiquidEase)) + fadeIn(tween(180)),
                                exit = if (reduced) ExitTransition.None else shrinkVertically(tween(160, easing = LiquidEase)) + fadeOut(tween(140)),
                            ) {
                                Text(item.waveTrace.orEmpty(), Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Box {
                        IconButton({menu=true},Modifier.size(48.dp)){AnimatedIcon(AppIcons.More,"Действия в очереди: "+item.title)}
                        fun currentQueueIndex() = queueItemKeys(playback.playback.value.queue).indexOf(itemKey)
                        LiquidMenu(menu,{menu=false}) {
                            LiquidMenuHeader(item.title, item.artist, artwork = item.artwork)
                            if (waveActive) trackIndex[item.id]?.let { track ->
                                LiquidMenuAction("Не рекомендовать в волне", { menu = false; library.dislikeForWave(track) },
                                    AppIcons.Remove, closeOnClick = true)
                            }
                            LiquidMenuAction("Выше", {
                                val from = currentQueueIndex()
                                menu = false
                                playback.moveQueueItem(from, from - 1)
                            }, AppIcons.ArrowUp, enabled = index > 0, closeOnClick = true)
                            LiquidMenuAction("Ниже", {
                                val from = currentQueueIndex()
                                menu = false
                                playback.moveQueueItem(from, from + 1)
                            }, AppIcons.ArrowDown, enabled = index < now.queue.lastIndex, closeOnClick = true)
                            LiquidMenuDivider()
                            LiquidMenuAction("Убрать из очереди", {
                                menu = false
                                remove()
                            }, AppIcons.Remove, destructive = true, closeOnClick = true)
                        }
                    }
                }
                }
        }
        LiquidReveal(now.error!=null) {Text(now.error.orEmpty(),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall,
            modifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite}.padding(vertical=6.dp))}
        PlayerTransport(now,playback::shuffle,playback::previous,playback::toggle,playback::next,playback::repeat)
    }
}

@Composable
internal fun PlaybackQueueList(
    now: NowPlaying,
    modifier: Modifier,
    restoreScroll: Boolean,
    latestPlayback: () -> NowPlaying?,
    onClear: () -> Unit,
    trackRow: @Composable LazyItemScope.(index: Int, item: QueueRow, key: String) -> Unit,
) {
    val list = rememberLazyListState()
    val keys = remember(now.queue) { queueItemKeys(now.queue) }
    val scroll = Modifier.restorePlayingRow(list, restoreScroll, 76.dp, restoreOnEntry = true) {
        latestPlayback()?.takeIf { it.queue === now.queue }?.let { latest ->
            latest.activeIndex.takeIf { it in latest.queue.indices }?.let { index ->
                index + if (latest.queue.size > 1) 1 else 0
            }
        }
    }
    LazyColumn(modifier.fillMaxWidth().then(scroll), state = list,
        contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (now.queue.isEmpty()) item { EmptyState("Очередь пуста", "Выберите трек в библиотеке или поиске") }
        if (now.queue.size > 1) item(key = "clear-queue") {
            TextButton(onClear) { Text("Очистить очередь, оставив текущий трек") }
        }
        itemsIndexed(now.queue, key = { index, _ -> keys[index] }) { index, item ->
            trackRow(index, item, keys[index])
        }
    }
}

private val playerArtistSeparator = Regex("(?i)[,;]|\\s+(?:feat(?:uring)?\\.?|ft\\.?)\\s+")
private val unknownPlayerArtists = setOf("", "неизвестный исполнитель", "unknown artist", "<unknown>")

internal fun resolveQueueItemAvailability(
    itemId: String,
    trackRecord: Track?,
    offline: Boolean,
    downloadState: String?,
    stored: TrackAvailabilityRecord?,
    now: Long = System.currentTimeMillis(),
): TrackAvailability? {
    if (trackRecord != null) {
        return resolveEffectiveTrackAvailability(trackRecord, offline, downloadState, stored, now = now).first
    }
    if (downloadState == "complete") return TrackAvailability.AVAILABLE
    val isLocal = stored?.isLocal == true || itemId.startsWith("local:") || itemId.startsWith("document:")
    if (isLocal) {
        return when (stored?.status) {
            TrackAvailability.AVAILABLE -> TrackAvailability.AVAILABLE
            TrackAvailability.UNAVAILABLE -> TrackAvailability.UNAVAILABLE
            TrackAvailability.PENDING -> if (isAvailabilityRecordFresh(stored, now)) TrackAvailability.PENDING else null
            else -> null
        }
    }
    if (offline) return TrackAvailability.OFFLINE_UNAVAILABLE
    if (itemId.substringBefore(':', "") == "hitmos") return TrackAvailability.EXTERNAL_ONLY
    return stored?.takeIf { isAvailabilityRecordFresh(it, now) }?.status
}

internal fun playerSourceLabel(source: String?, id: String, frosted: Boolean): String? {
    val provider = source ?: id.substringBefore(':').takeIf { frosted && ':' in id } ?: return null
    val resolvedId = id.substringAfter(':', "")
    val label = CommonSourceUtils.sourceLabel(provider, resolvedId)
    return if (provider == "youtube") "$label · экспериментально" else label
}

@Composable
internal fun PlayerTransport(now:NowPlaying,onShuffle:()->Unit,onPrevious:()->Unit,onToggle:()->Unit,
    onNext:()->Unit,onRepeat:()->Unit) {
    val hasTrack=now.id.isNotBlank()
    val pause=now.playing || now.buffering && now.playWhenReady
    val palette=MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top=12.dp)) {
        val centerWidth = (maxWidth - 192.dp).coerceIn(64.dp, 100.dp).coerceAtMost(maxWidth)
        val slotSize=minOf(48.dp,((maxWidth-centerWidth)/4).coerceAtLeast(0.dp))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
            PlayerActionIcon("Перемешивание", AppIcons.Shuffle, onShuffle, selected = now.shuffle, enabled = hasTrack, width = slotSize)
            PlayerActionIcon("Предыдущий трек", AppIcons.Previous, onPrevious, enabled = hasTrack, width = slotSize, iconSize = 24.dp)
            Box(Modifier.size(centerWidth, 48.dp).testTag("liquid-full-toggle").clip(RoundedCornerShape(14.dp))
                .background(if(hasTrack)palette.primary else palette.onSurface.copy(alpha=.12f))
                .semantics {
                    contentDescription=toggleLabel(now.playing,now.buffering,now.playWhenReady)
                    if(now.buffering)stateDescription="Буферизация"
                }.clickable(remember { MutableInteractionSource() }, ru.nedotify.app.ui.style.rememberBrandedIndication(), enabled=hasTrack,role=Role.Button,onClick=onToggle),contentAlignment=Alignment.Center) {
                MorphingPlayPauseGlyph(pause,now.buffering,if(hasTrack)palette.onPrimary else palette.onSurfaceVariant,24.dp,32.dp)
            }
            PlayerActionIcon("Следующий трек", AppIcons.Next, onNext, enabled = now.canSkipNext, width = slotSize, iconSize = 24.dp)
            PlayerActionIcon(
                "Режим повтора",
                if (now.repeat == 1) AppIcons.RepeatOne else AppIcons.Repeat,
                onRepeat,
                enabled = hasTrack,
                active = now.repeat != 0,
                iconState = now.repeat,
                width = slotSize,
                stateLabel = when (now.repeat) {
                    1 -> "Один трек"
                    2 -> "Вся очередь"
                    else -> "Повтор выключен"
                },
            )
        }
    }
}

/** Observe Android's animation preference without starting another player or polling it. */
@Composable
internal fun rememberReducedMotion():Boolean {
    val resolver=LocalContext.current.contentResolver
    fun read()=runCatching {Settings.Global.getFloat(resolver,Settings.Global.ANIMATOR_DURATION_SCALE,1f)<=0f}.getOrDefault(false)
    var disabled by remember(resolver) {mutableStateOf(read())}
    DisposableEffect(resolver) {
        val observer=object:ContentObserver(Handler(Looper.getMainLooper())) {override fun onChange(selfChange:Boolean) {disabled=read()}}
        val registered=runCatching {resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),false,observer)}.isSuccess
        if (registered) disabled = read()
        onDispose {if(registered)resolver.unregisterContentObserver(observer)}
    }
    return disabled
}

/** Only the timeline subscribes to position updates, so playback does not rebuild artwork or transport. */
@Composable
private fun PlayerTimeline(
    model: PlaybackConnection,
    now: NowPlaying,
    seekBarStyle: PlayerSeekBarStyle = PlayerSeekBarStyle.CLASSIC,
    active: Boolean = true,
) {
    val position = model.positionMs.collectAsStateWithLifecycle()
    PlayerTimelineContent(
        trackId = now.id,
        position = position,
        durationMs = now.duration,
        onSeek = model::seek,
        playing = active && now.playing && !now.buffering,
        playbackSpeed = now.playbackSpeed,
        seekBarStyle = seekBarStyle,
        active = active,
    )
}

@Composable
internal fun PlayerTimelineContent(
    trackId: String,
    position: State<Long>,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    playing: Boolean = false,
    playbackSpeed: Float = 1f,
    seekBarStyle: PlayerSeekBarStyle = PlayerSeekBarStyle.CLASSIC,
    active: Boolean = true,
) {
    val frost = LocalPlayerFrost.current
    val palette = MaterialTheme.colorScheme
    val frostTrackColor = remember(frost) {
        frost?.let { derivedStateOf { it.inkState.value.copy(alpha = .25f) } }
    }
    val seek = remember(trackId) { PlaybackSeekState() }
    ObservePlaybackSeek(seek) { position.value }
    val renderedPosition = rememberPlaybackDisplayPosition(
        trackId, { position.value },
        playing,
        playbackSpeed, durationMs, seek,
        active = active,
    )
    PlaybackSeekBar(
        durationMs, renderedPosition, seek, onSeek,
        fillColor = palette.primary,
        trackColor = palette.onSurface.copy(alpha = .25f),
        timeColor = palette.onSurfaceVariant,
        fillColorState = frost?.inkState,
        trackColorState = frostTrackColor,
        timeColorState = frost?.mutedState,
        style = seekBarStyle,
        playing = playing,
    )
}
