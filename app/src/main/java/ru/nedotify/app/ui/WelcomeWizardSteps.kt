package ru.nedotify.app.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import org.json.JSONArray
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.state.WelcomeArtistSearch
import ru.nedotify.app.ui.state.WelcomeDraft
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.controls.*
import ru.nedotify.app.ui.style.rememberBrandedIndication
import ru.nedotify.app.ui.tokens.DesignTokens

@Composable
internal fun WelcomeAccessStep(
    permissions: WelcomePermissions,
    scan: Boolean,
    onScan: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("welcome-step-access"),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.lg.dp),
    ) {
        WelcomeStepHeader(
            title = "Доступы Android",
            subtitle = "Разрешения необязательны — их можно включить сейчас или позже в настройках.",
        )

        WelcomePermissionCard(
            icon = LiquidIcons.FolderOpen,
            title = "Музыка на устройстве",
            description = "Позволяет найти локальные аудиофайлы и добавить их в библиотеку.",
            granted = permissions.audioGranted,
            tag = "welcome-permission-audio",
        ) {
            LiquidSwap(
                state = permissions.audioGranted,
                label = "welcome-audio-access",
                motion = { _, _ -> LiquidTransition.Fade },
                resize = true,
            ) { granted ->
                if (granted) {
                    Column(Modifier.fillMaxWidth()) {
                        ProfileDivider(DesignTokens.Spacing.lg.dp)
                        AppearanceToggleRow(
                            title = "Найти музыку после настройки",
                            subtitle = "Автоматически просканировать аудиофайлы на устройстве",
                            checked = scan,
                            onCheckedChange = onScan,
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = DesignTokens.Spacing.lg.dp, end = DesignTokens.Spacing.lg.dp, bottom = DesignTokens.Spacing.lg.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BrandedOutlinedButton(
                            onClick = permissions.requestAudio,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("welcome-request-audio-button"),
                        ) {
                            Text(if (permissions.audioSettings) "Открыть настройки Android" else "Разрешить доступ")
                        }
                        if (permissions.audioSettings) {
                            Text(
                                text = "Android больше не показывает системный запрос. Вы можете включить доступ в настройках приложения.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        WelcomePermissionCard(
            icon = LiquidIcons.Bell,
            title = "Уведомления",
            description = "Показывают прогресс скачивания треков и переноса плейлистов. Уведомление плеера доступно без этого разрешения.",
            granted = permissions.notificationsGranted,
            tag = "welcome-permission-notifications",
        ) {
            LiquidSwap(
                state = permissions.notificationsGranted,
                label = "welcome-notification-access",
                motion = { _, _ -> LiquidTransition.Fade },
                resize = true,
            ) { granted ->
                if (granted) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = DesignTokens.Spacing.lg.dp, end = DesignTokens.Spacing.lg.dp, bottom = DesignTokens.Spacing.lg.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AnimatedIcon(LiquidIcons.Check, null, Modifier.size(16.dp), tint = colors.primary)
                        Text(
                            text = "Уведомления включены",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.primary,
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = DesignTokens.Spacing.lg.dp, end = DesignTokens.Spacing.lg.dp, bottom = DesignTokens.Spacing.lg.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BrandedOutlinedButton(
                            onClick = permissions.requestNotifications,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("welcome-request-notifications-button"),
                        ) {
                            Text(if (permissions.notificationSettings) "Открыть настройки Android" else "Разрешить уведомления")
                        }
                        if (permissions.notificationSettings) {
                            Text(
                                text = "Включите уведомления для Soneth в системных настройках Android.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomePermissionCard(
    icon: ImageVector,
    title: String,
    description: String,
    granted: Boolean,
    tag: String,
    actionContent: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val badgeBg by animateColorAsState(
        targetValue = if (granted) colors.primaryContainer else colors.surfaceContainerHigh,
        animationSpec = BrandedMotion.state(reduced),
        label = "permission-badge-bg",
    )
    val badgeInk by animateColorAsState(
        targetValue = if (granted) colors.primary else colors.onSurfaceVariant,
        animationSpec = BrandedMotion.state(reduced),
        label = "permission-badge-ink",
    )
    AppearanceSectionCard(modifier = Modifier.testTag(tag)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(DesignTokens.Spacing.lg.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(badgeBg),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedIcon(
                        icon,
                        null,
                        Modifier.size(20.dp),
                        tint = badgeInk,
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(badgeBg)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = granted,
                        enter = if (reduced) EnterTransition.None else
                            fadeIn(BrandedMotion.state(false)) +
                                scaleIn(BrandedMotion.state(false), initialScale = .6f),
                        exit = if (reduced) ExitTransition.None else
                            fadeOut(BrandedMotion.switch(false)) +
                                scaleOut(BrandedMotion.switch(false), targetScale = .6f),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AnimatedIcon(LiquidIcons.Check, null, Modifier.size(13.dp), tint = badgeInk)
                            Spacer(Modifier.width(4.dp))
                        }
                    }
                    Text(
                        text = if (granted) "Разрешено" else "Не выдано",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = badgeInk,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        actionContent()
    }
}

private data class WelcomeArtistOption(val name: String, val image: String = "", val aliases: List<String> = emptyList())

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WelcomeArtistsStep(
    selected: List<String>,
    search: WelcomeArtistSearch,
    onQuery: (String) -> Unit,
    onToggle: (String) -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val quick = remember(context) {
        runCatching {
            val rows = context.assets.open("onboarding-artists/sources.json").bufferedReader().use { JSONArray(it.readText()) }
            List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                val aliases = row.optJSONArray("aliases")
                WelcomeArtistOption(
                    name = row.getString("name"),
                    image = "file:///android_asset/onboarding-artists/$index.jpg",
                    aliases = if (aliases == null) emptyList() else List(aliases.length()) { aliases.getString(it) },
                )
            }
        }.getOrDefault(emptyList())
    }

    val remaining = (MIN_FAVORITE_ARTISTS - selected.size).coerceAtLeast(0)
    val progress = (selected.size.toFloat() / MIN_FAVORITE_ARTISTS.toFloat()).coerceIn(0f, 1f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("welcome-step-artists"),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp),
    ) {
        WelcomeStepHeader(
            title = "Любимые артисты",
            subtitle = "Выберите хотя бы $MIN_FAVORITE_ARTISTS артистов для первых рекомендаций и «Моей волны».",
        )

        BrandedField(
            value = search.query,
            onValueChange = onQuery,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("welcome-artist-search-field"),
            label = { Text("Найти артиста") },
            placeholder = { Text("Введите имя исполнителя") },
            singleLine = true,
            leadingIcon = {
                AnimatedIcon(LiquidIcons.Search, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
            },
            trailingIcon = {
                when {
                    search.loading -> BrandedSpinner(18.dp)
                    search.query.isNotEmpty() -> BrandedIconButton(
                        onClick = { onQuery("") },
                        contentDescription = "Очистить поиск",
                    ) {
                        AnimatedIcon(LiquidIcons.Close, null, Modifier.size(18.dp))
                    }
                }
            },
        )

        AppearanceSectionCard(modifier = Modifier.testTag("welcome-artists-progress")) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Выбрано ${selected.size} из $MAX_FAVORITE_ARTISTS",
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = colors.onSurface,
                    )
                    Text(
                        text = if (remaining > 0) "Ещё $remaining для старта" else "Готово к «Волне»",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = if (remaining > 0) colors.onSurfaceVariant else colors.primary,
                    )
                }
                BrandedLinearProgress(progress = progress, modifier = Modifier.fillMaxWidth())
            }
        }

        LiquidReveal(selected.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                selected.forEach { name ->
                    key(artistKey(name)) {
                        BrandedChip(
                            selected = true,
                            onClick = { onToggle(name) },
                            label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = LiquidIcons.Close,
                        )
                    }
                }
            }
        }

        val term = search.query.trim()
        val options = remember(term, quick, search.artists) {
            if (term.isBlank()) {
                quick
            } else {
                (quick.filter { it.name.contains(term, ignoreCase = true) || it.aliases.any { alias -> alias.contains(term, ignoreCase = true) } } +
                    search.artists.map { WelcomeArtistOption(it.title, it.artwork) })
                    .distinctBy { artistKey(it.name) }
            }
        }

        if (options.isEmpty() && !search.loading) {
            AppearanceSectionCard {
                Text(
                    text = search.error ?: if (term.length < 2) {
                        "Введите хотя бы две буквы для поиска по каталогу."
                    } else {
                        "Артисты не найдены. Попробуйте другое написание."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(DesignTokens.Spacing.lg.dp),
                )
            }
        } else {
            val chosen = remember(selected) { selected.mapTo(hashSetOf(), ::artistKey) }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val fontScale = LocalDensity.current.fontScale
                val columns = when {
                    maxWidth < 300.dp || fontScale >= 1.55f -> 2
                    maxWidth > 470.dp && fontScale < 1.25f -> 4
                    else -> 3
                }
                val rows = remember(options, columns) { options.chunked(columns) }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    rows.forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            row.forEach { option ->
                                key(artistKey(option.name)) {
                                    val checked = artistKey(option.name) in chosen
                                    WelcomeArtistTile(
                                        option = option,
                                        selected = checked,
                                        enabled = checked || selected.size < MAX_FAVORITE_ARTISTS,
                                        modifier = Modifier.weight(1f),
                                        onClick = { onToggle(option.name) },
                                    )
                                }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeArtistTile(
    option: WelcomeArtistOption,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val interaction = remember { MutableInteractionSource() }
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.02f else 1f,
        animationSpec = if (reduced) snap() else BrandedMotion.select(),
        label = "artist-tile-scale",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (selected) 3.dp else 1.dp,
        animationSpec = BrandedMotion.state(reduced),
        label = "artist-tile-border-width",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) palette.primary else palette.outlineVariant,
        animationSpec = BrandedMotion.state(reduced),
        label = "artist-tile-border-color",
    )
    val badgeScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = if (reduced) snap() else BrandedMotion.select(),
        label = "artist-badge-scale",
    )

    Column(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(16.dp))
            .toggleable(
                value = selected,
                interactionSource = interaction,
                indication = rememberBrandedIndication(),
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onClick() },
            )
            .semantics {
                stateDescription = if (selected) "Выбрано" else "Не выбрано"
            }
            .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(
            modifier = Modifier.size(76.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(palette.surfaceContainerHigh)
                    .border(borderWidth, borderColor, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedIcon(LiquidIcons.Person, null, Modifier.size(26.dp), tint = palette.onSurfaceVariant)
                if (option.image.isNotBlank()) {
                    AsyncImage(
                        model = option.image,
                        contentDescription = null,
                        modifier = Modifier
                            .matchParentSize()
                            .padding(3.dp)
                            .clip(CircleShape),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
            if (badgeScale > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .graphicsLayer {
                            scaleX = badgeScale
                            scaleY = badgeScale
                            alpha = badgeScale.coerceIn(0f, 1f)
                        }
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(palette.primary)
                        .border(2.dp, palette.background, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedIcon(LiquidIcons.Check, null, Modifier.size(13.dp), tint = palette.onPrimary)
                }
            }
        }
        Text(
            text = option.name,
            modifier = Modifier.padding(horizontal = 2.dp),
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) palette.onBackground else palette.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun WelcomePlaylistImportStep(
    draft: WelcomeDraft,
    onSelectPlatform: (PlaylistPlatform?) -> Unit,
    onLink: (String) -> Unit,
    onCheckLink: () -> Unit,
    onCancelLinkCheck: () -> Unit,
    onVkTitle: (String) -> Unit,
    onCheckVkTrackList: (String, String) -> Unit,
    onRequestFilePicker: () -> Unit,
    onClearImport: () -> Unit,
    onFinishWithoutImport: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    var helpExpanded by rememberSaveable(draft.platform) { mutableStateOf(false) }
    var manualExpanded by rememberSaveable { mutableStateOf(false) }
    var vkText by rememberSaveable { mutableStateOf("") }

    val platforms = PlaylistPlatform.importOptions
    val activePlatform = draft.platform?.takeIf { it.importEnabled }

    val isVkFailure = draft.linkError != null && (
        draft.platform == PlaylistPlatform.VK ||
            "vk" in draft.link.lowercase() ||
            draft.linkError.contains("VK", ignoreCase = true)
        )
    val showManualBlock = draft.preview == null && (manualExpanded || isVkFailure || draft.fileName != null)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("welcome-step-import"),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp),
    ) {
        WelcomeStepHeader(
            title = "Перенос плейлиста",
            subtitle = "Выберите сервис, вставьте ссылку или загрузите файл — шаг необязательный.",
        )

        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            AppearanceSectionHeader("Источник музыки")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .testTag("welcome-import-platforms"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                platforms.chunked(2).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        row.forEach { platform ->
                            PlaylistServiceCard(
                                platform = platform,
                                selected = draft.platform == platform,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("welcome-platform-${platform.name.lowercase()}"),
                                onClick = {
                                    if (!draft.submitting) {
                                        onSelectPlatform(platform)
                                    }
                                },
                            )
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        AppearanceSectionCard(
            modifier = Modifier
                .clickable(enabled = !draft.submitting && !draft.checkingLink, role = Role.Button) {
                    manualExpanded = !manualExpanded
                }
                .testTag("welcome-manual-import-toggle"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = DesignTokens.Spacing.lg.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedIcon(LiquidIcons.PlaylistPlay, null, Modifier.size(18.dp), tint = colors.primary)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Файл M3U / TXT или список треков",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface,
                    )
                    Text(
                        text = "Загрузите плейлист с устройства или вставьте текстом",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                AnimatedIcon(
                    if (showManualBlock) AppIcons.ArrowUp else AppIcons.ArrowDown,
                    null,
                    Modifier.size(18.dp),
                    tint = colors.onSurfaceVariant,
                )
            }
        }

        LiquidReveal(activePlatform != null) {
            activePlatform?.let { platform ->
                AppearanceSectionCard(modifier = Modifier.testTag("welcome-platform-fields")) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(DesignTokens.Spacing.lg.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        BrandedField(
                            value = draft.link,
                            onValueChange = onLink,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("welcome-playlist-link-field"),
                            label = { Text("Ссылка на плейлист ${platform.label}") },
                            placeholder = { Text("https://…") },
                            singleLine = true,
                            isError = draft.linkError != null,
                            enabled = !draft.submitting && !draft.checkingLink,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (!draft.submitting && !draft.checkingLink && draft.link.isNotBlank()) {
                                    focus.clearFocus()
                                    onCheckLink()
                                }
                            }),
                            trailingIcon = {
                                BrandedTextButton(
                                    onClick = {
                                        scope.launch {
                                            val contents = clipboard.getClipEntry()?.clipData
                                            if (contents != null && contents.itemCount > 0) {
                                                val item = contents.getItemAt(0)
                                                (item.text?.toString() ?: item.uri?.toString())?.let(onLink)
                                            }
                                        }
                                    },
                                    enabled = !draft.submitting && !draft.checkingLink,
                                ) {
                                    Text("Вставить")
                                }
                            },
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BrandedButton(
                                onClick = {
                                    focus.clearFocus()
                                    onCheckLink()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("welcome-check-link-button"),
                                enabled = !draft.submitting && !draft.checkingLink && draft.link.isNotBlank(),
                            ) {
                                if (draft.checkingLink) {
                                    BrandedSpinner(16.dp, color = colors.onPrimary)
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    when {
                                        draft.checkingLink && draft.extracted > 0 ->
                                            "Прочитано ${trackCountLabel(draft.extracted)}"
                                        draft.checkingLink -> "Читаем плейлист…"
                                        else -> "Найти плейлист"
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (draft.checkingLink) {
                                BrandedOutlinedButton(
                                    onClick = onCancelLinkCheck,
                                    enabled = !draft.submitting,
                                    modifier = Modifier.testTag("welcome-cancel-check-button"),
                                ) {
                                    Text("Отмена")
                                }
                            }
                        }

                        BrandedTextButton(
                            onClick = { helpExpanded = !helpExpanded },
                            enabled = !draft.submitting,
                        ) {
                            Text("Где найти ссылку?")
                            AnimatedIcon(
                                if (helpExpanded) AppIcons.ArrowUp else AppIcons.ArrowDown,
                                null,
                                Modifier
                                    .padding(start = 4.dp)
                                    .size(16.dp),
                            )
                        }

                        LiquidReveal(helpExpanded) {
                            Text(
                                text = playlistLinkHelp(platform),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        LiquidReveal(showManualBlock) {
            AppearanceSectionCard(modifier = Modifier.testTag("welcome-manual-import-card")) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(DesignTokens.Spacing.lg.dp),
                ) {
                    VkFallbackImportBlock(
                        title = draft.vkTitle,
                        onTitle = onVkTitle,
                        text = vkText,
                        onText = { vkText = it.take(65_536) },
                        fileName = draft.fileName,
                        onReadText = {
                            focus.clearFocus()
                            onCheckVkTrackList(vkText, draft.vkTitle)
                        },
                        onPickFile = onRequestFilePicker,
                        checking = draft.checkingLink,
                        enabled = !draft.submitting,
                    )
                }
            }
        }

        LiquidReveal(draft.linkError != null) {
            draft.linkError?.let { errorText ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(DesignTokens.Radius.medium.dp))
                        .background(colors.errorContainer.copy(alpha = 0.72f))
                        .padding(14.dp)
                        .testTag("welcome-import-error"),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = colors.onErrorContainer,
                    )
                    if (
                        ("spotify" in draft.link.lowercase() || draft.platform == PlaylistPlatform.SPOTIFY) &&
                        !errorText.contains("подключите", ignoreCase = true)
                    ) {
                        Text(
                            text = "Подключите Spotify в разделе «Музыкальные сервисы» после настройки.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onErrorContainer.copy(alpha = 0.85f),
                        )
                    }
                }
            }
        }

        LiquidReveal(draft.preview != null) {
            draft.preview?.let { preview ->
                WelcomePlaylistPreviewCard(
                    preview = preview,
                    enabled = !draft.submitting,
                    onClear = onClearImport,
                )
            }
        }

        LiquidReveal(draft.preview == null && (draft.link.isNotBlank() || draft.fileName != null)) {
            BrandedTextButton(
                onClick = onFinishWithoutImport,
                enabled = !draft.submitting,
                modifier = Modifier.testTag("welcome-finish-without-import"),
            ) {
                Text("Сбросить и завершить без импорта")
            }
        }
    }
}

@Composable
private fun WelcomePlaylistPreviewCard(
    preview: ParsedPlaylistPreview,
    enabled: Boolean,
    onClear: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val coverUrl = preview.coverUrl.ifBlank {
        preview.tracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty()
    }
    val serviceLabel = PlaylistPlatform.entries
        .firstOrNull { preview.provider.startsWith(it.name.lowercase()) }
        ?.label ?: preview.provider

    AppearanceSectionCard(modifier = Modifier.testTag("welcome-playlist-preview")) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(DesignTokens.Spacing.lg.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Cover(
                    url = coverUrl,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(10.dp)),
                    description = "Обложка ${preview.title}",
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = preview.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$serviceLabel · ${trackCountLabel(preview.tracks.size)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BrandedIconButton(
                    onClick = onClear,
                    enabled = enabled,
                    contentDescription = "Убрать плейлист",
                ) {
                    AnimatedIcon(LiquidIcons.Close, null, Modifier.size(18.dp))
                }
            }

            preview.warning?.let { warning ->
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }

            if (preview.tracks.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f)),
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        itemsIndexed(preview.tracks, key = { index, track -> "$index:${track.key}" }) { index, track ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "${index + 1}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.widthIn(min = 22.dp),
                                )
                                Cover(track.coverUrl, Modifier.size(34.dp).clip(RoundedCornerShape(6.dp)))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = track.artist,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (track.durationMs > 0) {
                                    Text(
                                        text = clock(track.durationMs),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
