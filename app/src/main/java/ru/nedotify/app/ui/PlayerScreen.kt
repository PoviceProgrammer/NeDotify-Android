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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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
fun PlayerScreen(playback:PlaybackConnection,library:LibraryViewModel,lyricsModel:LyricsViewModel,settings:SettingsViewModel,onClose:()->Unit={},handleBack:Boolean=true,onLyricsVisibleChange:(Boolean)->Unit={}) {
    val now by playback.playback.collectAsStateWithLifecycle()
    val tracks by library.tracks.collectAsStateWithLifecycle()
    val lyrics by lyricsModel.lyricsState.collectAsStateWithLifecycle()
    val appearance by settings.appearance.collectAsStateWithLifecycle()
    var tab by rememberSaveable {mutableIntStateOf(0)}
    val trackIndex=remember(tracks){tracks.associateBy {it.id}}
    val current=trackIndex[now.id]
    val queueKeys=remember(now.queue){queueItemKeys(now.queue)}
    val tabState=rememberSaveableStateHolder()
    LaunchedEffect(now.id,tab){if(tab==2 && now.id.isNotBlank())lyricsModel.loadLyrics()}
    LaunchedEffect(tab){onLyricsVisibleChange(tab==2)}
    DisposableEffect(Unit){onDispose {onLyricsVisibleChange(false)}}
    BackHandler(handleBack && tab!=0){tab=0}
    LiquidSwap(tab,Modifier.fillMaxSize(),label="player-section",direction={from,to->if(to>from)1 else -1}) { page ->
        tabState.SaveableStateProvider(page) {
            if(page==0) {
                LiquidPlayerContent(now, current?.favorite, current?.let { track -> { library.favorite(track) } },
                    playback::shuffle,playback::previous,playback::toggle,playback::next,playback::repeat,
                    onQueue={tab=1},onLyrics={tab=2},onClose=onClose,
                    timeline={PlayerTimeline(playback,now.id,now.duration,now.playing)},sourceLabel=current?.source?.let {source->
                        when(source){"local"->"На устройстве";"soundcloud"->"SoundCloud";"youtube"->"YouTube Music · экспериментально";else->source}
                    })
            } else Column(Modifier.fillMaxSize().padding(horizontal=18.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min=62.dp),horizontalArrangement=Arrangement.spacedBy(9.dp),verticalAlignment=Alignment.CenterVertically) {
                    PlayerIconButton({tab=0}){Icon(LiquidIcons.Back,"К плееру")}
                    Column(Modifier.weight(1f)) {
                        Text(if(page==1)"Очередь" else "Текст песни",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                        val source=lyrics.source.takeIf { page==2 && lyrics.trackId==now.id && it.isNotBlank() }
                        LiquidReveal(source!=null) {
                            Text("Текст: ${source.orEmpty()}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    PlayerIconButton({tab=if(page==1)2 else 1},enabled=page==2 || now.id.isNotBlank()) {
                        Icon(if(page==1)LiquidIcons.Lyrics else LiquidIcons.Queue,if(page==1)"Открыть текст" else "Открыть очередь")
                    }
                    if(page==2) {
                        var menu by remember {mutableStateOf(false)}
                        Box {
                            PlayerIconButton({menu=true}) {Icon(LiquidIcons.More,"Действия с текстом песни")}
                            LiquidMenu(menu,{menu=false}) {
                                LiquidMenuHeader("Текст песни", now.title, icon = LiquidIcons.Lyrics)
                                LiquidMenuAction("Повторить поиск текста", {menu=false;lyricsModel.retryLyrics()},
                                    Icons.Outlined.Refresh, enabled = now.id.isNotBlank() && !lyrics.loading)
                                LiquidMenuAction("Свернуть плеер", {menu=false;onClose()}, LiquidIcons.Close)
                            }
                        }
                    } else {
                        PlayerIconButton(onClose){Icon(LiquidIcons.Close,"Свернуть плеер")}
                    }
                }
                if(page==2) {
                    val hasFullBleedDarkCover = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    CompositionLocalProvider(LocalLyricsBackdropProvided provides hasFullBleedDarkCover) {
                        LyricsHost(playback,lyricsModel,lyrics,now.id,now.duration,now.playing,now.playbackSpeed,now.artwork,appearance.lyricsAutoScroll,Modifier.weight(1f).fillMaxWidth())
                    }
                } else LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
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
                                    if(active)Icon(LiquidIcons.Wave,"Текущий трек",tint=Blue,modifier=Modifier.size(18.dp))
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
                                IconButton({menu=true},Modifier.size(48.dp)){Icon(LiquidIcons.More,"Действия в очереди: "+item.title)}
                                LiquidMenu(menu,{menu=false}) {
                                    LiquidMenuHeader(item.title, item.artist, artwork = item.artwork)
                                    LiquidMenuAction("Выше", {menu=false;playback.moveQueueItem(index,index-1)}, Icons.Outlined.ArrowUpward, enabled = index>0)
                                    LiquidMenuAction("Ниже", {menu=false;playback.moveQueueItem(index,index+1)}, Icons.Outlined.ArrowDownward, enabled = index<now.queue.lastIndex)
                                    LiquidMenuDivider()
                                    LiquidMenuAction("Убрать из очереди", {menu=false;playback.removeQueueItem(index)}, Icons.Outlined.RemoveCircleOutline, destructive = true)
                                }
                            }
                        }
                    }
                }
                LiquidReveal(now.error!=null) {Text(now.error.orEmpty(),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall,
                    modifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite}.padding(vertical=6.dp))}
                Box(Modifier.padding(bottom=if(page==2)10.dp else 0.dp)) {
                    PlayerTransport(now,playback::shuffle,playback::previous,playback::toggle,playback::next,playback::repeat,panel=page==2)
                }
            }
        }
    }
}

