package ru.nedotify.app.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import ru.nedotify.app.player.PlaybackSleepTimer
import ru.nedotify.app.player.SleepSelection
import ru.nedotify.app.ui.style.controls.BrandedTextButton

@Composable
internal fun AudioSleepTimer(hasTrack: Boolean) {
    val selection by PlaybackSleepTimer.state.collectAsStateWithLifecycle()
    val deadline = selection as? SleepSelection.Deadline
    var remaining by remember(deadline) { mutableLongStateOf(deadline.remainingMillis()) }
    LaunchedEffect(deadline) {
        if (deadline != null) {
            while (remaining > 0) {
                delay(((remaining - 1) % 1000) + 1)
                remaining = deadline.remainingMillis()
            }
        }
    }
    val time = when (selection) {
        null -> "00:00"
        SleepSelection.TrackEnd -> "—:—"
        is SleepSelection.Deadline -> clock(remaining + 999).padStart(5, '0')
    }
    val status = when (selection) {
        null -> "Таймер не установлен"
        SleepSelection.TrackEnd -> "Остановка в конце трека"
        is SleepSelection.Deadline -> if (remaining > 0) "До остановки воспроизведения" else "Затухание…"
    }
    val palette = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(Icons.Outlined.NightsStay, null, Modifier.size(30.dp), tint = palette.onSurfaceVariant)
        Text(time, style = sonethReadout(MaterialTheme.typography.headlineSmall.copy(
            fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")))
        Text(status, style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 252.dp * LocalDensity.current.fontScale) 2 else 4
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(15, 30, 45, 60).chunked(columns).forEach { choices ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    choices.forEach { minutes ->
                        SleepOption("$minutes мин", deadline?.minutes == minutes,
                            { PlaybackSleepTimer.setMinutes(minutes) }, Modifier.weight(1f))
                    }
                }
            }
            SleepOption("До конца трека", selection == SleepSelection.TrackEnd,
                PlaybackSleepTimer::setTrackEnd, Modifier.fillMaxWidth(), enabled = hasTrack)
            BrandedTextButton(PlaybackSleepTimer::cancel, Modifier.fillMaxWidth(), enabled = selection != null) {
                Text("Выключить таймер")
            }
        }
    }
}

private fun SleepSelection.Deadline?.remainingMillis(): Long =
    ((this?.elapsedMs ?: 0L) - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

@Composable
private fun SleepOption(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean = true,
) {
    val palette = MaterialTheme.colorScheme
    OutlinedButton(onClick, modifier.heightIn(min = 48.dp).semantics { selected = active },
        enabled = enabled, shape = CircleShape, contentPadding = PaddingValues(horizontal = 4.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (active) palette.surfaceContainerHighest else Color.Transparent,
            contentColor = palette.onSurface,
        ),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

