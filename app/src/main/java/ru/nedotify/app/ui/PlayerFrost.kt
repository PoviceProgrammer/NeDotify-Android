package ru.nedotify.app.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.style.rememberBrandedIndication

internal data class PlayerFrostColors(
    val ink: Color,
    val muted: Color,
    val active: Color,
    val lightweight: Boolean,
)

internal val LocalPlayerFrost = compositionLocalOf<PlayerFrostColors?> { null }

@Composable
internal fun PlayerFrostBackdrop(
    artwork: PlayerArtworkPalette?,
    dark: Boolean,
    backdropModifier: Modifier = Modifier,
    blurredArtwork: Bitmap? = null,
    content: @Composable () -> Unit,
) {
    val powerSave = LocalPowerSave.current
    val lightweight = powerSave || !LocalGlass.current
    val reduced = LocalReduceMotion.current
    val duration = if (reduced || lightweight) 0 else 650
    val neutral = if (dark) Color(0xFF202127) else Color(0xFFDADCE1)
    val palette = artwork ?: PlayerArtworkPalette(neutral, neutral, neutral)
    val hasArtwork = artwork != null
    val baseTarget = if (hasArtwork) palette.base.tonedForBackdrop(dark, glow = false) else neutral
    val upperTarget = if (hasArtwork) palette.upper.tonedForBackdrop(dark, glow = true) else neutral
    val lowerTarget = if (hasArtwork) palette.lower.tonedForBackdrop(dark, glow = true) else neutral
    val base by animateColorAsState(baseTarget, tween(duration, easing = LiquidEase), label = "player-base")
    val upper by animateColorAsState(upperTarget, tween(duration, easing = LiquidEase), label = "player-upper")
    val lower by animateColorAsState(lowerTarget, tween(duration, easing = LiquidEase), label = "player-lower")
    val ink = palette.base.mix(if (dark) Color(0xFFFFFDF7) else Color(0xFF191917), .06f)
    val colors = PlayerFrostColors(
        ink = ink,
        muted = ink.copy(alpha = if (dark) .79f else .80f),
        active = palette.base.mix(if (dark) Color(0xFFFFE7AC) else Color(0xFF352A16), .12f),
        lightweight = lightweight,
    )
    val coverLuminance = remember(artwork, dark) {
        if (artwork == null) if (dark) 0f else 1f
        else maxOf(artwork.base.luminance(), artwork.upper.luminance() * .85f, artwork.lower.luminance() * .85f)
    }
    val artworkFilter = remember(dark, coverLuminance) {
        val matrix = ColorMatrix().apply { setToSaturation(if (dark) 1.28f else 1.38f) }
        val values = matrix.values
        val scale = if (dark) {
            lerpFloat(.92f, .50f, ((coverLuminance - .12f) / .78f).coerceIn(0f, 1f))
        } else {
            .53f
        }
        val offset = if (dark) 0f else 255f * .47f
        for (row in 0..2) {
            val baseIndex = row * 5
            values[baseIndex] *= scale
            values[baseIndex + 1] *= scale
            values[baseIndex + 2] *= scale
            values[baseIndex + 4] = offset
        }
        ColorFilter.colorMatrix(matrix)
    }
    val artworkAlpha = if (dark) {
        if (!lightweight) .80f else .62f
    } else {
        if (!lightweight) .86f else .68f
    }
    val scrim = remember(dark, coverLuminance) {
        if (dark) {
            val mid = lerpFloat(.14f, .34f, ((coverLuminance - .15f) / .75f).coerceIn(0f, 1f))
            val top = (mid + .10f).coerceAtMost(.42f)
            val bottom = (mid + .24f).coerceAtMost(.54f)
            Brush.verticalGradient(
                0f to Color(0xFF0A0B0F).copy(alpha = top),
                .45f to Color(0xFF0A0B0F).copy(alpha = mid),
                1f to Color(0xFF0A0B0F).copy(alpha = bottom),
            )
        } else {
            Brush.verticalGradient(
                0f to Color(0xFFFAF9F6).copy(alpha = .12f),
                .45f to Color(0xFFFAF9F6).copy(alpha = .04f),
                1f to Color(0xFFFAF9F6).copy(alpha = .18f),
            )
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().clipToBounds().then(backdropModifier).drawWithCache {
            val background = base
            val lightWash = Brush.radialGradient(
                listOf(upper, upper.copy(alpha = .73f), Color.Transparent),
                center = Offset(size.width * .025f, size.height * .14f),
                radius = maxOf(size.width * .86f, size.height * .54f, 1f),
            )
            val lowerWash = Brush.radialGradient(
                listOf(lower, lower.copy(alpha = .55f), Color.Transparent),
                center = Offset(size.width * .22f, size.height * .83f),
                radius = maxOf(size.width * .80f, size.height * .40f, 1f),
            )
            onDrawBehind {
                drawRect(background)
                if (!powerSave && hasArtwork) {
                    drawRect(lightWash)
                    drawRect(lowerWash)
                }
            }
        }) {
            val visibleBitmap = if (!powerSave && hasArtwork) blurredArtwork else null
            Crossfade(
                visibleBitmap,
                Modifier.fillMaxSize(),
                animationSpec = tween(if (reduced || lightweight) 0 else 420, easing = LiquidEase),
                label = "player-cover-backdrop",
            ) { bitmap ->
                val image = remember(bitmap) { bitmap?.asImageBitmap() }
                if (image != null) {
                    val baseModifier = Modifier.fillMaxSize().graphicsLayer {
                        scaleX = 1.12f
                        scaleY = 1.12f
                    }
                    val extraBlur = LocalGlassStyle.current.backgroundBlurPx
                    val blurredModifier = if (!lightweight) {
                        baseModifier.blur((13 + extraBlur).dp, BlurredEdgeTreatment.Rectangle)
                    } else if (extraBlur > 0 && !powerSave && !reduced) {
                        baseModifier.blur(extraBlur.dp, BlurredEdgeTreatment.Rectangle)
                    } else {
                        baseModifier
                    }
                    Image(
                        image,
                        null,
                        blurredModifier,
                        contentScale = ContentScale.Crop,
                        alpha = artworkAlpha,
                        colorFilter = artworkFilter,
                        filterQuality = FilterQuality.Medium,
                    )
                }
            }
            if (!powerSave && visibleBitmap != null) {
                Box(Modifier.fillMaxSize().background(scrim))
            }
        }
        CompositionLocalProvider(LocalPlayerFrost provides colors, content = content)
    }
}

