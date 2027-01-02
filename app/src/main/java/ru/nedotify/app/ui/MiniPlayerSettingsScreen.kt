package ru.nedotify.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ru.nedotify.app.data.MiniPlayerBackground
import ru.nedotify.app.data.MiniPlayerConfig
import ru.nedotify.app.data.MiniPlayerCornerRadius
import ru.nedotify.app.data.MiniPlayerCoverShape
import ru.nedotify.app.data.MiniPlayerOverrides
import ru.nedotify.app.data.MiniPlayerProgressIndicator
import ru.nedotify.app.data.MiniPlayerStyle
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.state.SettingsViewModel
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.rememberBrandedIndication
import ru.nedotify.app.ui.tokens.DesignTokens

internal const val MINI_PLAYER_CARD_TRANSITION_MS = DesignTokens.MotionBranded.screen
internal const val MINI_PLAYER_SCRIM_FADE_MS = 250
internal const val MINI_PLAYER_SCRIM_TARGET_ALPHA = 0.45f
// Kept temporarily for MiniPlayerConfigTest.kt:465; sheet dismissal starts immediately with no delay.
internal const val MINI_PLAYER_SHEET_DISMISS_DELAY_MS = 150L
internal const val MINI_PLAYER_CARD_PRESS_SCALE = 0.975f

/**
 * Активная шторка параметра мини-плеера.
 */
internal enum class MiniPlayerSettingsSheet {
    BACKGROUND,
    COVER_SHAPE,
    CORNER_RADIUS,
    PROGRESS_INDICATOR,
}

/**
 * При выборе «Кольцо на обложке» при скрытой обложке автоматически возвращает круглую обложку,
 * чтобы индикатор прогресса был виден пользователю.
 */
internal fun applyProgressIndicatorSelection(
    config: MiniPlayerConfig,
    indicator: MiniPlayerProgressIndicator,
): MiniPlayerConfig =
    if (indicator == MiniPlayerProgressIndicator.COVER_RING && config.coverShape == MiniPlayerCoverShape.HIDDEN) {
        config.copy(
            progressIndicator = indicator,
            coverShape = MiniPlayerCoverShape.CIRCLE,
        )
    } else {
        config.copy(progressIndicator = indicator)
    }

/**
 * При скрытии обложки, если активен индикатор «Кольцо на обложке»,
 * автоматически сбрасывает индикатор прогресса в «Нет», избегая противоречивого состояния настроек.
 */
internal fun applyCoverShapeSelection(
    config: MiniPlayerConfig,
    shape: MiniPlayerCoverShape,
): MiniPlayerConfig =
    if (shape == MiniPlayerCoverShape.HIDDEN && config.progressIndicator == MiniPlayerProgressIndicator.COVER_RING) {
        config.copy(
            coverShape = shape,
            progressIndicator = MiniPlayerProgressIndicator.NONE,
        )
    } else {
        config.copy(coverShape = shape)
    }

/**
 * Формирует overrides для карточки варианта индикатора прогресса в шторке.
 * Если обложка скрыта, в превью «Кольцо на обложке» временно показывается круглая обложка для наглядности.
 */
internal fun progressIndicatorSheetOverrides(
    config: MiniPlayerConfig,
    option: MiniPlayerProgressIndicator,
): MiniPlayerOverrides =
    if (option == MiniPlayerProgressIndicator.COVER_RING && config.coverShape == MiniPlayerCoverShape.HIDDEN) {
        MiniPlayerOverrides(
            progressIndicator = option,
            coverShape = MiniPlayerCoverShape.CIRCLE,
        )
    } else {
        MiniPlayerOverrides(progressIndicator = option)
    }

