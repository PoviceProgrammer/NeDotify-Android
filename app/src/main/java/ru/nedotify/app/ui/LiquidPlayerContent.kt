package ru.nedotify.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.Image as CoilImage
import coil3.compose.asPainter
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.nedotify.app.data.artworkModel

internal fun playerTrackDirection(from: NowPlaying, to: NowPlaying): Int {
    if (from.activeIndex < 0 || to.activeIndex < 0 || from.id == to.id) return 0
    if (from.queue == to.queue && from.queue.size > 2 && to.repeat == 2) {
        if (from.activeIndex == from.queue.lastIndex && to.activeIndex == 0) return 1
        if (from.activeIndex == 0 && to.activeIndex == from.queue.lastIndex) return -1
    }
    return if (from.queue == to.queue) to.activeIndex.compareTo(from.activeIndex) else 0
}

/** Real player content, with data/callbacks and a leaf timeline slot for isolated native fixtures. */
@Composable
internal fun LiquidPlayerContent(now: NowPlaying, favorite: Boolean?, onLike: (() -> Unit)?,
    onShuffle: () -> Unit, onPrevious: () -> Unit, onToggle: () -> Unit, onNext: () -> Unit, onRepeat: () -> Unit,
    onQueue: () -> Unit, onLyrics: () -> Unit, onClose: () -> Unit, timeline: @Composable () -> Unit,
    modifier: Modifier = Modifier, artworkPainter: Painter? = null, sourceLabel: String? = null,
    onSwipePrevious: () -> Unit = onPrevious, onArtistClick: (() -> Unit)? = null) {
    val openYouTube = rememberYouTubeTrackOpener(now.id)
    val frost = LocalPlayerFrost.current
    Column(modifier.fillMaxSize().testTag("liquid-full-player")) {
        PlayerHeader(now, favorite, onLike, onQueue, onLyrics, onClose, sourceLabel)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val availableWidth=maxWidth
            val availableHeight=maxHeight
            val fontScale = LocalDensity.current.fontScale
            val wide = availableWidth >= 520.dp && availableWidth > availableHeight
            if (wide) {
                Row(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val artSize = minOf(300.dp, availableWidth * .34f, (availableHeight - 24.dp).coerceAtLeast(80.dp))
                    PlayerArtwork(now, artworkPainter, artSize, onSwipePrevious, onNext, Modifier.width(artSize))
                    Column(Modifier.weight(1f)) {
                        PlayerDetails(now, favorite, onLike, onArtistClick)
                        Spacer(Modifier.height(12.dp))
                        timeline()
                        FullPlayerTransport(now, onShuffle, onPrevious, onToggle, onNext, onRepeat)
                        PlayerSecondaryActions(now.id.isNotBlank(), onQueue, onLyrics)
                    }
                }
            } else if (frost != null) {
                val compact = availableHeight < 540.dp || availableWidth < 340.dp
                val gutter = if (availableWidth < 340.dp) 16.dp else 24.dp
                val extraFontScale = (fontScale - 1f).coerceAtLeast(0f)
                val controlsSpace = (if (compact) 370.dp else 362.dp) + 96.dp * extraFontScale
                val coverWidth = (availableWidth * .78f - 18.dp * extraFontScale).coerceIn(
                    96.dp, (availableWidth - gutter * 2).coerceAtLeast(96.dp),
                )
                val artSize = minOf(
                    460.dp, coverWidth, (availableHeight - controlsSpace).coerceAtLeast(96.dp),
                )
                val margin = if (compact) 10.dp else ((availableHeight - 660.dp) / 3).coerceIn(18.dp, 28.dp)
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(start = gutter, end = gutter, top = margin, bottom = margin),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    PlayerArtwork(now, artworkPainter, artSize, onSwipePrevious, onNext, Modifier.width(artSize))
                    Spacer(Modifier.height(if (compact) 12.dp else 22.dp))
                    Column(Modifier.widthIn(max = 440.dp).fillMaxWidth()) {
                        PlayerDetails(now, favorite, onLike, onArtistClick)
                        Spacer(Modifier.height(if (compact) 10.dp else 18.dp))
                        timeline()
                        FullPlayerTransport(now, onShuffle, onPrevious, onToggle, onNext, onRepeat, compact)
                        PlayerSecondaryActions(now.id.isNotBlank(), onQueue, onLyrics, compact)
                    }
                }
            } else {
                val controlsSpace = 336.dp + 92.dp * (fontScale - 1f).coerceAtLeast(0f)
                val artSize = minOf(300.dp, availableWidth * .55f, (availableHeight - controlsSpace).coerceAtLeast(88.dp))
                val gutter = if (availableWidth < 350.dp) 12.dp else 28.dp
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(start = gutter, end = gutter, top = 32.dp, bottom = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    PlayerArtwork(now, artworkPainter, artSize, onSwipePrevious, onNext, Modifier.widthIn(max = 440.dp).fillMaxWidth())
                    Spacer(Modifier.height(16.dp))
                    Column(Modifier.widthIn(max = 440.dp).fillMaxWidth()) {
                        PlayerDetails(now, favorite, onLike, onArtistClick)
                        Spacer(Modifier.height(4.dp))
                        timeline()
                        FullPlayerTransport(now, onShuffle, onPrevious, onToggle, onNext, onRepeat)
                        PlayerSecondaryActions(now.id.isNotBlank(), onQueue, onLyrics)
                    }
                }
            }
        }
        LiquidReveal(now.error!=null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
                Text(now.error.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                openYouTube?.let { TextButton(onClick = it) { Text("Открыть в YouTube") } }
            }
        }
    }
}

