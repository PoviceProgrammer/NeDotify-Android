package ru.nedotify.app.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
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

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag

@Composable
fun PlayerScreen(playback:PlaybackConnection,library:LibraryViewModel,lyricsModel:LyricsViewModel,settings:SettingsViewModel,
    tab:Int,onTab:(Int)->Unit,onClose:()->Unit={},handleBack:Boolean=true) {
    val now by playback.playback.collectAsStateWithLifecycle()
    val trackIndex by library.trackIndex.collectAsStateWithLifecycle()
    val lyrics by lyricsModel.lyricsState.collectAsStateWithLifecycle()
    val appearance by settings.appearance.collectAsStateWithLifecycle()
    val current=trackIndex[now.id]
    val queueKeys=remember(now.queue){queueItemKeys(now.queue)}
    val tabState=rememberSaveableStateHolder()
    LaunchedEffect(now.id,tab){if(tab==2 && now.id.isNotBlank())lyricsModel.loadLyrics()}
    BackHandler(handleBack && tab!=0){onTab(0)}
    LiquidSwap(tab,Modifier.fillMaxSize(),label="player-section",direction={from,to->if(to>from)1 else -1}) { page ->
        tabState.SaveableStateProvider(page) {
            if(page==0) {
                LiquidPlayerContent(now, current?.favorite, current?.let { track -> { library.favorite(track) } },
                    playback::shuffle,playback::previous,playback::toggle,playback::next,playback::repeat,
                    onQueue={onTab(1)},onLyrics={onTab(2)},onClose=onClose,
                    timeline={PlayerTimeline(playback,now.id,now.duration)},sourceLabel=current?.source?.let {source->
                        when(source){"local"->"На устройстве";"soundcloud"->"SoundCloud";"youtube"->"YouTube Music · экспериментально";else->source}
                    }, onSwipePrevious=playback::previousTrack)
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
                    Text("Очередь",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                    PlayerIconButton({onTab(2)},enabled=now.id.isNotBlank()) {
                        AnimatedIcon(AppIcons.Lyrics,"Открыть текст")
                    }
                    PlayerIconButton(onClose){AnimatedIcon(AppIcons.Close,"Свернуть плеер")}
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    if(now.queue.isEmpty())item {EmptyState("Очередь пуста","Выберите трек в библиотеке или поиске")}
                    if(now.queue.size>1)item(key="clear-queue") {TextButton(playback::clearQueue){Text("Очистить очередь, оставив текущий трек")}}
                    itemsIndexed(now.queue,key={index,_->queueKeys[index]}) {index,item->
                        val active=index==now.activeIndex
                        var menu by remember {mutableStateOf(false)}
                        val highlight by animateColorAsState(MaterialTheme.colorScheme.primary.copy(alpha=if(active).09f else 0f),tween(260,easing=LiquidEase),label="queue-highlight")
                        Row(Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut).fillMaxWidth().heightIn(min=76.dp).semantics {selected=active}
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
                                }
                            }
                            Box {
                                IconButton({menu=true},Modifier.size(48.dp)){AnimatedIcon(AppIcons.More,"Действия в очереди: "+item.title)}
                                LiquidMenu(menu,{menu=false}) {
                                    LiquidMenuHeader(item.title, item.artist, artwork = item.artwork)
                                    LiquidMenuAction("Выше", {menu=false;playback.moveQueueItem(index,index-1)}, AppIcons.ArrowUp, enabled = index>0)
                                    LiquidMenuAction("Ниже", {menu=false;playback.moveQueueItem(index,index+1)}, AppIcons.ArrowDown, enabled = index<now.queue.lastIndex)
                                    LiquidMenuDivider()
                                    LiquidMenuAction("Убрать из очереди", {menu=false;playback.removeQueueItem(index)}, AppIcons.Remove, destructive = true)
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
    }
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
private fun PlayerTimeline(model:PlaybackConnection,trackId:String,durationMs:Long) {
    val position by model.positionMs.collectAsStateWithLifecycle()
    PlayerTimelineContent(trackId,position,durationMs,model::seek,flatTrack = true)
}

/** Thin visible track, broad native Slider hit target, and acknowledgement-safe scrub state. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun PlayerTimelineContent(trackId:String,position:Long,durationMs:Long,onSeek:(Long)->Unit,flatTrack:Boolean=false) {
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
