package ru.nedotify.app.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.state.*

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag

@Composable
fun PlayerScreen(playback:PlaybackConnection,library:LibraryViewModel,lyricsModel:LyricsViewModel,settings:SettingsViewModel,
    tab:Int,onTab:(Int)->Unit,onClose:()->Unit={},handleBack:Boolean=true,
    findArtist: suspend (String, String) -> CatalogKey?, onOpenArtist: (CatalogKey) -> Unit) {
    val now by playback.playback.collectAsStateWithLifecycle()
    val trackIndex by library.trackIndex.collectAsStateWithLifecycle()
    val lyrics by lyricsModel.lyricsState.collectAsStateWithLifecycle()
    val appearance by settings.appearance.collectAsStateWithLifecycle()
    val waveActive by playback.waveActive.collectAsStateWithLifecycle()
    var showWaveDetails by rememberSaveable { mutableStateOf(false) }
    val current=trackIndex[now.id]
    val names = remember(now.artist) {
        playerArtistSeparator.split(now.artist)
            .map(RiffTrackIdentity::stripYoutubeTopic)
            .filter { MusicCatalogRepository.normalizeTagKey(it) !in unknownPlayerArtists }
            .distinctBy { MusicCatalogRepository.normalizeTagKey(it) }
    }
    var artistDialog by remember(now.id, now.artist, tab, handleBack) { mutableStateOf(false) }
    var selectedArtist by remember(now.id, now.artist, tab, handleBack) { mutableStateOf<String?>(null) }
    var artistMissing by remember(selectedArtist) { mutableStateOf(false) }
    fun dismissArtistDialog() {
        artistDialog = false
        selectedArtist = null
    }
    if (artistDialog && handleBack && tab == 0) {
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
    val tabState=rememberSaveableStateHolder()
    LaunchedEffect(now.id,tab){if(tab==2 && now.id.isNotBlank())lyricsModel.loadLyrics()}
    val motion = rememberLiquidBackTransition(tab, 0, handleBack, "player-section", onBack = { onTab(0) })
    motion.LiquidSwap(tab, Modifier.fillMaxSize(), direction = { from, to -> to.compareTo(from) }) { page ->
        tabState.SaveableStateProvider(page) {
            if(page==0) {
                LiquidPlayerContent(now, current?.favorite, current?.let { track -> { library.favorite(track) } },
                    playback::shuffle,playback::previous,playback::toggle,playback::next,playback::repeat,
                    onQueue={onTab(1)},onLyrics={onTab(2)},onClose=onClose,
                    timeline={PlayerTimeline(playback,now.id,now.duration,now.playing && !now.buffering)},
                    sourceLabel=playerSourceLabel(current?.source, now.id, LocalPlayerFrost.current != null),
                    onSwipePrevious=playback::previousTrack,
                    onArtistClick = if (handleBack && now.id.isNotBlank() && names.isNotEmpty()) {
                        {
                            selectedArtist = names.singleOrNull()
                            artistDialog = true
                        }
                    } else null)
            } else if(page==2) {
                val position=playback.positionMs.collectAsStateWithLifecycle()
                val atmosphere=rememberCoverAtmosphere(now.artwork,appearance.offline)
                LyricsPanel(now,lyrics.takeIf {it.trackId==now.id} ?: LyricsState(trackId=now.id,loading=now.id.isNotBlank()),position,appearance.lyricsAutoScroll,atmosphere?.accent,
                    onBack={onTab(0)},onQueue={onTab(1)},onClose=onClose,onRetry=lyricsModel::retryLyrics,
                    onSeek=playback::seek,onPrevious=playback::previous,onToggle=playback::toggle,onNext=playback::next,
                    onShuffle=playback::shuffle,onRepeat=playback::repeat)
            } else Column(Modifier.fillMaxSize().padding(horizontal=18.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min=62.dp),horizontalArrangement=Arrangement.spacedBy(9.dp),verticalAlignment=Alignment.CenterVertically) {
                    PlayerIconButton({onTab(0)}){AnimatedIcon(AppIcons.Back,"К плееру")}
                    Text(if (waveActive) "Моя волна" else "Очередь",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                    PlayerIconButton({onTab(2)},enabled=now.id.isNotBlank()) {
                        AnimatedIcon(AppIcons.Lyrics,"Открыть текст")
                    }
                    PlayerIconButton(onClose){AnimatedIcon(AppIcons.Close,"Свернуть плеер")}
                }
                if (waveActive || now.queue.any { it.waveTrace != null }) Row(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Почему выбран трек", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(showWaveDetails, { showWaveDetails = it }, Modifier.semantics { contentDescription = "Отладка волны" })
                }
                PlaybackQueueList(now, Modifier.weight(1f), handleBack && tab == page,
                    playback::snapshotForScroll, playback::clearQueue) { index, item, itemKey ->
                        val active=index==now.activeIndex
                        var menu by remember {mutableStateOf(false)}
                        val reduced = LocalReduceMotion.current
                        val highlight by animateColorAsState(MaterialTheme.colorScheme.primary.copy(alpha=if(active).09f else 0f),
                            if (reduced) snap() else tween(260, easing = LiquidEase), label = "queue-highlight")
                        Row(liquidItemMotion().fillMaxWidth().heightIn(min=76.dp).semantics {selected=active}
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
                                    (item.durationMs.takeIf {it>0}?:trackIndex[item.id]?.durationMs)?.takeIf {it>0}?.let {
                                        Text(clock(it),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (showWaveDetails) item.waveTrace?.let { trace ->
                                        Text(trace, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelMedium,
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
                                        playback.removeQueueItem(currentQueueIndex())
                                    }, AppIcons.Remove, destructive = true, closeOnClick = true)
                                }
                            }
                        }
                }
                LiquidReveal(now.error!=null) {Text(now.error.orEmpty(),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall,
                    modifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite}.padding(vertical=6.dp))}
                PlayerTransport(now,playback::shuffle,playback::previous,playback::toggle,playback::next,playback::repeat)
            }
        }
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
    val scroll = Modifier.restorePlayingRow(list, restoreScroll, 76.dp) {
        latestPlayback()?.takeIf { it.queue === now.queue }?.let { latest ->
            if (latest.activeIndex in latest.queue.indices) {
                latest.activeIndex + if (latest.queue.size > 1) 1 else 0
            } else -1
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

private fun playerSourceLabel(source: String?, id: String, frosted: Boolean): String? {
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
        val tile=Modifier.size(width=slotSize,height=48.dp)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
            IconToggleButton(now.shuffle,{onShuffle()},tile,enabled=hasTrack) {
                AnimatedIcon(AppIcons.Shuffle,"Перемешивание",Modifier.size(23.dp),tint=if(now.shuffle)palette.primary else palette.onSurfaceVariant)
            }
            IconButton(onPrevious,tile,enabled=hasTrack){AnimatedIcon(AppIcons.Previous,"Предыдущий трек",Modifier.size(24.dp),tint=palette.onSurface)}
            Box(Modifier.size(centerWidth, 48.dp).testTag("liquid-full-toggle").clip(RoundedCornerShape(14.dp))
                .background(if(hasTrack)palette.primary else palette.onSurface.copy(alpha=.12f))
                .semantics {
                    contentDescription=toggleLabel(now.playing,now.buffering,now.playWhenReady)
                    if(now.buffering)stateDescription="Буферизация"
                }.clickable(enabled=hasTrack,role=Role.Button,onClick=onToggle),contentAlignment=Alignment.Center) {
                TransportGlyph(pause,now.buffering,if(hasTrack)palette.onPrimary else palette.onSurfaceVariant,24.dp,32.dp)
            }
            IconButton(onNext,tile,enabled=now.canSkipNext){AnimatedIcon(AppIcons.Next,"Следующий трек",Modifier.size(24.dp))}
            IconButton(onRepeat,tile.semantics {
                stateDescription=when(now.repeat){1->"Один трек";2->"Вся очередь";else->"Повтор выключен"}
            },enabled=hasTrack) {
                Box(contentAlignment=Alignment.Center) {
                    AnimatedIcon(AppIcons.Repeat,"Режим повтора",Modifier.size(23.dp),tint=if(now.repeat!=0)palette.primary else palette.onSurfaceVariant)
                    if(now.repeat==1)Text("1",fontSize=9.sp,fontWeight=FontWeight.Bold,color=palette.primary)
                }
            }
        }
    }
}

/** Observe Android's animation preference without starting another player or polling it. */
@Composable
internal fun rememberReducedMotion():Boolean {
    val resolver=LocalContext.current.contentResolver
    fun read()=runCatching {Settings.Global.getFloat(resolver,Settings.Global.ANIMATOR_DURATION_SCALE,1f)==0f}.getOrDefault(false)
    var disabled by remember(resolver) {mutableStateOf(read())}
    DisposableEffect(resolver) {
        val observer=object:ContentObserver(Handler(Looper.getMainLooper())) {override fun onChange(selfChange:Boolean) {disabled=read()}}
        val registered=runCatching {resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),false,observer)}.isSuccess
        onDispose {if(registered)resolver.unregisterContentObserver(observer)}
    }
    return disabled
}

