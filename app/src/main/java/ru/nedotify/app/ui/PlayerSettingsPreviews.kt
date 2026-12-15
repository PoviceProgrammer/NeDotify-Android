package ru.nedotify.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import ru.nedotify.app.data.PlayerBackgroundStyle
import ru.nedotify.app.data.PlayerPlayButtonShape
import ru.nedotify.app.data.PlayerQueueStyle
import ru.nedotify.app.data.PlayerSeekBarStyle
import ru.nedotify.app.data.PlayerStyle
import ru.nedotify.app.data.PlayerTitleAlignment

/**
 * Miniature layout thumbnail for Section 1 («Стиль плеера»).
 */
@Composable
internal fun PlayerStyleThumbnail(
    style: PlayerStyle,
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val cardBg = if (isDark) colors.surfaceContainerHighest else Color.White.copy(alpha = 0.88f)
    val artColor = if (selected) {
        if (isDark) lerp(colors.primary, colors.onSurface, 0.35f) else colors.onSurface.copy(alpha = 0.78f)
    } else {
        colors.onSurfaceVariant.copy(alpha = if (isDark) 0.52f else 0.48f)
    }
    val lineStrong = colors.onSurfaceVariant.copy(alpha = if (selected) 0.55f else 0.34f)
    val lineSoft = colors.onSurfaceVariant.copy(alpha = if (selected) 0.30f else 0.20f)
    val shape = RoundedCornerShape(12.dp)

    Box(
        modifier
            .size(width = 48.dp, height = 64.dp)
            .clip(shape)
            .background(cardBg)
            .border(
                width = if (selected) 1.dp else 0.5.dp,
                color = if (selected) colors.primary.copy(alpha = 0.38f) else colors.outlineVariant.copy(alpha = 0.45f),
                shape = shape,
            ),
    ) {
        when (style) {
            PlayerStyle.STANDARD -> {
                Column(
                    Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .size(29.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(artColor),
                    )
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.width(24.dp).height(3.dp).clip(CircleShape).background(lineStrong))
                    Spacer(Modifier.height(3.dp))
                    Box(Modifier.width(15.dp).height(2.5.dp).clip(CircleShape).background(lineSoft))
                    Spacer(Modifier.height(5.dp))
                    Box(Modifier.fillMaxWidth().height(2.dp).clip(CircleShape).background(lineSoft))
                }
            }

            PlayerStyle.VINYL -> {
                Column(
                    Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Canvas(Modifier.size(30.dp)) {
                        val radius = size.minDimension / 2f
                        drawCircle(artColor, radius = radius)
                        drawCircle(
                            color = cardBg.copy(alpha = 0.22f),
                            radius = radius * 0.72f,
                            style = Stroke(width = 0.9.dp.toPx()),
                        )
                        drawCircle(cardBg, radius = radius * 0.22f)
                    }
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.width(24.dp).height(3.dp).clip(CircleShape).background(lineStrong))
                    Spacer(Modifier.height(3.dp))
                    Box(Modifier.width(15.dp).height(2.5.dp).clip(CircleShape).background(lineSoft))
                    Spacer(Modifier.height(5.dp))
                    Box(Modifier.fillMaxWidth().height(2.dp).clip(CircleShape).background(lineSoft))
                }
            }

            PlayerStyle.LARGE -> {
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(0.58f)
                            .background(
                                Brush.verticalGradient(
                                    0f to artColor,
                                    0.64f to artColor.copy(alpha = 0.80f),
                                    1f to cardBg,
                                ),
                            ),
                    )
                    Column(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.width(24.dp).height(3.dp).clip(CircleShape).background(lineStrong))
                        Spacer(Modifier.height(3.dp))
                        Box(Modifier.width(15.dp).height(2.5.dp).clip(CircleShape).background(lineSoft))
                        Spacer(Modifier.height(5.dp))
                        Box(Modifier.fillMaxWidth().height(2.dp).clip(CircleShape).background(lineSoft))
                    }
                }
            }
        }
    }
}