private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction

internal fun Color.tonedForBackdrop(dark: Boolean, glow: Boolean): Color {
    val srgb = convert(ColorSpaces.Srgb)
    val hsv = FloatArray(3)
    AndroidColor.colorToHSV(srgb.toArgb(), hsv)
    val saturated = hsv[1] >= .06f
    val saturation = if (!saturated) hsv[1] else if (dark) {
        (hsv[1] * 1.18f).coerceIn(.16f, .88f)
    } else {
        (hsv[1] * .68f).coerceIn(.22f, .58f)
    }
    val value = if (dark) {
        if (!saturated) {
            if (glow) hsv[2].coerceIn(.18f, .30f) else hsv[2].coerceIn(.14f, .24f)
        } else {
            if (glow) hsv[2].coerceIn(.28f, .52f) else hsv[2].coerceIn(.20f, .40f)
        }
    } else {
        if (!saturated) {
            if (glow) hsv[2].coerceIn(.84f, .94f) else hsv[2].coerceIn(.78f, .88f)
        } else {
            if (glow) hsv[2].coerceIn(.84f, .94f) else hsv[2].coerceIn(.80f, .90f)
        }
    }
    var result = Color.hsv(hsv[0], saturation, value)
    if (!dark) {
        var guard = 0
        while (result.luminance() < .34f && guard < 4) {
            result = lerp(result, Color(0xFFFCFCFA), .22f)
            guard++
        }
    }
    return result
}

internal fun Color.mix(anchor: Color, strength: Float): Color {
    val sample = convert(ColorSpaces.Srgb)
    return Color(
        anchor.red + (sample.red - anchor.red) * strength,
        anchor.green + (sample.green - anchor.green) * strength,
        anchor.blue + (sample.blue - anchor.blue) * strength,
    )
}

@Composable
internal fun Modifier.playerPress(
    enabled: Boolean = true,
    selected: Boolean? = null,
    onClick: () -> Unit,
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val indication = rememberBrandedIndication()
    return if (selected == null) clickable(interaction, indication, enabled, role = Role.Button, onClick = onClick)
    else toggleable(selected, interaction, indication, enabled, Role.Checkbox) { onClick() }
}

@Composable
internal fun BrandedPlayerIconButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    selected: Boolean? = null,
    active: Boolean = selected == true,
    stateLabel: String? = null,
    content: @Composable () -> Unit,
) {
    val colors = checkNotNull(LocalPlayerFrost.current)
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).playerPress(enabled, selected, onClick).semantics {
            if (stateLabel != null) stateDescription = stateLabel
        },
        contentAlignment = Alignment.Center,
    ) {
        val tint = if (!enabled) colors.ink.copy(alpha = .38f) else if (active) colors.active else colors.ink
        CompositionLocalProvider(LocalContentColor provides tint, content = content)
    }
}
