package ru.nedotify.app.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.ui.state.PlaybackConnection

/** Only the progress leaf observes position. Transport state comes from the shared Media3 mirror. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun MiniPlayer(model: PlaybackConnection, now: NowPlaying, favorite: Boolean,
    onOpen: () -> Unit, onToggle: () -> Unit, onLike: () -> Unit) {
    if (now.id.isBlank()) return
    MiniPlayerLayout(now, onOpen, onToggle) { MiniProgress(model, now) }
}

/** Pure production layout used by native screenshot and interaction fixtures. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun MiniPlayerBar(now: NowPlaying, position: Long, favorite: Boolean,
    onOpen: () -> Unit, onToggle: () -> Unit, onLike: () -> Unit,
    modifier: Modifier = Modifier, artworkPainter: Painter? = null) {
    if (now.id.isBlank()) return
    MiniPlayerLayout(now, onOpen, onToggle, modifier, artworkPainter) { MiniProgressBar(position, now.duration) }
}

@Composable
private fun MiniPlayerLayout(now: NowPlaying, onOpen: () -> Unit, onToggle: () -> Unit,
    modifier: Modifier = Modifier, artworkPainter: Painter? = null, progress: @Composable () -> Unit) {
    val palette = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth()
        .testTag("liquid-mini-player")
        .glass(18.dp, frosted = true)
        .border(1.dp, palette.outline.copy(alpha = .38f), RoundedCornerShape(18.dp))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 61.dp).padding(start = 8.dp, end = 8.dp, top = 5.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 48.dp).testTag("liquid-mini-open")
                .clickable(role = Role.Button, onClickLabel = "Открыть плеер", onClick = onOpen),
                verticalAlignment = Alignment.CenterVertically) {
                if (artworkPainter == null) Cover(now.artwork, Modifier.sharedPlayerArtwork(now.id).size(44.dp))
                else Image(artworkPainter, null, Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
                LiquidSwap(now.title to now.artist,Modifier.weight(1f).padding(start = 10.dp, end = 8.dp).sharedPlayerTitle(now.id),label="mini-track") { (title,artist) ->
                    Column(Modifier.fillMaxWidth()) {
                        Text(title.ifBlank { "Без названия" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant)
                    }
                }
            }
            LiquidPlayPause(now, onToggle)
        }
        progress()
    }
}

/** The 64x48dp touch area stays fixed while the longer pause pill morphs into a circle. */
@Composable
private fun LiquidPlayPause(now: NowPlaying, onToggle: () -> Unit) {
    val pause = now.playing || now.buffering && now.playWhenReady
    val reducedMotion = rememberReducedMotion()
    val animation = tween<androidx.compose.ui.unit.Dp>(if (reducedMotion) 0 else 210, easing = FastOutSlowInEasing)
    val width by animateDpAsState(if (pause) 64.dp else 48.dp, animation, label = "mini-control-width")
    val height by animateDpAsState(if (pause) 44.dp else 48.dp, animation, label = "mini-control-height")
    val radius by animateDpAsState(if (pause) 14.dp else 24.dp, animation, label = "mini-control-radius")
    Box(Modifier.size(width=64.dp,height=48.dp).testTag("liquid-mini-toggle")
        .semantics {
            contentDescription = toggleLabel(now.playing, now.buffering, now.playWhenReady)
            stateDescription = if (now.buffering) "Буферизация" else if (pause) "Воспроизведение" else "На паузе"
        }
        .clickable(role = Role.Button, onClick = onToggle), contentAlignment = Alignment.Center) {
        Box(Modifier.size(width = width, height = height).testTag("liquid-mini-toggle-shape")
            .clip(RoundedCornerShape(radius)).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
            TransportGlyph(pause,now.buffering,MaterialTheme.colorScheme.onPrimary,26.dp,34.dp)
        }
    }
}

@Composable
private fun MiniProgress(model: PlaybackConnection, now: NowPlaying) {
    val position by model.positionMs.collectAsStateWithLifecycle()
    MiniProgressBar(position, now.duration, rememberAnimatedPosition(now.id,position,now.playing))
}

@Composable
private fun MiniProgressBar(position: Long, duration: Long, animated: State<Float>? = null) {
    val fraction = if (duration > 0) (position.toDouble() / duration).toFloat().coerceIn(0f, 1f) else 0f
    val palette = MaterialTheme.colorScheme
    Canvas(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 3.dp).fillMaxWidth().height(4.dp)
        .testTag("liquid-mini-progress").semantics {
        contentDescription = "Прогресс воспроизведения"
        progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
        stateDescription = if (duration > 0) "${clock(position)} из ${clock(duration)}" else "Длительность неизвестна"
    }) {
        val radius = androidx.compose.ui.geometry.CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(palette.onSurface.copy(alpha = .24f), cornerRadius = radius)
        val drawn = if (duration > 0 && animated != null) (animated.value / duration).coerceIn(0f, 1f) else fraction
        if (drawn > 0f) {
            drawRoundRect(palette.primary, size = androidx.compose.ui.geometry.Size(size.width * drawn, size.height), cornerRadius = radius)
        }
    }
}
