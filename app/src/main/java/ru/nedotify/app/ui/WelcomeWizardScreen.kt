package ru.nedotify.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import ru.nedotify.app.R
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.brandedEntrance
import ru.nedotify.app.ui.style.controls.*
import ru.nedotify.app.ui.tokens.DesignTokens

@Composable
internal fun WelcomeWizardScreen(
    model: WelcomeViewModel,
    draft: WelcomeDraft,
    permissions: WelcomePermissions,
    reopened: Boolean = false,
    playback: PlaybackConnection? = null,
) {
    val search by model.artistSearch.collectAsStateWithLifecycle()
    val powerSave = rememberPowerSaveMode()
    val previewState = if (playback != null) {
        rememberMiniPlayerPreviewState(playback)
    } else {
        MiniPlayerPreviewState.Fallback
    }
    WelcomeWizardContent(
        draft = draft,
        artistSearch = search,
        permissions = permissions,
        reopened = reopened,
        powerSave = powerSave,
        previewState = previewState,
        onSkip = model::skip,
        onChangeStep = model::changeStep,
        onGoToStep = model::goToStep,
        onName = model::name,
        onAppearance = model::appearance,
        onMiniPlayer = model::miniPlayer,
        onScan = model::scan,
        onSearchArtists = model::searchArtists,
        onToggleArtist = model::toggleArtist,
        onSelectPlatform = model::selectPlatform,
        onLink = model::link,
        onCheckLink = model::checkLink,
        onCancelLinkCheck = model::cancelLinkCheck,
        onVkTitle = model::vkTitle,
        onCheckVkTrackList = model::checkVkTrackList,
        onRequestPlaylistFilePicker = model::requestPlaylistFilePicker,
        onClearPlaylistImport = model::clearPlaylistImport,
        onFinish = { model.finish(permissions.audioGranted) },
    )
}

