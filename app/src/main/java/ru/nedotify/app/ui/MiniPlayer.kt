package ru.nedotify.app.ui

import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.rememberBrandedIndication
import kotlin.math.roundToInt

private val MiniStart = 10.dp
private val MiniCoverSize = 44.dp
private val MiniTitleGap = 10.dp
private val MiniSeekThumbHalfWidth = 2.dp
private val MiniSeekHeight = 24.dp

/** Position is collected inside the seek bar; artwork and transport do not observe ticks. */
@Composable
internal fun MiniPlayer(
    model: PlaybackConnection,
    now: NowPlaying,
    favorite: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onLike: (() -> Unit)?,
    onQueue: () -> Unit,
) {
    if (now.id.isBlank()) return
    MiniPlayerLayout(now, favorite, onOpen, onToggle, onLike, onQueue) {
        val position by model.positionMs.collectAsStateWithLifecycle()
        MiniProgressBar(now.id, position, now.duration, now.playing, model::seek)
    }
}

/** The same layout drives native interaction and screenshot fixtures. */
@Composable
internal fun MiniPlayerBar(
    now: NowPlaying,
    position: Long,
    favorite: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onLike: () -> Unit,
    modifier: Modifier = Modifier,
    artworkPainter: Painter? = null,
    onSeek: (Long) -> Unit = {},
    onQueue: (() -> Unit)? = null,
) {
    if (now.id.isBlank()) return
    MiniPlayerLayout(now, favorite, onOpen, onToggle, onLike, onQueue, modifier, artworkPainter) {
        MiniProgressBar(now.id, position, now.duration, now.playing, onSeek)
    }
}

@Composable
private fun MiniPlayerLayout(
    now: NowPlaying,
    favorite: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onLike: (() -> Unit)?,
    onQueue: (() -> Unit)?,
    modifier: Modifier = Modifier,
    artworkPainter: Painter? = null,
    progress: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val branded = LocalUiStyle.current == UiStyle.Branded
    val fadeMillis = if (LocalReduceMotion.current) 0 else 150
    val compact = LocalScrollChromeProgress.current
    val showActions by remember(compact) { derivedStateOf { (compact?.value ?: 0f) < 1f } }
    val horizontalDirection = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val openInteraction = remember { MutableInteractionSource() }
    val openIndication = if (branded) rememberBrandedIndication() else LocalIndication.current
    val reserveHeight = if (compact == null) Modifier else Modifier.layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val reduction = miniSeekHeightReduction(compact.value)
        layout(child.width, child.height + reduction) { child.placeRelative(0, reduction) }
    }
    ChromeGlass(22.dp, modifier.fillMaxWidth().then(reserveHeight).testTag("liquid-mini-player")) {
        Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = MiniStart, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                    .testTag("liquid-mini-open").clickable(
                        interactionSource = openInteraction,
                        indication = openIndication,
                        role = Role.Button,
                        onClickLabel = "Открыть плеер",
                        onClick = onOpen,
                    ),
                    verticalAlignment = Alignment.CenterVertically) {
                    Crossfade(now.artwork, Modifier.size(MiniCoverSize).sharedPlayerArtwork(now.id)
                        .clip(RoundedCornerShape(if (branded) 10.dp else 8.dp)), animationSpec = tween(fadeMillis), label = "mini-artwork") { url ->
                        if (artworkPainter == null) Cover(url, Modifier.fillMaxSize())
                        else Image(artworkPainter, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                    LiquidSwap(now, Modifier.weight(1f).padding(start = MiniTitleGap, end = 4.dp).sharedPlayerTitle(now.id),
                        label = "mini-track", direction = ::playerTrackDirection,
                        contentKey = { Triple(it.id, it.title, it.artist) }) { track ->
                        Column(Modifier.fillMaxWidth()) {
                            Text(track.title.ifBlank { "Без названия" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                            Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (branded) colors.onSurfaceVariant else colors.onSurface.copy(alpha = .79f))
                        }
                    }
                }
                if (showActions) Box(Modifier.fadeMiniAction(compact)) {
                    FavoriteButton(
                        favorite,
                        { onLike?.invoke() },
                        enabled = onLike != null,
                        unselectedTint = if (branded) colors.onSurface.copy(alpha = .86f) else colors.onSurface,
                        unselectedIcon = if (branded) LiquidIcons.Favorite else AppIcons.Favorite,
                    )
                }
                val toggleMotion = if (compact != null && showActions) Modifier.zIndex(1f).graphicsLayer {
                    translationX = horizontalDirection * 48.dp.toPx() * compact.value.coerceIn(0f, 1f)
                } else Modifier
                MiniPlayPause(now, onToggle, toggleMotion)
                if (showActions) Box(Modifier.fadeMiniAction(compact)) {
                    MiniTrackMenu(now, favorite, onOpen, onLike, onQueue)
                }
            }
            progress()
        }
    }
}

