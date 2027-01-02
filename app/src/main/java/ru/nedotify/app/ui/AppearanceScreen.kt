package ru.nedotify.app.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import ru.nedotify.app.data.Appearance
import ru.nedotify.app.data.PreferenceValues
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.controls.BrandedSlider
import ru.nedotify.app.ui.style.controls.BrandedSwitch
import ru.nedotify.app.ui.style.rememberBrandedIndication
import ru.nedotify.app.ui.tokens.DesignTokens

private data class AppearanceModeOption(
    val id: String,
    val label: String,
    val subtitle: String? = null,
)

internal data class AppearanceRadioOption(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector? = null,
    val fontFamilyPreview: FontFamily? = null,
    val tabPreviewId: String? = null,
)

private val supportedThemeModes = listOf(
    AppearanceModeOption("system", "Системная", "Авто"),
    AppearanceModeOption("dark", "Тёмная"),
    AppearanceModeOption("light", "Светлая"),
)

private data class TabSegmentOption(
    val id: String,
    val label: String,
)

private val inlineTabStyleOptions = listOf(
    TabSegmentOption("standard", "Стандартный"),
    TabSegmentOption("compact", "Компактный"),
    TabSegmentOption("dots", "Точки"),
)

internal fun appearanceAccentLabel(id: String): String = when (id) {
    "track" -> "Спектр"
    "neutral" -> "Туман"
    "amoled" -> "Полночь"
    "blue" -> "Лазурь"
    "mint" -> "Эвкалипт"
    "violet" -> "Аметист"
    "floral" -> "Сакура"
    "sand" -> "Дюна"
    "cyan" -> "Лагуна"
    "sunset" -> "Янтарь"
    "graphite" -> "Антрацит"
    "system" -> "Синхро"
    else -> id.replaceFirstChar { it.uppercase() }
}

private fun accentSwatchColor(id: String): Color = when (id) {
    "neutral" -> Color(0xFF68737E)
    "amoled" -> Color(0xFF000000)
    "blue" -> Color(0xFF8EC5FF)
    "mint" -> Color(0xFF69F0C8)
    "violet" -> Color(0xFF8A38F5)
    "floral" -> Color(0xFFFAD0DE)
    "sand" -> Color(0xFFE2C39B)
    "cyan" -> Color(0xFF2CB5C9)
    "sunset" -> Color(0xFFFFB24D)
    "graphite" -> Color(0xFF2F343C)
    else -> Color(0xFF68737E)
}

private fun fontFamilyLabel(id: String): String = when (id) {
    "inter" -> "Inter"
    "system" -> "Системный"
    "serif" -> "С засечками"
    "mono" -> "Моно"
    else -> "Стандартный"
}

private fun glassTierLabel(id: String): String = when (id) {
    "ultra" -> "Ультра"
    "none" -> "Без блюра"
    else -> "Баланс"
}

internal val tabStyleOptions = listOf(
    AppearanceRadioOption("standard", "Стандартный", "Панель во всю нижнюю кромку", tabPreviewId = "standard"),
    AppearanceRadioOption("rounded", "Закруглённый", "Та же панель со скруглёнными верхними углами", tabPreviewId = "rounded"),
    AppearanceRadioOption("floating", "Плавающий", "Панель парит над кромкой", tabPreviewId = "floating"),
    AppearanceRadioOption("compact", "Компактный", "Меньшая и узкая панель над кромкой", tabPreviewId = "compact"),
)

private val fontFamilyOptions = listOf(
    AppearanceRadioOption("default", "Стандартный", "Фирменная пара Unbounded + Inter"),
    AppearanceRadioOption("inter", "Inter", "Чистая современная гарнитура без засечек"),
    AppearanceRadioOption("system", "Системный", "Шрифт по умолчанию из настроек Android", fontFamilyPreview = FontFamily.SansSerif),
    AppearanceRadioOption("serif", "С засечками", "Выразительный классический стиль", fontFamilyPreview = FontFamily.Serif),
    AppearanceRadioOption("mono", "Моноширинный", "Технический ритм с равной шириной символов", fontFamilyPreview = FontFamily.Monospace),
)

private val glassTierOptions = listOf(
    AppearanceRadioOption("balanced", "Баланс", "Оптимальное размытие и производительность", icon = AppearanceIcons.Balance),
    AppearanceRadioOption("ultra", "Ультра", "Максимальное качество, высокая нагрузка", icon = AppearanceIcons.Layers),
    AppearanceRadioOption("none", "Без блюра", "Отключение размытия для экономии батареи", icon = AppearanceIcons.BlurOff),
)

/**
 * The app-wide "Размер шрифта" preference scales MaterialTheme typography (bodyMedium is
 * 16sp at the default 16px setting). Local Appearance metrics follow the same scale so the
 * settings screen itself reflects the chosen font size instead of staying frozen.
 */
@Composable
private fun appearanceFontScale(): Float =
    (MaterialTheme.typography.bodyMedium.fontSize.value / 16f).coerceIn(0.75f, 1.4f)

