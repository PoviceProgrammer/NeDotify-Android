package ru.nedotify.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.data.PlayerBackgroundStyle
import ru.nedotify.app.data.PlayerCustomizationState
import ru.nedotify.app.data.PlayerPlayButtonShape
import ru.nedotify.app.data.PlayerQueueStyle
import ru.nedotify.app.data.PlayerSeekBarStyle
import ru.nedotify.app.data.PlayerStyle
import ru.nedotify.app.data.PlayerTitleAlignment
import ru.nedotify.app.ui.state.SettingsViewModel
import ru.nedotify.app.ui.style.controls.BrandedSwitch

private enum class PlayerSettingsSheet {
    QUEUE,
    TITLE_ALIGNMENT,
    SEEK_BAR,
    PLAY_BUTTON,
}

@Composable
internal fun PlayerSettingsScreen(
    settings: SettingsViewModel,
    onBack: () -> Unit,
) {
    val state by settings.playerCustomization.collectAsStateWithLifecycle()
    PlayerSettingsContent(
        state = state,
        onBack = onBack,
        onStyle = settings::playerStyle,
        onBackgroundStyle = settings::playerBackgroundStyle,
        onQueueStyle = settings::playerQueueStyle,
        onTitleAlignment = settings::playerTitleAlignment,
        onSeekBarStyle = settings::playerSeekBarStyle,
        onPlayButtonShape = settings::playerPlayButtonShape,
        onCoverInCover = settings::playerCoverInCover,
    )
}