/**
 * Miniature backdrop thumbnail for Section 2 («Фон плеера»).
 */
@Composable
internal fun PlayerBackgroundThumbnail(
    style: PlayerBackgroundStyle,
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val baseBg = if (isDark) colors.surfaceContainerHighest else Color.White.copy(alpha = 0.90f)
    val accentTone = if (isDark) {
        lerp(colors.surfaceContainerHighest, colors.primary, 0.42f)
    } else {
        lerp(Color(0xFF9EA69F), colors.primary, 0.25f)
    }
    val secondaryTone = if (isDark) {
        lerp(colors.surfaceContainerHighest, colors.tertiary, 0.45f)
    } else {
        lerp(Color(0xFFC5CCC6), colors.tertiary, 0.22f)
    }
    val coverSilhouette = if (selected) {
        colors.onSurface.copy(alpha = if (isDark) 0.50f else 0.34f)
    } else {
        colors.onSurfaceVariant.copy(alpha = if (isDark) 0.36f else 0.26f)
    }
    val barSilhouette = colors.onSurface.copy(alpha = if (selected) 0.52f else 0.32f)
    val shape = RoundedCornerShape(12.dp)

    Box(
        modifier
            .size(width = 48.dp, height = 64.dp)
            .clip(shape)
            .background(baseBg)
            .border(
                width = if (selected) 1.dp else 0.5.dp,
                color = if (selected) colors.primary.copy(alpha = 0.42f) else colors.outlineVariant.copy(alpha = 0.45f),
                shape = shape,
            ),
    ) {
        when (style) {
            PlayerBackgroundStyle.NONE -> Unit

            PlayerBackgroundStyle.TINT -> {
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to accentTone.copy(alpha = 0.92f),
                            0.55f to accentTone.copy(alpha = 0.38f),
                            1f to baseBg,
                        ),
                    ),
                )
            }

            PlayerBackgroundStyle.BLENDED -> {
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.linearGradient(
                            colors = listOf(
                                accentTone.copy(alpha = 0.92f),
                                baseBg,
                                secondaryTone.copy(alpha = 0.88f),
                            ),
                            start = Offset(0f, 0f),
                            end = Offset(140f, 180f),
                        ),
                    ),
                )
            }

            PlayerBackgroundStyle.COVER -> {
                Canvas(Modifier.fillMaxSize()) {
                    drawRect(accentTone.copy(alpha = 0.82f))
                    drawCircle(
                        color = secondaryTone.copy(alpha = 0.65f),
                        radius = size.width * 0.52f,
                        center = Offset(size.width * 0.14f, size.height * 0.26f),
                    )
                    drawCircle(
                        color = baseBg.copy(alpha = 0.55f),
                        radius = size.width * 0.44f,
                        center = Offset(size.width * 0.90f, size.height * 0.72f),
                    )
                    drawRect(Color.Black.copy(alpha = if (isDark) 0.28f else 0.14f))
                }
            }

            PlayerBackgroundStyle.COLOR -> {
                Box(Modifier.fillMaxSize().background(accentTone.copy(alpha = 0.58f)))
            }
        }

        if (style != PlayerBackgroundStyle.COVER) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp)
                    .size(20.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(coverSilhouette),
            )
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp)
                    .width(22.dp)
                    .height(3.dp)
                    .clip(CircleShape)
                    .background(barSilhouette),
            )
        }
    }
}

/**
 * Preview for Queue style («Очередь») used both in the settings row chip and Bottom Sheet cards.
 */
