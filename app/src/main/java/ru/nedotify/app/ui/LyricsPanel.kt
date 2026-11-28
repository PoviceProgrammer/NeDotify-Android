package ru.nedotify.app.ui

import android.graphics.Color as AndroidColor
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val lyricsBase = Color(0xFF121717)
internal val LyricsInk = Color(0xFFFAF9F3)
internal val LyricsMeasure = 688.dp

@Composable
internal fun LyricsPanel(
    now: NowPlaying,
    lyrics: LyricsState,
    position: State<Long>,
    autoScroll: Boolean,
    artworkColor: Color?,
    onBack: () -> Unit,
    onQueue: () -> Unit,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onSeek: (Long) -> Unit,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalReduceMotion.current
    val artworkTone = remember(artworkColor) {
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV((artworkColor ?: Color(0xFF748E88)).toArgb(), hsv)
        Color.hsv(hsv[0], (hsv[1] * 2.4f).coerceAtMost(0.76f), 0.48f)
    }
    val tone by animateColorAsState(
        artworkTone,
        if (reducedMotion) snap() else tween(360, easing = LiquidEase),
        label = "lyrics-artwork-tone",
    )
    val start = lerp(lyricsBase, tone, 0.66f)
    val end = lerp(lyricsBase, tone, 0.18f)
    val accent = lerp(tone, LyricsInk, 0.76f)
    val palette = darkColorScheme(
        primary = accent, onPrimary = lyricsBase,
        background = end, surface = end,
        onBackground = LyricsInk, onSurface = LyricsInk, onSurfaceVariant = Color(0xFFCDD1CF),
        surfaceContainerLow = end, surfaceContainerHigh = start,
        outlineVariant = LyricsInk.copy(alpha = 0.18f),
    )
    MaterialTheme(colorScheme = palette) {
        CompositionLocalProvider(LocalContentColor provides palette.onSurface, LocalReduceMotion provides reducedMotion) {
            BoxWithConstraints(modifier.fillMaxSize().background(Brush.verticalGradient(listOf(start, end)))) {
                val compact = maxWidth < 340.dp
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    LyricsHeader(now, lyrics.loading, onBack, onQueue, onClose, onRetry, onShuffle, onRepeat,
                        compact, onPrevious, onNext)
                    LyricsContent(
                        state = lyrics, trackId = now.id, position = 0, duration = now.duration,
                        autoScroll = autoScroll, modifier = Modifier.weight(1f).fillMaxWidth(),
                        onSeek = onSeek, onRetry = onRetry, positionUpdates = position,
                        playing = now.playing, playbackSpeed = now.playbackSpeed,
                    )
                    LyricsPlaybackBar(now, position, onSeek, onPrevious, onToggle, onNext, compact)
                }
            }
        }
    }
}

@Composable
private fun LyricsHeader(
    now: NowPlaying,
    loading: Boolean,
    onBack: () -> Unit,
    onQueue: () -> Unit,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    compact: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val hasTrack = now.id.isNotBlank()
    Row(
        Modifier.widthIn(max = LyricsMeasure).fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onBack) { AnimatedIcon(AppIcons.Back, "К плееру", Modifier.size(24.dp)) }
        Text(
            "Текст песни",
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { heading() },
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.titleMedium,
        )
        IconButton(onQueue) { AnimatedIcon(AppIcons.Queue, "Открыть очередь", Modifier.size(24.dp)) }
        Box {
            IconButton({ menu = true }) {
                AnimatedIcon(AppIcons.More, "Действия с текстом песни", Modifier.size(24.dp))
            }
            LiquidMenu(menu, { menu = false }) {
                LiquidMenuAction("Повторить поиск текста", { menu = false; onRetry() },
                    AppIcons.Refresh, enabled = hasTrack && !loading)
                LiquidMenuDivider()
                if (compact) {
                    LiquidMenuAction("Предыдущий трек", { menu = false; onPrevious() }, AppIcons.Previous, enabled = hasTrack)
                    LiquidMenuAction("Следующий трек", { menu = false; onNext() }, AppIcons.Next, enabled = now.canSkipNext)
                }
                LiquidMenuAction("Перемешивание", { menu = false; onShuffle() },
                    AppIcons.Shuffle, enabled = hasTrack, selected = now.shuffle)
                val repeatLabel = when (now.repeat) {
                    1 -> "Повтор одного трека"
                    2 -> "Повтор всей очереди"
                    else -> "Повтор выключен"
                }
                LiquidMenuAction(repeatLabel, { menu = false; onRepeat() },
                    AppIcons.Repeat, enabled = hasTrack, selected = now.repeat != 0)
                LiquidMenuAction("Свернуть плеер", { menu = false; onClose() }, AppIcons.Close)
            }
        }
    }
}

@Composable
private fun LyricsPlaybackBar(
    now: NowPlaying,
    position: State<Long>,
    onSeek: (Long) -> Unit,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    compact: Boolean,
) {
    val palette = MaterialTheme.colorScheme
    val hasTrack = now.id.isNotBlank()
    Column(Modifier.widthIn(max = LyricsMeasure).fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 12.dp)) {
        now.error?.let { message ->
            Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(bottom = 8.dp),
                color = palette.error, style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider(color = palette.outlineVariant)
        LyricsTimeline(now, position, onSeek)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(now.artwork, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    now.title.ifBlank { "Трек не выбран" },
                    style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (now.artist.isNotBlank()) Text(
                    now.artist, color = palette.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!compact) IconButton(onPrevious, enabled = hasTrack) {
                    AnimatedIcon(AppIcons.Previous, "Предыдущий трек", Modifier.size(20.dp))
                }
                IconButton(onToggle, enabled = hasTrack) {
                    val pause = now.playing || now.buffering && now.playWhenReady
                    Box(
                        Modifier.size(40.dp).background(
                            if (hasTrack) palette.primary else palette.onSurface.copy(alpha = 0.12f), CircleShape,
                        ).semantics {
                            contentDescription = toggleLabel(now.playing, now.buffering, now.playWhenReady)
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        TransportGlyph(pause, now.buffering, palette.onPrimary, 20.dp, 32.dp)
                    }
                }
                if (!compact) IconButton(onNext, enabled = now.canSkipNext) {
                    AnimatedIcon(AppIcons.Next, "Следующий трек", Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun LyricsTimeline(now: NowPlaying, position: State<Long>, onSeek: (Long) -> Unit) {
    val current = position.value
    PlayerTimelineContent(now.id, current, now.duration, onSeek)
}
