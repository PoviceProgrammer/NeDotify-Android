package ru.nedotify.app.ui.style

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.glass
import ru.nedotify.app.ui.tokens.DesignTokens

/**
 * Semantic names over the existing palette; the kit invents no colours of its own.
 * Glass is reserved for floating layers (toasts), matte for in-place controls.
 */
internal enum class BrandedSurfaceLevel { Flat, Matte, Raised, Glass }

@Composable
internal fun Modifier.brandedSurface(
    level: BrandedSurfaceLevel,
    radius: Dp = DesignTokens.Radius.medium.dp,
    contour: Boolean = false,
): Modifier {
    val shape: Shape = RoundedCornerShape(radius)
    val palette = MaterialTheme.colorScheme
    return when (level) {
        BrandedSurfaceLevel.Flat -> clip(shape).background(palette.background)
        BrandedSurfaceLevel.Matte -> clip(shape).background(palette.surface)
            .then(if (contour) Modifier.border(1.dp, palette.outlineVariant, shape) else Modifier)
        BrandedSurfaceLevel.Raised -> clip(shape).background(palette.surfaceContainerHigh)
        BrandedSurfaceLevel.Glass -> glass(radius, frosted = true)
    }
}