@Composable
internal fun PlayerSettingsContent(
    state: PlayerCustomizationState,
    onBack: () -> Unit,
    onStyle: (PlayerStyle) -> Unit,
    onBackgroundStyle: (PlayerBackgroundStyle) -> Unit,
    onQueueStyle: (PlayerQueueStyle) -> Unit,
    onTitleAlignment: (PlayerTitleAlignment) -> Unit,
    onSeekBarStyle: (PlayerSeekBarStyle) -> Unit,
    onPlayButtonShape: (PlayerPlayButtonShape) -> Unit,
    onCoverInCover: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val bottomPadding = chromeBottomPadding()
    var activeSheet by rememberSaveable { mutableStateOf<PlayerSettingsSheet?>(null) }

    fun tapHaptic() = haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)

    Column(
        modifier
            .fillMaxSize()
            .background(colors.background)
            .testTag("player-settings-screen"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PlayerSettingsTopBar(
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
                .testTag("player-settings-list"),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 6.dp,
                bottom = 28.dp + bottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "section-style") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PlayerSettingsSectionHeading("Стиль плеера")
                    PlayerSettingsPastelCard(
                        modifier = Modifier
                            .selectableGroup()
                            .testTag("player-style-card"),
                    ) {
                        PlayerStyle.entries.forEach { option ->
                            val selected = state.style == option
                            PlayerOptionRow(
                                label = playerStyleLabel(option),
                                selected = selected,
                                onClick = {
                                    tapHaptic()
                                    onStyle(option)
                                },
                                modifier = Modifier.testTag("player-style-${option.storageKey}"),
                                preview = {
                                    PlayerStyleThumbnail(style = option, selected = selected)
                                },
                            )
                        }
                    }
                }
            }

            item(key = "section-background") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PlayerSettingsSectionHeading("Фон плеера")
                    PlayerSettingsPastelCard(
                        modifier = Modifier
                            .selectableGroup()
                            .testTag("player-background-card"),
                    ) {
                        PlayerBackgroundStyle.entries.forEach { option ->
                            val selected = state.backgroundStyle == option
                            PlayerOptionRow(
                                label = playerBackgroundLabel(option),
                                selected = selected,
                                onClick = {
                                    tapHaptic()
                                    onBackgroundStyle(option)
                                },
                                modifier = Modifier.testTag("player-background-${option.storageKey}"),
                                preview = {
                                    PlayerBackgroundThumbnail(style = option, selected = selected)
                                },
                            )
                        }
                    }
                }
            }

            item(key = "section-elements") {
                PlayerSettingsPastelCard(
                    modifier = Modifier.testTag("player-elements-card"),
                ) {
                    PlayerDetailPreviewRow(
                        title = "Очередь",
                        subtitle = "Как выглядит очередь",
                        selectedDescription = playerQueueStyleLabel(state.queueStyle),
                        onClick = { activeSheet = PlayerSettingsSheet.QUEUE },
                        modifier = Modifier.testTag("player-setting-queue"),
                    ) {
                        val reduced = LocalReduceMotion.current
                        AnimatedContent(
                            targetState = state.queueStyle,
                            label = "chip-queue-preview",
                            transitionSpec = {
                                if (reduced) EnterTransition.None togetherWith ExitTransition.None
                                else fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                            },
                        ) { queueStyle ->
                            QueueStylePreview(
                                style = queueStyle,
                                active = true,
                                compactChip = true,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    PlayerDetailPreviewRow(
                        title = "Заголовок",
                        subtitle = "Где стоит название трека",
                        selectedDescription = playerTitleAlignmentLabel(state.titleAlignment),
                        onClick = { activeSheet = PlayerSettingsSheet.TITLE_ALIGNMENT },
                        modifier = Modifier.testTag("player-setting-title-alignment"),
                    ) {
                        val reduced = LocalReduceMotion.current
                        AnimatedContent(
                            targetState = state.titleAlignment,
                            label = "chip-title-preview",
                            transitionSpec = {
                                if (reduced) EnterTransition.None togetherWith ExitTransition.None
                                else fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                            },
                        ) { alignment ->
                            TitleAlignmentPreview(
                                alignment = alignment,
                                active = true,
                                compactChip = true,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    PlayerDetailPreviewRow(
                        title = "Ползунок",
                        subtitle = "Вид полосы перемотки",
                        selectedDescription = playerSeekBarStyleLabel(state.seekBarStyle),
                        onClick = { activeSheet = PlayerSettingsSheet.SEEK_BAR },
                        modifier = Modifier.testTag("player-setting-seekbar"),
                    ) {
                        SeekBarStylePreview(
                            style = state.seekBarStyle,
                            active = true,
                            compactChip = true,
                            modifier = Modifier.fillMaxSize(),
                            animate = activeSheet == null,
                        )
                    }

                    PlayerDetailPreviewRow(
                        title = "Кнопка воспроизведения",
                        subtitle = "Форма кнопки воспроизведения",
                        selectedDescription = playerPlayButtonShapeLabel(state.playButtonShape),
                        onClick = { activeSheet = PlayerSettingsSheet.PLAY_BUTTON },
                        modifier = Modifier.testTag("player-setting-play-button"),
                    ) {
                        val reduced = LocalReduceMotion.current
                        AnimatedContent(
                            targetState = state.playButtonShape,
                            label = "chip-playbutton-preview",
                            transitionSpec = {
                                if (reduced) EnterTransition.None togetherWith ExitTransition.None
                                else fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                            },
                        ) { shape ->
                            PlayButtonShapePreview(
                                shape = shape,
                                active = true,
                                compactChip = true,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    PlayerCoverInCoverRow(
                        checked = state.coverInCover,
                        onCheckedChange = {
                            tapHaptic()
                            onCoverInCover(it)
                        },
                        modifier = Modifier.testTag("player-setting-cover-in-cover"),
                    )
                }
            }
        }
    }

    when (activeSheet) {
        PlayerSettingsSheet.QUEUE -> {
            PlayerChoiceBottomSheet(
                options = PlayerQueueStyle.entries,
                selected = state.queueStyle,
                labelOf = ::playerQueueStyleLabel,
                tagPrefix = "sheet-queue",
                cardHeight = 68.dp,
                onSelect = {
                    tapHaptic()
                    onQueueStyle(it)
                    activeSheet = null
                },
                onDismiss = { activeSheet = null },
            ) { option, isSelected ->
                QueueStylePreview(
                    style = option,
                    active = isSelected,
                    compactChip = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        PlayerSettingsSheet.TITLE_ALIGNMENT -> {
            PlayerChoiceBottomSheet(
                options = PlayerTitleAlignment.entries,
                selected = state.titleAlignment,
                labelOf = ::playerTitleAlignmentLabel,
                tagPrefix = "sheet-title",
                cardHeight = 68.dp,
                onSelect = {
                    tapHaptic()
                    onTitleAlignment(it)
                    activeSheet = null
                },
                onDismiss = { activeSheet = null },
            ) { option, isSelected ->
                TitleAlignmentPreview(
                    alignment = option,
                    active = isSelected,
                    compactChip = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        PlayerSettingsSheet.SEEK_BAR -> {
            val sharedSeekBarClock = rememberSeekBarAnimationClock(
                active = true,
                label = "seekbar-sheet-preview-clock",
            )
            PlayerChoiceBottomSheet(
                options = PlayerSeekBarStyle.entries,
                selected = state.seekBarStyle,
                labelOf = ::playerSeekBarStyleLabel,
                tagPrefix = "sheet-seekbar",
                cardHeight = 58.dp,
                onSelect = {
                    tapHaptic()
                    onSeekBarStyle(it)
                    activeSheet = null
                },
                onDismiss = { activeSheet = null },
            ) { option, isSelected ->
                SeekBarStylePreview(
                    style = option,
                    active = isSelected,
                    compactChip = false,
                    modifier = Modifier.fillMaxSize(),
                    animationClock = sharedSeekBarClock,
                )
            }
        }

        PlayerSettingsSheet.PLAY_BUTTON -> {
            PlayerChoiceBottomSheet(
                options = PlayerPlayButtonShape.entries,
                selected = state.playButtonShape,
                labelOf = ::playerPlayButtonShapeLabel,
                tagPrefix = "sheet-playbutton",
                cardHeight = 68.dp,
                onSelect = {
                    tapHaptic()
                    onPlayButtonShape(it)
                    activeSheet = null
                },
                onDismiss = { activeSheet = null },
            ) { option, isSelected ->
                PlayButtonShapePreview(
                    shape = option,
                    active = isSelected,
                    compactChip = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        null -> Unit
    }
}

@Composable
private fun PlayerSettingsTopBar(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val pillBg = if (isDark) colors.surfaceContainerHigh else Color.White.copy(alpha = 0.96f)
    val pillBorder = colors.outlineVariant.copy(alpha = if (isDark) 0.45f else 0.35f)

    Row(
        modifier = modifier.heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(pillBg)
                .border(0.8.dp, pillBorder, CircleShape)
                .clickable(role = Role.Button, onClick = onBack)
                .semantics { contentDescription = "Назад" }
                .testTag("player-settings-back"),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedIcon(LiquidIcons.Back, null, Modifier.size(22.dp), tint = colors.onSurface)
        }

        Box(
            Modifier
                .weight(1f)
                .height(52.dp)
                .clip(CircleShape)
                .background(pillBg)
                .border(0.8.dp, pillBorder, CircleShape)
                .padding(horizontal = 20.dp)
                .testTag("player-settings-title-pill"),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Плеер",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
        }
    }
}

@Composable
private fun PlayerSettingsSectionHeading(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall.copy(
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(horizontal = 6.dp)
            .semantics { heading() },
    )
}

@Composable
private fun PlayerSettingsPastelCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val container = lerp(
        colors.surfaceContainer,
        colors.primaryContainer,
        if (isDark) 0.24f else 0.44f,
    )
    val shape = RoundedCornerShape(24.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(container)
            .padding(vertical = 8.dp),
        content = content,
    )
}

@Composable
private fun PlayerOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    preview: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        preview()
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 16.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (selected) colors.onSurface else colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (selected) {
                AnimatedIcon(
                    LiquidIcons.Check,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = colors.onSurface,
                )
            }
        }
    }
}

@Composable
private fun PlayerDetailPreviewRow(
    title: String,
    subtitle: String,
    selectedDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    previewChipContent: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val chipBg = lerp(
        colors.surfaceContainerHigh,
        colors.primaryContainer,
        if (isDark) 0.22f else 0.34f,
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = selectedDescription }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = colors.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                color = colors.onSurfaceVariant,
            )
        }
        Box(
            Modifier
                .size(width = 74.dp, height = 44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(chipBg),
            contentAlignment = Alignment.Center,
        ) {
            previewChipContent()
        }
    }
}

@Composable
private fun PlayerCoverInCoverRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .semantics { stateDescription = if (checked) "Включено" else "Выключено" }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = "Обложка в обложке",
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = colors.onSurface,
            )
            Text(
                text = "Показывать маленькую обложку в плеере",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                color = colors.onSurfaceVariant,
            )
        }
        BrandedSwitch(checked = checked, onCheckedChange = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> PlayerChoiceBottomSheet(
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    tagPrefix: String,
    cardHeight: Dp,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    preview: @Composable (option: T, isSelected: Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetBg = if (isDark) colors.surfaceContainer else colors.background
    val selectedCardBg = lerp(
        colors.surfaceContainer,
        colors.primaryContainer,
        if (isDark) 0.45f else 0.72f,
    )
    val unselectedCardBg = if (isDark) {
        colors.surfaceContainerHigh.copy(alpha = 0.52f)
    } else {
        lerp(colors.background, colors.onBackground, 0.042f)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = sheetBg,
        contentColor = colors.onSurface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 14.dp, bottom = 10.dp)
                    .size(width = 44.dp, height = 5.dp)
                    .clip(CircleShape)
                    .background(colors.onSurfaceVariant.copy(alpha = 0.42f)),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 4.dp)
                .selectableGroup()
                .testTag("$tagPrefix-sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            options.forEachIndexed { index, option ->
                val isSelected = option == selected
                val cardShape = RoundedCornerShape(20.dp)
                val reduced = LocalReduceMotion.current
                val cardBg by animateColorAsState(
                    targetValue = if (isSelected) selectedCardBg else unselectedCardBg,
                    animationSpec = if (reduced) snap() else tween(200),
                    label = "$tagPrefix-card-bg-$index",
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = { onSelect(option) },
                        )
                        .testTag("$tagPrefix-option-$index"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(cardHeight)
                            .clip(cardShape)
                            .background(cardBg)
                            .then(
                                if (isSelected) {
                                    Modifier.border(1.dp, colors.primary.copy(alpha = 0.28f), cardShape)
                                } else {
                                    Modifier
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        preview(option, isSelected)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = labelOf(option),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = if (isSelected) colors.onSurface else colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

internal fun playerStyleLabel(style: PlayerStyle): String = when (style) {
    PlayerStyle.STANDARD -> "Стандартный"
    PlayerStyle.VINYL -> "Пластинка"
    PlayerStyle.LARGE -> "Большой"
}

internal fun playerBackgroundLabel(style: PlayerBackgroundStyle): String = when (style) {
    PlayerBackgroundStyle.NONE -> "Нет"
    PlayerBackgroundStyle.TINT -> "Оттенок"
    PlayerBackgroundStyle.BLENDED -> "Объединенный"
    PlayerBackgroundStyle.COVER -> "Обложка"
    PlayerBackgroundStyle.COLOR -> "Цвет"
}

internal fun playerQueueStyleLabel(style: PlayerQueueStyle): String = when (style) {
    PlayerQueueStyle.COMPACT -> "Обычный"
    PlayerQueueStyle.EXPANDED -> "Расширенный"
}

internal fun playerTitleAlignmentLabel(alignment: PlayerTitleAlignment): String = when (alignment) {
    PlayerTitleAlignment.START -> "Слева"
    PlayerTitleAlignment.CENTER -> "По центру"
    PlayerTitleAlignment.END -> "Справа"
}

internal fun playerSeekBarStyleLabel(style: PlayerSeekBarStyle): String = when (style) {
    PlayerSeekBarStyle.CLASSIC -> "Классический"
    PlayerSeekBarStyle.THIN -> "Тонкий"
    PlayerSeekBarStyle.SMOOTH -> "Плавный"
    PlayerSeekBarStyle.WAVY -> "Волнистый"
    PlayerSeekBarStyle.SHIMMER -> "Переливы"
    PlayerSeekBarStyle.WAVEFORM -> "Волновой"
    PlayerSeekBarStyle.LIVE_WAVE -> "Живая волна"
}

internal fun playerPlayButtonShapeLabel(shape: PlayerPlayButtonShape): String = when (shape) {
    PlayerPlayButtonShape.CIRCLE -> "Круг"
    PlayerPlayButtonShape.SQUARE -> "Квадрат"
    PlayerPlayButtonShape.CLEAN -> "Чистый"
}