@Composable
private fun PlayerHeader(now: NowPlaying, favorite: Boolean?, onLike: (() -> Unit)?, onQueue: () -> Unit,
    onLyrics: () -> Unit, onClose: () -> Unit, sourceLabel: String?) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        PlayerHeaderRow(now, favorite, onLike, onQueue, onLyrics, onClose, sourceLabel, maxWidth < 350.dp)
    }
}

@Composable
private fun PlayerHeaderRow(now: NowPlaying, favorite: Boolean?, onLike: (() -> Unit)?, onQueue: () -> Unit,
    onLyrics: () -> Unit, onClose: () -> Unit, sourceLabel: String?, narrow: Boolean) {
    var menu by remember(now.id) { mutableStateOf(false) }
    val frost = LocalPlayerFrost.current
    val padding = if (frost == null) 8.dp else if (narrow) 12.dp else 16.dp
    val largeText = narrow && frost != null && LocalDensity.current.fontScale >= 1.55f
    Row(Modifier.fillMaxWidth().padding(horizontal = padding).heightIn(min = if (frost == null) 56.dp else 64.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (frost == null) {
            PlayerIconButton(onClose) { AnimatedIcon(Icons.Outlined.KeyboardArrowDown, "Свернуть плеер", Modifier.size(28.dp)) }
        } else {
            BrandedPlayerIconButton(onClose) { AnimatedIcon(AppIcons.Back, "Свернуть плеер", Modifier.size(24.dp)) }
        }
        Column(Modifier.weight(1f).padding(horizontal = if (frost == null) 0.dp else if (narrow) 4.dp else 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Сейчас играет", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                fontSize = if (frost == null) MaterialTheme.typography.titleMedium.fontSize else if (largeText) 16.sp else 19.sp,
                maxLines = if (largeText) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
                color = frost?.ink ?: MaterialTheme.colorScheme.onBackground, fontWeight = FontWeight.SemiBold)
            sourceLabel?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = frost?.muted ?: MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Box {
            if (frost == null) {
                PlayerIconButton({ menu = true }) { AnimatedIcon(LiquidIcons.More, "Действия с текущим треком", Modifier.size(23.dp)) }
            } else {
                BrandedPlayerIconButton({ menu = true }) { AnimatedIcon(LiquidIcons.More, "Действия с текущим треком", Modifier.size(23.dp)) }
            }
            LiquidMenu(menu, { menu = false }) {
                if (now.id.isNotBlank()) LiquidMenuHeader(now.title, now.artist, artwork = now.artwork,
                    artworkPlaceholder = LiquidIcons.Music)
                if (onLike != null) {
                    LiquidMenuAction(if (favorite == true) "Убрать из избранного" else "В избранное",
                        { menu = false; onLike() }, LiquidIcons.Favorite)
                    LiquidMenuDivider()
                }
                LiquidMenuAction("Открыть очередь", { menu = false; onQueue() }, LiquidIcons.Queue)
                LiquidMenuAction("Текст песни", { menu = false; onLyrics() }, LiquidIcons.Lyrics, enabled = now.id.isNotBlank())
            }
        }
    }
}

@Composable
internal fun PlayerIconButton(onClick:()->Unit, enabled:Boolean=true, content:@Composable ()->Unit) {
    IconButton(onClick, Modifier.size(48.dp), enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurface), content = content)
}

@Composable
private fun PlayerArtwork(
    now: NowPlaying, painter: Painter?, artSize: Dp,
    onPrevious: () -> Unit, onNext: () -> Unit, modifier: Modifier,
) {
    val reducedMotion = LocalReduceMotion.current
    val frost = LocalPlayerFrost.current
    val previous by rememberUpdatedState(onPrevious)
    val next by rememberUpdatedState(onNext)
    val canSkipNext by rememberUpdatedState(now.canSkipNext)
    val canSkipPrevious by rememberUpdatedState(now.canSkipPrevious)
    val scope = rememberCoroutineScope()
    var dragTrackId by remember { mutableStateOf("") }
    var drag by remember { mutableFloatStateOf(0f) }
    var settle by remember { mutableStateOf<Job?>(null) }
    val swipe = if (now.id.isBlank()) Modifier else Modifier.pointerInput(now.id, reducedMotion, artSize) {
        val threshold = maxOf(36.dp.toPx(), artSize.toPx() * .18f)
        val limit = artSize.toPx() * .55f
        fun release(committed: Boolean) {
            if (reducedMotion) drag = 0f
            else settle = scope.launch {
                if (committed) delay(360)
                animate(initialValue = drag, targetValue = 0f,
                    animationSpec = spring(dampingRatio = .84f, stiffness = 480f)) { value, _ ->
                    drag = value
                }
            }
        }
        detectHorizontalDragGestures(
            onDragStart = { settle?.cancel(); dragTrackId = now.id; drag = 0f },
            onDragEnd = {
                val forwards = drag <= -threshold && canSkipNext
                val backwards = drag >= threshold && canSkipPrevious
                release(forwards || backwards)
                if (forwards) next()
                if (backwards) previous()
            },
            onDragCancel = { release(false) },
            onHorizontalDrag = { _, delta -> drag = (drag + delta).coerceIn(-limit, limit) },
        )
    }
    Box(modifier.then(swipe), contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(if (frost == null) 24.dp else 28.dp)
        val depth = if (frost != null && !frost.lightweight) Modifier.shadow(10.dp, shape, clip = false) else Modifier
        val artwork = Modifier.size(artSize).testTag("liquid-full-artwork").sharedPlayerArtwork(now.id).then(depth).clip(shape)
            .border(Dp.Hairline, (frost?.ink ?: MaterialTheme.colorScheme.onSurface).copy(alpha = if (frost == null) .18f else .30f), shape)
            .semantics { if (now.title.isNotBlank()) contentDescription = now.title }
        LiquidSwap(now, artwork, label = "player-cover", direction = ::playerTrackDirection,
            contentKey = { it.id },
            motion = { from, to -> if (playerTrackDirection(from, to) == 0) LiquidTransition.Fade else LiquidTransition.Page }) { track ->
            val movement = Modifier.fillMaxSize().graphicsLayer {
                if (!reducedMotion && track.id == dragTrackId) {
                    val blocked = track.id == now.id && if (drag < 0f) !canSkipNext else !canSkipPrevious
                    translationX = drag * if (blocked) .14f else .82f
                }
            }
            when {
                painter != null -> Image(painter, null, movement, contentScale = ContentScale.Crop)
                frost != null -> key(LocalOffline.current) { FrostedPlayerCover(track.artwork, artSize, movement) }
                else -> Cover(track.artwork, movement, placeholder = LiquidIcons.Music)
            }
        }
    }
}

@Composable
private fun FrostedPlayerCover(artwork: String, size: Dp, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    val offline = LocalOffline.current
    val reduced = LocalReduceMotion.current
    val pixels = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(1) }
    // Keep the last decoded cover behind the incoming layer until Coil has pixels to show.
    val displayed by produceState<CoilImage?>(null, artwork, pixels, context) {
        val model = withContext(Dispatchers.IO) { artworkModel(artwork, offline, context.filesDir) }
        val result = model?.let {
            context.imageLoader.execute(
                ImageRequest.Builder(context).data(it).size(pixels, pixels).scale(Scale.FILL).build(),
            )
        }
        value = (result as? SuccessResult)?.image
    }
    AnimatedContent(displayed, modifier, label = "player-loaded-cover", transitionSpec = {
        (fadeIn(if (reduced) snap() else tween(200, easing = LiquidEase)) togetherWith ExitTransition.None)
            .apply { targetContentZIndex = 1f }
    }) { image ->
        if (image != null) {
            val painter = remember(image, context) { image.asPainter(context) }
            Image(painter, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                AnimatedIcon(LiquidIcons.Music, null, Modifier.size(38.dp))
            }
        }
    }
}

