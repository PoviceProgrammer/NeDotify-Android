package ru.nedotify.app.ui

import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlin.math.roundToInt

@Composable
internal fun FullPlayerTransport(
    now: NowPlaying,
    onShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onRepeat: () -> Unit,
) {
    val hasTrack = now.id.isNotBlank()
    val palette = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row(
            Modifier.align(Alignment.CenterHorizontally),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerIconButton(onPrevious, enabled = hasTrack) {
                AnimatedIcon(Icons.Rounded.FastRewind, "Предыдущий трек", Modifier.size(36.dp))
            }
            Box(
                Modifier.size(56.dp).testTag("liquid-full-toggle").clip(CircleShape)
                    .semantics {
                        contentDescription = toggleLabel(now.playing, now.buffering, now.playWhenReady)
                        if (now.buffering) stateDescription = "Буферизация"
                    }
                    .clickable(enabled = hasTrack, role = Role.Button, onClick = onToggle),
                contentAlignment = Alignment.Center,
            ) {
                TransportGlyph(
                    pause = now.playing || now.buffering && now.playWhenReady,
                    buffering = now.buffering,
                    tint = palette.onSurface.copy(alpha = if (hasTrack) 1f else .38f),
                    size = 40.dp,
                    ring = 48.dp,
                    playIcon = LiquidIcons.Play,
                    pauseIcon = LiquidIcons.Pause,
                )
            }
            PlayerIconButton(onNext, enabled = now.canSkipNext) {
                AnimatedIcon(Icons.Rounded.FastForward, "Следующий трек", Modifier.size(36.dp))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconToggleButton(now.shuffle, { onShuffle() }, Modifier.size(48.dp), enabled = hasTrack) {
                AnimatedIcon(Icons.Rounded.Shuffle, "Перемешивание", Modifier.size(23.dp),
                    tint = if (hasTrack && now.shuffle) palette.primary else LocalContentColor.current,
                    stateKey = now.shuffle, enabled = hasTrack)
            }
            MediaVolumeSlider(Modifier.weight(1f))
            IconButton(
                onRepeat,
                Modifier.size(48.dp).semantics {
                    stateDescription = when (now.repeat) {
                        1 -> "Один трек"
                        2 -> "Вся очередь"
                        else -> "Повтор выключен"
                    }
                },
                enabled = hasTrack,
            ) {
                AnimatedIcon(if (now.repeat == 1) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    "Режим повтора", Modifier.size(23.dp),
                    tint = if (hasTrack && now.repeat != 0) palette.primary else LocalContentColor.current,
                    stateKey = now.repeat, enabled = hasTrack)
            }
        }
    }
}

@Composable
private fun MediaVolumeSlider(modifier: Modifier) {
    val context = LocalContext.current
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) } ?: return
    val stream = AudioManager.STREAM_MUSIC
    val minVolume = audio.getStreamMinVolume(stream)
    val maxVolume = audio.getStreamMaxVolume(stream)
    var level by remember(audio) { mutableIntStateOf(audio.getStreamVolume(stream)) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { level = audio.getStreamVolume(stream) }
    DisposableEffect(context, audio) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                level = audio.getStreamVolume(stream)
            }
        }
        resolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
        level = audio.getStreamVolume(stream)
        onDispose { resolver.unregisterContentObserver(observer) }
    }

    Row(
        modifier.padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedIcon(if (level <= minVolume) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
            contentDescription = null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        FullPlayerSlider(
            value = level.toFloat(),
            onValueChange = { value ->
                val target = value.roundToInt()
                if (target != level) {
                    try {
                        audio.setStreamVolume(stream, target, 0)
                    } catch (_: SecurityException) {
                        // Android can reject a volume change under the current Do Not Disturb policy.
                    }
                    level = audio.getStreamVolume(stream)
                }
            },
            range = minVolume.toFloat()..maxVolume.coerceAtLeast(minVolume + 1).toFloat(),
            modifier = Modifier.weight(1f).height(48.dp).semantics {
                contentDescription = "Громкость мультимедиа"
            },
            enabled = !audio.isVolumeFixed && maxVolume > minVolume,
            steps = (maxVolume - minVolume - 1).coerceAtLeast(0),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullPlayerSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
    modifier: Modifier,
    enabled: Boolean,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val tint = MaterialTheme.colorScheme.onSurface
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = range,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        thumb = { Spacer(Modifier.size(0.dp)) },
        track = {
            val fraction = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
            Canvas(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape)) {
                drawRect(tint.copy(alpha = if (enabled) .24f else .12f))
                val filled = size.width * fraction
                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - filled else 0f
                drawRect(tint.copy(alpha = if (enabled) 1f else .38f),
                    topLeft = Offset(left, 0f), size = Size(filled, size.height))
            }
        },
    )
}
