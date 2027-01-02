package ru.nedotify.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.nedotify.app.data.CatalogKey
import ru.nedotify.app.data.DailyMix
import ru.nedotify.app.data.HomeCollection
import ru.nedotify.app.data.HomeDiscoveryItem
import ru.nedotify.app.data.HomeReleaseItem
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.TrackAvailability
import ru.nedotify.app.data.availabilityDisplayLabel
import ru.nedotify.app.data.WaveMode
import ru.nedotify.app.data.WaveMood
import ru.nedotify.app.data.WaveSettings
import ru.nedotify.app.data.WaveStatus
import ru.nedotify.app.ui.style.controls.*
import ru.nedotify.app.ui.style.BrandedSurfaceLevel
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.brandedContourColor
import ru.nedotify.app.ui.style.brandedSurface
import ru.nedotify.app.ui.style.rememberBrandedIndication
import ru.nedotify.app.ui.tokens.DesignTokens

/** Pure screen inputs. Artwork always belongs to the represented track/playlist. */
data class LiquidPlaylistCard(
    val id:String,val title:String,val trackCount:Int,val coverUrl:String="",
    val unavailableCount: Int = 0, val offlineCount: Int = 0,
) {
    fun playableCount(offline: Boolean): Int =
        if (offline) offlineCount.coerceIn(0, trackCount)
        else (trackCount - unavailableCount).coerceAtLeast(0)

    fun canPlay(offline: Boolean): Boolean = trackCount > 0 && playableCount(offline) > 0

    fun availabilitySubtitle(offline: Boolean): String = when {
        offline && trackCount > 0 -> "Офлайн: $offlineCount из $trackCount"
        unavailableCount > 0 -> "${trackCountLabel(trackCount)} · $unavailableCount недоступно"
        else -> trackCountLabel(trackCount)
    }
}
data class LiquidHomeState(
    val hero:Track?,val continueTracks:List<Track>,val quickPlaylists:List<LiquidPlaylistCard>,
    val favorites:List<Track>,val offlineCount:Int=0,val localCount:Int=0,
    val recommendations:List<Track> = emptyList(),val recommendationLoading:Boolean=false,val recommendationError:String?=null,
    val dailyMixes:List<DailyMix> = emptyList(),val recommendationDescription:String="",
    val currentTrack: NowPlaying? = null, val emptyLibrary: Boolean = false, val artworkBackground: Boolean = false,
    val recommendationTitle: String = "Для тебя",
    val waveStarting: Boolean = false,
    val waveActive: Boolean = false,
    val waveSettings: WaveSettings = WaveSettings(),
    val waveStatus: WaveStatus = WaveStatus.IDLE,
    val waveStatusMessage: String? = null,
    val waveAheadCount: Int = 0,
    val forYouCollections: List<HomeCollection> = emptyList(),
    val discoveries: List<HomeDiscoveryItem> = emptyList(),
    val newReleases: List<HomeReleaseItem> = emptyList(),
    val isColdStart: Boolean = false,
    val hasPersonalizationData: Boolean = false,
    val backgroundRefreshing: Boolean = false,
    val offline: Boolean = false,
    val totalPlaylistCount: Int = quickPlaylists.size,
)
data class LiquidHomeActions(
    val play:(Track,List<Track>)->Unit,val openPlaylist:(String)->Unit,val openLibrary:(String)->Unit,
    val onImport:()->Unit,val onSearch:()->Unit,val startFlow:()->Unit,val refreshRecommendations:(()->Unit)?=null,
    val openMix:((DailyMix)->Unit)?=null,
    val openCurrent: () -> Unit = {},
    val resumeCurrent: () -> Unit = {},
    val startWave: (() -> Unit)? = null,
    val toggleWave: (() -> Unit)? = null,
    val setWaveMode: ((WaveMode) -> Unit)? = null,
    val setWaveMood: ((WaveMood) -> Unit)? = null,
    val setWaveSettings: ((WaveSettings) -> Unit)? = null,
    val resetWaveSettings: (() -> Unit)? = null,
    val retryWave: (() -> Unit)? = null,
    val openArtist: ((CatalogKey) -> Unit)? = null,
    val openAlbum: ((CatalogKey) -> Unit)? = null,
    val openWaveTuning: (() -> Unit)? = null,
    val openWaveBlocked: (() -> Unit)? = null,
    val playPlaylist: ((String) -> Unit)? = null,
    val renamePlaylist: ((String, String) -> Unit)? = null,
    val deletePlaylist: ((String) -> Unit)? = null,
    val playCollection: ((List<Track>) -> Unit)? = null,
)
data class LiquidLibraryState(
    val playlists:List<LiquidPlaylistCard>,val sortLabel:String="Недавно созданные",val grid:Boolean=true
)
data class LiquidLibraryActions(
    val openPlaylist:(String)->Unit,val create:()->Unit,
    val sort:()->Unit,val toggleLayout:()->Unit,val playlistMore:(String)->Unit
)
data class LiquidPlaylistState(
    val name:String,val tracks:List<Track>,val coverUrl:String="",val currentTrackId:String="",
    val smart:Boolean=false,val loading:Boolean=false,val shuffled:Boolean=false,
    val artworkTracks: List<Track> = tracks, val currentArtwork: String = "",
    val artworkBackground: Boolean = true, val sortLabel: String = "По порядку",
    val availabilitySummary: String? = null,
    val playEnabled: Boolean = tracks.isNotEmpty(),
)
data class LiquidPlaylistActions(
    val back:()->Unit,val more:()->Unit,val play:()->Unit,val shuffle:()->Unit,
    val download:(()->Unit)?=null,val sort:()->Unit,val playTrack:(Track)->Unit,val trackMore:((Track)->Unit)?=null,
    val edit: (() -> Unit)? = null, val addTracks: (() -> Unit)? = null
)