@Composable
private fun PlayerDetails(now: NowPlaying, favorite: Boolean?, onLike: (() -> Unit)?, onArtistClick: (() -> Unit)?) {
    val frost = LocalPlayerFrost.current
    if (frost != null) {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            val side = if (onLike != null) 52.dp else 8.dp
            LiquidSwap(now, Modifier.fillMaxWidth().padding(horizontal = side).sharedPlayerTitle(now.id), label = "player-track",
                direction = ::playerTrackDirection, contentKey = { it.id },
                motion = { from, to -> if (playerTrackDirection(from, to) == 0) LiquidTransition.Fade else LiquidTransition.Page }) { track ->
                Column(Modifier.fillMaxWidth()) {
                    Text(track.title.ifBlank { "Выберите трек" }, fontSize = 28.sp, lineHeight = 32.sp,
                        fontWeight = FontWeight.SemiBold, color = frost.ink, textAlign = TextAlign.Center,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                    if (track.artist.isNotBlank()) Text(track.artist, fontSize = 17.sp, lineHeight = 22.sp,
                        color = frost.muted, textAlign = TextAlign.Center, maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().playerArtistClick(track, now, onArtistClick))
                }
            }
            if (onLike != null) key(now.id) {
                FavoriteButton(favorite == true, onLike, Modifier.align(Alignment.CenterEnd), unselectedTint = frost.ink,
                    selectedTint = frost.active, unselectedIcon = LiquidIcons.Favorite, selectedIcon = Icons.Filled.Favorite,
                    gentle = true)
            }
        }
        return
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        val side = if (onLike != null) 48.dp else 0.dp
        LiquidSwap(now, Modifier.fillMaxWidth().padding(horizontal = side).sharedPlayerTitle(now.id),
            label = "player-track", direction = ::playerTrackDirection,
            contentKey = { Triple(it.id, it.title, it.artist) }) { track ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(track.title.ifBlank { "Выберите трек" }, style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onBackground, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (track.artist.isNotBlank()) Text(track.artist, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.playerArtistClick(track, now, onArtistClick).padding(top = 4.dp))
            }
        }
        if (onLike != null) key(now.id) {
            FavoriteButton(favorite == true, onLike, Modifier.align(Alignment.CenterEnd),
                unselectedIcon = LiquidIcons.Favorite, selectedIcon = Icons.Filled.Favorite)
        }
    }
}

