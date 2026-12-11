package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle

internal class ChromeBackdrop(val state: HazeState, val lightweight: Boolean)
internal val LocalChromeBackdrop = staticCompositionLocalOf<ChromeBackdrop?> { null }

@OptIn(ExperimentalHazeApi::class)
@Composable
internal fun ChromeGlass(
    radius: Dp,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val backdrop = LocalChromeBackdrop.current
    val dark = colors.background.luminance() < .4f
    val branded = LocalUiStyle.current == UiStyle.Branded
    val neutral = when {
        branded && dark -> Color(0xFF13141A)
        branded -> Color(0xFFF6F7FA)
        dark -> Color(0xFF111214)
        else -> Color(0xFFF8F9FA)
    }
    val tint = neutral.copy(
        alpha = when {
            branded && dark -> .66f
            branded -> .74f
            dark -> .56f
            else -> .58f
        }
    )
    val fallback = if (LocalGlass.current) neutral.copy(alpha = if (branded) .78f else .64f) else colors.surface
    val shape = remember(radius) { RoundedCornerShape(radius) }
    val rim = remember(dark, branded) {
        when {
            branded && dark -> Brush.verticalGradient(listOf(Color.White.copy(alpha = .14f), Color.White.copy(alpha = .06f), Color.White.copy(alpha = .09f)))
            branded -> Brush.verticalGradient(listOf(Color.Black.copy(alpha = .08f), Color.Black.copy(alpha = .05f), Color.Black.copy(alpha = .09f)))
            dark -> Brush.verticalGradient(listOf(Color.White.copy(alpha = .30f), Color.White.copy(alpha = .10f), Color.White.copy(alpha = .19f)))
            else -> Brush.verticalGradient(listOf(Color.White.copy(alpha = .82f), Color.Black.copy(alpha = .09f), Color.Black.copy(alpha = .19f)))
        }
    }
    val borderWidth = if (branded) 1.dp else Dp.Hairline
    Box(modifier.clip(shape).border(borderWidth, rim, shape)) {
        if (backdrop == null) {
            Box(Modifier.matchParentSize().background(fallback))
        } else {
            // Both surfaces read one source. Only their bounded background layers are filtered.
            Box(Modifier.matchParentSize().hazeEffect(backdrop.state, HazeStyle(
                backgroundColor = colors.background,
                tint = HazeTint(tint),
                blurRadius = if (backdrop.lightweight) 4.dp else 7.dp,
                noiseFactor = 0f,
                fallbackTint = HazeTint(fallback),
            )) {
                inputScale = HazeInputScale.Fixed(.40f)
            })
        }
        content()
    }
}