@Composable
private fun appearanceSectionTitleStyle(): TextStyle {
    val scale = appearanceFontScale()
    return MaterialTheme.typography.bodyMedium.copy(
        fontSize = (17f * scale).sp,
        lineHeight = (22f * scale).sp,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun appearanceRowTitleStyle(): TextStyle {
    val scale = appearanceFontScale()
    return MaterialTheme.typography.bodyMedium.copy(
        fontSize = (15f * scale).sp,
        lineHeight = (20f * scale).sp,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun appearanceSubtitleStyle(): TextStyle {
    val scale = appearanceFontScale()
    return MaterialTheme.typography.bodySmall.copy(
        fontSize = (12.5f * scale).sp,
        lineHeight = (16.5f * scale).sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    )
}

/**
 * Modular Appearance («Внешний вид») screen composed of independent sections.
 * Every control is persisted in Preferences and wired into live rendering.
 */
@Composable
internal fun AppearanceScreen(
    appearance: Appearance,
    onMode: (String) -> Unit,
    onAccent: (String) -> Unit,
    onTabStyle: (String) -> Unit,
    onShowPlatforms: (Boolean) -> Unit,
    onShowNavLabels: (Boolean) -> Unit,
    onFontFamily: (String) -> Unit,
    onFontSizeSp: (Int) -> Unit,
    onGlass: (Boolean) -> Unit,
    onGlassTier: (String) -> Unit,
    onGlassOpacity: (Int) -> Unit,
    onGlassBlurPx: (Int) -> Unit,
    onBackgroundBlurPx: (Int) -> Unit,
    onBackground: (Boolean) -> Unit,
    onReduceMotion: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    onReset: () -> Unit = {},
    showDockSetting: Boolean = false,
    showInnerScreenToggle: Boolean = false,
    screenRole: DisplayScreenRole = DisplayScreenRole.SINGLE,
    wideScreenNow: Boolean = false,
    onDockPlacement: (String) -> Unit = {},
    onDockOnInnerScreen: (Boolean) -> Unit = {},
    onSwapDockBars: (Boolean) -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val systemDark = isSystemInDarkTheme()
    val previewDark = appearanceIsDark(appearance, systemDark)
    val accents = remember { PreferenceValues.accents }
    val bottomPadding = chromeBottomPadding()

    var fontSheetOpen by rememberSaveable { mutableStateOf(false) }
    var glassSheetOpen by rememberSaveable { mutableStateOf(false) }
    var resetConfirmOpen by rememberSaveable { mutableStateOf(false) }

    var draftOpacity by remember(appearance.glassOpacity) { mutableFloatStateOf(appearance.glassOpacity.toFloat()) }
    var draftGlassBlur by remember(appearance.glassBlurPx) { mutableFloatStateOf(appearance.glassBlurPx.toFloat()) }
    var draftBgBlur by remember(appearance.backgroundBlurPx) { mutableFloatStateOf(appearance.backgroundBlurPx.toFloat()) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .testTag("appearance-screen"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AppearanceTopBar(
            onBack = onBack,
            onResetClick = { resetConfirmOpen = true },
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )

        LazyColumn(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 24.dp + bottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item(key = "mode") {
                AppearanceModeSection(
                    appearance = appearance,
                    activeMode = appearance.mode,
                    onMode = onMode,
                )
            }
            item(key = "accent") {
                AppearanceAccentSection(
                    appearance = appearance,
                    accents = accents,
                    previewDark = previewDark,
                    onAccent = onAccent,
                )
            }
            item(key = "interface") {
                AppearanceInterfaceSection(
                    appearance = appearance,
                    onTabStyle = onTabStyle,
                    onShowPlatforms = onShowPlatforms,
                    onShowNavLabels = onShowNavLabels,
                    onSwapDockBars = onSwapDockBars,
                    showDockSetting = showDockSetting,
                    showInnerScreenToggle = showInnerScreenToggle,
                    screenRole = screenRole,
                    wideScreenNow = wideScreenNow,
                    onDockPlacement = onDockPlacement,
                    onDockOnInnerScreen = onDockOnInnerScreen,
                )
            }
            item(key = "font") {
                AppearanceFontSection(
                    appearance = appearance,
                    onOpenFontFamily = { fontSheetOpen = true },
                    onFontSizeSp = onFontSizeSp,
                )
            }
            item(key = "glass") {
                AppearanceGlassSection(
                    appearance = appearance,
                    draftOpacity = draftOpacity,
                    draftGlassBlur = draftGlassBlur,
                    draftBgBlur = draftBgBlur,
                    onGlass = onGlass,
                    onOpenGlassTier = { glassSheetOpen = true },
                    onDraftOpacity = { draftOpacity = it },
                    onCommitOpacity = { onGlassOpacity(draftOpacity.roundToInt()) },
                    onDraftGlassBlur = { draftGlassBlur = it },
                    onCommitGlassBlur = { onGlassBlurPx(draftGlassBlur.roundToInt()) },
                    onDraftBgBlur = { draftBgBlur = it },
                    onCommitBgBlur = { onBackgroundBlurPx(draftBgBlur.roundToInt()) },
                    onBackground = onBackground,
                    onReduceMotion = onReduceMotion,
                )
            }
        }
    }

    if (fontSheetOpen) {
        AppearanceRadioSheet(
            title = "Шрифт",
            subtitle = "Шрифт всего приложения",
            options = fontFamilyOptions,
            selectedId = appearance.fontFamily,
            confirmActions = false,
            onConfirm = { selected ->
                onFontFamily(selected)
                fontSheetOpen = false
            },
            onDismiss = { fontSheetOpen = false },
        )
    }

    if (glassSheetOpen) {
        AppearanceRadioSheet(
            title = "Тип стекла",
            subtitle = "Качество размытия и нагрузка на систему",
            options = glassTierOptions,
            selectedId = appearance.glassTier,
            confirmActions = true,
            onConfirm = { selected ->
                onGlassTier(selected)
                glassSheetOpen = false
            },
            onDismiss = { glassSheetOpen = false },
        )
    }

    if (resetConfirmOpen) {
        LiquidAlertDialog(
            onDismissRequest = { resetConfirmOpen = false },
            title = { Text("Сбросить внешний вид?") },
            text = { Text("Настройки темы, шрифта и стекла вернутся к значениям по умолчанию.") },
            confirmButton = {
                WindowAction(
                    onClick = {
                        resetConfirmOpen = false
                        onReset()
                    },
                    closeOnClick = true,
                ) {
                    Text("Сбросить")
                }
            },
            dismissButton = {
                WindowAction(
                    onClick = { resetConfirmOpen = false },
                    closeOnClick = true,
                ) {
                    Text("Отмена")
                }
            },
        )
    }
}

@Composable
private fun AppearanceTopBar(
    onBack: () -> Unit,
    onResetClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .heightIn(min = 50.dp)
            .testTag("appearance-topbar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrandedIconButton(
            onClick = onBack,
            contentDescription = "Назад",
            modifier = Modifier.testTag("appearance-back"),
        ) {
            AnimatedIcon(
                LiquidIcons.Back,
                contentDescription = null,
                modifier = Modifier.size(21.dp),
                tint = colors.onBackground,
            )
        }
        Text(
            text = "Внешний вид",
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = (20f * appearanceFontScale()).sp,
                fontWeight = FontWeight.Bold,
            ),
            color = colors.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp)
                .semantics { heading() },
        )
        BrandedIconButton(
            onClick = onResetClick,
            contentDescription = "Сбросить внешний вид",
            modifier = Modifier.testTag("appearance-reset"),
        ) {
            AnimatedIcon(
                AppearanceIcons.Reset,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

/** Unified section heading. */
@Composable
internal fun AppearanceSectionHeader(
    title: String,
    trailing: String? = null,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            title,
            style = appearanceSectionTitleStyle(),
            color = colors.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                trailing,
                style = appearanceSubtitleStyle(),
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

/** Unified rounded container for every independent section card. */
@Composable
internal fun AppearanceSectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.5f), shape),
        content = content,
    )
}

/** Unified boolean toggle row. Tapping anywhere on the row or the switch toggles state. */
@Composable
internal fun AppearanceToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
            .semantics { stateDescription = if (checked) "Включено" else "Выключено" }
            .padding(horizontal = DesignTokens.Spacing.lg.dp, vertical = DesignTokens.Spacing.md.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = appearanceRowTitleStyle(),
                color = colors.onSurface,
            )
            Text(
                subtitle,
                style = appearanceSubtitleStyle(),
                color = colors.onSurfaceVariant,
            )
        }
        BrandedSwitch(checked = checked, onCheckedChange = null)
    }
}