@Composable
internal fun MiniPlayerSettingsScreen(
    settings: SettingsViewModel,
    playback: PlaybackConnection?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val config by settings.miniPlayerConfig.collectAsStateWithLifecycle()
    val appearance by settings.appearance.collectAsStateWithLifecycle()
    val previewState = rememberMiniPlayerPreviewState(playback)
    var activeSheet by rememberSaveable { mutableStateOf<MiniPlayerSettingsSheet?>(null) }

    MiniPlayerSettingsContent(
        config = config,
        previewState = previewState,
        activeSheet = activeSheet,
        onBack = onBack,
        onSelectStyle = settings::miniPlayerStyle,
        onSelectBackground = settings::miniPlayerBackground,
        onSelectCoverShape = { shape ->
            settings.updateMiniPlayerConfig { applyCoverShapeSelection(it, shape) }
        },
        onSelectCornerRadius = settings::miniPlayerCornerRadius,
        onSelectProgressIndicator = { indicator ->
            settings.updateMiniPlayerConfig { applyProgressIndicatorSelection(it, indicator) }
        },
        onOpenSheet = { activeSheet = it },
        onDismissSheet = { activeSheet = null },
        modifier = modifier,
        miniPlayerScrub = appearance.miniPlayerScrub,
        onMiniPlayerScrub = settings::miniPlayerScrub,
    )
}

@Composable
internal fun MiniPlayerSettingsContent(
    config: MiniPlayerConfig,
    previewState: MiniPlayerPreviewState,
    activeSheet: MiniPlayerSettingsSheet?,
    onBack: () -> Unit,
    onSelectStyle: (MiniPlayerStyle) -> Unit,
    onSelectBackground: (MiniPlayerBackground) -> Unit,
    onSelectCoverShape: (MiniPlayerCoverShape) -> Unit,
    onSelectCornerRadius: (MiniPlayerCornerRadius) -> Unit,
    onSelectProgressIndicator: (MiniPlayerProgressIndicator) -> Unit,
    onOpenSheet: (MiniPlayerSettingsSheet) -> Unit,
    onDismissSheet: () -> Unit,
    modifier: Modifier = Modifier,
    miniPlayerScrub: Boolean = true,
    onMiniPlayerScrub: ((Boolean) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val bottomPadding = chromeBottomPadding()

    fun tapHaptic() = haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .testTag("mini-player-settings-screen"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MiniPlayerSettingsTopBar(
            onBack = onBack,
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )

        LazyColumn(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .weight(1f)
                .fillMaxWidth()
                .testTag("mini-player-settings-list"),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 28.dp + bottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            item(key = "section-style") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = "Стиль",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = colors.onBackground,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "Предпросмотр текущего трека в разных стилях",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 13.5.sp,
                                lineHeight = 18.sp,
                            ),
                            color = colors.onSurfaceVariant,
                        )
                    }

                    CompositionLocalProvider(
                        LocalChromeContentVisible provides (LocalChromeContentVisible.current && activeSheet == null),
                    ) {
                        MiniPlayerStyleGrid(
                            config = config,
                            previewState = previewState,
                            onSelectStyle = { style ->
                                if (style != config.style) tapHaptic()
                                onSelectStyle(style)
                            },
                        )
                    }
                }
            }

            item(key = "section-parameters") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Параметры",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = colors.onBackground,
                        modifier = Modifier.semantics { heading() },
                    )

                    MiniPlayerParametersCard(
                        config = config,
                        activeSheet = activeSheet,
                        onOpenSheet = { sheet ->
                            tapHaptic()
                            onOpenSheet(sheet)
                        },
                    )
                }
            }
            if (onMiniPlayerScrub != null) {
                item(key = "section-gestures") {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AppearanceSectionHeader("Жесты и управление")
                        AppearanceSectionCard {
                            AppearanceToggleRow(
                                title = "Перемотка свайпом по полоске",
                                subtitle = "Удерживайте палец 0,5 с на полоске прогресса мини-плеера, затем проведите. Быстрый свайп переключает трек.",
                                checked = miniPlayerScrub,
                                onCheckedChange = onMiniPlayerScrub,
                                modifier = Modifier.testTag("mini-player-scrub-switch"),
                            )
                        }
                    }
                }
            }
        }
    }

    MiniPlayerParameterSheets(
        activeSheet = activeSheet,
        config = config,
        previewState = previewState,
        onSelectBackground = onSelectBackground,
        onSelectCoverShape = onSelectCoverShape,
        onSelectCornerRadius = onSelectCornerRadius,
        onSelectProgressIndicator = onSelectProgressIndicator,
        onValueChanged = ::tapHaptic,
        onDismiss = onDismissSheet,
    )
}

