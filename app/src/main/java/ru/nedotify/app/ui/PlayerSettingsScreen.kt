package ru.nedotify.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.state.SettingsViewModel
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.controls.BrandedSwitch
import ru.nedotify.app.ui.style.rememberBrandedIndication

private val PLAYER_OPTION_WIDTH = 104.dp
private val PLAYER_OPTION_HEIGHT = 108.dp

/**
 * Background cards intentionally exclude [PlayerBackgroundStyle.COLOR]:
 * the mode stays readable for saved settings and backups, but it is no longer offered.
 */
private val playerBackgroundOptions: List<PlayerBackgroundStyle> =
    PlayerBackgroundStyle.entries.filter { it != PlayerBackgroundStyle.COLOR }

@Composable
internal fun PlayerSettingsScreen(
    settings: SettingsViewModel,
    playback: PlaybackConnection?,
    onBack: () -> Unit,
) {
    val state by settings.playerCustomization.collectAsStateWithLifecycle()
    val previewState = rememberMiniPlayerPreviewState(playback)
    PlayerSettingsContent(
        state = state,
        previewState = previewState,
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
    previewState: MiniPlayerPreviewState = MiniPlayerPreviewState.Fallback,
) {
    val colors = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val bottomPadding = chromeBottomPadding()
    var seekSheetOpen by rememberSaveable { mutableStateOf(false) }

    fun tapHaptic() = haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)

    Column(
        modifier = modifier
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
                top = 8.dp,
                bottom = 28.dp + bottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "card-preview") {
                PlayerSettingsLivePreview(
                    state = state,
                    previewState = previewState,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            item(key = "card-style") {
                PlayerSettingsChoiceCard(
                    title = "Стиль",
                    subtitle = "Как выглядит обложка",
                    cardTag = "player-style-card",
                    rowTag = "player-style-row",
                    options = PlayerStyle.entries,
                    selected = state.style,
                    labelOf = ::playerStyleLabel,
                    tagOf = { "player-style-${it.storageKey}" },
                    onSelect = {
                        tapHaptic()
                        onStyle(it)
                    },
                ) { option, selected ->
                    PlayerStyleThumbnail(
                        style = option,
                        selected = selected,
                    )
                }
            }

            item(key = "card-background") {
                PlayerSettingsChoiceCard(
                    title = "Фон",
                    subtitle = "За элементами плеера",
                    cardTag = "player-background-card",
                    rowTag = "player-background-row",
                    options = playerBackgroundOptions,
                    selected = state.backgroundStyle,
                    labelOf = ::playerBackgroundLabel,
                    tagOf = { "player-background-option-${it.storageKey}" },
                    onSelect = {
                        tapHaptic()
                        onBackgroundStyle(it)
                    },
                ) { option, selected ->
                    PlayerBackgroundThumbnail(
                        style = option,
                        selected = selected,
                    )
                }
            }

            item(key = "card-title") {
                PlayerSettingsChoiceCard(
                    title = "Заголовок",
                    subtitle = "Где стоит название трека",
                    cardTag = "player-title-card",
                    rowTag = "player-title-row",
                    options = PlayerTitleAlignment.entries,
                    selected = state.titleAlignment,
                    labelOf = ::playerTitleAlignmentLabel,
                    tagOf = { "player-title-option-${it.storageKey}" },
                    onSelect = {
                        tapHaptic()
                        onTitleAlignment(it)
                    },
                ) { option, selected ->
                    TitleAlignmentPreview(
                        alignment = option,
                        active = selected,
                        compactChip = false,
                    )
                }
            }

            item(key = "card-queue") {
                PlayerSettingsChoiceCard(
                    title = "Очередь",
                    subtitle = "Как выглядит очередь",
                    cardTag = "player-queue-card",
                    rowTag = "player-queue-row",
                    options = PlayerQueueStyle.entries,
                    selected = state.queueStyle,
                    labelOf = ::playerQueueStyleLabel,
                    tagOf = { "player-queue-option-${it.storageKey}" },
                    onSelect = {
                        tapHaptic()
                        onQueueStyle(it)
                    },
                ) { option, selected ->
                    QueueStylePreview(
                        style = option,
                        active = selected,
                        compactChip = false,
                    )
                }
            }

            item(key = "card-play-button") {
                PlayerSettingsChoiceCard(
                    title = "Кнопка воспроизведения",
                    subtitle = "Форма кнопки play",
                    cardTag = "player-playbutton-card",
                    rowTag = "player-playbutton-row",
                    options = PlayerPlayButtonShape.entries,
                    selected = state.playButtonShape,
                    labelOf = ::playerPlayButtonShapeLabel,
                    tagOf = { "player-playbutton-option-${it.storageKey}" },
                    onSelect = {
                        tapHaptic()
                        onPlayButtonShape(it)
                    },
                ) { option, selected ->
                    PlayButtonShapePreview(
                        shape = option,
                        active = selected,
                        compactChip = false,
                    )
                }
            }

            item(key = "card-seekbar") {
                PlayerSettingsSeekCard(
                    style = state.seekBarStyle,
                    animate = !seekSheetOpen,
                    onClick = {
                        tapHaptic()
                        seekSheetOpen = true
                    },
                )
            }

            item(key = "card-cover-in-cover") {
                PlayerSettingsSwitchCard(
                    title = "Обложка в обложке",
                    subtitle = "Показывать маленькую обложку в плеере",
                    checked = state.coverInCover,
                    onCheckedChange = {
                        tapHaptic()
                        onCoverInCover(it)
                    },
                    tag = "player-setting-cover-in-cover",
                )
            }
        }
    }

    if (seekSheetOpen) {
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
                seekSheetOpen = false
            },
            onDismiss = { seekSheetOpen = false },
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
}