/** Only the timeline subscribes to the position poll, so a tick never rebuilds artwork/queue. */
@Composable
private fun PlayerTimeline(model:PlaybackConnection,trackId:String,durationMs:Long,playing:Boolean) {
    val position by model.positionMs.collectAsStateWithLifecycle()
    PlayerTimelineContent(trackId,position,durationMs,model::seek,flatTrack = true,playing = playing)
}

/** Thin visible track, broad native Slider hit target, and acknowledgement-safe scrub state. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun PlayerTimelineContent(
    trackId: String,
    position: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    flatTrack: Boolean = false,
    playing: Boolean = false,
) {
    val duration=durationMs.coerceAtLeast(0)
    var scrub by rememberSaveable(trackId) {mutableStateOf<Float?>(null)}
    var pending by rememberSaveable(trackId) {mutableStateOf<Long?>(null)}
    var committedAt by rememberSaveable(trackId) {mutableLongStateOf(0)}
    LaunchedEffect(position,pending) {pending=pendingSeekPosition(pending,position,android.os.SystemClock.elapsedRealtime()-committedAt)}
    LaunchedEffect(pending) {if(pending!=null){kotlinx.coroutines.delay(2_000);pending=null}}
    val shown=(scrub?.toLong()?:pending?:position).coerceIn(0,duration)
    val palette=MaterialTheme.colorScheme
    val range = 0f..duration.toFloat().coerceAtLeast(1f)
    val seek = {
        scrub?.toLong()?.coerceIn(0,duration)?.let { target ->
            if (duration > 0) {
                pending = target
                committedAt = android.os.SystemClock.elapsedRealtime()
                onSeek(target)
            }
        }
        scrub = null
    }
    val sliderModifier = Modifier.fillMaxWidth().height(48.dp)
        .semantics { contentDescription = "Позиция воспроизведения" }
    val frost = LocalPlayerFrost.current
    if (flatTrack && frost != null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val timeStyle = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
            Text(clock(shown), style = timeStyle, color = frost.ink, maxLines = 1)
            key(trackId) {
                val smooth = playing && scrub == null && pending == null &&
                    !LocalReduceMotion.current && !frost.lightweight
                val animated = rememberAnimatedPosition(trackId, shown, smooth)
                FullPlayerSlider(shown.toFloat(), { scrub = it }, range,
                    Modifier.weight(1f).height(48.dp).semantics { contentDescription = "Позиция воспроизведения" },
                    enabled = duration > 0, onValueChangeFinished = seek,
                    visualValue = { if (smooth) animated.value else shown.toFloat() })
            }
            Text(if (duration > 0) clock(duration) else "—:—", style = timeStyle, color = frost.ink, maxLines = 1)
        }
        return
    }
    // Keep the seek touch target tall while placing the time labels next to the visible track.
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (flatTrack) (-12).dp else 0.dp)) {
        if (flatTrack) {
            FullPlayerSlider(shown.toFloat(), { scrub = it }, range, sliderModifier,
                enabled = duration > 0, onValueChangeFinished = seek)
        } else Slider(value=shown.toFloat(),onValueChange={scrub=it},onValueChangeFinished=seek,
            valueRange=range,enabled=duration>0,modifier=sliderModifier,
            thumb={Box(Modifier.size(11.dp).background(Color.White, CircleShape).border(1.dp, palette.primary, CircleShape))},
            track={
                val fraction=if(duration>0)(shown.toDouble()/duration).toFloat().coerceIn(0f,1f) else 0f
                Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                    val radius=androidx.compose.ui.geometry.CornerRadius(2.dp.toPx(),2.dp.toPx())
                    drawRoundRect(palette.onSurface.copy(alpha=.24f),cornerRadius=radius)
                    drawRoundRect(palette.primary,size=androidx.compose.ui.geometry.Size(size.width*fraction,size.height),cornerRadius=radius)
                }
            })
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text(clock(shown),style=MaterialTheme.typography.labelMedium,color=palette.onSurfaceVariant)
            Text(if(duration>0)clock(duration) else "—:—",style=MaterialTheme.typography.labelMedium,color=palette.onSurfaceVariant)
        }
    }
}