private fun Modifier.playerArtistClick(track: NowPlaying, now: NowPlaying, onClick: (() -> Unit)?): Modifier =
    if (onClick != null && track.id == now.id && track.artist == now.artist) {
        clickable(role = Role.Button, onClickLabel = "Открыть профиль исполнителя", onClick = onClick)
    } else this

@Composable
private fun PlayerSecondaryActions(hasTrack: Boolean, onQueue: () -> Unit, onLyrics: () -> Unit, compact: Boolean = false) {
    if (LocalPlayerFrost.current != null) {
        Row(Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 300.dp).fillMaxWidth()
            .padding(top = if (compact) 12.dp else 18.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BrandedSecondaryAction("Очередь", Icons.AutoMirrored.Rounded.QueueMusic, Modifier.weight(1f), true, onQueue)
            BrandedSecondaryAction("Текст", Icons.Rounded.Mic, Modifier.weight(1f), hasTrack, onLyrics)
        }
        return
    }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val buttonColors = ButtonDefaults.outlinedButtonColors(containerColor = colors.onSurface.copy(alpha = .075f))
    val border = BorderStroke(1.dp, colors.onSurface.copy(alpha = .12f))
    FlowRow(Modifier.fillMaxWidth().padding(top=8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp,Alignment.CenterHorizontally),
        verticalArrangement=Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onQueue, shape = shape, colors = buttonColors, border = border) {
            AnimatedIcon(Icons.AutoMirrored.Rounded.QueueMusic, null, Modifier.size(19.dp)); Spacer(Modifier.width(6.dp)); Text("Очередь")
        }
        OutlinedButton(onLyrics, enabled = hasTrack, shape = shape, colors = buttonColors, border = border) {
            AnimatedIcon(Icons.Rounded.Mic, null, Modifier.size(19.dp)); Spacer(Modifier.width(6.dp)); Text("Текст")
        }
    }
}

@Composable
private fun BrandedSecondaryAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = checkNotNull(LocalPlayerFrost.current)
    val showIcon = LocalDensity.current.fontScale < 1.65f
    Row(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
            .playerPress(enabled, onClick = onClick).padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = colors.ink.copy(alpha = if (enabled) 1f else .38f)
        if (showIcon) AnimatedIcon(icon, null, Modifier.size(21.dp), tint = tint)
        Text(label, color = tint, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