@Composable
private fun PlayerSettingsTopBar(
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
            .testTag("player-settings-topbar"),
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
                .testTag("player-settings-back"),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedIcon(
                LiquidIcons.Back,
                null,
                Modifier.size(20.dp),
                tint = colors.onSurface,
            )
        }

        Text(
            text = "Плеер",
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
                .testTag("player-settings-title"),
        )
    }
}

@Composable
private fun PlayerSettingsCard(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val shape = RoundedCornerShape(20.dp)
    val surface = if (isDark) colors.surfaceContainer else colors.surface
    val borderColor = colors.outlineVariant.copy(alpha = if (isDark) 0.55f else 0.72f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(surface)
            .border(1.dp, borderColor, shape)
            .padding(top = 14.dp, bottom = 12.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(
                fontSize = 15.5.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = colors.onSurface,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .semantics { heading() },
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
            ),
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(12.dp))
        content()
    }
}

@Composable
private fun <T> PlayerSettingsChoiceCard(
    title: String,
    subtitle: String,
    cardTag: String,
    rowTag: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    tagOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    preview: @Composable (option: T, selected: Boolean) -> Unit,
) {
    PlayerSettingsCard(
        title = title,
        subtitle = subtitle,
        modifier = modifier.testTag(cardTag),
    ) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
                .testTag(rowTag),
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(options, key = { tagOf(it) }) { option ->
                val isSelected = option == selected
                PlayerSettingsOptionCard(
                    label = labelOf(option),
                    selected = isSelected,
                    onClick = { onSelect(option) },
                    tag = tagOf(option),
                ) {
                    preview(option, isSelected)
                }
            }
        }
    }
}

@Composable
private fun PlayerSettingsOptionCard(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    preview: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val reduced = LocalReduceMotion.current
    val shape = RoundedCornerShape(16.dp)
    val base = if (isDark) {
        colors.surfaceContainerHigh.copy(alpha = 0.55f)
    } else {
        colors.surfaceContainerLowest.copy(alpha = 0.92f)
    }
    val targetBg = if (selected) {
        lerp(base, colors.primary, if (isDark) 0.17f else 0.09f)
    } else {
        base
    }
    val targetBorder = if (selected) {
        colors.primary.copy(alpha = 0.92f)
    } else {
        colors.outlineVariant.copy(alpha = if (isDark) 0.55f else 0.68f)
    }
    val colorSpec = BrandedMotion.state<Color>(reduced)
    val dpSpec = BrandedMotion.state<Dp>(reduced)
    val containerColor by animateColorAsState(targetBg, colorSpec, label = "player-option-bg-$tag")
    val borderColor by animateColorAsState(targetBorder, colorSpec, label = "player-option-border-$tag")
    val borderWidth by animateDpAsState(if (selected) 1.5.dp else 1.dp, dpSpec, label = "player-option-stroke-$tag")
    val labelColor by animateColorAsState(
        targetValue = if (selected) colors.onSurface else colors.onSurfaceVariant,
        animationSpec = colorSpec,
        label = "player-option-label-$tag",
    )

    val interactionSource = remember { MutableInteractionSource() }
    val pressScale = rememberCardPressScale(interactionSource, reduced)

    Box(
        modifier = modifier
            .width(PLAYER_OPTION_WIDTH)
            .height(PLAYER_OPTION_HEIGHT)
            .graphicsLayer {
                scaleX = pressScale.value
                scaleY = pressScale.value
            }
            .clip(shape)
            .background(containerColor)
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
            .testTag(tag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 8.dp, end = 8.dp, top = 16.dp, bottom = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                preview()
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }

        StyleSelectionBadge(
            selected = selected,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 6.dp, end = 6.dp),
            size = 18.dp,
            testTagPrefix = "player-option",
        )
    }
}

