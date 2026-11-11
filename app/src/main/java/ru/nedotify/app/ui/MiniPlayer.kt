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
    MiniPlayerLayout(now, onOpen, onToggle) { MiniProgress(model, now.duration) }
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
        Row(Modifier.fillMaxWidth().heightIn(min = 66.dp).padding(start = 8.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 48.dp).testTag("liquid-mini-open")
                .clickable(role = Role.Button, onClickLabel = "Открыть плеер", onClick = onOpen),
                verticalAlignment = Alignment.CenterVertically) {
                if (artworkPainter == null) Cover(now.artwork, Modifier.size(44.dp))
                else Image(artworkPainter, null, Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
                Column(Modifier.weight(1f).padding(start = 10.dp, end = 8.dp)) {
                    Text(now.title.ifBlank { "Без названия" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    Text(now.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant)
                }
            }
            LiquidPlayPause(now, onToggle)
        }
        progress()
    }
}

/** The 56x48dp touch area stays fixed while the longer pause pill morphs into a circle. */
@Composable
private fun LiquidPlayPause(now: NowPlaying, onToggle: () -> Unit) {
    val pause = now.playing || now.buffering && now.playWhenReady
    val reducedMotion = rememberReducedMotion()
    val animation = tween<androidx.compose.ui.unit.Dp>(if (reducedMotion) 0 else 210, easing = FastOutSlowInEasing)
    val width by animateDpAsState(if (pause) 54.dp else 42.dp, animation, label = "mini-control-width")
    val height by animateDpAsState(if (pause) 34.dp else 42.dp, animation, label = "mini-control-height")
    val radius by animateDpAsState(if (pause) 11.dp else 21.dp, animation, label = "mini-control-radius")
    Box(Modifier.size(width=56.dp,height=48.dp).testTag("liquid-mini-toggle")
        .semantics {
            contentDescription = toggleLabel(now.playing, now.buffering, now.playWhenReady)
            stateDescription = if (now.buffering) "Буферизация" else if (pause) "Воспроизведение" else "На паузе"
        }
        .clickable(role = Role.Button, onClick = onToggle), contentAlignment = Alignment.Center) {
        Box(Modifier.size(width = width, height = height).testTag("liquid-mini-toggle-shape")
            .clip(RoundedCornerShape(radius)).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
            if(now.buffering) androidx.compose.material3.CircularProgressIndicator(Modifier.size(28.dp),color=MaterialTheme.colorScheme.onPrimary,strokeWidth=1.dp)
            Icon(if (pause) LiquidIcons.Pause else LiquidIcons.Play, null, Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onPrimary)
        }
    }
}

@Composable
private fun MiniProgress(model: PlaybackConnection, duration: Long) {
    val position by model.positionMs.collectAsStateWithLifecycle()
    MiniProgressBar(position, duration)
}

@Composable
private fun MiniProgressBar(position: Long, duration: Long) {
    val fraction = if (duration > 0) (position.toDouble() / duration).toFloat().coerceIn(0f, 1f) else 0f
    val palette = MaterialTheme.colorScheme
    Canvas(Modifier.padding(horizontal = 10.dp).fillMaxWidth().height(2.dp).semantics {
        contentDescription = "Прогресс воспроизведения"
        progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
        stateDescription = if (duration > 0) "${clock(position)} из ${clock(duration)}" else "Длительность неизвестна"
    }) {
        drawRect(palette.onSurface.copy(alpha = .22f))
        drawRect(palette.primary, size = androidx.compose.ui.geometry.Size(size.width * fraction, size.height))
    }
}