@Composable
internal fun MiniPlayerParameterSheets(
    activeSheet: MiniPlayerSettingsSheet?,
    config: MiniPlayerConfig,
    previewState: MiniPlayerPreviewState,
    onSelectBackground: (MiniPlayerBackground) -> Unit,
    onSelectCoverShape: (MiniPlayerCoverShape) -> Unit,
    onSelectCornerRadius: (MiniPlayerCornerRadius) -> Unit,
    onSelectProgressIndicator: (MiniPlayerProgressIndicator) -> Unit,
    onValueChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    activeSheet?.let { sheet ->
        when (sheet) {
            MiniPlayerSettingsSheet.BACKGROUND -> MiniPlayerSheetHost(
                title = "Фон мини-плеера",
                subtitle = "Выберите фоновое оформление плеера",
                options = remember {
                    MiniPlayerBackground.entries.map { option ->
                        MiniPlayerSheetOption(
                            value = option,
                            title = option.label,
                            description = option.description,
                            overrides = MiniPlayerOverrides(background = option),
                            tagSuffix = option.storageKey,
                        )
                    }
                },
                selected = config.background,
                config = config,
                previewState = previewState,
                sheetTag = "mini-player-sheet-background",
                onSelect = onSelectBackground,
                onValueChanged = onValueChanged,
                onDismiss = onDismiss,
            )

            MiniPlayerSettingsSheet.COVER_SHAPE -> MiniPlayerSheetHost(
                title = "Форма обложки",
                subtitle = "Форма обложки в мини-плеере",
                options = remember(config.progressIndicator) {
                    val ringActive = config.progressIndicator == MiniPlayerProgressIndicator.COVER_RING
                    MiniPlayerCoverShape.entries.map { option ->
                        MiniPlayerSheetOption(
                            value = option,
                            title = option.label,
                            description = option.description,
                            overrides = MiniPlayerOverrides(coverShape = option),
                            note = if (option == MiniPlayerCoverShape.HIDDEN && ringActive) {
                                "Кольцо на обложке будет отключено"
                            } else {
                                null
                            },
                            tagSuffix = option.storageKey,
                        )
                    }
                },
                selected = config.coverShape,
                config = config,
                previewState = previewState,
                sheetTag = "mini-player-sheet-cover-shape",
                onSelect = onSelectCoverShape,
                onValueChanged = onValueChanged,
                onDismiss = onDismiss,
            )

            MiniPlayerSettingsSheet.CORNER_RADIUS -> MiniPlayerSheetHost(
                title = "Скругление границ",
                subtitle = "Форма его краёв",
                options = remember {
                    MiniPlayerCornerRadius.entries.map { option ->
                        MiniPlayerSheetOption(
                            value = option,
                            title = option.label,
                            description = option.description,
                            overrides = MiniPlayerOverrides(cornerRadius = option),
                            tagSuffix = option.storageKey,
                        )
                    }
                },
                selected = config.cornerRadius,
                config = config,
                previewState = previewState,
                sheetTag = "mini-player-sheet-corner-radius",
                onSelect = onSelectCornerRadius,
                onValueChanged = onValueChanged,
                onDismiss = onDismiss,
            )

            MiniPlayerSettingsSheet.PROGRESS_INDICATOR -> MiniPlayerSheetHost(
                title = "Индикаторы прогресса",
                subtitle = "Где виден прогресс",
                options = remember(config.coverShape) {
                    val coverHidden = config.coverShape == MiniPlayerCoverShape.HIDDEN
                    MiniPlayerProgressIndicator.entries.map { option ->
                        MiniPlayerSheetOption(
                            value = option,
                            title = option.label,
                            description = option.description,
                            overrides = progressIndicatorSheetOverrides(config, option),
                            note = if (option == MiniPlayerProgressIndicator.COVER_RING && coverHidden) {
                                "Обложка скрыта — выбор включит круглую обложку"
                            } else {
                                null
                            },
                            tagSuffix = option.storageKey,
                        )
                    }
                },
                selected = config.progressIndicator,
                config = config,
                previewState = previewState,
                sheetTag = "mini-player-sheet-progress-indicator",
                onSelect = onSelectProgressIndicator,
                onValueChanged = onValueChanged,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun MiniPlayerSettingsTopBar(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val buttonShape = RoundedCornerShape(12.dp)
    val buttonBg = if (isDark) colors.surfaceContainerHigh else colors.surface
    val buttonBorder = colors.outlineVariant.copy(alpha = if (isDark) 0.55f else 0.72f)

    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag("mini-player-settings-topbar"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .size(44.dp)
                .clip(buttonShape)
                .background(buttonBg)
                .border(1.dp, buttonBorder, buttonShape)
                .clickable(role = Role.Button, onClick = onBack)
                .semantics { contentDescription = "Назад" }
                .testTag("mini-player-settings-back"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = LiquidIcons.Back,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = colors.onSurface,
            )
        }

        Text(
            text = "Мини-плеер",
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = colors.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(horizontal = 56.dp)
                .semantics { heading() }
                .testTag("mini-player-settings-title"),
        )
    }
}

@Composable
internal fun MiniPlayerStyleGrid(
    config: MiniPlayerConfig,
    previewState: MiniPlayerPreviewState,
    onSelectStyle: (MiniPlayerStyle) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
    val uniformCardHeight = (176f + (fontScale - 1f) * 28f).dp
    val gridVisible = LocalChromeContentVisible.current
    val gridPreviewState = remember(previewState, gridVisible) {
        if (gridVisible) {
            previewState
        } else {
            val frozenProgress = Snapshot.withoutReadObservation { previewState.progressProvider() }
            MiniPlayerPreviewState(
                track = previewState.track,
                atmosphere = previewState.atmosphere,
                progressProvider = { frozenProgress },
                blurredImageBitmap = previewState.blurredImageBitmap,
            )
        }
    }

    val rows = listOf(
        MiniPlayerStyle.CAPSULE to MiniPlayerStyle.STANDARD,
        MiniPlayerStyle.MINIMAL to MiniPlayerStyle.DECK,
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup()
            .testTag("mini-player-style-grid"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        rows.forEach { (leftStyle, rightStyle) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(uniformCardHeight),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MiniPlayerStyleCard(
                    style = leftStyle,
                    selected = config.style == leftStyle,
                    config = config,
                    previewState = gridPreviewState,
                    onClick = { onSelectStyle(leftStyle) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
                MiniPlayerStyleCard(
                    style = rightStyle,
                    selected = config.style == rightStyle,
                    config = config,
                    previewState = gridPreviewState,
                    onClick = { onSelectStyle(rightStyle) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun MiniPlayerStyleCard(
    style: MiniPlayerStyle,
    selected: Boolean,
    config: MiniPlayerConfig,
    previewState: MiniPlayerPreviewState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val reduced = LocalReduceMotion.current
    val shape = RoundedCornerShape(16.dp)

    val neutralSurface = if (isDark) colors.surfaceContainer else colors.surface
    val targetBg = if (selected) {
        lerp(neutralSurface, colors.primary, if (isDark) 0.14f else 0.085f)
    } else {
        neutralSurface
    }
    val targetBorderColor = if (selected) {
        colors.primary
    } else {
        colors.outlineVariant.copy(alpha = if (isDark) 0.55f else 0.72f)
    }
    val targetBorderWidth = if (selected) 2.dp else 1.dp

    val colorSpec = if (reduced) snap<Color>() else tween(MINI_PLAYER_CARD_TRANSITION_MS, easing = LiquidEase)
    val dpSpec = if (reduced) snap() else tween<androidx.compose.ui.unit.Dp>(MINI_PLAYER_CARD_TRANSITION_MS, easing = LiquidEase)

    val containerBg by animateColorAsState(targetBg, colorSpec, label = "style-card-bg-${style.storageKey}")
    val borderColor by animateColorAsState(targetBorderColor, colorSpec, label = "style-card-border-${style.storageKey}")
    val borderWidth by animateDpAsState(targetBorderWidth, dpSpec, label = "style-card-stroke-${style.storageKey}")

    val interactionSource = remember { MutableInteractionSource() }
    val pressScale = rememberCardPressScale(interactionSource, reduced)

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale.value
                scaleY = pressScale.value
            }
            .clip(shape)
            .background(containerBg)
            .border(borderWidth, borderColor, shape)
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = rememberBrandedIndication(),
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics {
                stateDescription = if (selected) "Выбрано" else "Не выбрано"
            }
            .testTag("mini-player-style-card-${style.storageKey}"),
    ) {
        // Индикатор выбора в правом верхнем углу карточки
        StyleSelectionBadge(
            selected = selected,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 12.dp, end = 12.dp),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Запас сверху, чтобы превью не перекрывало круглый бейдж выбора
            Spacer(Modifier.height(18.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                MiniPlayerPreview(
                    config = config,
                    previewState = previewState,
                    overrides = MiniPlayerOverrides(style = style),
                    compact = true,
                )
            }

            Spacer(Modifier.height(10.dp))

            Text(
                text = style.label,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
internal fun rememberCardPressScale(
    interactionSource: MutableInteractionSource,
    reducedMotion: Boolean,
): androidx.compose.runtime.State<Float> {
    val pressed by interactionSource.collectIsPressedAsState()
    return animateFloatAsState(
        targetValue = if (pressed && !reducedMotion) MINI_PLAYER_CARD_PRESS_SCALE else 1f,
        animationSpec = when {
            reducedMotion -> snap()
            pressed -> BrandedMotion.press(false)
            else -> BrandedMotion.select()
        },
        label = "mini-player-card-press-scale",
    )
}

@Composable
internal fun StyleSelectionBadge(
    selected: Boolean,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 22.dp,
    testTagPrefix: String = "mini-player-style",
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val reduced = LocalReduceMotion.current

    val checkScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = when {
            reduced -> snap()
            selected -> BrandedMotion.select()
            else -> BrandedMotion.switch(false)
        },
        label = "selection-badge-scale",
    )
    val checkAlpha by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = BrandedMotion.state(reduced),
        label = "selection-badge-alpha",
    )
    val outlineAlpha by animateFloatAsState(
        targetValue = if (selected) 0f else 1f,
        animationSpec = BrandedMotion.switch(reduced),
        label = "selection-badge-outline-alpha",
    )

    Box(
        modifier = modifier
            .size(size)
            .testTag(if (selected) "$testTagPrefix-badge-selected" else "$testTagPrefix-badge-unselected"),
        contentAlignment = Alignment.Center,
    ) {
        if (outlineAlpha > 0.001f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = outlineAlpha }
                    .clip(CircleShape)
                    .border(
                        width = 1.5.dp,
                        color = colors.outline.copy(alpha = if (isDark) 0.65f else 0.55f),
                        shape = CircleShape,
                    ),
            )
        }
        if (checkAlpha > 0.001f || checkScale > 0.001f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = checkScale
                        scaleY = checkScale
                        alpha = checkAlpha
                    }
                    .clip(CircleShape)
                    .background(colors.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = LiquidIcons.Check,
                    contentDescription = null,
                    modifier = Modifier.size((size.value * 0.59f).dp),
                    tint = colors.onPrimary,
                )
            }
        }
    }
}

@Composable
internal fun MiniPlayerParametersCard(
    config: MiniPlayerConfig,
    activeSheet: MiniPlayerSettingsSheet?,
    onOpenSheet: (MiniPlayerSettingsSheet) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val shape = RoundedCornerShape(16.dp)
    val surfaceColor = if (isDark) colors.surfaceContainer else colors.surface
    val borderColor = colors.outlineVariant.copy(alpha = if (isDark) 0.55f else 0.72f)
    val dividerColor = colors.outlineVariant.copy(alpha = if (isDark) 0.42f else 0.62f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(surfaceColor)
            .border(1.dp, borderColor, shape)
            .testTag("mini-player-parameters-card"),
    ) {
        MiniPlayerParameterRow(
            title = "Фон",
            subtitle = "Фон мини-плеера",
            valueLabel = config.background.label,
            icon = LiquidIcons.ProfileAppearance,
            sheetActive = activeSheet == MiniPlayerSettingsSheet.BACKGROUND,
            onClick = { onOpenSheet(MiniPlayerSettingsSheet.BACKGROUND) },
            modifier = Modifier.testTag("mini-player-param-background"),
        )
        HorizontalDivider(thickness = 0.8.dp, color = dividerColor)

        MiniPlayerParameterRow(
            title = "Форма обложки",
            subtitle = "Форма обложки в нём",
            valueLabel = config.coverShape.label,
            icon = MiniPlayerSettingsIcons.CoverShape,
            sheetActive = activeSheet == MiniPlayerSettingsSheet.COVER_SHAPE,
            onClick = { onOpenSheet(MiniPlayerSettingsSheet.COVER_SHAPE) },
            modifier = Modifier.testTag("mini-player-param-cover-shape"),
        )
        HorizontalDivider(thickness = 0.8.dp, color = dividerColor)

        MiniPlayerParameterRow(
            title = "Скругление границ",
            subtitle = "Форма его краёв",
            valueLabel = config.cornerRadius.label,
            icon = MiniPlayerSettingsIcons.CornerRadius,
            sheetActive = activeSheet == MiniPlayerSettingsSheet.CORNER_RADIUS,
            onClick = { onOpenSheet(MiniPlayerSettingsSheet.CORNER_RADIUS) },
            modifier = Modifier.testTag("mini-player-param-corner-radius"),
        )
        HorizontalDivider(thickness = 0.8.dp, color = dividerColor)

        MiniPlayerParameterRow(
            title = "Индикаторы прогресса",
            subtitle = "Где виден прогресс",
            valueLabel = config.progressIndicator.label,
            icon = MiniPlayerSettingsIcons.ProgressIndicator,
            sheetActive = activeSheet == MiniPlayerSettingsSheet.PROGRESS_INDICATOR,
            onClick = { onOpenSheet(MiniPlayerSettingsSheet.PROGRESS_INDICATOR) },
            modifier = Modifier.testTag("mini-player-param-progress-indicator"),
        )
    }
}

@Composable
private fun MiniPlayerParameterRow(
    title: String,
    subtitle: String,
    valueLabel: String,
    icon: ImageVector,
    sheetActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val reduced = LocalReduceMotion.current
    val pillBg = if (isDark) colors.surfaceContainerHigh else colors.surfaceContainerLow
    val targetPillBorder = if (sheetActive) {
        colors.primary.copy(alpha = 0.65f)
    } else {
        colors.outlineVariant.copy(alpha = if (isDark) 0.55f else 0.78f)
    }
    val pillBorder by animateColorAsState(
        targetValue = targetPillBorder,
        animationSpec = if (reduced) snap() else tween(MINI_PLAYER_CARD_TRANSITION_MS, easing = LiquidEase),
        label = "param-pill-border",
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                stateDescription = valueLabel
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = colors.onSurface.copy(alpha = 0.80f),
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                ),
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(
            modifier = Modifier
                .widthIn(max = 164.dp)
                .heightIn(min = 32.dp)
                .clip(CircleShape)
                .background(pillBg)
                .border(1.dp, pillBorder, CircleShape)
                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            AnimatedContent(
                targetState = valueLabel,
                transitionSpec = {
                    if (reduced) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        (fadeIn(BrandedMotion.state(false)) +
                            slideInVertically(BrandedMotion.state(false)) { height ->
                                (height * 0.45f).toInt()
                            })
                            .togetherWith(
                                fadeOut(tween(DesignTokens.Motion.fast, easing = LiquidEase)) +
                                    slideOutVertically(BrandedMotion.state(false)) { height ->
                                        -(height * 0.35f).toInt()
                                    },
                            )
                            .using(
                                SizeTransform(clip = false) { _, _ ->
                                    tween(MINI_PLAYER_CARD_TRANSITION_MS, easing = LiquidEase)
                                },
                            )
                    }
                },
                modifier = Modifier.weight(1f, fill = false),
                label = "param-pill-value-transition",
            ) { animatedLabel ->
                Text(
                    text = animatedLabel,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = LiquidIcons.Chevron,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

@Immutable
private data class MiniPlayerSheetOption<T>(
    val value: T,
    val title: String,
    val description: String,
    val overrides: MiniPlayerOverrides,
    val note: String? = null,
    val tagSuffix: String,
)

/**
 * Единый параметризованный шаблон модальной шторки для всех 4 параметров мини-плеера.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> MiniPlayerSheetHost(
    title: String,
    subtitle: String,
    options: List<MiniPlayerSheetOption<T>>,
    selected: T,
    config: MiniPlayerConfig,
    previewState: MiniPlayerPreviewState,
    sheetTag: String,
    onSelect: (T) -> Unit,
    onValueChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val reduced = LocalReduceMotion.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetContainerColor = if (isDark) colors.surfaceContainer else colors.surface
    val scope = rememberCoroutineScope()
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    var pendingDismissJob by remember { mutableStateOf<Job?>(null) }
    var closing by remember { mutableStateOf(false) }

    fun dismissSmoothly() {
        if (closing) return
        closing = true
        pendingDismissJob?.cancel()
        pendingDismissJob = scope.launch {
            try {
                sheetState.hide()
            } finally {
                if (isActive) {
                    latestOnDismiss()
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            pendingDismissJob?.cancel()
            closing = true
            latestOnDismiss()
        },
        sheetState = sheetState,
        containerColor = sheetContainerColor,
        contentColor = colors.onSurface,
        scrimColor = Color.Black.copy(alpha = MINI_PLAYER_SCRIM_TARGET_ALPHA),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 8.dp)
                    .size(width = 42.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(colors.onSurfaceVariant.copy(alpha = if (isDark) 0.38f else 0.28f)),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(sheetTag),
        ) {
            // Заголовок, подзаголовок и кнопка закрытия «×»
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 14.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 20.sp,
                            lineHeight = 25.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = colors.onSurface,
                        modifier = Modifier
                            .semantics { heading() }
                            .testTag("$sheetTag-title"),
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.5.sp,
                            lineHeight = 18.sp,
                        ),
                        color = colors.onSurfaceVariant,
                    )
                }

                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = { dismissSmoothly() })
                        .semantics { contentDescription = "Закрыть" }
                        .testTag("$sheetTag-close"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = LiquidIcons.Close,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }

            // Вертикальный список карточек выбора с полноширинным MiniPlayerPreview
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, bottom = 20.dp)
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                options.forEach { option ->
                    MiniPlayerSheetOptionCard(
                        option = option,
                        selected = option.value == selected,
                        config = config,
                        previewState = previewState,
                        onClick = {
                            if (closing) return@MiniPlayerSheetOptionCard
                            if (option.value != selected) onValueChanged()
                            onSelect(option.value)
                            dismissSmoothly()
                        },
                        modifier = Modifier.testTag("$sheetTag-option-${option.tagSuffix}"),
                    )
                }
            }
        }
    }
}

@Composable
private fun <T> MiniPlayerSheetOptionCard(
    option: MiniPlayerSheetOption<T>,
    selected: Boolean,
    config: MiniPlayerConfig,
    previewState: MiniPlayerPreviewState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val reduced = LocalReduceMotion.current
    val cardShape = RoundedCornerShape(16.dp)

    val neutralSurface = if (isDark) colors.surfaceContainerHigh else colors.surface
    val targetBg = if (selected) {
        lerp(neutralSurface, colors.primary, if (isDark) 0.14f else 0.075f)
    } else {
        neutralSurface
    }
    val targetBorderColor = if (selected) {
        colors.primary
    } else {
        colors.outlineVariant.copy(alpha = if (isDark) 0.52f else 0.72f)
    }
    val targetBorderWidth = if (selected) 2.dp else 1.dp

    val colorSpec = if (reduced) snap<Color>() else tween(MINI_PLAYER_CARD_TRANSITION_MS, easing = LiquidEase)
    val dpSpec = if (reduced) snap() else tween<androidx.compose.ui.unit.Dp>(MINI_PLAYER_CARD_TRANSITION_MS, easing = LiquidEase)

    val cardBg by animateColorAsState(targetBg, colorSpec, label = "sheet-option-bg-${option.tagSuffix}")
    val borderColor by animateColorAsState(targetBorderColor, colorSpec, label = "sheet-option-border-${option.tagSuffix}")
    val borderWidth by animateDpAsState(targetBorderWidth, dpSpec, label = "sheet-option-stroke-${option.tagSuffix}")

    val targetTitleColor = if (selected) colors.primary else colors.onSurface
    val targetDescriptionColor = if (selected) {
        colors.primary.copy(alpha = if (isDark) 0.85f else 0.78f)
    } else {
        colors.onSurfaceVariant
    }
    val titleColor by animateColorAsState(targetTitleColor, colorSpec, label = "sheet-option-title-${option.tagSuffix}")
    val descriptionColor by animateColorAsState(targetDescriptionColor, colorSpec, label = "sheet-option-desc-${option.tagSuffix}")

    val interactionSource = remember { MutableInteractionSource() }
    val pressScale = rememberCardPressScale(interactionSource, reduced)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = pressScale.value
                scaleY = pressScale.value
            }
            .clip(cardShape)
            .background(cardBg)
            .border(borderWidth, borderColor, cardShape)
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = rememberBrandedIndication(),
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics {
                stateDescription = if (selected) "Выбрано" else "Не выбрано"
            }
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = option.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 15.5.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = titleColor,
                )
                Text(
                    text = option.description,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                    ),
                    color = descriptionColor,
                )
                if (option.note != null) {
                    Text(
                        text = option.note,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = colors.primary,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .testTag("mini-player-sheet-option-note-${option.tagSuffix}"),
                    )
                }
            }

            StyleSelectionBadge(selected = selected)
        }

        MiniPlayerPreview(
            config = config,
            previewState = previewState,
            overrides = option.overrides,
            compact = false,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Нативные векторные иконки параметров экрана «Мини-плеер», соответствующие макету и стилю LiquidIcons.
 */
private object MiniPlayerSettingsIcons {
    /** Геометрические фигуры (треугольник сверху, круг слева внизу, квадрат справа внизу). */
    val CoverShape: ImageVector by lazy {
        ImageVector.Builder(
            name = "MiniPlayerCoverShape",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            addPath(
                pathData = PathParser().parsePathString(
                    "M12 3.2 15.8 10.2 H8.2 Z",
                ).toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                pathData = PathParser().parsePathString(
                    "M4 17 A3.2 3.2 0 1 0 10.4 17 A3.2 3.2 0 1 0 4 17 Z",
                ).toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                pathData = PathParser().parsePathString(
                    "M14.4 13.8 H19.2 Q20 13.8 20 14.6 V19.4 Q20 20.2 19.2 20.2 H14.4 Q13.6 20.2 13.6 19.4 V14.6 Q13.6 13.8 14.4 13.8 Z",
                ).toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    /** Пунктирный скруглённый квадрат («Скругление границ»). */
    val CornerRadius: ImageVector by lazy {
        ImageVector.Builder(
            name = "MiniPlayerCornerRadius",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            addPath(
                pathData = PathParser().parsePathString(
                    "M4.5 8 V7.5 A3 3 0 0 1 7.5 4.5 H8 " +
                        "M16 4.5 H16.5 A3 3 0 0 1 19.5 7.5 V8 " +
                        "M19.5 16 V16.5 A3 3 0 0 1 16.5 19.5 H16 " +
                        "M8 19.5 H7.5 A3 3 0 0 1 4.5 16.5 V16 " +
                        "M11 4.5 H13 M19.5 11 V13 M11 19.5 H13 M4.5 11 V13",
                ).toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    /** Иконка полосы прогресса-пилюли («Индикаторы прогресса»). */
    val ProgressIndicator: ImageVector by lazy {
        ImageVector.Builder(
            name = "MiniPlayerProgressIndicator",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            addPath(
                pathData = PathParser().parsePathString(
                    "M6 8.5 H18 A3.5 3.5 0 0 1 18 15.5 H6 A3.5 3.5 0 0 1 6 8.5 Z",
                ).toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                pathData = PathParser().parsePathString(
                    "M6 9.5 H12.5 A2.5 2.5 0 0 1 12.5 14.5 H6 A2.5 2.5 0 0 1 6 9.5 Z",
                ).toNodes(),
                fill = SolidColor(Color.Black),
                stroke = null,
            )
        }.build()
    }
}