@Composable
private fun PlayerSettingsSeekCard(
    style: PlayerSeekBarStyle,
    animate: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val reduced = LocalReduceMotion.current
    val rowShape = RoundedCornerShape(14.dp)
    val rowBg = if (isDark) {
        colors.surfaceContainerHigh.copy(alpha = 0.52f)
    } else {
        colors.surfaceContainerLowest.copy(alpha = 0.78f)
    }
    val rowBorder = colors.outlineVariant.copy(alpha = if (isDark) 0.45f else 0.62f)
    val interactionSource = remember { MutableInteractionSource() }
    val pressScale = rememberCardPressScale(interactionSource, reduced)

    PlayerSettingsCard(
        title = "Ползунок",
        subtitle = "Вид полосы перемотки",
        modifier = modifier.testTag("player-setting-seekbar-card"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .graphicsLayer {
                    scaleX = pressScale.value
                    scaleY = pressScale.value
                }
                .clip(rowShape)
                .background(rowBg)
                .border(0.8.dp, rowBorder, rowShape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = rememberBrandedIndication(),
                    role = Role.Button,
                    onClick = onClick,
                )
                .semantics {
                    stateDescription = playerSeekBarStyleLabel(style)
                }
                .padding(horizontal = 12.dp, vertical = 9.dp)
                .testTag("player-setting-seekbar"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(30.dp),
                contentAlignment = Alignment.Center,
            ) {
                SeekBarStylePreview(
                    style = style,
                    active = true,
                    compactChip = false,
                    modifier = Modifier.fillMaxSize(),
                    animate = animate,
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = playerSeekBarStyleLabel(style),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(3.dp))
            AnimatedIcon(
                LiquidIcons.Chevron,
                null,
                Modifier.size(14.dp),
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PlayerSettingsSwitchCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val shape = RoundedCornerShape(20.dp)
    val surface = if (isDark) colors.surfaceContainer else colors.surface
    val borderColor = colors.outlineVariant.copy(alpha = if (isDark) 0.55f else 0.72f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(surface)
            .border(1.dp, borderColor, shape)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .semantics {
                stateDescription = if (checked) "Включено" else "Выключено"
            }
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = 15.5.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = colors.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                ),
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

    // Material3 owns the sheet show/hide/dismiss motion (documented D2 exception);
    // the card state changes inside still follow BrandedMotion and LocalReduceMotion.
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
                val colorSpec = BrandedMotion.state<Color>(reduced)
                val dpSpec = BrandedMotion.state<Dp>(reduced)
                val cardBg by animateColorAsState(
                    targetValue = if (isSelected) selectedCardBg else unselectedCardBg,
                    animationSpec = colorSpec,
                    label = "$tagPrefix-card-bg-$index",
                )
                val borderColor by animateColorAsState(
                    targetValue = if (isSelected) colors.primary.copy(alpha = 0.28f) else Color.Transparent,
                    animationSpec = colorSpec,
                    label = "$tagPrefix-card-border-$index",
                )
                val borderWidth by animateDpAsState(
                    targetValue = if (isSelected) 1.dp else 0.dp,
                    animationSpec = dpSpec,
                    label = "$tagPrefix-card-stroke-$index",
                )
                val labelColor by animateColorAsState(
                    targetValue = if (isSelected) colors.onSurface else colors.onSurfaceVariant,
                    animationSpec = colorSpec,
                    label = "$tagPrefix-card-label-$index",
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
                            .border(borderWidth, borderColor, cardShape),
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
                        color = labelColor,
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