@Composable
internal fun PlayerTransport(now:NowPlaying,onShuffle:()->Unit,onPrevious:()->Unit,onToggle:()->Unit,
    onNext:()->Unit,onRepeat:()->Unit,panel:Boolean=false) {
    val hasTrack=now.id.isNotBlank()
    val pause=now.playing || now.buffering && now.playWhenReady
    val palette=MaterialTheme.colorScheme
    val bar=if(panel)Modifier.glass(22.dp,frosted=true).padding(horizontal=5.dp,vertical=9.dp)
        else Modifier.padding(top=12.dp,bottom=5.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().then(bar)) {
        val centerSize=if(maxWidth>=310.dp)68.dp else 60.dp
        val slotSize=minOf(48.dp,((maxWidth-centerSize)/4).coerceAtLeast(0.dp))
        val tile=Modifier.size(width=slotSize,height=48.dp)
        val controlTile=if(panel)tile else tile.glass(15.dp)
        val controlHeight by androidx.compose.animation.core.animateDpAsState(
            if(pause && !panel)centerSize-9.dp else centerSize,tween(260,easing=LiquidEase),label="transport-height")
        val controlRadius by androidx.compose.animation.core.animateDpAsState(
            if(pause && !panel)20.dp else centerSize/2,tween(260,easing=LiquidEase),label="transport-radius")
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
            IconToggleButton(now.shuffle,{onShuffle()},controlTile,enabled=hasTrack) {
                Icon(LiquidIcons.Shuffle,"Перемешивание",Modifier.size(23.dp),tint=if(now.shuffle)palette.primary else palette.onSurfaceVariant)
            }
            IconButton(onPrevious,controlTile,enabled=hasTrack){Icon(LiquidIcons.Previous,"Предыдущий трек",Modifier.size(25.dp))}
            Box(Modifier.size(centerSize).testTag("liquid-full-toggle").clip(if(panel)CircleShape else RoundedCornerShape(23.dp))
                .semantics {
                    contentDescription=toggleLabel(now.playing,now.buffering,now.playWhenReady)
                    if(now.buffering)stateDescription="Буферизация"
                }.clickable(enabled=hasTrack,role=Role.Button,onClick=onToggle),contentAlignment=Alignment.Center) {
                Box(Modifier.size(centerSize,controlHeight).clip(RoundedCornerShape(controlRadius))
                    .background(if(hasTrack)palette.primary else palette.onSurface.copy(alpha=.12f)),contentAlignment=Alignment.Center) {
                    TransportGlyph(pause,now.buffering,if(hasTrack)palette.onPrimary else palette.onSurfaceVariant,29.dp,48.dp)
                }
            }
            IconButton(onNext,controlTile,enabled=hasTrack){Icon(LiquidIcons.Next,"Следующий трек",Modifier.size(25.dp))}
            IconButton(onRepeat,controlTile.semantics {
                stateDescription=when(now.repeat){1->"Один трек";2->"Вся очередь";else->"Повтор выключен"}
            },enabled=hasTrack) {
                Box(contentAlignment=Alignment.Center) {
                    Icon(LiquidIcons.Repeat,"Режим повтора",Modifier.size(23.dp),tint=if(now.repeat!=0)palette.primary else palette.onSurfaceVariant)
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
    val animated = rememberAnimatedPosition(trackId,position,playing)
    PlayerTimelineContent(trackId,position,durationMs,model::seek,animated)
}

/** Thin visible track, broad native Slider hit target, and acknowledgement-safe scrub state. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun PlayerTimelineContent(trackId:String,position:Long,durationMs:Long,onSeek:(Long)->Unit,animated:State<Float>?=null) {
    val duration=durationMs.coerceAtLeast(0)
    var scrub by rememberSaveable(trackId) {mutableStateOf<Float?>(null)}
    var pending by rememberSaveable(trackId) {mutableStateOf<Long?>(null)}
    var committedAt by rememberSaveable(trackId) {mutableLongStateOf(0)}
    LaunchedEffect(position,pending) {pending=pendingSeekPosition(pending,position,android.os.SystemClock.elapsedRealtime()-committedAt)}
    LaunchedEffect(pending) {if(pending!=null){kotlinx.coroutines.delay(2_000);pending=null}}
    val shown=(scrub?.toLong()?:pending?:animated?.value?.toLong()?:position).coerceIn(0,duration.coerceAtLeast(1))
    val palette=MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Slider(value=shown.toFloat(),onValueChange={scrub=it},onValueChangeFinished={
            scrub?.toLong()?.coerceIn(0,duration)?.let {target->
                if(duration>0){pending=target;committedAt=android.os.SystemClock.elapsedRealtime();onSeek(target)}
            };scrub=null
        },valueRange=0f..duration.toFloat().coerceAtLeast(1f),enabled=duration>0,
            modifier=Modifier.fillMaxWidth().height(48.dp).semantics {contentDescription="Позиция воспроизведения"},
            thumb={Box(Modifier.size(12.dp).clip(CircleShape).background(palette.primary))},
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

@Composable
private fun LyricsHost(model:PlaybackConnection,lyricsModel:LyricsViewModel,lyrics:LyricsState,id:String,duration:Long,playing:Boolean,playbackSpeed:Float,artwork:String,follow:Boolean,modifier:Modifier) {
    val position=model.positionMs.collectAsStateWithLifecycle()
    LyricsContent(lyrics,id,0L,duration,follow,modifier,model::seek,lyricsModel::retryLyrics,positionUpdates=position,playing=playing,playbackSpeed=playbackSpeed,artwork=artwork)
}
