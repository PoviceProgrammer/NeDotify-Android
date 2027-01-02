package ru.nedotify.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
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
import ru.nedotify.app.data.AudioSettings
import ru.nedotify.app.data.CacheCategory
import ru.nedotify.app.data.CacheCategoryStats
import ru.nedotify.app.data.CacheStorageSnapshot
import ru.nedotify.app.ui.state.DownloadsViewModel
import ru.nedotify.app.ui.state.SettingsViewModel
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.controls.BrandedSpinner
import ru.nedotify.app.ui.tokens.DesignTokens
import java.util.Locale

@Composable
internal fun CacheStorageScreen(
    settings: SettingsViewModel,
    downloads: DownloadsViewModel,
    onBack: () -> Unit,
) {
    val audioSettings by settings.audioSettings.collectAsStateWithLifecycle()
    val snapshot by settings.cacheStorage.collectAsStateWithLifecycle()
    val downloadRows by downloads.downloads.collectAsStateWithLifecycle()

    LaunchedEffect(settings) {
        settings.refreshCacheStorage()
    }

    val downloadedCount = remember(downloadRows) { downloadRows.count { it.download.state == "complete" } }
    val downloadedBytes = remember(downloadRows) {
        downloadRows.filter { it.download.state == "complete" }.sumOf { it.download.bytes.coerceAtLeast(0L) }
    }

    CacheStorageContent(
        snapshot = snapshot,
        cacheLimitMb = audioSettings.cacheLimitMb,
        wifiOnlyDownloads = audioSettings.wifiOnlyDownloads,
        downloadedCount = downloadedCount,
        downloadedBytes = downloadedBytes,
        onBack = onBack,
        onCacheLimitChange = { mb -> settings.updateAudio { it.copy(cacheLimitMb = mb) } },
        onWifiOnlyChange = { enabled -> settings.updateAudio { it.copy(wifiOnlyDownloads = enabled) } },
        onClearSelected = { categories -> settings.clearCache(categories) },
    )
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun CacheStorageContent(
    snapshot: CacheStorageSnapshot,
    cacheLimitMb: Int,
    wifiOnlyDownloads: Boolean,
    downloadedCount: Int,
    downloadedBytes: Long,
    onBack: () -> Unit,
    onCacheLimitChange: (Int) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onClearSelected: (Set<CacheCategory>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    var selectedCategories by remember {
        mutableStateOf(CacheCategory.entries.toSet())
    }
    var limitSheetOpen by rememberSaveable { mutableStateOf(false) }
    var infoSheetOpen by rememberSaveable { mutableStateOf(false) }
    val bottomPadding = chromeBottomPadding()

    val selectedBytes = snapshot.bytesFor(selectedCategories)
    val canClear = !snapshot.loading && !snapshot.clearing && selectedCategories.isNotEmpty() && selectedBytes > 0L

    val segmentColors = remember(colors.primary) {
        mapOf(
            CacheCategory.AUDIO_CACHE to colors.primary,
            CacheCategory.ARTWORK to colors.primary.copy(alpha = 0.76f),
            CacheCategory.LYRICS to colors.primary.copy(alpha = 0.52f),
            CacheCategory.OTHER to colors.primary.copy(alpha = 0.30f),
        )
    }

    Box(modifier.fillMaxSize().background(colors.background).testTag("cache-storage-screen")) {
        LazyColumn(
            Modifier.widthIn(max = 640.dp).fillMaxSize().align(Alignment.TopCenter),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = 24.dp + bottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "header") {
                CacheStorageHeader(
                    onBack = onBack,
                    onInfo = { infoSheetOpen = true },
                )
            }

            item(key = "donut") {
                CacheOverviewCard(
                    snapshot = snapshot,
                    cacheLimitMb = cacheLimitMb,
                    segmentColors = segmentColors,
                )
            }

            item(key = "contents") {
                CacheContentsCard(
                    snapshot = snapshot,
                    selected = selectedCategories,
                    segmentColors = segmentColors,
                    onToggle = { category ->
                        selectedCategories = if (category in selectedCategories) {
                            selectedCategories - category
                        } else {
                            selectedCategories + category
                        }
                    },
                )
            }

            item(key = "settings") {
                AppearanceSectionCard(modifier = Modifier.testTag("cache-settings-card")) {
                    CacheLimitRow(
                        limitLabel = formatCacheLimitMb(cacheLimitMb),
                        onClick = { limitSheetOpen = true },
                    )
                    ProfileDivider(16.dp)
                    StorageLocationRow(freeDeviceBytes = snapshot.freeDeviceBytes)
                    ProfileDivider(16.dp)
                    AppearanceToggleRow(
                        title = "Скачивать только по Wi-Fi",
                        subtitle = "Только безлимитная сеть: загрузки приостанавливаются в мобильной и тарифицируемой сети",
                        checked = wifiOnlyDownloads,
                        onCheckedChange = onWifiOnlyChange,
                    )
                    ProfileDivider(16.dp)
                    DownloadedMusicRow(
                        count = downloadedCount,
                        bytes = downloadedBytes,
                    )
                }
            }

            item(key = "clear-action") {
                Column(
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val buttonBg = if (canClear) colors.primary else colors.surfaceContainerHigh
                    val buttonInk = if (canClear) colors.onPrimary else colors.onSurfaceVariant
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(CircleShape)
                            .background(buttonBg)
                            .clickable(enabled = canClear, role = Role.Button) {
                                onClearSelected(selectedCategories)
                            }
                            .testTag("cache-clear-button")
                            .padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        if (snapshot.clearing) {
                            BrandedSpinner(
                                size = 18.dp,
                                color = buttonInk,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "Очищаем кэш…",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = buttonInk,
                            )
                        } else {
                            AnimatedIcon(CacheIcons.Trash, null, Modifier.size(18.dp), tint = buttonInk)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (selectedBytes > 0L) "Очистить кэш · ${formatCacheBytes(selectedBytes)}" else "Очистить кэш",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = buttonInk,
                            )
                        }
                    }
                    Text(
                        when {
                            snapshot.loading -> "Подсчитываем размер кэша…"
                            selectedCategories.isEmpty() -> "Выберите категории, которые нужно очистить."
                            selectedBytes <= 0L -> "Кэш выбранных категорий пуст. Скачанная музыка сохранена."
                            else -> "Будет освобождено ${formatCacheBytes(selectedBytes)}. Скачанная музыка останется."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
        }
    }

    if (limitSheetOpen) {
        val limitOptions = remember {
            AudioSettings.validCacheLimitsMb.map { mb ->
                AppearanceRadioOption(
                    id = mb.toString(),
                    title = formatCacheLimitMb(mb),
                    subtitle = when {
                        mb <= 128 -> "Минимальный расход памяти устройства"
                        mb <= 512 -> "Оптимальный баланс для повседневного прослушивания"
                        else -> "Больше треков останется в быстром потоковом кэше"
                    },
                )
            }
        }
        AppearanceRadioSheet(
            title = "Лимит кэша",
            subtitle = "Максимальный объём потокового кэша аудио. Скачанная музыка хранится отдельно.",
            options = limitOptions,
            selectedId = cacheLimitMb.toString(),
            confirmActions = false,
            onConfirm = { chosen ->
                chosen.toIntOrNull()?.let(onCacheLimitChange)
                limitSheetOpen = false
            },
            onDismiss = { limitSheetOpen = false },
        )
    }

    if (infoSheetOpen) {
        CacheInfoBottomSheet(onDismiss = { infoSheetOpen = false })
    }
}

@Composable
private fun CacheStorageHeader(
    onBack: () -> Unit,
    onInfo: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrandedIconButton(onBack, Modifier.size(44.dp), contentDescription = "Назад") {
            AnimatedIcon(LiquidIcons.Back, null, Modifier.size(22.dp), tint = colors.onBackground)
        }
        Text(
            "Кэш и хранилище",
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = colors.onBackground,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        BrandedIconButton(onInfo, Modifier.size(44.dp), contentDescription = "О кэше и хранилище") {
            AnimatedIcon(LiquidIcons.ProfileInfo, null, Modifier.size(22.dp), tint = colors.onBackground)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CacheOverviewCard(
    snapshot: CacheStorageSnapshot,
    cacheLimitMb: Int,
    segmentColors: Map<CacheCategory, Color>,
) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val limitBytes = cacheLimitMb.toLong() * 1024L * 1024L
    val usedBytes = snapshot.totalBytes
    val freeLimitBytes = (limitBytes - usedBytes).coerceAtLeast(0L)
    val usedPercent = if (limitBytes > 0L) (usedBytes.toDouble() / limitBytes.toDouble() * 100.0).coerceIn(0.0, 100.0) else 0.0
    val animatedFill = animateFloatAsState(
        targetValue = if (snapshot.loading) 0f else 1f,
        animationSpec = BrandedMotion.palette(reduced),
        label = "cache-donut-fill",
    )

    AppearanceSectionCard(modifier = Modifier.testTag("cache-donut-card")) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Box(Modifier.size(196.dp), contentAlignment = Alignment.Center) {
                val trackColor = colors.surfaceContainerHigh
                Canvas(Modifier.fillMaxSize().padding(10.dp)) {
                    val strokeWidth = 14.dp.toPx()
                    val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                    val diameter = size.minDimension - strokeWidth
                    val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
                    val arcSize = Size(diameter, diameter)

                    drawArc(
                        color = trackColor,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = stroke,
                    )

                    val nonZero = snapshot.categories.filter { it.bytes > 0L }
                    val sum = nonZero.sumOf { it.bytes }.coerceAtLeast(1L)
                    if (nonZero.isNotEmpty()) {
                        val gapDegrees = if (nonZero.size > 1) 7f else 0f
                        val fill = animatedFill.value
                        val availableSweep = (360f - gapDegrees * nonZero.size).coerceAtLeast(60f) * fill
                        var startAngle = -90f
                        nonZero.forEach { item ->
                            val rawSweep = (item.bytes.toFloat() / sum.toFloat()) * availableSweep
                            val sweep = rawSweep.coerceAtLeast(if (fill > 0.1f) 6f else 0f)
                            drawArc(
                                color = segmentColors[item.category] ?: colors.primary,
                                startAngle = startAngle,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = stroke,
                            )
                            startAngle += sweep + gapDegrees
                        }
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (snapshot.loading) "…" else formatCacheBytes(usedBytes),
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = 27.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = colors.onSurface,
                        maxLines = 1,
                    )
                    Text(
                        "из ${formatCacheLimitMb(cacheLimitMb)} лимита",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Занято ${formatPercent(usedPercent)} · Свободно ${formatCacheBytes(freeLimitBytes)}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontFeatureSettings = "tnum",
                        ),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                snapshot.categories.forEach { item ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(segmentColors[item.category] ?: colors.primary),
                        )
                        Text(
                            cacheCategoryTitle(item.category),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CacheContentsCard(
    snapshot: CacheStorageSnapshot,
    selected: Set<CacheCategory>,
    segmentColors: Map<CacheCategory, Color>,
    onToggle: (CacheCategory) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val total = snapshot.totalBytes.coerceAtLeast(1L)

    AppearanceSectionCard(modifier = Modifier.testTag("cache-contents-card")) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Содержимое кэша",
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            snapshot.categories.forEach { item ->
                val isSelected = item.category in selected
                val share = if (snapshot.totalBytes > 0L) (item.bytes.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                CacheCategoryRow(
                    stats = item,
                    checked = isSelected,
                    barFraction = share,
                    barColor = segmentColors[item.category] ?: colors.primary,
                    onClick = { onToggle(item.category) },
                )
            }
        }
    }
}

@Composable
private fun CacheCategoryRow(
    stats: CacheCategoryStats,
    checked: Boolean,
    barFraction: Float,
    barColor: Color,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val animatedShare = animateFloatAsState(
        targetValue = barFraction,
        animationSpec = if (reduced) snap() else tween(360, easing = LiquidEase),
        label = "cache-bar",
    )
    val rowShape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .clickable(role = Role.Checkbox, onClick = onClick)
            .semantics { selected = checked }
            .padding(vertical = 4.dp, horizontal = 2.dp)
            .testTag("cache-category-${stats.category.name.lowercase(Locale.ROOT)}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (checked) {
            Box(
                Modifier.size(22.dp).clip(CircleShape).background(colors.primary),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedIcon(LiquidIcons.Check, null, Modifier.size(13.dp), tint = colors.onPrimary)
            }
        } else {
            Box(Modifier.size(22.dp).clip(CircleShape).border(1.5.dp, colors.outline, CircleShape))
        }

        Box(
            Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedIcon(cacheCategoryIcon(stats.category), null, Modifier.size(18.dp), tint = colors.primary)
        }

        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        cacheCategoryTitle(stats.category),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        cacheCategorySubtitle(stats),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    formatCacheBytes(stats.bytes),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.onSurface,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(3.5.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceContainerHigh)
                    .drawBehind {
                        val share = animatedShare.value
                        if (share > 0f) {
                            val w = size.width * share.coerceAtLeast(0.025f)
                            drawRoundRect(
                                color = barColor,
                                size = Size(w, size.height),
                                cornerRadius = CornerRadius(size.height / 2f, size.height / 2f),
                            )
                        }
                    },
            )
        }
    }
}

@Composable
private fun CacheLimitRow(
    limitLabel: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = DesignTokens.Spacing.lg.dp, vertical = 12.dp)
            .testTag("cache-limit-row"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AnimatedIcon(LiquidIcons.Settings, null, Modifier.size(20.dp), tint = colors.primary)
        Text(
            "Лимит кэша",
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = colors.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            limitLabel,
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            color = colors.onSurfaceVariant,
        )
        AnimatedIcon(LiquidIcons.Chevron, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun StorageLocationRow(freeDeviceBytes: Long) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = DesignTokens.Spacing.lg.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AnimatedIcon(LiquidIcons.Device, null, Modifier.size(20.dp), tint = colors.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "Место хранения",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
            )
            Text(
                "Память устройства",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        Text(
            if (freeDeviceBytes > 0L) "Свободно ${formatCacheBytes(freeDeviceBytes)}" else "Недоступно",
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun DownloadedMusicRow(count: Int, bytes: Long) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = DesignTokens.Spacing.lg.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AnimatedIcon(LiquidIcons.Download, null, Modifier.size(20.dp), tint = colors.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "Скачанная музыка",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
            )
            Text(
                "Хранится отдельно и не удаляется при очистке кэша",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        Text(
            "$count · ${formatCacheBytes(bytes)}",
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = colors.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CacheInfoBottomSheet(onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "Как работает кэш и хранилище",
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold),
                color = colors.onSurface,
            )
            Text(
                "• Кэш треков ускоряет повторное воспроизведение и автоматически очищается при достижении выбранного лимита.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Text(
                "• Обложки и тексты песен сохраняются локально, чтобы страницы и тексты открывались мгновенно и работали офлайн.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Text(
                "• Скачанная музыка для офлайна хранится отдельно от кэша и всегда остаётся на месте при очистке кэша.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .clip(CircleShape)
                    .background(colors.primary)
                    .clickable(role = Role.Button, onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "Понятно",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onPrimary,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

private fun cacheCategoryTitle(category: CacheCategory): String = when (category) {
    CacheCategory.AUDIO_CACHE -> "Кэш треков"
    CacheCategory.ARTWORK -> "Обложки"
    CacheCategory.LYRICS -> "Тексты"
    CacheCategory.OTHER -> "Остальное"
}

private fun cacheCategoryIcon(category: CacheCategory): ImageVector = when (category) {
    CacheCategory.AUDIO_CACHE -> LiquidIcons.Music
    CacheCategory.ARTWORK -> CacheIcons.Artwork
    CacheCategory.LYRICS -> LiquidIcons.Lyrics
    CacheCategory.OTHER -> LiquidIcons.FolderOpen
}

private fun cacheCategorySubtitle(stats: CacheCategoryStats): String = when (stats.category) {
    CacheCategory.AUDIO_CACHE -> russianCount(stats.itemCount, "трек", "трека", "треков")
    CacheCategory.ARTWORK -> russianCount(stats.itemCount, "обложка", "обложки", "обложек")
    CacheCategory.LYRICS -> russianCount(stats.itemCount, "песня", "песни", "песен")
    CacheCategory.OTHER -> "Служебные данные"
}

private fun russianCount(count: Int, one: String, few: String, many: String): String {
    val mod100 = count % 100
    val mod10 = count % 10
    val word = when {
        mod100 in 11..14 -> many
        mod10 == 1 -> one
        mod10 in 2..4 -> few
        else -> many
    }
    return "$count $word"
}

internal fun formatCacheLimitMb(mb: Int): String = when {
    mb >= 1024 && mb % 1024 == 0 -> "${mb / 1024} ГБ"
    else -> "$mb МБ"
}

internal fun formatCacheBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        safe >= gb -> String.format(Locale.US, "%.2f ГБ", safe / gb).replace(".00 ", " ")
        safe >= mb -> String.format(Locale.US, "%.1f МБ", safe / mb).replace(".0 ", " ")
        safe >= kb -> String.format(Locale.US, "%.1f КБ", safe / kb).replace(".0 ", " ")
        else -> "$safe Б"
    }
}

private fun formatPercent(value: Double): String = when {
    value <= 0.0 -> "0%"
    value < 10.0 -> String.format(Locale.US, "%.1f%%", value)
    else -> String.format(Locale.US, "%.0f%%", value)
}

private object CacheIcons {
    val Artwork: ImageVector by lazy {
        ImageVector.Builder("CacheArtwork", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                PathParser().parsePathString(
                    "M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2ZM3.5 16.5 9 11l4 4 2.5-2.5L20.5 17.5",
                ).toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                PathParser().parsePathString("M8.5 8.5a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0-2.4 0Z").toNodes(),
                fill = SolidColor(Color.Black),
            )
        }.build()
    }

    val Trash: ImageVector by lazy {
        ImageVector.Builder("CacheTrash", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                PathParser().parsePathString(
                    "M4 7h16M10 11v6M14 11v6M6 7l1 12a2 2 0 0 0 2 2h6a2 2 0 0 0 2-2l1-12M9 7V4a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v3",
                ).toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }
}
