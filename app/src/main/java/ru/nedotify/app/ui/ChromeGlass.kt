package ru.nedotify.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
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

internal class TopBackdropHost {
    var active by mutableStateOf(false)
    var provider by mutableStateOf<(() -> Float)?>(null)
    var gutter by mutableStateOf(16.dp)
    var offline by mutableStateOf(false)
}
internal val LocalTopBackdropHost = staticCompositionLocalOf<TopBackdropHost?> { null }

@OptIn(ExperimentalHazeApi::class)
@Composable
internal fun ChromeGlass(
    radius: Dp,
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = remember(radius) { RoundedCornerShape(radius) },
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val anim = LocalAnimatedPalette.current
    val backdrop = LocalChromeBackdrop.current
    val style = LocalGlassStyle.current
    val glassOn = LocalGlass.current && style.enabled
    val dark = colors.background.luminance() < .4f
    val branded = LocalUiStyle.current == UiStyle.Branded
    val neutral = when {
        branded && dark -> colors.surfaceContainerLow
        branded -> colors.surface
        dark -> Color(0xFF111214)
        else -> Color(0xFFF8F9FA)
    }
    // opacity = 0 means opaque (alpha ~0.95), opacity = 100 means maximum translucency (alpha ~0.22).
    val translucencyAlpha = (1f - (style.opacity / 100f) * 0.74f).coerceIn(0.22f, 0.96f)
    val tint = neutral.copy(alpha = if (glassOn) translucencyAlpha else 1f)
    val fallback = if (glassOn) neutral.copy(alpha = translucencyAlpha.coerceAtLeast(0.32f)) else colors.surface
    val blurEnabled = backdrop != null && glassOn && style.tier != "none" && style.blurPx > 0
    val blurRadius = when {
        !blurEnabled -> 0.dp
        backdrop!!.lightweight -> (style.blurPx * 0.25f).dp.coerceAtLeast(2.dp)
        style.tier == "ultra" -> style.blurPx.dp
        else -> (style.blurPx * 0.55f).dp.coerceAtLeast(2.dp)
    }
    val hazeScale = if (style.tier == "ultra") HazeInputScale.Fixed(0.85f) else HazeInputScale.Fixed(0.42f)
    val rim = remember(dark, branded, colors.onSurface) {
        when {
            branded && dark -> Brush.verticalGradient(listOf(colors.onSurface.copy(alpha = .14f), colors.onSurface.copy(alpha = .06f), colors.onSurface.copy(alpha = .09f)))
            branded -> Brush.verticalGradient(listOf(colors.onSurface.copy(alpha = .08f), colors.onSurface.copy(alpha = .05f), colors.onSurface.copy(alpha = .09f)))
            dark -> Brush.verticalGradient(listOf(Color.White.copy(alpha = .30f), Color.White.copy(alpha = .10f), Color.White.copy(alpha = .19f)))
            else -> Brush.verticalGradient(listOf(Color.White.copy(alpha = .82f), Color.Black.copy(alpha = .09f), Color.Black.copy(alpha = .19f)))
        }
    }
    val borderWidth = if (branded) 1.dp else Dp.Hairline
    Box(modifier.clip(shape).border(borderWidth, rim, shape)) {
        if (!blurEnabled) {
            Box(Modifier.matchParentSize().drawBehind {
                val color = if (glassOn) {
                    val base = when {
                        branded && dark -> if (anim != null) lerp(anim.background.value, anim.surface.value, 0.5f) else neutral
                        branded -> anim?.surface?.value ?: neutral
                        else -> neutral
                    }
                    base.copy(alpha = translucencyAlpha.coerceAtLeast(0.32f))
                } else {
                    anim?.surface?.value ?: colors.surface
                }
                drawRect(color)
            })
        } else {
            // Both surfaces read one source. Only their bounded background layers are filtered.
            val hazeStyle = remember(colors.background, tint, blurRadius, fallback) {
                HazeStyle(
                    backgroundColor = colors.background,
                    tint = HazeTint(tint),
                    blurRadius = blurRadius,
                    noiseFactor = 0f,
                    fallbackTint = HazeTint(fallback),
                )
            }
            Box(Modifier.matchParentSize().hazeEffect(backdrop!!.state, hazeStyle) {
                inputScale = hazeScale
            })
        }
        content()
    }
}