private fun Density.miniSeekHeightReduction(progress: Float): Int =
    (14.dp.toPx() * progress.coerceIn(0f, 1f)).roundToInt()

private fun Modifier.fadeMiniAction(progress: State<Float>?): Modifier {
    if (progress == null) return this
    return graphicsLayer { alpha = (1f - 1.65f * progress.value).coerceIn(0f, 1f) }
}

@Composable
private fun MiniPlayPause(now: NowPlaying, onToggle: () -> Unit, modifier: Modifier) {
    val pause = now.playing || now.buffering && now.playWhenReady
    val colors = MaterialTheme.colorScheme
    val branded = LocalUiStyle.current == UiStyle.Branded
    val interaction = remember { MutableInteractionSource() }
    val indication = if (branded) rememberBrandedIndication() else LocalIndication.current
    Box(modifier.size(48.dp).clip(CircleShape).testTag("liquid-mini-toggle")
        .semantics {
            contentDescription = toggleLabel(now.playing, now.buffering, now.playWhenReady)
            stateDescription = if (now.buffering) "Буферизация" else if (pause) "Воспроизведение" else "На паузе"
        }.clickable(interactionSource = interaction, indication = indication, role = Role.Button, onClick = onToggle),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(40.dp).testTag("liquid-mini-toggle-shape").background(colors.primary, CircleShape),
            contentAlignment = Alignment.Center) {
            TransportGlyph(
                pause,
                now.buffering,
                colors.onPrimary,
                if (branded) 20.dp else 23.dp,
                30.dp,
                playIcon = if (branded) LiquidIcons.Play else AppIcons.Play,
                pauseIcon = if (branded) LiquidIcons.Pause else AppIcons.Pause,
            )
        }
    }
}