/** Unified clickable setting row with custom trailing control. */
@Composable
internal fun AppearanceSettingRow(
    title: String,
    subtitle: String,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val clickMod = if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .then(clickMod)
            .padding(horizontal = DesignTokens.Spacing.lg.dp, vertical = DesignTokens.Spacing.md.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = appearanceRowTitleStyle(),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle,
                style = appearanceSubtitleStyle(),
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing()
    }
}

/** Soft pill selector trailing a setting row: «Стандартный ›» / «Ультра ▾». */
@Composable
private fun AppearanceSelectorPill(
    text: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val scale = appearanceFontScale()
    Row(
        modifier
            .clip(CircleShape)
            .background(colors.surfaceContainerHigh)
            .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = (12.5f * scale).sp,
                lineHeight = (16f * scale).sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.sp,
            ),
            color = colors.onSurface,
            maxLines = 1,
            softWrap = false,
        )
        AnimatedIcon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = colors.onSurfaceVariant,
        )
    }
}

/** Unified reusable bottom sheet with radio selection for multi-option settings. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppearanceRadioSheet(
    title: String,
    subtitle: String?,
    options: List<AppearanceRadioOption>,
    selectedId: String,
    confirmActions: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pending by remember(selectedId) { mutableStateOf(selectedId) }
    val rowMotion = BrandedMotion.state<Color>(reduced)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surfaceContainer,
        contentColor = colors.onSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.outlineVariant) },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold),
                color = colors.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                options.forEach { option ->
                    val isSelected = pending == option.id
                    val rowShape = RoundedCornerShape(14.dp)
                    val rowBackground by animateColorAsState(
                        targetValue = if (isSelected) colors.surfaceContainerHigh else Color.Transparent,
                        animationSpec = rowMotion,
                        label = "radio-row-bg-${option.id}",
                    )
                    val iconBackground by animateColorAsState(
                        targetValue = if (isSelected) colors.primaryContainer else colors.surfaceContainerHigh,
                        animationSpec = rowMotion,
                        label = "radio-icon-bg-${option.id}",
                    )
                    val iconTint by animateColorAsState(
                        targetValue = if (isSelected) colors.primary else colors.onSurfaceVariant,
                        animationSpec = rowMotion,
                        label = "radio-icon-tint-${option.id}",
                    )
                    val interaction = remember { MutableInteractionSource() }
                    val pressScale = rememberCardPressScale(interaction, reduced)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                scaleX = pressScale.value
                                scaleY = pressScale.value
                            }
                            .clip(rowShape)
                            .background(rowBackground)
                            .selectable(
                                selected = isSelected,
                                interactionSource = interaction,
                                indication = rememberBrandedIndication(),
                                role = Role.RadioButton,
                                onClick = {
                                    if (confirmActions) pending = option.id else onConfirm(option.id)
                                },
                            )
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        when {
                            option.tabPreviewId != null -> TabStyleMiniPreview(
                                styleId = option.tabPreviewId,
                                active = isSelected,
                            )
                            option.icon != null -> Box(
                                Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(iconBackground),
                                contentAlignment = Alignment.Center,
                            ) {
                                AnimatedIcon(
                                    option.icon,
                                    null,
                                    Modifier.size(18.dp),
                                    tint = iconTint,
                                )
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                option.title,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = option.fontFamilyPreview ?: MaterialTheme.typography.bodyMedium.fontFamily,
                                ),
                                color = colors.onSurface,
                            )
                            Text(
                                option.subtitle,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = option.fontFamilyPreview ?: MaterialTheme.typography.bodySmall.fontFamily,
                                ),
                                color = colors.onSurfaceVariant,
                            )
                        }
                        RadioCheckIndicator(selected = isSelected)
                    }
                }
            }
            if (confirmActions) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(46.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.primary)
                            .clickable(role = Role.Button) { onConfirm(pending) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "Применить",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onPrimary,
                        )
                    }
                    Box(
                        Modifier
                            .weight(1f)
                            .height(46.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.surfaceContainerHigh)
                            .clickable(role = Role.Button, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "Закрыть",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = colors.onSurface,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun RadioCheckIndicator(selected: Boolean) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val fill by animateColorAsState(
        targetValue = if (selected) colors.primary else Color.Transparent,
        animationSpec = BrandedMotion.state(reduced),
        label = "radio-check-fill",
    )
    val stroke by animateColorAsState(
        targetValue = if (selected) Color.Transparent else colors.outline,
        animationSpec = BrandedMotion.state(reduced),
        label = "radio-check-stroke",
    )
    Box(
        Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(fill)
            .border(1.5.dp, stroke, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.animation.AnimatedVisibility(
            visible = selected,
            enter = if (reduced) EnterTransition.None else
                fadeIn(BrandedMotion.state(false)) +
                    scaleIn(BrandedMotion.state(false), initialScale = .6f),
            exit = if (reduced) ExitTransition.None else
                fadeOut(BrandedMotion.switch(false)) +
                    scaleOut(BrandedMotion.switch(false), targetScale = .6f),
        ) {
            AnimatedIcon(LiquidIcons.Check, null, Modifier.size(13.dp), tint = colors.onPrimary)
        }
    }
}

/**
 * 3 visual phone-preview theme mode cards (Системная / Тёмная / Светлая)
 * with check badge and subtle accent outline on the selected mode.
 */