@Composable
internal fun WelcomeWizardContent(
    draft: WelcomeDraft,
    artistSearch: WelcomeArtistSearch,
    permissions: WelcomePermissions,
    reopened: Boolean = false,
    powerSave: Boolean = false,
    previewState: MiniPlayerPreviewState = MiniPlayerPreviewState.Fallback,
    onSkip: () -> Unit,
    onChangeStep: (Int) -> Unit,
    onGoToStep: (Int) -> Unit,
    onName: (String) -> Unit,
    onAppearance: ((Appearance) -> Appearance) -> Unit,
    onMiniPlayer: ((MiniPlayerConfig) -> MiniPlayerConfig) -> Unit,
    onScan: (Boolean) -> Unit,
    onSearchArtists: (String) -> Unit,
    onToggleArtist: (String) -> Unit,
    onSelectPlatform: (PlaylistPlatform?) -> Unit,
    onLink: (String) -> Unit,
    onCheckLink: () -> Unit,
    onCancelLinkCheck: () -> Unit,
    onVkTitle: (String) -> Unit,
    onCheckVkTrackList: (String, String) -> Unit,
    onRequestPlaylistFilePicker: () -> Unit,
    onClearPlaylistImport: () -> Unit,
    onFinish: () -> Unit,
) {
    val dark = appearanceIsDark(draft.appearance, isSystemInDarkTheme())
    val focus = LocalFocusManager.current
    val stepScrolls = rememberSaveable(
        saver = listSaver<List<ScrollState>, Int>(
            save = { states -> states.map { it.value } },
            restore = { values -> values.map { ScrollState(it) } },
        ),
    ) { List(LAST_WELCOME_STEP + 1) { ScrollState(0) } }
    BackHandler {
        if (!draft.submitting) {
            focus.clearFocus()
            if (draft.step == 0) onSkip() else onChangeStep(-1)
        }
    }
    NeDotifyTheme(draft.appearance, dark, null, powerSave = powerSave) {
        val colors = MaterialTheme.colorScheme
        val backdrop = remember { HazeState() }
        val density = LocalDensity.current
        var bottomBarHeightPx by remember { mutableIntStateOf(0) }
        val bottomBarClearance = remember(bottomBarHeightPx, density) {
            if (bottomBarHeightPx > 0) with(density) { bottomBarHeightPx.toDp() } + 16.dp else 132.dp
        }
        CompositionLocalProvider(
            LocalBackdrop provides backdrop,
            LocalPowerSave provides powerSave,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("welcome-wizard"),
                color = colors.background,
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding(),
                ) {
                    val screenCapabilities = rememberDeviceScreenCapabilities(maxWidth.value.toInt(), maxHeight.value.toInt())
                    val preferredDock = DockPlacement.fromId(draft.appearance.dockPlacement)
                    val showDockSetting = shouldShowDockSetting(screenCapabilities, preferredDock, draft.appearance.dockOnInnerScreen)
                    val showInnerScreenToggle = shouldShowInnerScreenDockSetting(screenCapabilities, draft.appearance.dockOnInnerScreen)
                    val screenRole = currentDisplayScreenRole(screenCapabilities)
                    val wideScreenNow = isWideScreenForDock(screenCapabilities)
                    // Ambient background + scrollable step body feed Haze for the floating bottom dock.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .hazeSource(backdrop),
                    ) {
                        WelcomeAmbientBackdrop(
                            dark = dark,
                            enabled = draft.appearance.background,
                            modifier = Modifier.matchParentSize(),
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            WelcomeTopBar(
                                step = draft.step,
                                totalSteps = LAST_WELCOME_STEP + 1,
                                reopened = reopened,
                                submitting = draft.submitting,
                                onSkip = {
                                    focus.clearFocus()
                                    onSkip()
                                },
                                modifier = Modifier
                                    .widthIn(max = 620.dp)
                                    .fillMaxWidth(),
                            )
                            LiquidSwap(
                                state = draft.step,
                                modifier = Modifier
                                    .weight(1f)
                                    .widthIn(max = 620.dp)
                                    .fillMaxWidth(),
                                label = "welcome-step",
                                direction = { from, to -> to.compareTo(from) },
                            ) { step ->
                                val scroll = stepScrolls[step]
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(scroll)
                                        .testTag("welcome-step-scroll")
                                        .padding(
                                            start = DesignTokens.Spacing.xl.dp,
                                            end = DesignTokens.Spacing.xl.dp,
                                            top = DesignTokens.Spacing.sm.dp,
                                            bottom = bottomBarClearance,
                                        ),
                                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.lg.dp),
                                ) {
                                    when (step) {
                                        0 -> WelcomeIntroStep(
                                            name = draft.name,
                                            onName = onName,
                                        )
                                        1 -> WelcomeAppearanceStep(
                                            appearance = draft.appearance,
                                            dark = dark,
                                            onAppearance = onAppearance,
                                        )
                                        2 -> WelcomeEffectsStep(
                                            appearance = draft.appearance,
                                            miniPlayer = draft.miniPlayer,
                                            previewState = previewState,
                                            onAppearance = onAppearance,
                                            onMiniPlayer = onMiniPlayer,
                                            showDockSetting = showDockSetting,
                                            showInnerScreenToggle = showInnerScreenToggle,
                                            screenRole = screenRole,
                                            wideScreenNow = wideScreenNow,
                                        )
                                        3 -> WelcomeAccessStep(
                                            permissions = permissions,
                                            scan = draft.scan,
                                            onScan = onScan,
                                        )
                                        ARTIST_WELCOME_STEP -> WelcomeArtistsStep(
                                            selected = draft.artists,
                                            search = artistSearch,
                                            onQuery = onSearchArtists,
                                            onToggle = onToggleArtist,
                                        )
                                        LAST_WELCOME_STEP -> WelcomePlaylistImportStep(
                                            draft = draft,
                                            onSelectPlatform = onSelectPlatform,
                                            onLink = onLink,
                                            onCheckLink = onCheckLink,
                                            onCancelLinkCheck = onCancelLinkCheck,
                                            onVkTitle = onVkTitle,
                                            onCheckVkTrackList = onCheckVkTrackList,
                                            onRequestFilePicker = onRequestPlaylistFilePicker,
                                            onClearImport = onClearPlaylistImport,
                                            onFinishWithoutImport = {
                                                focus.clearFocus()
                                                onClearPlaylistImport()
                                                onFinish()
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Soft fade over the system navigation bar inset so scrolled content never clashes with OS buttons.
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .windowInsetsBottomHeight(WindowInsets.navigationBars)
                            .background(colors.background.copy(alpha = 0.92f)),
                    )

                    WelcomeBottomBar(
                        draft = draft,
                        onJumpToStep = { target ->
                            focus.clearFocus()
                            onGoToStep(target)
                        },
                        onBack = {
                            focus.clearFocus()
                            onChangeStep(-1)
                        },
                        onNext = {
                            focus.clearFocus()
                            if (draft.step == LAST_WELCOME_STEP) onFinish() else onChangeStep(1)
                        },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .onSizeChanged { bottomBarHeightPx = it.height }
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                            .widthIn(max = 620.dp)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun WelcomeAmbientBackdrop(
    dark: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val background = MaterialTheme.colorScheme.background
    val accent = MaterialTheme.colorScheme.primary
    val reduced = LocalReduceMotion.current
    val washAlpha by animateFloatAsState(
        targetValue = if (enabled) (if (dark) 0.11f else 0.065f) else 0f,
        animationSpec = if (reduced) snap() else tween(DesignTokens.MotionBranded.palette, easing = LiquidEase),
        label = "welcome-ambient-wash",
    )
    Canvas(modifier) {
        drawRect(background)
        if (washAlpha > 0.001f) {
            val w = size.width
            val h = size.height
            val radius = maxOf(w * 0.92f, 1f)
            val center = Offset(w * 0.85f, h * 0.10f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = washAlpha), Color.Transparent),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
        }
    }
}

@Composable
private fun WelcomeTopBar(
    step: Int,
    totalSteps: Int,
    reopened: Boolean,
    submitting: Boolean,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        modifier = modifier
            .padding(start = DesignTokens.Spacing.xl.dp, end = DesignTokens.Spacing.md.dp, top = 8.dp, bottom = 4.dp)
            .heightIn(min = DesignTokens.Layout.touchTarget.dp)
            .testTag("welcome-topbar"),
    ) {
        val compactBadge = maxWidth < 360.dp || fontScale >= 1.35f
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_soneth_launcher),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp)),
                )
                Text(
                    text = "Soneth",
                    style = sonethWordmark(MaterialTheme.typography.titleMedium).copy(
                        fontSize = 18.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = colors.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(colors.surfaceContainerHigh)
                        .border(1.dp, colors.outlineVariant.copy(alpha = 0.55f), CircleShape)
                        .semantics { contentDescription = "Шаг ${step + 1} из $totalSteps" }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .testTag("welcome-step-badge"),
                ) {
                    Text(
                        text = if (compactBadge) "${step + 1}/$totalSteps" else "Шаг ${step + 1} из $totalSteps",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFeatureSettings = "tnum",
                            fontWeight = FontWeight.Medium,
                        ),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            BrandedTextButton(
                onClick = onSkip,
                enabled = !submitting,
                modifier = Modifier.testTag("welcome-skip-button"),
            ) {
                Text(if (reopened) "Закрыть" else "Пропустить", maxLines = 1)
            }
        }
    }
}

@Composable
private fun WelcomeBottomBar(
    draft: WelcomeDraft,
    onJumpToStep: (Int) -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val nextEnabled = when (draft.step) {
        LAST_WELCOME_STEP -> draft.canFinish
        ARTIST_WELCOME_STEP -> !draft.submitting && draft.artists.size >= MIN_FAVORITE_ARTISTS
        else -> !draft.submitting
    }
    val nextLabel = when {
        draft.step != LAST_WELCOME_STEP -> "Далее"
        draft.preview != null -> "Импортировать и завершить"
        else -> "Готово"
    }

    Column(
        modifier = modifier
            .glass(DesignTokens.Radius.large.dp, frosted = true)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("welcome-bottom-bar"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LiquidReveal(draft.submitError != null) {
            Text(
                text = draft.submitError.orEmpty(),
                color = colors.error,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
            )
        }

        Row(
            modifier = Modifier
                .semantics {
                    contentDescription = "Шаг ${draft.step + 1} из ${LAST_WELCOME_STEP + 1}"
                }
                .testTag("welcome-step-dots"),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(LAST_WELCOME_STEP + 1) { index ->
                val active = index == draft.step
                val visited = index <= draft.maxVisitedStep
                val canJump = draft.canJumpToStep(index)
                val pillWidth by animateDpAsState(
                    targetValue = if (active) 24.dp else 7.dp,
                    animationSpec = BrandedMotion.state(reduced),
                    label = "welcome-dot-width-$index",
                )
                val pillColor by animateColorAsState(
                    targetValue = when {
                        active -> colors.primary
                        visited -> colors.primary.copy(alpha = 0.42f)
                        else -> colors.outlineVariant
                    },
                    animationSpec = BrandedMotion.state(reduced),
                    label = "welcome-dot-color-$index",
                )
                Box(
                    modifier = Modifier
                        .height(24.dp)
                        .widthIn(min = 24.dp)
                        .clip(CircleShape)
                        .then(
                            if (canJump) {
                                Modifier.clickable(
                                    role = Role.Tab,
                                    onClickLabel = "Перейти к шагу ${index + 1}",
                                    onClick = { onJumpToStep(index) },
                                )
                            } else {
                                Modifier
                            },
                        )
                        .semantics {
                            selected = active
                            contentDescription = "Шаг ${index + 1}"
                        }
                        .padding(horizontal = 4.dp)
                        .testTag("welcome-dot-$index"),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = pillWidth, height = 7.dp)
                            .clip(CircleShape)
                            .background(pillColor),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandedOutlinedButton(
                onClick = onBack,
                enabled = draft.step > 0 && !draft.submitting,
                modifier = Modifier.testTag("welcome-back-button"),
            ) {
                Text("Назад", maxLines = 1)
            }
            Spacer(Modifier.width(10.dp))
            BrandedButton(
                onClick = onNext,
                enabled = nextEnabled,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .testTag("welcome-next-button"),
            ) {
                if (draft.submitting) {
                    BrandedSpinner(18.dp, color = colors.onPrimary)
                } else {
                    Text(nextLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun WelcomeStepHeader(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = colors.onBackground,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun WelcomeIntroStep(
    name: String,
    onName: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var entered by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!entered) {
            delay(DesignTokens.MotionBranded.screen.toLong() + 50L)
            entered = true
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .brandedEntrance(entered, origin = TransformOrigin(0.5f, 0.25f))
            .testTag("welcome-step-intro"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(CircleShape)
                .background(colors.primary.copy(alpha = 0.12f))
                .border(1.dp, colors.primary.copy(alpha = 0.24f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_soneth_launcher),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp)),
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Добро пожаловать в Soneth",
                style = MaterialTheme.typography.headlineMedium,
                color = colors.onBackground,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Настройте оформление, выберите любимых артистов и перенесите плейлисты за пару минут.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }

        AppearanceSectionCard {
            WelcomeIntroHighlightRow(
                icon = LiquidIcons.Music,
                title = "Музыка из разных источников",
                subtitle = "Локальные файлы, поиск и онлайн-каталоги в одном плеере",
            )
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            WelcomeIntroHighlightRow(
                icon = LiquidIcons.Wave,
                title = "Персональная «Волна»",
                subtitle = "Умные подборки под ваш вкус и реальную историю прослушиваний",
            )
            ProfileDivider(DesignTokens.Spacing.lg.dp)
            WelcomeIntroHighlightRow(
                icon = LiquidIcons.PlaylistPlay,
                title = "Быстрый перенос плейлистов",
                subtitle = "Импорт по ссылкам из популярных сервисов и файлов M3U / TXT",
            )
        }

        AppearanceSectionCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(DesignTokens.Spacing.lg.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BrandedField(
                    value = name,
                    onValueChange = onName,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("welcome-name-field"),
                    label = { Text("Имя профиля") },
                    placeholder = { Text("Например, Артём") },
                    supportingText = { Text("Можно оставить пустым — имя всегда можно изменить в профиле") },
                    singleLine = true,
                    trailingIcon = if (name.isNotEmpty()) {
                        {
                            BrandedIconButton(
                                onClick = { onName("") },
                                contentDescription = "Очистить имя",
                            ) {
                                AnimatedIcon(LiquidIcons.Close, null, Modifier.size(18.dp))
                            }
                        }
                    } else {
                        null
                    },
                )
                val trimmed = name.trim()
                LiquidReveal(trimmed.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surfaceContainerHigh)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(colors.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            AnimatedIcon(
                                LiquidIcons.Person,
                                null,
                                Modifier.size(16.dp),
                                tint = colors.primary,
                            )
                        }
                        Text(
                            text = "Привет, $trimmed",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeIntroHighlightRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DesignTokens.Spacing.lg.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedIcon(icon, null, Modifier.size(18.dp), tint = colors.primary)
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WelcomeAppearanceStep(
    appearance: Appearance,
    dark: Boolean,
    onAppearance: ((Appearance) -> Appearance) -> Unit,
) {
    val accents = remember { PreferenceValues.accents }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("welcome-step-appearance"),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.lg.dp),
    ) {
        WelcomeStepHeader(
            title = "Внешний вид",
            subtitle = "Выберите режим оформления и палитру — цвета сразу обновятся по всему экрану.",
        )

        WelcomeThemeLivePreview(
            modeLabel = when (appearance.mode) {
                "system" -> "Системная"
                "light" -> "Светлая"
                else -> "Тёмная"
            },
            accentLabel = appearanceAccentLabel(appearance.accent),
        )

        AppearanceModeSection(
            appearance = appearance,
            activeMode = appearance.mode,
            onMode = { mode -> onAppearance { it.copy(mode = mode) } },
        )

        AppearanceAccentSection(
            appearance = appearance,
            accents = accents,
            previewDark = dark,
            onAccent = { accent -> onAppearance { it.copy(accent = accent) } },
        )
    }
}

@Composable
private fun WelcomeThemeLivePreview(
    modeLabel: String,
    accentLabel: String,
) {
    val colors = MaterialTheme.colorScheme
    AppearanceSectionCard(modifier = Modifier.testTag("welcome-theme-preview")) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.primaryContainer)
                    .border(1.dp, colors.primary.copy(alpha = 0.25f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedIcon(LiquidIcons.Music, null, Modifier.size(20.dp), tint = colors.primary)
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Ваш звук в Soneth",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$modeLabel · $accentLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(colors.primary),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedIcon(LiquidIcons.Play, null, Modifier.size(16.dp), tint = colors.onPrimary)
            }
        }
    }
}

@Composable
private fun WelcomeEffectsStep(
    appearance: Appearance,
    miniPlayer: MiniPlayerConfig,
    previewState: MiniPlayerPreviewState,
    onAppearance: ((Appearance) -> Appearance) -> Unit,
    onMiniPlayer: ((MiniPlayerConfig) -> MiniPlayerConfig) -> Unit,
    showDockSetting: Boolean = false,
    showInnerScreenToggle: Boolean = false,
    screenRole: DisplayScreenRole = DisplayScreenRole.SINGLE,
    wideScreenNow: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val powerSave = LocalPowerSave.current
    var activeSheet by rememberSaveable { mutableStateOf<MiniPlayerSettingsSheet?>(null) }

    fun tapHaptic() = haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)

    val glassSubtitle = when {
        !appearance.glass -> "Матовые панели без размытия"
        appearance.reduceMotion && powerSave -> "Размытие приостановлено режимом производительности и энергосбережением"
        appearance.reduceMotion -> "Размытие приостановлено режимом производительности"
        powerSave -> "Размытие приостановлено энергосбережением"
        else -> "Мягкое размытие под плавающими панелями"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("welcome-step-effects"),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.lg.dp),
    ) {
        WelcomeStepHeader(
            title = "Эффекты и мини-плеер",
            subtitle = "Настройте эффекты, нижнюю панель вкладок и внешний вид мини-плеера.",
        )

        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            AppearanceSectionHeader("Эффекты и производительность")
            AppearanceSectionCard {
                AppearanceToggleRow(
                    title = "Стеклянные панели",
                    subtitle = glassSubtitle,
                    checked = appearance.glass,
                    onCheckedChange = { value -> onAppearance { it.copy(glass = value) } },
                )
                ProfileDivider(DesignTokens.Spacing.lg.dp)
                AppearanceToggleRow(
                    title = "Атмосферный фон",
                    subtitle = "Мягкое цветное свечение и фон обложки в плеере",
                    checked = appearance.background,
                    onCheckedChange = { value -> onAppearance { it.copy(background = value) } },
                )
                ProfileDivider(DesignTokens.Spacing.lg.dp)
                AppearanceToggleRow(
                    title = "Режим производительности",
                    subtitle = "Убирает размытие и упрощает анимации",
                    checked = appearance.reduceMotion,
                    onCheckedChange = { value -> onAppearance { it.copy(reduceMotion = value) } },
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            AppearanceSectionHeader("Интерфейс и плеер")
            AppearanceSectionCard {
                AppearanceToggleRow(
                    title = "Следовать тексту песни",
                    subtitle = "Автоматически прокручивать текст к текущей строке",
                    checked = appearance.lyricsAutoScroll,
                    onCheckedChange = { value -> onAppearance { it.copy(lyricsAutoScroll = value) } },
                )
                ProfileDivider(DesignTokens.Spacing.lg.dp)
                WelcomeTabStylePicker(
                    selectedStyle = appearance.tabStyle,
                    onSelectStyle = { style -> onAppearance { it.copy(tabStyle = style) } },
                )
                if (showDockSetting) {
                    ProfileDivider(DesignTokens.Spacing.lg.dp)
                    DockPlacementControls(
                        selectedPlacement = appearance.dockPlacement,
                        dockOnInnerScreen = appearance.dockOnInnerScreen,
                        showInnerScreenToggle = showInnerScreenToggle,
                        screenRole = screenRole,
                        wideScreenNow = wideScreenNow,
                        onSelectPlacement = { placement -> onAppearance { it.copy(dockPlacement = placement) } },
                        onToggleInnerScreen = { enabled -> onAppearance { it.copy(dockOnInnerScreen = enabled) } },
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            AppearanceSectionHeader(
                title = "Мини-плеер",
                trailing = miniPlayer.style.label,
            )

            AppearanceSectionCard(modifier = Modifier.testTag("welcome-mini-player-live-preview")) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    MiniPlayerPreview(
                        config = miniPlayer,
                        previewState = previewState,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            MiniPlayerStyleGrid(
                config = miniPlayer,
                previewState = previewState,
                onSelectStyle = { style ->
                    if (style != miniPlayer.style) tapHaptic()
                    onMiniPlayer { it.copy(style = style) }
                },
            )

            MiniPlayerParametersCard(
                config = miniPlayer,
                activeSheet = activeSheet,
                onOpenSheet = { sheet ->
                    tapHaptic()
                    activeSheet = sheet
                },
            )
        }
    }

    MiniPlayerParameterSheets(
        activeSheet = activeSheet,
        config = miniPlayer,
        previewState = previewState,
        onSelectBackground = { bg -> onMiniPlayer { it.copy(background = bg) } },
        onSelectCoverShape = { shape -> onMiniPlayer { applyCoverShapeSelection(it, shape) } },
        onSelectCornerRadius = { radius -> onMiniPlayer { it.copy(cornerRadius = radius) } },
        onSelectProgressIndicator = { indicator -> onMiniPlayer { applyProgressIndicatorSelection(it, indicator) } },
        onValueChanged = ::tapHaptic,
        onDismiss = { activeSheet = null },
    )
}

@Composable
private fun WelcomeTabStylePicker(
    selectedStyle: String,
    onSelectStyle: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DesignTokens.Spacing.lg.dp, vertical = DesignTokens.Spacing.md.dp)
            .testTag("welcome-tab-style-picker"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Стиль нижней панели вкладок",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
            )
            Text(
                text = "Выберите внешний вид навигации внизу экрана",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fontScale = LocalDensity.current.fontScale
            val columns = if (maxWidth < 330.dp || fontScale >= 1.3f) 2 else 4
            val rows = remember(columns) { tabStyleOptions.chunked(columns) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rows.forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowItems.forEach { option ->
                            val isSelected = selectedStyle == option.id
                            val borderColor by animateColorAsState(
                                targetValue = if (isSelected) colors.primary else colors.outlineVariant.copy(alpha = 0.65f),
                                animationSpec = BrandedMotion.state(reduced),
                                label = "tab-style-border-${option.id}",
                            )
                            val tileBg by animateColorAsState(
                                targetValue = if (isSelected) colors.surfaceContainerHigh else colors.surfaceContainerLow,
                                animationSpec = BrandedMotion.state(reduced),
                                label = "tab-style-bg-${option.id}",
                            )
                            val borderWidth by animateDpAsState(
                                targetValue = if (isSelected) 2.dp else 1.dp,
                                animationSpec = BrandedMotion.state(reduced),
                                label = "tab-style-border-width-${option.id}",
                            )
                            val textColor by animateColorAsState(
                                targetValue = if (isSelected) colors.onSurface else colors.onSurfaceVariant,
                                animationSpec = BrandedMotion.state(reduced),
                                label = "tab-style-text-${option.id}",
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
                                        onClick = { onSelectStyle(option.id) },
                                    )
                                    .padding(horizontal = 6.dp, vertical = 10.dp)
                                    .testTag("welcome-tab-style-${option.id}"),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                TabStyleMiniPreview(styleId = option.id, active = isSelected)
                                Text(
                                    text = option.title,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = textColor,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 11.5.sp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        repeat(columns - rowItems.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}