@Composable
private fun MiniTrackMenu(
    now: NowPlaying, favorite: Boolean, onOpen: () -> Unit, onLike: (() -> Unit)?, onQueue: (() -> Unit)?,
) {
    var expanded by remember(now.id) { mutableStateOf(false) }
    val openYouTube = rememberYouTubeTrackOpener(now.id)
    val branded = LocalUiStyle.current == UiStyle.Branded
    Box {
        if (branded) {
            BrandedIconButton({ expanded = true }, contentDescription = "Действия с текущим треком") {
                AnimatedIcon(LiquidIcons.MoreVertical, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onSurface)
            }
        } else {
            IconButton(onClick = { expanded = true }, modifier = Modifier.size(48.dp)) {
                AnimatedIcon(AppIcons.MoreVertical, "Действия с текущим треком", Modifier.size(23.dp), tint = MaterialTheme.colorScheme.onSurface)
            }
        }
        LiquidMenu(expanded, { expanded = false }) {
            LiquidMenuHeader(now.title, now.artist, artwork = now.artwork)
            LiquidMenuAction("Открыть плеер", { expanded = false; onOpen() }, AppIcons.Music)
            onQueue?.let { openQueue ->
                LiquidMenuAction("Очередь", { expanded = false; openQueue() }, AppIcons.Queue)
            }
            onLike?.let { toggle ->
                LiquidMenuAction(if (favorite) "Убрать из избранного" else "В избранное",
                    { expanded = false; toggle() }, if (favorite) AppIcons.FavoriteFilled else AppIcons.Favorite)
            }
            openYouTube?.let { open ->
                LiquidMenuAction("Открыть в YouTube", { expanded = false; open() }, AppIcons.ExternalLink)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MiniProgressBar(trackId: String, position: Long, duration: Long, playing: Boolean, onSeek: (Long) -> Unit) {
    var scrub by remember(trackId) { mutableStateOf<Float?>(null) }
    var pending by remember(trackId) { mutableStateOf<Long?>(null) }
    var committedAt by remember(trackId) { mutableLongStateOf(0) }
    LaunchedEffect(position, pending) {
        pending = pendingSeekPosition(pending, position, SystemClock.elapsedRealtime() - committedAt)
    }
    LaunchedEffect(pending) {
        if (pending != null) {
            delay(2_000)
            pending = null
        }
    }

    val override = scrub ?: pending?.toFloat()
    val shown = (override ?: position.toFloat()).coerceIn(0f, duration.coerceAtLeast(0).toFloat())
    val playingPosition = rememberAnimatedPosition(trackId, position, playing && !LocalReduceMotion.current)
    val colors = MaterialTheme.colorScheme
    val trackBgAlpha = if (LocalUiStyle.current == UiStyle.Branded) .16f else .23f
    val compact = LocalScrollChromeProgress.current
    val visibleTrack = if (compact == null) Modifier else Modifier.clipToBounds().layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val visibleHeight = (child.height - miniSeekHeightReduction(compact.value)).coerceAtLeast(constraints.minHeight)
        layout(child.width, visibleHeight) { child.placeRelative(0, (visibleHeight - child.height) / 2) }
    }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        Slider(
            value = shown,
            onValueChange = { scrub = it },
            onValueChangeFinished = {
                scrub?.toLong()?.coerceIn(0L, duration.coerceAtLeast(0L))?.let { target ->
                    if (duration > 0) {
                        pending = target
                        committedAt = SystemClock.elapsedRealtime()
                        onSeek(target)
                    }
                }
                scrub = null
            },
            valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
            enabled = duration > 0,
            // Slider insets the track by half the thumb width at each end.
            modifier = Modifier.fillMaxWidth().padding(
                start = MiniStart + MiniCoverSize + MiniTitleGap - MiniSeekThumbHalfWidth,
                end = 16.dp - MiniSeekThumbHalfWidth,
            ).then(visibleTrack).height(MiniSeekHeight)
                .testTag("liquid-mini-progress")
                .semantics {
                    contentDescription = "Прогресс воспроизведения"
                    stateDescription = if (duration > 0) "${clock(shown.toLong())} из ${clock(duration)}" else "Длительность неизвестна"
                },
            thumb = { Spacer(Modifier.size(width = MiniSeekThumbHalfWidth * 2, height = 0.dp)) },
            track = {
                Box(Modifier.fillMaxWidth().height(MiniSeekHeight), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxWidth().height(4.dp).testTag("liquid-mini-progress-track")) {
                        val radius = CornerRadius(size.height / 2f)
                        drawRoundRect(colors.onSurface.copy(alpha = trackBgAlpha), cornerRadius = radius)
                        val fraction = if (duration > 0) ((override ?: playingPosition.value) / duration).coerceIn(0f, 1f) else 0f
                        val width = size.width * fraction
                        if (width > 0f) {
                            val left = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - width
                            drawRoundRect(colors.primary, topLeft = Offset(left, 0f), size = Size(width, size.height), cornerRadius = radius)
                        }
                    }
                }
            },
        )
    }
}
