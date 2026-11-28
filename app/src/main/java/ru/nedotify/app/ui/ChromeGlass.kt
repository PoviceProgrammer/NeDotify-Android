package ru.nedotify.app.ui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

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
    val neutral = if (dark) Color(0xFF111214) else Color(0xFFF8F9FA)
    val tint = neutral.copy(alpha = if (dark) .56f else .58f)
    val fallback = if (LocalGlass.current) neutral.copy(alpha = .64f) else colors.surface
    val shape = remember(radius) { RoundedCornerShape(radius) }
    val rim = remember(dark) {
        if (dark) Brush.verticalGradient(listOf(Color.White.copy(alpha = .30f), Color.White.copy(alpha = .10f), Color.White.copy(alpha = .19f)))
        else Brush.verticalGradient(listOf(Color.White.copy(alpha = .82f), Color.Black.copy(alpha = .09f), Color.Black.copy(alpha = .19f)))
    }
    Box(modifier.clip(shape).border(Dp.Hairline, rim, shape)) {
        if (backdrop == null) {
            Box(Modifier.matchParentSize().background(fallback))
        } else {
            val optics = if (Build.VERSION.SDK_INT >= 33 && !backdrop.lightweight) Modifier.edgeRefraction(radius) else Modifier
            // Both surfaces read one source. Only their bounded background layers are filtered.
            Box(Modifier.matchParentSize().then(optics).hazeEffect(backdrop.state, HazeStyle(
                backgroundColor = colors.background,
                tint = HazeTint(tint),
                blurRadius = if (backdrop.lightweight) 4.dp else 7.dp,
                noiseFactor = 0f,
                fallbackTint = HazeTint(fallback),
            )) {
                inputScale = HazeInputScale.Fixed(if (backdrop.lightweight) .40f else .60f)
            })
        }
        content()
    }
}

@RequiresApi(33)
@Composable
private fun Modifier.edgeRefraction(radius: Dp): Modifier {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val effect = remember(size, radius, density) {
        if (size.width == 0 || size.height == 0) null else with(density) {
            val shader = RuntimeShader(EdgeRefraction)
            shader.setFloatUniform("panelSize", size.width.toFloat(), size.height.toFloat())
            shader.setFloatUniform("corner", radius.toPx().coerceAtMost(minOf(size.width, size.height) / 2f))
            shader.setFloatUniform("rimWidth", 9.dp.toPx())
            shader.setFloatUniform("strength", 3.dp.toPx())
            RenderEffect.createRuntimeShaderEffect(shader, "backdrop").asComposeRenderEffect()
        }
    }
    return this.onSizeChanged { size = it }.graphicsLayer { renderEffect = effect }
}

// Bend the sample towards the interior along the rounded-rectangle normal.
// The central region keeps the original sample coordinates.
private const val EdgeRefraction = """
    uniform shader backdrop;
    uniform float2 panelSize;
    uniform float corner;
    uniform float rimWidth;
    uniform float strength;

    half4 main(float2 xy) {
        float2 point = xy - panelSize * 0.5;
        float2 core = panelSize * 0.5 - corner;
        float2 delta = point - clamp(point, -core, core);
        float distance = length(delta);
        float bend = strength * smoothstep(corner - rimWidth, corner, distance);
        float2 sampleAt = xy - delta * (bend / max(distance, 0.001));
        return backdrop.eval(sampleAt);
    }
"""
