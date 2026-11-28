package ru.nedotify.app.ui

import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.style.controls.*
import ru.nedotify.app.ui.tokens.DesignTokens

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.data.Appearance
import ru.nedotify.app.data.detail
import ru.nedotify.app.data.message

@Composable
fun SettingsScreen(model: SettingsViewModel, connectionsModel:ConnectionsViewModel, transfers:TransfersViewModel, downloadsModel:DownloadsViewModel, searchModel:SearchViewModel, onImport: () -> Unit, onScan: () -> Unit, onExportBackup: () -> Unit, onImportBackup: () -> Unit, backupPickerOpen: Boolean, onImportDesktop: (String) -> Unit = {},
    onReopenWelcome: (() -> Unit)? = null, onImportLink: (() -> Unit)? = null) {
    val appearance by model.appearance.collectAsStateWithLifecycle()
    val backupBusy by transfers.backupBusy.collectAsStateWithLifecycle()
    val backupStatus by transfers.backupStatus.collectAsStateWithLifecycle()
    val backupError by transfers.backupError.collectAsStateWithLifecycle()
    val searches by searchModel.searchHistory.collectAsStateWithLifecycle()
    val audio by model.audioSettings.collectAsStateWithLifecycle()
    val audioStatus by model.audioStatus.collectAsStateWithLifecycle()
    val audioFailure by model.audioFailure.collectAsStateWithLifecycle()
    val connections by connectionsModel.connections.collectAsStateWithLifecycle()
    val resets by model.pendingResets.collectAsStateWithLifecycle()
    var clearSearches by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 20.dp + chromeBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item { PageTitle("Настройки", "Настройте приложение под себя") }
        if (onReopenWelcome != null) item {
            BrandedOutlinedButton(onReopenWelcome, Modifier.fillMaxWidth()) { Text("Пройти преднастройку заново") }
        }
        if (resets.isNotEmpty()) {
            item(key="preference-resets") {
                Column(Modifier.animateItem(LiquidItemIn,LiquidPlacement,LiquidItemOut).fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Every pending reset is listed: two damaged files are two
                    // losses, and the second one must not hide the first.
                    resets.forEach { reset ->
                        Text(reset.message(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        Text(reset.detail(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item { SettingsHeading("Оформление") }
        item {
            val systemDark = isSystemInDarkTheme()
            AppearanceControls(appearance, model::uiStyle, model::mode, {model.accent(it,systemDark)}, model::glass, model::background)
        }
        item {
            Column(Modifier.fillMaxWidth().glass().padding(16.dp)) {
                SettingSwitch("Режим производительности", "Убирает размытие и упрощает анимации", appearance.reduceMotion, model::reduceMotion)
            }
        }
        item { SettingsHeading("Плеер") }
        item { AudioSettingsControls(audio, model::updateAudio, audioStatus, audioFailure) }
        item {
            Column(Modifier.fillMaxWidth().glass().padding(16.dp)) {
                SettingSwitch("Следовать тексту песни", "Прокручивать синхронизированный текст к текущей строке", appearance.lyricsAutoScroll, model::lyricsAutoScroll)
                Text("Текст загружается при открытии вкладки. Уже полученные тексты доступны офлайн из ограниченного кэша. Android может очистить этот кэш.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item { SettingsHeading("Музыка и хранилище") }
        item { ConnectionsControls(connections, connectionsModel::configureSpotify, connectionsModel::beginSpotifyLogin, connectionsModel::saveYandexToken, connectionsModel::logoutProvider, connectionsModel::openCatalog,connectionsModel.credentialDraft) }
        item { CatalogImportSummary(connectionsModel) }
        if (onImportLink != null) item {
            BrandedOutlinedButton(onImportLink, Modifier.fillMaxWidth()) { Text("Импорт плейлистов") }
        }
        item {
            Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingSwitch("Офлайн-режим", "Поиск в локальной библиотеке; воспроизведение файлов и завершённых загрузок", appearance.offline, model::offline)
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .35f))
                DownloadsSummary(downloadsModel)
                BrandedTextButton(onImport, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    AnimatedIcon(AppIcons.FolderOpen, null); Spacer(Modifier.width(10.dp)); Text("Выбрать аудиофайлы")
                }
                BrandedTextButton(onScan, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    AnimatedIcon(AppIcons.MusicLibrary, null); Spacer(Modifier.width(10.dp)); Text("Найти музыку на устройстве")
                }
            }
        }
        item { BackupControls(backupBusy, backupStatus, backupError, backupPickerOpen, onExportBackup, onImportBackup) }
        item { DesktopImportControls(backupBusy || backupPickerOpen, onImportDesktop) }
        item { SettingsHeading("Конфиденциальность") }
        item {
            Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("История поиска", style = MaterialTheme.typography.titleMedium)
                Text("Сохранена только на этом устройстве: ${searches.size} запросов.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                BrandedOutlinedButton({ clearSearches = true }, enabled = searches.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text("Очистить историю поиска") }
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("NeDotify для Android", style = MaterialTheme.typography.titleMedium)
                Text("Музыка всегда с тобой", style = MaterialTheme.typography.bodyMedium, color = Blue)
                Text("Воспроизведение работает в фоне. После перезапуска очередь восстанавливается на паузе.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (clearSearches) LiquidAlertDialog(onDismissRequest = { clearSearches = false }, title = { Text("Очистить историю поиска?") },
        text = { Text("Сохранённые поисковые запросы будут удалены с этого устройства.") },
        confirmButton = { WindowAction({ searchModel.clearSearchHistory(); clearSearches = false }) { Text("Очистить") } },
        dismissButton = { WindowAction({ clearSearches = false }) { Text("Отмена") } })
}

/** Recovery controls stay reachable after process recreation or closing the catalogue. */
@Composable
internal fun CatalogImportSummary(model:ConnectionsViewModel) {
    val state by model.catalogImports.state.collectAsStateWithLifecycle()
    LiquidReveal(state.importing || state.paused) {Column(Modifier.fillMaxWidth().glass().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Импорт: ${state.title}",style=MaterialTheme.typography.titleMedium)
        Text("Добавлено ${state.completed}; недоступно ${state.unavailable}; всего ${state.total}",style=MaterialTheme.typography.bodySmall)
        LiquidReveal(state.error!=null) {Text(state.error.orEmpty(),color=MaterialTheme.colorScheme.error)}
        LiquidSwap(state.importing,label="import-action") { importing ->
            if(importing)BrandedOutlinedButton(model::pauseCatalogImport) {Text("Приостановить импорт")}
            else BrandedButton(model::resumeCatalogImport) {Text("Продолжить импорт")}
        }
        BrandedTextButton(model::discardCatalogImport) {Text("Завершить импорт, сохранив добавленное")}
    }}
}

/**
 * The download summary.
 *
 * The progress of a download is written every 750 ms. The list is read here
 * and not in the scope of the whole screen, so a progress write does not
 * re-run every control of the settings.
 */
@Composable
private fun DownloadsSummary(model: DownloadsViewModel) {
    val downloads by model.downloads.collectAsStateWithLifecycle()
    Text("Скачано ${downloads.count { it.download.state == "complete" }} треков · ${downloadSize(downloads.filter {it.download.state=="complete"}.sumOf { it.download.bytes.coerceAtLeast(0) })}",
        style = MaterialTheme.typography.bodyMedium)
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun AppearanceControls(appearance: Appearance, onUiStyle: (String) -> Unit, onMode: (String) -> Unit, onAccent: (String) -> Unit, onGlass: (Boolean) -> Unit, onBackground: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Стиль интерфейса", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("classic" to "Классический", "branded" to "Фирменный").forEach { (id, title) ->
                FilterChip(appearance.uiStyle == id, { onUiStyle(id) },
                    label = { Text(title) }, modifier = Modifier.heightIn(min = 48.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer))
            }
        }
        Text(if (appearance.uiStyle == "branded") "Авторские компоненты и анимации вместо Material." else "Стандартный вид приложения.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .35f))
        Text("Тема приложения", style = MaterialTheme.typography.titleMedium)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("artwork" to "Обложка", "material" to "Material You", "dark" to "Тёмная", "light" to "Светлая").forEach { (id, title) ->
                BrandedChip(appearance.mode == id || id=="material" && appearance.mode=="system", { onMode(id) },
                    label = { Text(title) }, modifier = Modifier.heightIn(min=48.dp))
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .35f))
        Text("Акцент фиксированных тем", style = MaterialTheme.typography.titleMedium)
        val fixedTheme = appearance.mode == "dark" || appearance.mode == "light"
        val accentNote = if (fixedTheme) null else "Выбор акцента включит фиксированную тему с текущей яркостью."
        LiquidReveal(accentNote!=null) { Text(accentNote.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("cyan" to "Голубой", "blue" to "Синий", "violet" to "Фиолетовый", "mint" to "Мятный", "system" to "Из системы").forEach { (id, title) ->
                FilterChip(fixedTheme && appearance.accent == id, { onAccent(id) }, label = { Text(title) },modifier=Modifier.heightIn(min=48.dp),
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer),
                    leadingIcon = { AnimatedIcon(AppIcons.Circle, null, tint = themeAccentColors(id, MaterialTheme.colorScheme.background.luminance() < .5f).first, modifier = Modifier.size(14.dp)) })
            }
        }
        LiquidReveal(fixedTheme && appearance.accent == "system") { Text(
            "Акцент из палитры обоев Android. Светлая и тёмная тема выбираются отдельно.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        SettingSwitch("Стеклянные панели", "Размытие под мини-плеером и навигацией. При экономии энергии остаётся прозрачность.", appearance.glass, onGlass)
        SettingSwitch("Атмосферный фон", "Цвет обложки на главной и в плеере", appearance.background, onBackground)
    }
}

@Composable
private fun SettingsHeading(title: String) { Text(title, style = MaterialTheme.typography.titleMedium) }

@Composable
fun SettingSwitch(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        BrandedSwitch(checked, onCheckedChange = null)
    }
}