@Composable
internal fun LiquidSectionHeading(title:String,action:String?=null,onAction:()->Unit={}) {
    FlowHeading(title,action,onAction)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowHeading(title:String,action:String?,onAction:()->Unit) {
    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalArrangement=Arrangement.spacedBy(0.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 8.dp, bottom = 8.dp, end = 8.dp))
        if(action!=null)BrandedTextButton(onAction,Modifier.heightIn(min=48.dp)) {
            Text(action,fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            AnimatedIcon(AppIcons.Chevron,null,Modifier.size(15.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private val HomeTrackCoverSize = DpSize(152.dp, 152.dp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiquidHomeContent(state:LiquidHomeState,actions:LiquidHomeActions,modifier:Modifier=Modifier,
    cover:@Composable (String,Modifier)->Unit={url,mod->Cover(url,mod)}) {
    val gutter = DesignTokens.Spacing.lg.dp
    val featuredId = state.currentTrack?.id ?: state.hero?.id
    val recent = remember(state.continueTracks, featuredId) { state.continueTracks.filterNot { it.id == featuredId } }
    val wavePrimaryAction = actions.toggleWave ?: actions.startWave
    val waveBlockedByError = state.waveStatus == WaveStatus.TEMPORARY_ERROR || state.waveStatus == WaveStatus.EXHAUSTED
    val isWavePreparing = state.waveStarting || state.waveStatus == WaveStatus.PREPARING
    val now = state.currentTrack
    val waveIsPlayingOrBuffering = state.waveActive && !waveBlockedByError &&
        now != null && (now.playing || (now.buffering && now.playWhenReady))
    var waveSettingsSheetOpen by rememberSaveable { mutableStateOf(false) }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(start = gutter, end = gutter, bottom = 24.dp + chromeBottomPadding())) {
        wavePrimaryAction?.let { primaryAction ->
            item(key = "my-wave") {
                val palette = MaterialTheme.colorScheme
                val shape = RoundedCornerShape(DesignTokens.Radius.small.dp)
                val primaryEnabled = !isWavePreparing
                val caption = when {
                    isWavePreparing -> "Запускаем…"
                    state.waveStatus == WaveStatus.TEMPORARY_ERROR -> "Ошибка подбора"
                    state.waveStatus == WaveStatus.EXHAUSTED -> "Нет доступных треков"
                    state.waveStatus == WaveStatus.REPLENISHING -> "Формируем рекомендации…"
                    waveIsPlayingOrBuffering && now != null && now.title.isNotBlank() ->
                        "${waveModeCaption(state.waveSettings)} · ${now.title}"
                    state.waveActive && state.waveStatus == WaveStatus.PAUSED ->
                        "На паузе · ${waveModeCaption(state.waveSettings)}"
                    else -> waveModeCaption(state.waveSettings)
                }
                val actionLabel = when {
                    isWavePreparing -> "Запускаем «Мою волну»"
                    waveIsPlayingOrBuffering -> "Пауза «Моя волна»"
                    else -> "Включить «Мою волну»"
                }
                Column(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp)
                                .clip(shape)
                                .background(palette.primary)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = rememberBrandedIndication(),
                                    enabled = primaryEnabled,
                                    role = Role.Button,
                                    onClickLabel = actionLabel,
                                    onClick = primaryAction,
                                )
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (isWavePreparing) {
                                BrandedSpinner(size = 20.dp, color = palette.onPrimary, strokeWidth = 2.dp)
                            } else {
                                AnimatedIcon(
                                    when {
                                        waveIsPlayingOrBuffering -> AppIcons.Pause
                                        state.waveActive -> AppIcons.Play
                                        else -> AppIcons.Wave
                                    },
                                    null,
                                    Modifier.size(20.dp),
                                    tint = palette.onPrimary,
                                )
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(
                                    "Моя волна",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.onPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    caption,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.onPrimary.copy(alpha = 0.86f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        BrandedIconButton(
                            onClick = { waveSettingsSheetOpen = true },
                            modifier = Modifier
                                .size(48.dp)
                                .heightIn(min = 48.dp)
                                .clip(shape)
                                .background(palette.surfaceContainerHigh.copy(alpha = 0.72f))
                                .border(1.dp, brandedContourColor(), shape)
                                .testTag("my-wave-settings-button"),
                            contentDescription = "Настройки волны",
                        ) {
                            AnimatedIcon(LiquidIcons.LyricsSettings, null, Modifier.size(20.dp), tint = palette.onSurface)
                        }
                    }
                    if (waveBlockedByError) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .brandedSurface(
                                    BrandedSurfaceLevel.Matte,
                                    12.dp,
                                    contour = true,
                                    backgroundColor = palette.surfaceContainerLow,
                                )
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .testTag("my-wave-recovery-row"),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = state.waveStatusMessage?.takeIf { it.isNotBlank() }
                                    ?: if (state.waveStatus == WaveStatus.EXHAUSTED) {
                                        "Нет доступных рекомендаций под текущие настройки"
                                    } else {
                                        "Временная ошибка подбора треков"
                                    },
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val canReset = !state.waveSettings.isDefault &&
                                (actions.resetWaveSettings != null || actions.setWaveSettings != null)
                            val retryAction = actions.retryWave ?: actions.startWave
                            if (canReset || retryAction != null) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                                ) {
                                    if (canReset) {
                                        BrandedTextButton(
                                            onClick = {
                                                actions.resetWaveSettings?.invoke()
                                                    ?: actions.setWaveSettings?.invoke(WaveSettings())
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("my-wave-reset-button"),
                                        ) {
                                            Text("Сбросить")
                                        }
                                    }
                                    if (retryAction != null) {
                                        BrandedTextButton(
                                            onClick = retryAction,
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("my-wave-retry-button"),
                                        ) {
                                            Text("Повторить")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (featuredId != null) item(key = "hero") {
            LiquidSectionHeading("Продолжить слушать")
            LiquidHomeHero(state, actions, cover)
        } else if (state.emptyLibrary) item(key = "empty") {
            Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Ваша музыка", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                BrandedButton(actions.onSearch, Modifier.heightIn(min = 48.dp)) { Text("Найти музыку") }
                BrandedTextButton(actions.onImport, Modifier.heightIn(min = 48.dp)) { Text("Импортировать файлы") }
            }
        }
        item(key="quick-title") {Spacer(Modifier.height(16.dp));LiquidSectionHeading("Быстрый доступ")}
        item(key="quick-grid") {
            val quick=state.quickPlaylists.take(3)
            val titles=quick.map {it.title}.toMutableList()
            val covers=quick.map {it.coverUrl}.toMutableList()
            val clicks=quick.map {{actions.openPlaylist(it.id)}}.toMutableList()
            if(titles.size<3){titles+="Скачанные";covers+="";clicks+={actions.openLibrary("downloads")}}
            if(titles.size<3){titles+="На устройстве";covers+="";clicks+={actions.openLibrary("local")}}
            if(titles.size<3 && !state.emptyLibrary){titles+="Найти музыку";covers+="";clicks+=actions.onSearch}
            titles+="Любимые";covers+=state.favorites.firstOrNull()?.coverUrl.orEmpty();clicks+={actions.openLibrary("favorites")}
            val columns=if(LocalDensity.current.fontScale>=1.3f)1 else 2
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                titles.indices.chunked(columns).forEach {indices->
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        indices.forEach {i->LiquidQuickAccess(titles[i],covers[i],Modifier.weight(1f),clicks[i],cover)}
                        if(indices.size<columns)Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        if(recent.isNotEmpty()) {
            item(key="continue-title") {LiquidListItem {Spacer(Modifier.height(16.dp));LiquidSectionHeading("Недавние треки")}}
            item(key="continue-cards") {
                LazyRow(liquidItemMotion(),horizontalArrangement=Arrangement.spacedBy(13.dp)) {
                    items(recent.take(12), key = { it.id }) { track ->
                        LiquidListItem {
                            LiquidTrackCoverCard(track, { actions.play(track, state.continueTracks) }, HomeTrackCoverSize, cover)
                        }
                    }
                }
            }
        }
        homeDiscovery(state, actions, cover)
    }
    if (waveSettingsSheetOpen) {
        WaveSettingsBottomSheet(
            waveSettings = state.waveSettings,
            hasPersonalizationData = state.hasPersonalizationData,
            isColdStart = state.isColdStart,
            offline = state.offline,
            onDismiss = { waveSettingsSheetOpen = false },
            onSelectMode = { mode ->
                actions.setWaveSettings?.invoke(state.waveSettings.copy(mode = mode))
                    ?: actions.setWaveMode?.invoke(mode)
            },
            onSelectMood = { mood ->
                val atomic = actions.setWaveSettings
                if (atomic != null) {
                    atomic(WaveSettings(WaveMode.MOOD, mood))
                } else {
                    actions.setWaveMood?.invoke(mood)
                    if (state.waveSettings.mode != WaveMode.MOOD) {
                        actions.setWaveMode?.invoke(WaveMode.MOOD)
                    }
                }
            },
            onResetWaveSettings = actions.resetWaveSettings ?: actions.setWaveSettings?.let { set ->
                { set(WaveSettings()) }
            },
            onOpenYourSound = actions.openWaveTuning?.let { open ->
                {
                    waveSettingsSheetOpen = false
                    open()
                }
            },
            onOpenBlocked = actions.openWaveBlocked?.let { open ->
                {
                    waveSettingsSheetOpen = false
                    open()
                }
            },
        )
    }
}

@Composable
internal fun WaveStartButton(onStart: () -> Unit, starting: Boolean) {
    BrandedButton(onStart, Modifier.fillMaxWidth().padding(bottom = 10.dp).heightIn(min = 48.dp), enabled = !starting) {
        if (starting) BrandedSpinner(size = 20.dp, color = LocalContentColor.current, strokeWidth = 2.dp)
        else AnimatedIcon(AppIcons.Wave, null, Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        val style = if (!starting && LocalUiStyle.current == UiStyle.Branded) {
            MaterialTheme.typography.headlineSmall.copy(fontSize = 17.sp, lineHeight = 22.sp)
        } else LocalTextStyle.current
        Text(if (starting) "Запускаем «Мою волну»…" else "Моя волна", style = style)
    }
}

internal fun LazyListScope.homeDiscovery(
    state: LiquidHomeState, actions: LiquidHomeActions, cover: @Composable (String, Modifier) -> Unit,
    showFavoriteFallback: Boolean = true,
    mixCoverSize: Dp = 142.dp,
    trackCoverSize: DpSize = HomeTrackCoverSize,
) {
        val hasRecommendations=state.recommendations.isNotEmpty() || state.dailyMixes.isNotEmpty()
        if(hasRecommendations || state.recommendationLoading || state.recommendationError!=null || state.recommendationDescription.isNotBlank()) {
            item(key="discovery-title") {LiquidListItem {
                Spacer(Modifier.height(15.dp))
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(state.recommendationTitle, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.weight(1f).padding(vertical = 8.dp))
                    actions.refreshRecommendations?.let {refresh->
                        BrandedIconButton(refresh,enabled=!state.recommendationLoading,modifier=Modifier.size(48.dp),contentDescription="Обновить «${state.recommendationTitle}»") {
                            AnimatedIcon(AppIcons.Refresh,null)
                        }
                    }
                }
                if(state.recommendationDescription.isNotBlank()) {
                    Text(state.recommendationDescription,fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(bottom=8.dp))
                }
            }}
            if(hasRecommendations) item(key="discovery-mixes") {
                LazyRow(liquidItemMotion(),horizontalArrangement=Arrangement.spacedBy(13.dp)) {
                    if(state.recommendations.isNotEmpty()) {
                        item(key="for-you-wave") {
                            val waveCovers=state.recommendations.map {it.coverUrl}.filter {it.isNotBlank()}.distinct().take(4)
                            LiquidMixCard(state.recommendationTitle,state.recommendationDescription,waveCovers,{
                                actions.playCollection?.invoke(state.recommendations)
                                    ?: state.recommendations.firstOrNull()?.let {actions.play(it,state.recommendations)}
                            }, cover, mixCoverSize, liquidItemMotion())
                        }
                    }
                    items(state.dailyMixes,key={it.id}) {mix->
                        LiquidMixCard(mix.title,mix.subtitle,mix.coverUrls,{
                            val open=actions.openMix
                            if(open!=null)open(mix)
                            else actions.playCollection?.invoke(mix.tracks)
                                ?: mix.tracks.firstOrNull()?.let {actions.play(it,mix.tracks)}
                        }, cover, mixCoverSize, liquidItemMotion())
                    }
                }
            }
            if(state.recommendations.isNotEmpty()) {
                item(key="discovery-tracks-title") {LiquidListItem {Spacer(Modifier.height(14.dp));LiquidSectionHeading(if (state.recommendationTitle == "Для тебя") "Новое для тебя" else "Треки")}}
                item(key="discovery-tracks") {
                    LazyRow(liquidItemMotion(),horizontalArrangement=Arrangement.spacedBy(13.dp)) {
                        items(state.recommendations,key={"rec:${it.id}"}) {track->
                            LiquidListItem {
                                LiquidTrackCoverCard(track, { actions.play(track, state.recommendations) }, trackCoverSize, cover)
                            }
                        }
                    }
                }
            }
        } else if (showFavoriteFallback) {
            val personal=state.favorites.take(2)
            if(personal.isNotEmpty()) {
                item(key="discovery-title") {LiquidListItem {Spacer(Modifier.height(15.dp));LiquidSectionHeading("Любимая музыка")}}
                item(key="discovery-cards") {
                    Row(liquidItemMotion().fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        personal.forEach { track ->
                            LiquidDiscoveryCard(track.title, track.coverUrl, Modifier.weight(1f).heightIn(min = 128.dp),
                                { actions.play(track, personal) }, cover)
                        }
                    }
                }
            }
        }
        if(state.recommendationLoading)item(key="recommendation-loading") {LiquidListItem {Spacer(Modifier.height(16.dp));BrandedLinearProgress(null,Modifier.fillMaxWidth())}}
        state.recommendationError?.let {error->item(key="recommendation-error") { LiquidListItem {
            Text(error,fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=12.dp))
        }}}
        if(!state.emptyLibrary)item(key="flow") {Spacer(Modifier.height(20.dp));
            BrandedOutlinedButton(actions.startFlow,Modifier.fillMaxWidth().heightIn(min=48.dp)) {AnimatedIcon(AppIcons.Shuffle,null,Modifier.size(19.dp));Spacer(Modifier.width(8.dp));Text("Мой микс")}}
}

@Composable
private fun LiquidHomeHero(state: LiquidHomeState, actions: LiquidHomeActions, cover: @Composable (String, Modifier) -> Unit) {
    val current = state.currentTrack
    val recent = state.hero
    val title = (current?.title ?: recent?.title).orEmpty().ifBlank { "Без названия" }
    val artist = (current?.artist ?: recent?.artist).orEmpty()
    val artwork = (current?.artwork ?: recent?.coverUrl).orEmpty()
    val opensPlayer = current?.let { it.playing || it.buffering && it.playWhenReady } == true
    val label = when {
        opensPlayer -> "Открыть плеер"
        current != null -> "Продолжить воспроизведение"
        else -> "Слушать $title"
    }
    val play: () -> Unit = {
        when {
            opensPlayer -> actions.openCurrent()
            current != null -> actions.resumeCurrent()
            recent != null -> {
                val queue = state.continueTracks.ifEmpty { listOf(recent) }
                actions.playCollection?.invoke(queue) ?: actions.play(recent, queue)
            }
            else -> Unit
        }
    }
    val palette = MaterialTheme.colorScheme
    val showAtmosphere = state.artworkBackground && !LocalPowerSave.current
    val atmosphere = rememberCoverAtmosphere(if (showAtmosphere) artwork else "")
    val surface = atmosphere?.accent?.copy(alpha = .12f)?.compositeOver(palette.surface) ?: palette.surface
    Row(
        Modifier.fillMaxWidth().heightIn(min = 104.dp)
            .clip(RoundedCornerShape(DesignTokens.Radius.medium.dp)).background(surface)
            .clickable(role = Role.Button, onClickLabel = label, onClick = play).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        cover(artwork, Modifier.size(80.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = contrastInk(surface, palette.onSurface),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (artist.isNotBlank()) Text(artist, style = MaterialTheme.typography.bodySmall,
                color = contrastInk(surface, palette.onSurfaceVariant), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(20.dp)).background(palette.primary), contentAlignment = Alignment.Center) {
            AnimatedIcon(if (opensPlayer) AppIcons.Wave else AppIcons.Play, null, Modifier.size(20.dp), tint = palette.onPrimary)
        }
    }
}

@Composable
private fun LiquidQuickAccess(title:String,url:String,modifier:Modifier,onClick:()->Unit,cover:@Composable (String,Modifier)->Unit) {
    Row(modifier.heightIn(min=57.dp).clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha=.72f))
        .clickable(role=Role.Button,onClick=onClick),verticalAlignment=Alignment.CenterVertically) {
        if(url.isNotBlank())cover(url,Modifier.size(55.dp))
        else Box(Modifier.size(55.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh),contentAlignment=Alignment.Center) {AnimatedIcon(if(title=="Любимые")AppIcons.Favorite else AppIcons.Library,null,tint=MaterialTheme.colorScheme.primary)}
        Text(title,fontSize=13.sp,lineHeight=16.sp,fontWeight=FontWeight.SemiBold,maxLines=3,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f).padding(start=10.dp,end=5.dp,top=8.dp,bottom=8.dp))
    }
}

@Composable
internal fun LiquidTrackCoverCard(
    track: Track, onPlay: () -> Unit, artworkSize: DpSize = DpSize(129.dp, 121.dp),
    cover: @Composable (String, Modifier) -> Unit,
) {
    Column(Modifier.width(artworkSize.width).clickable(role=Role.Button,onClickLabel="Слушать ${track.title}",onClick=onPlay)) {
        Box(Modifier.clip(RoundedCornerShape(11.dp))) {
            cover(track.coverUrl, Modifier.size(artworkSize.width, artworkSize.height))
        }
        Text(track.title, style = sonethCardTitle(13.sp, 17.sp), maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 9.dp))
        Text(track.artist,fontSize=12.sp,lineHeight=16.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=4.dp))
    }
}

@Composable
fun LiquidDiscoveryCard(title:String,url:String,modifier:Modifier=Modifier,onClick:()->Unit,cover:@Composable (String,Modifier)->Unit={u,m->Cover(u,m)}) {
    Box(modifier.heightIn(min=108.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(role=Role.Button,onClick=onClick)) {
        cover(url,Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent,Color(0xFF080E18).copy(alpha=.78f)))))
        Text(title,fontSize=14.sp,lineHeight=18.sp,fontWeight=FontWeight.Bold,color=Color.White,maxLines=3,overflow=TextOverflow.Ellipsis,
            modifier=Modifier.align(Alignment.BottomStart).padding(12.dp))
    }
}

@Composable
internal fun LiquidMixCard(title:String,subtitle:String,coverUrls:List<String>,onClick:()->Unit,
    cover:@Composable (String,Modifier)->Unit={u,m->Cover(u,m)}, artworkSize: Dp = 142.dp,
    modifier: Modifier = Modifier) {
    Column(modifier.width(artworkSize).clickable(role=Role.Button,onClickLabel=title,onClick=onClick)) {
        val displayedCovers = if (coverUrls.size >= 4) coverUrls.take(4) else coverUrls.take(1)
        LiquidSwap(displayedCovers,
            Modifier.size(artworkSize).clip(RoundedCornerShape(13.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            label = "mix-artwork", motion = { _, _ -> LiquidTransition.Fade }) { covers ->
            if (covers.size == 4) {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        cover(covers[0],Modifier.weight(1f).fillMaxHeight())
                        cover(covers[1],Modifier.weight(1f).fillMaxHeight())
                    }
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        cover(covers[2],Modifier.weight(1f).fillMaxHeight())
                        cover(covers[3],Modifier.weight(1f).fillMaxHeight())
                    }
                }
            } else {
                cover(covers.firstOrNull().orEmpty(),Modifier.fillMaxSize())
            }
        }
        Text(title, style = sonethCardTitle(14.sp, 18.sp), maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 9.dp))
        if(subtitle.isNotBlank())Text(subtitle,fontSize=12.sp,lineHeight=16.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=3.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiquidLibraryContent(state:LiquidLibraryState,actions:LiquidLibraryActions,modifier:Modifier=Modifier,
    header:(@Composable ()->Unit)?=null,
    onClearSearch:(() -> Unit)?=null,
    showCreateFooter:Boolean=true,
    cover:@Composable (String,Modifier)->Unit={url,mod->Cover(url,mod)}) {
    val columns=if(!state.grid || LocalDensity.current.fontScale>=1.6f)1 else 2
    LazyVerticalGrid(columns=GridCells.Fixed(columns),modifier=modifier.fillMaxSize(),contentPadding=PaddingValues(start=18.dp,end=18.dp,bottom = 24.dp + chromeBottomPadding()),
        horizontalArrangement=Arrangement.spacedBy(16.dp),verticalArrangement=Arrangement.spacedBy(24.dp)) {
        if (header != null) item(key="setup",span={GridItemSpan(maxLineSpan)}) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { header() }
        }
        item(key="tools",span={GridItemSpan(maxLineSpan)}) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                BrandedTextButton(actions.sort,modifier=Modifier.weight(1f).heightIn(min=48.dp)) {
                    AnimatedIcon(AppIcons.Sort,null,Modifier.size(20.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant);Spacer(Modifier.width(7.dp))
                    Text(state.sortLabel,fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BrandedIconButton(actions.toggleLayout,Modifier.size(48.dp),contentDescription=if(state.grid)"Показать списком" else "Показать сеткой"){AnimatedIcon(AppIcons.Grid,null)}
            }
        }
        if(state.playlists.isEmpty())item(key="empty",span={GridItemSpan(maxLineSpan)}) {
            val movement = if (LocalReduceMotion.current) Modifier else Modifier.animateItem()
            Box(movement) {
                if (onClearSearch != null) LibraryCatalogNoResults(onClearSearch)
                else EmptyState("Пока нет плейлистов","Соберите любимую музыку в свой первый плейлист.","Создать плейлист",actions.create)
            }
        }
        items(state.playlists,key={"playlist:${it.id}"}) {card->
            val movement = if (LocalReduceMotion.current) Modifier else Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut)
            Column(movement.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().combinedClickable(role=Role.Button,onClickLabel="Открыть плейлист ${card.title}",onLongClickLabel="Действия с плейлистом ${card.title}",
                    onClick={actions.openPlaylist(card.id)},onLongClick={actions.playlistMore(card.id)})) {
                    Box(Modifier.fillMaxWidth().aspectRatio(if(columns==1 && !state.grid)2.1f else 1f).clip(RoundedCornerShape(12.dp))) {cover(card.coverUrl,Modifier.matchParentSize())}
                    Text(card.title,fontSize=14.sp,lineHeight=19.sp,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=9.dp))
                    val offline = LocalOffline.current
                    val subtitle = when {
                        offline && card.trackCount > 0 -> "Плейлист · офлайн ${card.offlineCount} из ${card.trackCount}"
                        card.unavailableCount > 0 -> "Плейлист · ${trackCountLabel(card.trackCount)} · ${card.unavailableCount} недоступно"
                        else -> "Плейлист · ${trackCountLabel(card.trackCount)}"
                    }
                    Text(subtitle,fontSize=13.sp,lineHeight=17.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=4.dp))
                }
            }
        }
        if (showCreateFooter) {
            item(key="create",span={GridItemSpan(maxLineSpan)}) {Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.CenterEnd) {BrandedIconButton(actions.create,Modifier.size(48.dp),contentDescription="Создать плейлист"){AnimatedIcon(AppIcons.Plus,null)}}}
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiquidPlaylistContent(state:LiquidPlaylistState,actions:LiquidPlaylistActions,modifier:Modifier=Modifier,
    cover:@Composable (String,Modifier)->Unit={url,mod->Cover(url,mod)},
    trackRow:(@Composable (Track,Int)->Unit)?=null,
    restoreScroll: Boolean = true,
    playingTrackId: () -> String? = { state.currentTrackId },
) {
    if (LocalUiStyle.current == UiStyle.Branded) {
        BrandedPlaylistPage(state, actions, modifier, cover, trackRow,
            playEnabled = state.playEnabled, additionalInfo = state.availabilitySummary,
            restoreScroll = restoreScroll, playingTrackId = playingTrackId)
        return
    }
    val gutter = DesignTokens.Spacing.lg.dp
    val list = rememberLazyListState()
    val bottom = chromeBottomPadding()
    val scroll = Modifier.restorePlayingRow(list, restoreScroll, 60.dp, bottom) {
        val id = playingTrackId()
        if (state.loading || id == null) null
        else state.tracks.indexOfFirst { it.id == id }.let { if (it >= 0) it + 4 else -1 }
    }
    LazyColumn(modifier.fillMaxSize().then(scroll), state = list,
        contentPadding = PaddingValues(start = gutter, end = gutter, bottom = 24.dp + bottom)) {
        item(key = "top") {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                BrandedIconButton(actions.back, Modifier.size(48.dp), contentDescription = "Все плейлисты") { AnimatedIcon(AppIcons.Back, null) }
                Spacer(Modifier.weight(1f))
                BrandedIconButton(actions.more, Modifier.size(48.dp), contentDescription = "Действия с плейлистом") { AnimatedIcon(AppIcons.More, null) }
            }
        }
        item(key = "hero") {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                cover(state.coverUrl, Modifier.size(76.dp))
                val summary = listOfNotNull(playlistSummary(state.tracks), state.availabilitySummary).joinToString(" · ")
                PlaylistHeading(if (state.smart) "Умный плейлист" else "Плейлист", state.name,
                    summary, Modifier.weight(1f))
            }
        }
        item(key = "controls") {
            FlowRow(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                BrandedButton(actions.play, enabled = state.playEnabled, modifier = Modifier.heightIn(min = 48.dp)) {
                    AnimatedIcon(AppIcons.Play, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Слушать")
                }
                BrandedIconButton(actions.shuffle, Modifier.size(48.dp), enabled = state.playEnabled, contentDescription = "Слушать вперемешку") {
                    AnimatedIcon(AppIcons.Shuffle, null,
                        tint = if (state.shuffled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BrandedIconButton({ actions.download?.invoke() }, Modifier.size(48.dp), enabled = actions.download != null, contentDescription = "Скачать доступные треки плейлиста") {
                    AnimatedIcon(AppIcons.Download, null)
                }
            }
        }
        item(key="tracks-heading") {LiquidSectionHeading("Треки","Сортировка",actions.sort)}
        if(state.loading)item(key="loading") {BrandedLinearProgress(null,Modifier.fillMaxWidth());Text(if(state.smart)"Подбираем треки…" else "Загружаем плейлист…",style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(vertical=16.dp))}
        else if(state.tracks.isEmpty())item(key="empty") {EmptyState(
            if(state.smart)"Нет подходящих треков" else "Добавьте первые треки",
            if(state.smart)"Измените правила или обновите подборку." else "В меню записи выберите «Добавить в плейлист».")}
        itemsIndexed(state.tracks,key={_,track->"track:${track.id}"}) {index,track->
            LiquidListItem {
            if(trackRow!=null)trackRow(track,index)
            else LiquidTrackListRow(track,state.currentTrackId==track.id,index+1,{actions.playTrack(track)},actions.trackMore?.let {callback->{callback(track)}},cover)
            }
        }
    }
}

@Composable
fun LiquidTrackListRow(track:Track,active:Boolean=false,number:Int?=null,onPlay:()->Unit,onMore:(()->Unit)?,
    cover:@Composable (String,Modifier)->Unit={url,mod->Cover(url,mod)},
    availability: TrackAvailability? = null, availabilityReason: String? = null) {
    val dimmed = availability == TrackAvailability.UNAVAILABLE || availability == TrackAvailability.OFFLINE_UNAVAILABLE
    val caption = availabilityDisplayLabel(availability, availabilityReason)
    Row(Modifier.fillMaxWidth().heightIn(min=60.dp).clip(RoundedCornerShape(10.dp)).background(if(active)MaterialTheme.colorScheme.onSurface.copy(alpha=.065f) else Color.Transparent),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min=60.dp).graphicsLayer { alpha = if (dimmed) 0.52f else 1f }.clickable(role=Role.Button,onClickLabel="Слушать ${track.title}",onClick=onPlay).padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
            if (active || number != null) Box(Modifier.width(24.dp)) {
                if (active) AnimatedIcon(AppIcons.Wave, "Текущий трек", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                else Text(number.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp))) {cover(track.coverUrl,Modifier.matchParentSize())}
            Column(Modifier.weight(1f).padding(start=10.dp,end=2.dp)) {
                Text(track.title,fontSize=14.sp,lineHeight=18.sp,fontWeight=FontWeight.SemiBold,color=if(active)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text(track.artist,fontSize=13.sp,lineHeight=18.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=4.dp))
                if (caption != null) Text(caption, style = MaterialTheme.typography.labelSmall,
                    color = if (availability == TrackAvailability.UNAVAILABLE) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
        }
        if(onMore!=null)BrandedIconButton(onMore,Modifier.size(48.dp),contentDescription="Действия с треком") {AnimatedIcon(AppIcons.More,null,Modifier.size(20.dp))}
    }
}