@Composable
internal fun AppearanceModeSection(
    appearance: Appearance,
    activeMode: String,
    onMode: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AppearanceSectionHeader("Режим темы")
        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Max)
                .selectableGroup()
                .testTag("appearance-mode-section"),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            supportedThemeModes.forEach { option ->
                ModePreviewTile(
                    option = option,
                    selected = activeMode == option.id,
                    onClick = { onMode(option.id) },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun ModePreviewTile(
    option: AppearanceModeOption,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hostColors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val ringColor by animateColorAsState(
        targetValue = if (selected) hostColors.primary else hostColors.outlineVariant.copy(alpha = 0.65f),
        animationSpec = BrandedMotion.state(reduced),
        label = "mode-ring",
    )
    val cardBackground by animateColorAsState(
        targetValue = if (selected) hostColors.primary.copy(alpha = 0.04f).compositeOver(hostColors.surface) else hostColors.surface,
        animationSpec = BrandedMotion.state(reduced),
        label = "mode-bg",
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) hostColors.onSurface else hostColors.onSurfaceVariant,
        animationSpec = BrandedMotion.state(reduced),
        label = "mode-label",
    )
    val ringWidth by animateDpAsState(
        targetValue = if (selected) 1.75.dp else 1.dp,
        animationSpec = BrandedMotion.state(reduced),
        label = "mode-ring-width",
    )
    val outerShape = RoundedCornerShape(16.dp)
    val previewShape = RoundedCornerShape(11.dp)
    val diagonalPath = remember { Path() }

    Column(
        modifier
            .clip(outerShape)
            .background(cardBackground)
            .border(ringWidth, ringColor, outerShape)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(90.dp)
                .clip(previewShape),
        ) {
            when (option.id) {
                "system" -> Box(Modifier.fillMaxSize()) {
                    // Right / night half
                    PhoneModeIllustration(
                        dark = true,
                        backdropBrush = Brush.verticalGradient(
                            listOf(Color(0xFF172336), Color(0xFF3E3557)),
                        ),
                        modifier = Modifier.fillMaxSize(),
                    )
                    // Left / day half clipped along a crisp diagonal
                    Box(
                        Modifier
                            .fillMaxSize()
                            .drawWithContent {
                                diagonalPath.rewind()
                                diagonalPath.moveTo(0f, 0f)
                                diagonalPath.lineTo(size.width * 0.62f, 0f)
                                diagonalPath.lineTo(size.width * 0.38f, size.height)
                                diagonalPath.lineTo(0f, size.height)
                                diagonalPath.close()
                                clipPath(diagonalPath) {
                                    this@drawWithContent.drawContent()
                                }
                                drawLine(
                                    color = Color.White.copy(alpha = 0.85f),
                                    start = Offset(size.width * 0.62f, 0f),
                                    end = Offset(size.width * 0.38f, size.height),
                                    strokeWidth = 1.5.dp.toPx(),
                                )
                            },
                    ) {
                        PhoneModeIllustration(
                            dark = false,
                            backdropBrush = Brush.verticalGradient(
                                listOf(Color(0xFFAECAE8), Color(0xFFF3DEC8)),
                            ),
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                "dark" -> PhoneModeIllustration(
                    dark = true,
                    backdropBrush = SolidColor(Color(0xFF1E2630)),
                    modifier = Modifier.fillMaxSize(),
                )
                else -> PhoneModeIllustration(
                    dark = false,
                    backdropBrush = SolidColor(Color(0xFFF1F3F6)),
                    modifier = Modifier.fillMaxSize(),
                )
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = selected,
                modifier = Modifier.align(Alignment.TopEnd),
                enter = if (reduced) EnterTransition.None else
                    fadeIn(BrandedMotion.state(false)) +
                        scaleIn(BrandedMotion.state(false), initialScale = .6f),
                exit = if (reduced) ExitTransition.None else
                    fadeOut(BrandedMotion.switch(false)) +
                        scaleOut(BrandedMotion.switch(false), targetScale = .6f),
            ) {
                Box(
                    Modifier
                        .padding(5.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(hostColors.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedIcon(
                        LiquidIcons.Check,
                        contentDescription = null,
                        modifier = Modifier.size(11.dp),
                        tint = hostColors.onPrimary,
                    )
                }
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 4.dp, start = 2.dp, end = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            val scale = appearanceFontScale()
            Text(
                option.label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = (13f * scale).sp,
                    lineHeight = (17f * scale).sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = labelColor,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(minFontSize = (9.5f * scale).sp, maxFontSize = (13f * scale).sp),
                modifier = Modifier.fillMaxWidth(),
            )
            if (option.subtitle != null) {
                Text(
                    option.subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = (11f * scale).sp,
                        lineHeight = (14f * scale).sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    color = hostColors.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun PhoneModeIllustration(
    dark: Boolean,
    backdropBrush: Brush,
    modifier: Modifier = Modifier,
) {
    val bezelColor = if (dark) Color(0xFF0A0C0F) else Color(0xFF1A1E24)
    val screenColor = if (dark) Color(0xFF151921) else Color(0xFFFFFFFF)
    val islandColor = if (dark) Color(0xFF050608) else Color(0xFF1A1E24)
    val lineColor = if (dark) Color(0xFF2B323D) else Color(0xFFE3E7ED)
    val moonColor = Color(0xFFD6DCE5)
    val sunColor = Color(0xFFF6B728)

    Canvas(modifier) {
        drawRect(backdropBrush)

        val phoneW = size.width * 0.62f
        val phoneLeft = (size.width - phoneW) / 2f
        val phoneTop = size.height * 0.12f
        val phoneH = size.height - phoneTop + 10.dp.toPx()
        val outerRadius = 12.dp.toPx()
        val bezel = 2.2.dp.toPx()

        // Outer phone frame
        drawRoundRect(
            color = bezelColor,
            topLeft = Offset(phoneLeft, phoneTop),
            size = Size(phoneW, phoneH),
            cornerRadius = CornerRadius(outerRadius, outerRadius),
        )

        // Screen surface
        val screenLeft = phoneLeft + bezel
        val screenTop = phoneTop + bezel
        val screenW = (phoneW - bezel * 2f).coerceAtLeast(1f)
        val screenH = (phoneH - bezel * 2f).coerceAtLeast(1f)
        val innerRadius = (outerRadius - bezel).coerceAtLeast(4.dp.toPx())
        drawRoundRect(
            color = screenColor,
            topLeft = Offset(screenLeft, screenTop),
            size = Size(screenW, screenH),
            cornerRadius = CornerRadius(innerRadius, innerRadius),
        )

        // Dynamic Island pill
        val pillW = screenW * 0.34f
        val pillH = 4.dp.toPx()
        drawRoundRect(
            color = islandColor,
            topLeft = Offset(screenLeft + (screenW - pillW) / 2f, screenTop + 4.dp.toPx()),
            size = Size(pillW, pillH),
            cornerRadius = CornerRadius(pillH / 2f, pillH / 2f),
        )

        // Moon (dark) or Sun (light) in upper-right corner of the phone screen
        val iconCenter = Offset(screenLeft + screenW * 0.77f, screenTop + 15.dp.toPx())
        if (dark) {
            val r = 4.dp.toPx()
            drawCircle(color = moonColor, radius = r, center = iconCenter)
            drawCircle(
                color = screenColor,
                radius = r * 0.85f,
                center = Offset(iconCenter.x + r * 0.45f, iconCenter.y - r * 0.25f),
            )
        } else {
            val r = 2.6.dp.toPx()
            drawCircle(color = sunColor, radius = r, center = iconCenter)
            val rayStart = r + 1.3.dp.toPx()
            val rayEnd = r + 2.5.dp.toPx()
            for (i in 0 until 8) {
                val angle = Math.toRadians(i * 45.0)
                val dx = cos(angle).toFloat()
                val dy = sin(angle).toFloat()
                drawLine(
                    color = sunColor,
                    start = Offset(iconCenter.x + dx * rayStart, iconCenter.y + dy * rayStart),
                    end = Offset(iconCenter.x + dx * rayEnd, iconCenter.y + dy * rayEnd),
                    strokeWidth = 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }

        // Three skeleton content bars inside the screen
        val barLeft = screenLeft + screenW * 0.14f
        val barMaxW = screenW * 0.72f
        val barH = 3.8.dp.toPx()
        val barStartY = screenTop + 29.dp.toPx()
        val barGap = 7.5.dp.toPx()
        listOf(0.86f, 0.96f, 0.68f).forEachIndexed { index, widthFraction ->
            val y = barStartY + index * barGap
            drawRoundRect(
                color = lineColor,
                topLeft = Offset(barLeft, y),
                size = Size(barMaxW * widthFraction, barH),
                cornerRadius = CornerRadius(barH / 2f, barH / 2f),
            )
        }
    }
}

@Composable
internal fun AppearanceAccentSection(
    appearance: Appearance,
    accents: List<String>,
    previewDark: Boolean,
    onAccent: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AppearanceSectionHeader("Цветовая тема")
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .testTag("appearance-accent-section"),
        ) {
            val fontScale = LocalDensity.current.fontScale
            val columns = when {
                maxWidth < 250.dp || fontScale >= 1.6f -> 2
                maxWidth < 330.dp || fontScale >= 1.3f -> 3
                else -> 4
            }
            val rows = remember(accents, columns) { accents.chunked(columns) }
            Column(
                Modifier.fillMaxWidth().selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                rows.forEach { rowItems ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        rowItems.forEach { id ->
                            AccentSwatchTile(
                                id = id,
                                label = appearanceAccentLabel(id),
                                selected = appearance.accent == id,
                                onClick = { onAccent(id) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(columns - rowItems.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
                LiquidReveal(appearance.accent == "system" || appearance.accent == "track") {
                    Text(
                        if (appearance.accent == "track") {
                            "Палитра и акцент динамически подстраиваются под обложку текущего играющего трека."
                        } else {
                            "Акцент берётся из палитры обоев Android. Тёмная и светлая тема выбираются отдельно."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AccentSwatchTile(
    id: String,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hostColors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val ringColor by animateColorAsState(
        targetValue = if (selected) hostColors.primary else hostColors.outlineVariant.copy(alpha = 0.65f),
        animationSpec = BrandedMotion.state(reduced),
        label = "swatch-ring",
    )
    val chipBg by animateColorAsState(
        targetValue = if (selected) hostColors.primary.copy(alpha = 0.09f).compositeOver(hostColors.surface) else hostColors.surface,
        animationSpec = BrandedMotion.state(reduced),
        label = "swatch-bg",
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) hostColors.onSurface else hostColors.onSurfaceVariant,
        animationSpec = BrandedMotion.state(reduced),
        label = "swatch-label",
    )
    val ringWidth by animateDpAsState(
        targetValue = if (selected) 1.5.dp else 1.dp,
        animationSpec = BrandedMotion.state(reduced),
        label = "swatch-border-width",
    )
    val chipShape = RoundedCornerShape(12.dp)

    val scale = appearanceFontScale()
    Row(
        modifier
            .heightIn(min = 42.dp)
            .clip(chipShape)
            .background(chipBg)
            .border(ringWidth, ringColor, chipShape)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 5.dp, vertical = 8.dp)
            .testTag("appearance-accent-$id"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AccentColorSwatchBox(id = id)
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = (10.5f * scale).sp,
                    lineHeight = (14f * scale).sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    letterSpacing = 0.sp,
                ),
                color = labelColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = (7.5f * scale).sp,
                    maxFontSize = (10.5f * scale).sp,
                ),
                modifier = Modifier.weight(1f),
            )
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = selected,
            enter = if (reduced) EnterTransition.None else
                expandHorizontally(BrandedMotion.state(false)) +
                    fadeIn(BrandedMotion.state(false)) +
                    scaleIn(BrandedMotion.state(false), initialScale = .7f),
            exit = if (reduced) ExitTransition.None else
                shrinkHorizontally(BrandedMotion.switch(false)) +
                    fadeOut(BrandedMotion.switch(false)) +
                    scaleOut(BrandedMotion.switch(false), targetScale = .7f),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(4.dp))
                Box(
                    Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(hostColors.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedIcon(
                        LiquidIcons.Check,
                        contentDescription = null,
                        modifier = Modifier.size(9.dp),
                        tint = hostColors.onPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun AccentColorSwatchBox(id: String) {
    val hostColors = MaterialTheme.colorScheme
    val isDark = hostColors.background.luminance() < 0.5f
    val borderColor = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.12f)
    val shape = RoundedCornerShape(5.dp)
    val swatchSize = 18.dp

    when (id) {
        "track" -> Box(
            Modifier
                .size(swatchSize)
                .clip(shape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color(0xFF4CC9FF),
                            Color(0xFF8A5CFF),
                            Color(0xFFFF6BA9),
                            Color(0xFFFFCA58),
                        ),
                    ),
                )
                .border(0.8.dp, borderColor, shape),
        )
        "system" -> Canvas(
            Modifier
                .size(swatchSize)
                .clip(shape)
                .border(1.dp, borderColor, shape),
        ) {
            drawRect(Color.White)
            val triangle = Path().apply {
                moveTo(size.width, 0f)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            drawPath(triangle, Color(0xFF101216))
        }
        else -> Box(
            Modifier
                .size(swatchSize)
                .clip(shape)
                .background(accentSwatchColor(id))
                .border(0.8.dp, borderColor, shape),
        )
    }
}

@Composable
private fun AppearanceInterfaceSection(
    appearance: Appearance,
    onTabStyle: (String) -> Unit,
    onShowPlatforms: (Boolean) -> Unit,
    onShowNavLabels: (Boolean) -> Unit,
    onSwapDockBars: (Boolean) -> Unit,
    showDockSetting: Boolean,
    showInnerScreenToggle: Boolean,
    screenRole: DisplayScreenRole,
    wideScreenNow: Boolean,
    onDockPlacement: (String) -> Unit,
    onDockOnInnerScreen: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AppearanceSectionHeader("Элементы интерфейса")
        AppearanceSectionCard(modifier = Modifier.testTag("appearance-interface-section")) {
            TabStyleSegmentedRow(
                selectedStyle = appearance.tabStyle,
                onSelectStyle = onTabStyle,
            )
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            AppearanceToggleRow(
                title = "Подписи вкладок",
                subtitle = "Показывать названия разделов под иконками нижней панели",
                checked = appearance.navLabels,
                onCheckedChange = onShowNavLabels,
            )
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            AppearanceToggleRow(
                title = "Показывать площадки",
                subtitle = "Отображает площадки трека в плеере и карточке",
                checked = appearance.showPlatforms,
                onCheckedChange = onShowPlatforms,
            )
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            AppearanceToggleRow(
                title = "Поменять местами плеер и навигацию",
                subtitle = "Отображать панель вкладок выше мини-плеера (в боковой панели — сверху)",
                checked = appearance.swapDockBars,
                onCheckedChange = onSwapDockBars,
                modifier = Modifier.testTag("appearance-swap-dock-bars"),
            )
            if (showDockSetting) {
                ProfileDivider(DesignTokens.Spacing.lg.dp)
                DockPlacementControls(
                    selectedPlacement = appearance.dockPlacement,
                    dockOnInnerScreen = appearance.dockOnInnerScreen,
                    showInnerScreenToggle = showInnerScreenToggle,
                    screenRole = screenRole,
                    wideScreenNow = wideScreenNow,
                    onSelectPlacement = onDockPlacement,
                    onToggleInnerScreen = onDockOnInnerScreen,
                )
            }
        }
    }
}

@Composable
internal fun DockPlacementControls(
    selectedPlacement: String,
    dockOnInnerScreen: Boolean,
    showInnerScreenToggle: Boolean,
    screenRole: DisplayScreenRole,
    wideScreenNow: Boolean,
    onSelectPlacement: (String) -> Unit,
    onToggleInnerScreen: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val options = remember {
        listOf(
            Triple("bottom", "Снизу", LiquidIcons.DockBottom),
            Triple("left", "Слева", LiquidIcons.DockLeft),
            Triple("right", "Справа", LiquidIcons.DockRight),
        )
    }
    val statusText = when {
        selectedPlacement == "bottom" ->
            "Классическое расположение вкладок и мини-плеера внизу экрана."
        screenRole == DisplayScreenRole.INNER && !dockOnInnerScreen ->
            "На внутреннем экране боковая панель отключена."
        wideScreenNow && screenRole == DisplayScreenRole.OUTER ->
            "Активно на широком внешнем экране."
        wideScreenNow ->
            "Боковая панель активна на текущем широком экране."
        else ->
            "Включится автоматически на широком экране или при раскрытии устройства."
    }
    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = DesignTokens.Spacing.lg.dp, vertical = DesignTokens.Spacing.md.dp)
                .testTag("dock-placement-controls"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Расположение панели",
                    style = appearanceRowTitleStyle(),
                    color = colors.onSurface,
                )
                Text(
                    text = statusText,
                    style = appearanceSubtitleStyle(),
                    color = colors.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                options.forEach { (id, label, icon) ->
                    val isSelected = selectedPlacement == id
                    val borderColor by animateColorAsState(
                        targetValue = if (isSelected) colors.primary else colors.outlineVariant.copy(alpha = 0.65f),
                        animationSpec = BrandedMotion.state(reduced),
                        label = "dock-placement-border-$id",
                    )
                    val tileBg by animateColorAsState(
                        targetValue = if (isSelected) colors.surfaceContainerHigh else colors.surfaceContainerLow,
                        animationSpec = BrandedMotion.state(reduced),
                        label = "dock-placement-bg-$id",
                    )
                    val borderWidth by animateDpAsState(
                        targetValue = if (isSelected) 2.dp else 1.dp,
                        animationSpec = BrandedMotion.state(reduced),
                        label = "dock-placement-border-width-$id",
                    )
                    val tint by animateColorAsState(
                        targetValue = if (isSelected) colors.primary else colors.onSurfaceVariant,
                        animationSpec = BrandedMotion.state(reduced),
                        label = "dock-placement-tint-$id",
                    )
                    val textColor by animateColorAsState(
                        targetValue = if (isSelected) colors.onSurface else colors.onSurfaceVariant,
                        animationSpec = BrandedMotion.state(reduced),
                        label = "dock-placement-text-$id",
                    )
                    val shape = RoundedCornerShape(14.dp)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(shape)
                            .background(tileBg)
                            .border(borderWidth, borderColor, shape)
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = { onSelectPlacement(id) },
                            )
                            .padding(horizontal = 6.dp, vertical = 10.dp)
                            .testTag("dock-placement-$id"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AnimatedIcon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = tint)
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        if (showInnerScreenToggle && selectedPlacement != "bottom") {
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            AppearanceToggleRow(
                title = "Включать на внутреннем экране",
                subtitle = "Использовать боковую панель в раскрытом режиме складного устройства",
                checked = dockOnInnerScreen,
                onCheckedChange = onToggleInnerScreen,
                modifier = Modifier.testTag("dock-inner-screen-toggle"),
            )
        }
    }
}

@Composable
private fun AppearanceFontSection(
    appearance: Appearance,
    onOpenFontFamily: () -> Unit,
    onFontSizeSp: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AppearanceSectionHeader("Шрифт и размер")
        AppearanceSectionCard(modifier = Modifier.testTag("appearance-font-section")) {
            AppearanceSettingRow(
                title = "Шрифт",
                subtitle = "Шрифт всего приложения",
                onClick = onOpenFontFamily,
            ) {
                AppearanceSelectorPill(
                    text = fontFamilyLabel(appearance.fontFamily),
                    icon = LiquidIcons.Chevron,
                )
            }
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            AppearanceSettingRow(
                title = "Размер шрифта",
                subtitle = "${appearance.fontSizeSp} px",
            ) {
                FontSizeStepper(
                    value = appearance.fontSizeSp,
                    onValueChange = onFontSizeSp,
                )
            }
        }
    }
}

@Composable
private fun TabStyleSegmentedRow(
    selectedStyle: String,
    onSelectStyle: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scale = appearanceFontScale()
    val activeSegment = when (selectedStyle) {
        "compact" -> "compact"
        "dots" -> "dots"
        else -> "standard"
    }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = DesignTokens.Spacing.lg.dp, vertical = 11.dp),
    ) {
        val systemFontScale = LocalDensity.current.fontScale
        val stackVertically = maxWidth < 318.dp * scale || systemFontScale >= 1.3f
        if (stackVertically) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Стиль вкладок",
                        style = appearanceRowTitleStyle(),
                        color = colors.onSurface,
                    )
                    Text(
                        "Вид нижних вкладок",
                        style = appearanceSubtitleStyle(),
                        color = colors.onSurfaceVariant,
                    )
                }
                TabStyleSegmentedPill(
                    activeSegment = activeSegment,
                    onSelectStyle = onSelectStyle,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Стиль вкладок",
                        style = appearanceRowTitleStyle(),
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "Вид нижних вкладок",
                        style = appearanceSubtitleStyle(),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TabStyleSegmentedPill(
                    activeSegment = activeSegment,
                    onSelectStyle = onSelectStyle,
                )
            }
        }
    }
}

@Composable
private fun TabStyleSegmentedPill(
    activeSegment: String,
    onSelectStyle: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val scale = appearanceFontScale()
    val outerShape = RoundedCornerShape(10.dp)
    val segmentShape = RoundedCornerShape(7.dp)

    Row(
        modifier = modifier
            .clip(outerShape)
            .background(colors.surfaceContainerHigh)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.5f), outerShape)
            .padding(3.dp)
            .selectableGroup()
            .testTag("appearance-tab-style-segmented"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        inlineTabStyleOptions.forEachIndexed { index, option ->
            val selected = activeSegment == option.id
            val nextSelected = index < inlineTabStyleOptions.lastIndex &&
                activeSegment == inlineTabStyleOptions[index + 1].id
            val bg by animateColorAsState(
                targetValue = if (selected) colors.surface else Color.Transparent,
                animationSpec = BrandedMotion.state(reduced),
                label = "tab-seg-bg-${option.id}",
            )
            val textColor by animateColorAsState(
                targetValue = if (selected) colors.onSurface else colors.onSurfaceVariant,
                animationSpec = BrandedMotion.state(reduced),
                label = "tab-seg-fg-${option.id}",
            )
            val elevation by animateDpAsState(
                targetValue = if (selected) 1.dp else 0.dp,
                animationSpec = BrandedMotion.state(reduced),
                label = "tab-seg-elevation-${option.id}",
            )
            Box(
                Modifier
                    .shadow(elevation, segmentShape)
                    .clip(segmentShape)
                    .background(bg)
                    .selectable(
                        selected = selected,
                        role = Role.RadioButton,
                        onClick = { onSelectStyle(option.id) },
                    )
                    .padding(horizontal = 6.dp, vertical = 6.dp)
                    .testTag("appearance-tab-style-${option.id}"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = (10.5f * scale).sp,
                        lineHeight = (13f * scale).sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        letterSpacing = 0.sp,
                    ),
                    color = textColor,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (index < inlineTabStyleOptions.lastIndex) {
                val dividerVisible = !selected && !nextSelected
                val dividerAlpha = animateFloatAsState(
                    targetValue = if (dividerVisible) 1f else 0f,
                    animationSpec = BrandedMotion.state(reduced),
                    label = "tab-seg-divider-a-${option.id}",
                )
                Box(
                    Modifier
                        .width(1.dp)
                        .height(12.dp)
                        .graphicsLayer {
                            val a = dividerAlpha.value
                            alpha = a
                            scaleX = a
                        }
                        .background(colors.outlineVariant.copy(alpha = 0.7f)),
                )
            }
        }
    }
}

@Composable
private fun FontSizeStepper(
    value: Int,
    onValueChange: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scale = appearanceFontScale()
    val canDecrease = value > PreferenceValues.MIN_FONT_SIZE_SP
    val canIncrease = value < PreferenceValues.MAX_FONT_SIZE_SP
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.7f), shape)
            .height(34.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(width = 36.dp, height = 34.dp)
                .clickable(enabled = canDecrease, role = Role.Button) { onValueChange(value - 1) }
                .semantics { contentDescription = "Уменьшить размер шрифта" },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "A\u2212",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = (12f * scale).sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = if (canDecrease) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
            )
        }
        Box(Modifier.width(1.dp).height(18.dp).background(colors.outlineVariant.copy(alpha = 0.65f)))
        Text(
            "$value px",
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = (12.5f * scale).sp,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
            color = colors.onSurface,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp),
        )
        Box(Modifier.width(1.dp).height(18.dp).background(colors.outlineVariant.copy(alpha = 0.65f)))
        Box(
            Modifier
                .size(width = 36.dp, height = 34.dp)
                .clickable(enabled = canIncrease, role = Role.Button) { onValueChange(value + 1) }
                .semantics { contentDescription = "Увеличить размер шрифта" },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "A+",
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = (13f * scale).sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = if (canIncrease) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
            )
        }
    }
}

@Composable
internal fun TabStyleMiniPreview(
    styleId: String,
    active: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val barColor by animateColorAsState(
        targetValue = if (active) colors.primary.copy(alpha = 0.30f) else colors.surfaceContainerHighest,
        animationSpec = BrandedMotion.state(reduced),
        label = "tab-preview-bar",
    )
    val dotActive by animateColorAsState(
        targetValue = if (active) colors.primary else colors.onSurfaceVariant,
        animationSpec = BrandedMotion.state(reduced),
        label = "tab-preview-dot",
    )
    val dotMuted = colors.onSurfaceVariant.copy(alpha = 0.5f)
    Box(
        Modifier
            .size(width = 50.dp, height = 34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.background)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.7f), RoundedCornerShape(8.dp)),
    ) {
        val barMod = when (styleId) {
            "standard" -> Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(11.dp)
                .background(barColor)
            "rounded" -> Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(12.dp)
                .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp)).background(barColor)
            "compact" -> Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).width(30.dp).height(9.dp)
                .clip(CircleShape).background(barColor)
            "dots" -> Modifier.align(Alignment.BottomCenter).padding(horizontal = 6.dp, vertical = 4.dp).fillMaxWidth().height(9.dp)
                .clip(CircleShape).background(barColor.copy(alpha = 0.55f))
            else -> Modifier.align(Alignment.BottomCenter).padding(horizontal = 4.dp, vertical = 4.dp).fillMaxWidth().height(10.dp)
                .clip(CircleShape).background(barColor)
        }
        Row(
            barMod.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            repeat(4) { index ->
                Box(
                    Modifier
                        .size(if (index == 0) 4.dp else 3.dp)
                        .clip(CircleShape)
                        .background(if (index == 0) dotActive else dotMuted),
                )
            }
        }
    }
}

@Composable
private fun AppearanceGlassSection(
    appearance: Appearance,
    draftOpacity: Float,
    draftGlassBlur: Float,
    draftBgBlur: Float,
    onGlass: (Boolean) -> Unit,
    onOpenGlassTier: () -> Unit,
    onDraftOpacity: (Float) -> Unit,
    onCommitOpacity: () -> Unit,
    onDraftGlassBlur: (Float) -> Unit,
    onCommitGlassBlur: () -> Unit,
    onDraftBgBlur: (Float) -> Unit,
    onCommitBgBlur: () -> Unit,
    onBackground: (Boolean) -> Unit,
    onReduceMotion: (Boolean) -> Unit,
) {
    val powerSave = LocalPowerSave.current
    val glassSubtitle = when {
        !appearance.glass -> "Отключено"
        appearance.reduceMotion && powerSave -> "Размытие отключено режимом производительности и энергосбережением"
        appearance.reduceMotion -> "Размытие отключено режимом производительности"
        powerSave -> "Размытие отключено энергосбережением"
        else -> "Включено (${draftOpacity.roundToInt()}%)"
    }
    val slidersEnabled = appearance.glass && !appearance.reduceMotion && !powerSave

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AppearanceSectionHeader("Прозрачность и стекло")
        AppearanceSectionCard(modifier = Modifier.testTag("appearance-glass-section")) {
            AppearanceToggleRow(
                title = "Прозрачность",
                subtitle = glassSubtitle,
                checked = appearance.glass,
                onCheckedChange = onGlass,
            )
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            AppearanceSettingRow(
                title = "Тип стекла",
                subtitle = "Нагрузка на систему",
                onClick = onOpenGlassTier,
            ) {
                AppearanceSelectorPill(
                    text = glassTierLabel(appearance.glassTier),
                    icon = AppearanceIcons.ChevronDown,
                )
            }
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            AppearanceSliderRow(
                title = "Уровень прозрачности",
                valueLabel = "${draftOpacity.roundToInt()}%",
                value = draftOpacity,
                valueRange = PreferenceValues.MIN_GLASS_OPACITY.toFloat()..PreferenceValues.MAX_GLASS_OPACITY.toFloat(),
                enabled = appearance.glass,
                onValueChange = onDraftOpacity,
                onValueChangeFinished = onCommitOpacity,
            )
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            AppearanceSliderRow(
                title = "Размытие стекла",
                valueLabel = "${draftGlassBlur.roundToInt()} px",
                value = draftGlassBlur,
                valueRange = PreferenceValues.MIN_BLUR_PX.toFloat()..PreferenceValues.MAX_BLUR_PX.toFloat(),
                enabled = slidersEnabled && appearance.glassTier != "none",
                onValueChange = onDraftGlassBlur,
                onValueChangeFinished = onCommitGlassBlur,
            )
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            AppearanceSliderRow(
                title = "Размытие фона",
                valueLabel = "${draftBgBlur.roundToInt()} px",
                value = draftBgBlur,
                valueRange = PreferenceValues.MIN_BLUR_PX.toFloat()..PreferenceValues.MAX_BLUR_PX.toFloat(),
                enabled = appearance.background && !appearance.reduceMotion && !powerSave,
                onValueChange = onDraftBgBlur,
                onValueChangeFinished = onCommitBgBlur,
            )
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            AppearanceToggleRow(
                title = "Атмосферный фон",
                subtitle = "Цвет обложки на главной и в плеере",
                checked = appearance.background,
                onCheckedChange = onBackground,
            )
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            AppearanceToggleRow(
                title = "Режим производительности",
                subtitle = "Убирает размытие и упрощает анимации",
                checked = appearance.reduceMotion,
                onCheckedChange = onReduceMotion,
            )
        }
    }
}

@Composable
private fun AppearanceSliderRow(
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scale = appearanceFontScale()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = DesignTokens.Spacing.lg.dp, vertical = 10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                title,
                style = appearanceRowTitleStyle(),
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
            )
            Text(
                valueLabel,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = (14f * scale).sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(2.dp))
        BrandedSlider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            enabled = enabled,
            showSteps = false,
            trackHeight = 4.dp,
            inactiveTrackColor = colors.outlineVariant.copy(alpha = 0.65f),
            thumbColor = Color.White,
            thumbBorderColor = colors.outlineVariant.copy(alpha = 0.85f),
            thumbSize = 18.dp,
            thumbElevation = 2.dp,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private object AppearanceIcons {
    val Reset: ImageVector by lazy {
        ImageVector.Builder("AppearanceReset", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                PathParser().parsePathString("M3 12a9 9 0 1 0 3-6.7L3 8").toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                PathParser().parsePathString("M3 3v5h5").toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    val ChevronDown: ImageVector by lazy {
        ImageVector.Builder("AppearanceChevronDown", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                PathParser().parsePathString("m6 9 6 6 6-6").toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    val Balance: ImageVector by lazy {
        ImageVector.Builder("AppearanceBalance", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                PathParser().parsePathString("M12 3v18M5 7h14M6 7l-3 6h6l-3-6ZM18 7l-3 6h6l-3-6ZM8 21h8").toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    val Layers: ImageVector by lazy {
        ImageVector.Builder("AppearanceLayers", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                PathParser().parsePathString("m12 3 9 4.5-9 4.5-9-4.5L12 3ZM3 12l9 4.5 9-4.5M3 16.5l9 4.5 9-4.5").toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    val BlurOff: ImageVector by lazy {
        ImageVector.Builder("AppearanceBlurOff", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                PathParser().parsePathString("M12 3.5c3.5 4.2 6 7.3 6 10.2a6 6 0 0 1-12 0c0-2.9 2.5-6 6-10.2ZM4 4l16 16").toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }
}