@Composable
internal fun QueueStylePreview(
    style: PlayerQueueStyle,
    active: Boolean,
    compactChip: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val ink = if (active) colors.onSurface else colors.onSurfaceVariant
    val strong = ink.copy(alpha = if (active) 0.78f else 0.56f)
    val muted = ink.copy(alpha = if (active) 0.28f else 0.18f)

    when (style) {
        PlayerQueueStyle.COMPACT -> {
            // Compact next-track pill with mini artwork and single track label line
            val pillHeight = if (compactChip) 20.dp else 30.dp
            val thumbSize = if (compactChip) 12.dp else 18.dp
            val padH = if (compactChip) 6.dp else 12.dp
            Box(modifier, contentAlignment = Alignment.Center) {
                Row(
                    Modifier
                        .height(pillHeight)
                        .clip(CircleShape)
                        .background(muted)
                        .padding(horizontal = padH),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (compactChip) 5.dp else 8.dp),
                ) {
                    Box(
                        Modifier
                            .size(thumbSize)
                            .clip(RoundedCornerShape(if (compactChip) 3.dp else 5.dp))
                            .background(strong),
                    )
                    Box(
                        Modifier
                            .width(if (compactChip) 30.dp else 96.dp)
                            .height(if (compactChip) 3.dp else 4.5.dp)
                            .clip(CircleShape)
                            .background(strong),
                    )
                }
            }
        }

        PlayerQueueStyle.EXPANDED -> {
            // Expanded multi-row list of upcoming tracks with mini artworks and title/artist lines
            val rows = if (compactChip) 2 else 2
            val thumbSize = if (compactChip) 10.dp else 16.dp
            val gap = if (compactChip) 4.dp else 8.dp
            Column(
                modifier = modifier.padding(horizontal = if (compactChip) 10.dp else 18.dp),
                verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
                horizontalAlignment = Alignment.Start,
            ) {
                repeat(rows) { index ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (compactChip) 6.dp else 10.dp),
                    ) {
                        Box(
                            Modifier
                                .size(thumbSize)
                                .clip(RoundedCornerShape(if (compactChip) 3.dp else 4.dp))
                                .background(muted),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(if (compactChip) 2.dp else 4.dp)) {
                            Box(
                                Modifier
                                    .width(if (compactChip) (32 - index * 5).dp else (78 - index * 12).dp)
                                    .height(if (compactChip) 2.5.dp else 4.dp)
                                    .clip(CircleShape)
                                    .background(strong),
                            )
                            Box(
                                Modifier
                                    .width(if (compactChip) (20 - index * 3).dp else (46 - index * 6).dp)
                                    .height(if (compactChip) 2.dp else 3.dp)
                                    .clip(CircleShape)
                                    .background(muted),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Preview for Title Alignment («Заголовок») used in row chip and Bottom Sheet cards.
 */
@Composable
internal fun TitleAlignmentPreview(
    alignment: PlayerTitleAlignment,
    active: Boolean,
    compactChip: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val ink = if (active) colors.onSurface else colors.onSurfaceVariant
    val primaryBar = ink.copy(alpha = if (active) 0.76f else 0.48f)
    val secondaryBar = ink.copy(alpha = if (active) 0.38f else 0.24f)

    val horizontalAlign = when (alignment) {
        PlayerTitleAlignment.START -> Alignment.Start
        PlayerTitleAlignment.CENTER -> Alignment.CenterHorizontally
        PlayerTitleAlignment.END -> Alignment.End
    }

    Column(
        modifier = modifier.padding(horizontal = if (compactChip) 12.dp else 20.dp),
        horizontalAlignment = horizontalAlign,
        verticalArrangement = Arrangement.spacedBy(if (compactChip) 4.dp else 6.dp, Alignment.CenterVertically),
    ) {
        Box(
            Modifier
                .width(if (compactChip) 30.dp else 56.dp)
                .height(if (compactChip) 3.5.dp else 5.dp)
                .clip(CircleShape)
                .background(primaryBar),
        )
        Box(
            Modifier
                .width(if (compactChip) 18.dp else 34.dp)
                .height(if (compactChip) 2.5.dp else 4.dp)
                .clip(CircleShape)
                .background(secondaryBar),
        )
    }
}

/**
 * Live looped mini-animation preview for SeekBar style («Ползунок») used in both
 * the settings row chip and Bottom Sheet cards.
 * Reads [animationClock] strictly inside Canvas draw scope for 60/120 FPS zero-recomposition rendering.
 */
@Composable
internal fun SeekBarStylePreview(
    style: PlayerSeekBarStyle,
    active: Boolean,
    compactChip: Boolean,
    modifier: Modifier = Modifier,
    animationClock: State<Float>? = null,
    animate: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val reduced = LocalReduceMotion.current
    val powerSave = LocalPowerSave.current
    val animated = animate && !reduced && !powerSave
    val clock = animationClock ?: rememberSeekBarAnimationClock(
        active = animated,
        label = "seekbar-chip-preview-${style.storageKey}",
    )
    val paths = remember { SeekBarPathPool() }

    val fill = if (active) {
        if (isDark) colors.primary else colors.onSurface.copy(alpha = 0.85f)
    } else {
        colors.onSurfaceVariant.copy(alpha = 0.65f)
    }
    val track = colors.onSurfaceVariant.copy(alpha = if (active) 0.26f else 0.20f)
    val thumb = if (style == PlayerSeekBarStyle.THIN || style == PlayerSeekBarStyle.SMOOTH) {
        if (isDark) Color(0xFFFFFDF7) else Color.White
    } else {
        fill
    }

    val spec = remember(style, fill, track, thumb) {
        PlayerSeekBarVisualSpec(
            style = style,
            progress = { 0.46f },
            scrubbing = false,
            playing = true,
            enabled = true,
            rtl = false,
            fillColor = fill,
            trackColor = track,
            thumbColor = thumb,
        )
    }

    Canvas(modifier.padding(horizontal = if (compactChip) 8.dp else 18.dp)) {
        val cycle = clock.value
        val motion = previewMotionForStyle(style = style, cycle = cycle, animated = animated)
        drawPlayerSeekBar(
            spec = spec,
            progress = motion.progress,
            scrubFactor = motion.scrubFactor,
            playEnergy = motion.playEnergy,
            cycle = cycle,
            paths = paths,
            compactPreview = compactChip,
        )
    }
}

/**
 * Preview for Play Button shape («Кнопка воспроизведения») used in row chip and Bottom Sheet cards.
 */
@Composable
internal fun PlayButtonShapePreview(
    shape: PlayerPlayButtonShape,
    active: Boolean,
    compactChip: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val containerFill = if (active) {
        if (isDark) colors.primary else colors.onSurface.copy(alpha = 0.82f)
    } else {
        colors.onSurfaceVariant.copy(alpha = 0.58f)
    }
    val glyphOnContainer = if (isDark) colors.onPrimary else Color.White
    val cleanGlyphTint = if (active) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.72f)
    val boxSize = if (compactChip) 24.dp else 36.dp
    val iconSize = if (compactChip) 14.dp else 20.dp

    Box(modifier, contentAlignment = Alignment.Center) {
        when (shape) {
            PlayerPlayButtonShape.CIRCLE -> {
                Box(
                    Modifier.size(boxSize).clip(CircleShape).background(containerFill),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedIcon(LiquidIcons.Play, null, Modifier.size(iconSize), tint = glyphOnContainer)
                }
            }

            PlayerPlayButtonShape.SQUARE -> {
                Box(
                    Modifier
                        .size(boxSize)
                        .clip(RoundedCornerShape(if (compactChip) 7.dp else 11.dp))
                        .background(containerFill),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedIcon(LiquidIcons.Play, null, Modifier.size(iconSize), tint = glyphOnContainer)
                }
            }

            PlayerPlayButtonShape.CLEAN -> {
                AnimatedIcon(
                    LiquidIcons.Play,
                    null,
                    Modifier.size(if (compactChip) 18.dp else 26.dp),
                    tint = cleanGlyphTint,
                )
            }
        }
    }
}
