package ru.nedotify.app.ui

import androidx.annotation.FontRes
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import ru.nedotify.app.R
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle

@OptIn(ExperimentalTextApi::class)
private fun bundledFont(@FontRes resource: Int, vararg weights: Int): FontFamily =
    FontFamily(weights.map { weight ->
        Font(resource, weight = FontWeight(weight),
            variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
    })

private val inter = bundledFont(R.font.soneth_inter, 400, 500, 600, 700, 800, 900)
private val unbounded = bundledFont(R.font.soneth_unbounded, 500, 600, 700, 800, 900)

private fun sonethStyle(family: FontFamily, size: Int, leading: Int, weight: FontWeight, tracking: Float = 0f) =
    TextStyle(fontFamily = family, fontSize = size.sp, lineHeight = leading.sp, fontWeight = weight,
        letterSpacing = tracking.sp, fontSynthesis = FontSynthesis.None)

internal val sonethTypography = sonethTypographyFor("default", 16)

internal fun sonethTypographyFor(fontFamily: String, fontSizeSp: Int): Typography {
    val scale = (fontSizeSp.coerceIn(13, 20) / 16f)
    val (displayFamily, bodyFamily) = when (fontFamily) {
        "inter" -> inter to inter
        "system" -> FontFamily.SansSerif to FontFamily.SansSerif
        "serif" -> FontFamily.Serif to FontFamily.Serif
        "mono" -> FontFamily.Monospace to FontFamily.Monospace
        else -> unbounded to inter
    }
    fun scaled(family: FontFamily, size: Int, leading: Int, weight: FontWeight, tracking: Float = 0f) = TextStyle(
        fontFamily = family,
        fontSize = (size * scale).sp,
        lineHeight = (leading * scale).sp,
        fontWeight = weight,
        letterSpacing = tracking.sp,
        fontSynthesis = FontSynthesis.None,
    )
    return Typography(
        displayLarge = scaled(displayFamily, 36, 44, FontWeight.Bold, -.65f),
        displayMedium = scaled(displayFamily, 32, 39, FontWeight.Bold, -.55f),
        displaySmall = scaled(displayFamily, 28, 35, FontWeight.ExtraBold, -.5f),
        headlineLarge = scaled(displayFamily, 26, 34, FontWeight.Bold, -.45f),
        headlineMedium = scaled(displayFamily, 23, 30, FontWeight.Bold, -.35f),
        headlineSmall = scaled(displayFamily, 20, 27, FontWeight.Bold, -.25f),
        titleLarge = scaled(bodyFamily, 24, 30, FontWeight.SemiBold, -.35f),
        titleMedium = scaled(bodyFamily, 16, 23, FontWeight.SemiBold, -.15f),
        titleSmall = scaled(bodyFamily, 14, 20, FontWeight.SemiBold, -.1f),
        bodyLarge = scaled(bodyFamily, 16, 24, FontWeight.Normal),
        bodyMedium = scaled(bodyFamily, 16, 23, FontWeight.Normal),
        bodySmall = scaled(bodyFamily, 14, 20, FontWeight.Normal, .05f),
        labelLarge = scaled(bodyFamily, 14, 20, FontWeight.Medium),
        labelMedium = scaled(bodyFamily, 12, 16, FontWeight.Medium, .1f),
        labelSmall = scaled(bodyFamily, 12, 16, FontWeight.Medium, .1f),
    )
}

@Composable
internal fun sonethWordmark(classic: TextStyle): TextStyle =
    if (LocalUiStyle.current == UiStyle.Branded) sonethTypography.displaySmall else classic

@Composable
internal fun sonethCardTitle(size: TextUnit, leading: TextUnit): TextStyle =
    if (LocalUiStyle.current == UiStyle.Branded) MaterialTheme.typography.titleSmall.copy(fontSize = size, lineHeight = leading)
    else TextStyle(fontSize = size, lineHeight = leading, fontWeight = FontWeight.Bold)

@Composable
internal fun sonethReadout(reference: TextStyle): TextStyle =
    if (LocalUiStyle.current == UiStyle.Branded) {
        reference.copy(fontFamily = inter, fontWeight = FontWeight.Medium, letterSpacing = 0.sp,
            fontFeatureSettings = "tnum")
    } else reference

@Composable
internal fun sonethLyricsStyle(size: TextUnit, leading: TextUnit, synced: Boolean): TextStyle {
    if (LocalUiStyle.current == UiStyle.Branded) {
        return MaterialTheme.typography.bodyLarge.copy(fontSize = size, lineHeight = leading,
            fontWeight = FontWeight.Bold, letterSpacing = (-.2).sp)
    }
    val typography = MaterialTheme.typography
    return (if (synced) typography.headlineMedium else typography.bodyLarge).copy(
        fontSize = size, lineHeight = leading, fontWeight = if (synced) FontWeight.SemiBold else FontWeight.Medium,
        letterSpacing = if (synced) (-.4).sp else TextUnit.Unspecified,
    )
}

@Composable
internal fun sonethHeadingAutoSize(maxSize: TextUnit, minSize: TextUnit = 18.sp): TextAutoSize? =
    if (LocalUiStyle.current == UiStyle.Branded && maxSize > minSize) {
        remember(minSize, maxSize) { TextAutoSize.StepBased(minSize, maxSize, 1.sp) }
    } else null

