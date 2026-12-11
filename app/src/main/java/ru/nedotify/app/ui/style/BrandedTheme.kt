package ru.nedotify.app.ui.style

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.accentColor
import ru.nedotify.app.ui.glass
import ru.nedotify.app.ui.tokens.DesignTokens

/**
 * Semantic names over the Branded graphite palette; glass is reserved for floating layers
 * (mini-player, bottom bar, toasts), matte for in-place cards and controls.
 */
internal enum class BrandedSurfaceLevel { Flat, Matte, Raised, Glass }

/** Graphite surface hierarchy for the Branded visual voice, independent of Material You. */
internal fun brandedColorScheme(dark: Boolean, primary: Color, onPrimary: Color): ColorScheme {
    val background = if (dark) Color(0xFF0F1014) else Color(0xFFF3F4F6)
    val surface = if (dark) Color(0xFF17181E) else Color(0xFFFFFFFF)
    val surfaceLow = if (dark) Color(0xFF131419) else Color(0xFFFAFAFC)
    val surfaceRaised = if (dark) Color(0xFF23252E) else Color(0xFFE7E9EE)
    val surfaceHighest = if (dark) Color(0xFF2B2D38) else Color(0xFFDFE2E9)
    val ink = if (dark) Color(0xFFF5F6F8) else Color(0xFF14151A)
    val muted = if (dark) Color(0xFFA2A6B3) else Color(0xFF565A66)
    val outline = if (dark) Color(0xFF3E4250) else Color(0xFF707582)
    val outlineVariant = if (dark) Color(0xFF282A34) else Color(0xFFE0E2E9)
    val container = primary.copy(alpha = if (dark) .22f else .14f).compositeOver(surface)
    val secondary = if (dark) Color(0xFFB3B8C6) else Color(0xFF474C59)
    val tertiary = if (dark) Color(0xFFD1B7C8) else Color(0xFF6B4C62)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = container,
        onPrimaryContainer = ink,
        inversePrimary = accentColor("cyan", !dark),
        secondary = secondary,
        onSecondary = if (dark) Color(0xFF0F1014) else Color.White,
        secondaryContainer = secondary.copy(alpha = .18f).compositeOver(surface),
        onSecondaryContainer = ink,
        tertiary = tertiary,
        onTertiary = if (dark) Color(0xFF0F1014) else Color.White,
        tertiaryContainer = tertiary.copy(alpha = .18f).compositeOver(surface),
        onTertiaryContainer = ink,
        background = background,
        onBackground = ink,
        surface = surface,
        onSurface = ink,
        surfaceVariant = surfaceRaised,
        onSurfaceVariant = muted,
        surfaceTint = primary,
        inverseSurface = if (dark) Color(0xFFECEEF3) else Color(0xFF18191F),
        inverseOnSurface = if (dark) Color(0xFF111216) else Color(0xFFF5F6F8),
        outline = outline,
        outlineVariant = outlineVariant,
        scrim = Color.Black,
        error = if (dark) Color(DesignTokens.Dark.error) else Color(DesignTokens.Light.error),
        onError = if (dark) Color(0xFF690005) else Color.White,
        errorContainer = if (dark) Color(0xFF93000A) else Color(0xFFFFDAD6),
        onErrorContainer = if (dark) Color(0xFFFFDAD6) else Color(0xFF410002),
        surfaceBright = surfaceRaised,
        surfaceDim = background,
        surfaceContainerLowest = background,
        surfaceContainerLow = surfaceLow,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceRaised,
        surfaceContainerHighest = surfaceHighest,
    )
}

/** Subtle neutral contour shared by Branded tiles, banners and playlist cards. */
@Composable
internal fun brandedContourColor(): Color {
    val palette = MaterialTheme.colorScheme
    val dark = palette.background.luminance() < .4f
    return palette.onSurface.copy(alpha = if (dark) .085f else .08f)
}

@Composable
internal fun Modifier.brandedSurface(
    level: BrandedSurfaceLevel,
    radius: Dp = DesignTokens.Radius.medium.dp,
    contour: Boolean = false,
    backgroundColor: Color? = null,
    borderColor: Color? = null,
): Modifier {
    val shape: Shape = RoundedCornerShape(radius)
    val palette = MaterialTheme.colorScheme
    val border = borderColor ?: brandedContourColor()
    return when (level) {
        BrandedSurfaceLevel.Flat -> clip(shape).background(backgroundColor ?: palette.background)
        BrandedSurfaceLevel.Matte -> clip(shape).background(backgroundColor ?: palette.surface)
            .then(if (contour) Modifier.border(1.dp, border, shape) else Modifier)
        BrandedSurfaceLevel.Raised -> clip(shape).background(backgroundColor ?: palette.surfaceContainerHigh)
            .then(if (contour) Modifier.border(1.dp, border, shape) else Modifier)
        BrandedSurfaceLevel.Glass -> glass(radius, frosted = true)
    }
}
