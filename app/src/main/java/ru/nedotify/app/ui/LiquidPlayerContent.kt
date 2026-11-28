package ru.nedotify.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Real player content, with data/callbacks and a leaf timeline slot for isolated native fixtures. */
@Composable
internal fun LiquidPlayerContent(now: NowPlaying, favorite: Boolean?, onLike: (() -> Unit)?,
    onShuffle: () -> Unit, onPrevious: () -> Unit, onToggle: () -> Unit, onNext: () -> Unit, onRepeat: () -> Unit,
    onQueue: () -> Unit, onLyrics: () -> Unit, onClose: () -> Unit, timeline: @Composable () -> Unit,
    modifier: Modifier = Modifier, artworkPainter: Painter? = null, sourceLabel: String? = null,
    onSwipePrevious: () -> Unit = onPrevious) {
    val openYouTube = rememberYouTubeTrackOpener(now.id)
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
                        PlayerDetails(now, favorite, onLike)
                        Spacer(Modifier.height(12.dp))
                        timeline()
                        FullPlayerTransport(now, onShuffle, onPrevious, onToggle, onNext, onRepeat)
                        PlayerSecondaryActions(now.id.isNotBlank(), onQueue, onLyrics)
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
                        PlayerDetails(now, favorite, onLike)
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
    var menu by remember(now.id) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        PlayerIconButton(onClose) { AnimatedIcon(Icons.Outlined.KeyboardArrowDown, "Свернуть плеер", Modifier.size(28.dp)) }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Сейчас играет", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground, fontWeight = FontWeight.SemiBold)
            sourceLabel?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Box {
            PlayerIconButton({ menu = true }) { AnimatedIcon(LiquidIcons.More, "Действия с текущим треком", Modifier.size(23.dp)) }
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
    val previous by rememberUpdatedState(onPrevious)
    val next by rememberUpdatedState(onNext)
    val canSkipNext by rememberUpdatedState(now.canSkipNext)
    val scope = rememberCoroutineScope()
    var drag by remember(now.id) { mutableFloatStateOf(0f) }
    var settle by remember(now.id) { mutableStateOf<Job?>(null) }
    val swipe = if (now.id.isBlank()) Modifier else Modifier.pointerInput(now.id, reducedMotion) {
        val threshold = 44.dp.toPx()
        fun release() {
            if (reducedMotion) drag = 0f
            else settle = scope.launch {
                animate(initialValue = drag, targetValue = 0f, animationSpec = tween(180, easing = LiquidEase)) { value, _ ->
                    drag = value
                }
            }
        }
        detectHorizontalDragGestures(
            onDragStart = { settle?.cancel(); drag = 0f },
            onDragEnd = {
                val distance = drag
                release()
                if (distance <= -threshold && canSkipNext) next()
                if (distance >= threshold) previous()
            },
            onDragCancel = { release() },
            onHorizontalDrag = { _, delta -> drag += delta },
        )
    }
    Box(modifier.then(swipe), contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(24.dp)
        val artwork = Modifier.size(artSize).testTag("liquid-full-artwork").graphicsLayer {
            if (!reducedMotion) {
                val resistance = if (drag < 0f && !canSkipNext) .10f else .24f
                translationX = (drag * resistance).coerceIn(-20.dp.toPx(), 20.dp.toPx())
            }
        }.sharedPlayerArtwork(now.id).clip(shape)
            .border(Dp.Hairline, MaterialTheme.colorScheme.onSurface.copy(alpha = .18f), shape)
            .semantics { if (now.title.isNotBlank()) contentDescription = now.title }
        Crossfade(now.artwork, artwork, tween(if (reducedMotion) 0 else 180), label = "player-cover") { url ->
            if (painter == null) Cover(url, Modifier.fillMaxSize(), placeholder = LiquidIcons.Music)
            else Image(painter, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
private fun PlayerDetails(now: NowPlaying, favorite: Boolean?, onLike: (() -> Unit)?) {
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        val side = if (onLike != null) 48.dp else 0.dp
        LiquidSwap(now.title to now.artist,Modifier.fillMaxWidth().padding(horizontal = side).sharedPlayerTitle(now.id),label="player-track") { (title,artist) ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title.ifBlank { "Выберите трек" }, style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onBackground, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (artist.isNotBlank()) Text(artist, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
        }
        if (onLike != null) key(now.id) {
            FavoriteButton(favorite == true, onLike, Modifier.align(Alignment.CenterEnd),
                unselectedIcon = LiquidIcons.Favorite, selectedIcon = Icons.Filled.Favorite)
        }
    }
}

@Composable
private fun PlayerSecondaryActions(hasTrack: Boolean, onQueue: () -> Unit, onLyrics: () -> Unit) {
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
