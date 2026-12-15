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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.accentColor
import ru.nedotify.app.ui.glass
import ru.nedotify.app.ui.tokens.DesignTokens

/**
 * Semantic names over the Branded palette; glass is reserved for floating layers
 * (mini-player, bottom bar, toasts), matte for in-place cards and controls.
 */
internal enum class BrandedSurfaceLevel { Flat, Matte, Raised, Glass }

/**
 * Branded surface hierarchy. Chromatic themes pass [surfaceTint] so the entire
 * background/card/control surface hierarchy harmonizes with the chosen theme
 * (e.g. deep burgundy/pastel blush for Floral, deep forest/pastel mint for Mint),
 * while Neutral/System keep graphite and AMOLED uses pitch black in dark mode.
 */
internal fun brandedColorScheme(
    dark: Boolean,
    primary: Color,
    onPrimary: Color,
    amoled: Boolean = false,
    surfaceTint: Color? = null,
): ColorScheme {
    fun tinted(base: Color, amount: Float): Color =
        if (surfaceTint != null && !amoled) lerp(base, surfaceTint, amount) else base

    val background = when {
        dark && amoled -> Color(0xFF000000)
        dark -> tinted(Color(0xFF0F1014), 0.09f)
        else -> tinted(Color(0xFFFDFDFE), 0.055f).let { if (surfaceTint == null) Color(0xFFF3F4F6) else it }
    }
    val surfaceLow = when {
        dark && amoled -> Color(0xFF070709)
        dark -> tinted(Color(0xFF131419), 0.115f)
        else -> tinted(Color(0xFFFAFBFD), 0.085f).let { if (surfaceTint == null) Color(0xFFFAFAFC) else it }
    }
    val surface = when {
        dark && amoled -> Color(0xFF0C0C10)
        dark -> tinted(Color(0xFF17181E), 0.145f)
        else -> tinted(Color(0xFFF7F8FA), 0.125f).let { if (surfaceTint == null) Color(0xFFFFFFFF) else it }
    }
    val surfaceRaised = when {
        dark && amoled -> Color(0xFF17171E)
        dark -> tinted(Color(0xFF23252E), 0.19f)
        else -> tinted(Color(0xFFECEEF2), 0.18f).let { if (surfaceTint == null) Color(0xFFE7E9EE) else it }
    }
    val surfaceHighest = when {
        dark && amoled -> Color(0xFF22222B)
        dark -> tinted(Color(0xFF2B2D38), 0.23f)
        else -> tinted(Color(0xFFE1E4EA), 0.23f).let { if (surfaceTint == null) Color(0xFFDFE2E9) else it }
    }
    val ink = if (dark) tinted(Color(0xFFF5F6F8), 0.04f) else tinted(Color(0xFF14151A), 0.06f)
    // The dark muted ink keeps >= 4.5:1 contrast on every chromatic surfaceContainerHigh tint.
    val muted = if (dark) tinted(Color(0xFFB0B4C0), 0.13f) else tinted(Color(0xFF565A66), 0.12f)
    val outline = when {
        dark && amoled -> Color(0xFF34343F)
        dark -> tinted(Color(0xFF3E4250), 0.24f)
        else -> tinted(Color(0xFF707582), 0.18f)
    }
    val outlineVariant = when {
        dark && amoled -> Color(0xFF1D1D24)
        dark -> tinted(Color(0xFF282A34), 0.20f)
        else -> tinted(Color(0xFFE0E2E9), 0.20f)
    }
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
