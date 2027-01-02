package ru.nedotify.app.ui

import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.style.controls.*

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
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

@Composable
internal fun SearchPrivacyControls(searchModel: SearchViewModel, compact: Boolean = false) {
    val searches by searchModel.searchHistory.collectAsStateWithLifecycle()
    var clearSearches by rememberSaveable { mutableStateOf(false) }
    SettingsControlGroup(compact) {
        Text("История поиска", style = MaterialTheme.typography.titleMedium)
        ProfileNote("Сохранена только на этом устройстве: ${searches.size} запросов.")
        BrandedOutlinedButton({ clearSearches = true }, enabled = searches.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text("Очистить историю поиска") }
    }
    if (clearSearches) LiquidAlertDialog(onDismissRequest = { clearSearches = false }, title = { Text("Очистить историю поиска?") },
        text = { Text("Сохранённые поисковые запросы будут удалены с этого устройства.") },
        confirmButton = { WindowAction({ searchModel.clearSearchHistory(); clearSearches = false }, closeOnClick = true) { Text("Очистить") } },
        dismissButton = { WindowAction({ clearSearches = false }) { Text("Отмена") } })
}

/** Recovery controls stay reachable after process recreation or closing the catalogue. */
@Composable
internal fun CatalogImportSummary(model:ConnectionsViewModel, compact: Boolean = false) {
    val state by model.catalogImports.state.collectAsStateWithLifecycle()
    LiquidReveal(state.importing || state.paused) { SettingsControlGroup(compact) {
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

@Composable
internal fun SettingsControlGroup(
    compact: Boolean,
    spacing: androidx.compose.ui.unit.Dp = 8.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (compact) ProfileControlPanel(content)
    else Column(Modifier.fillMaxWidth().glass().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(spacing), content = content)
}

/**
 * The download summary.
 *
 * The progress of a download is written every 750 ms. The list is read here
 * and not in the scope of the whole screen, so a progress write does not
 * re-run every control of the settings.
 */
@Composable
internal fun DownloadsSummary(model: DownloadsViewModel) {
    val downloads by model.downloads.collectAsStateWithLifecycle()
    Text("Скачано ${downloads.count { it.download.state == "complete" }} треков · ${downloadSize(downloads.filter {it.download.state=="complete"}.sumOf { it.download.bytes.coerceAtLeast(0) })}",
        style = MaterialTheme.typography.bodyMedium)
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun ColumnScope.ThemeControls(
    appearance: Appearance, onMode: (String) -> Unit, onAccent: (String) -> Unit,
) {
        Text("Тема приложения", style = MaterialTheme.typography.titleMedium)
        val activeMode = if (appearance.mode == "light") "light" else "dark"
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("dark" to "Тёмная", "light" to "Светлая").forEach { (id, title) ->
                BrandedChip(activeMode == id, { onMode(id) },
                    label = { Text(title) }, modifier = Modifier.heightIn(min=48.dp))
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .35f))
        Text("Акцент", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("cyan" to "Голубой", "blue" to "Синий", "violet" to "Фиолетовый", "mint" to "Мятный", "system" to "Из системы").forEach { (id, title) ->
                FilterChip(appearance.accent == id, { onAccent(id) }, label = { Text(title) },modifier=Modifier.heightIn(min=48.dp),
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer),
                    leadingIcon = { AnimatedIcon(AppIcons.Circle, null, tint = themeAccentColors(id, MaterialTheme.colorScheme.background.luminance() < .5f).first, modifier = Modifier.size(14.dp)) })
            }
        }
        LiquidReveal(appearance.accent == "system") { Text(
            "Акцент из палитры обоев Android. Светлая и тёмная тема выбираются отдельно.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
internal fun GlassControls(
    appearance: Appearance, onGlass: (Boolean) -> Unit, onBackground: (Boolean) -> Unit, compact: Boolean = false,
) {
        val glassNote = when {
            !compact -> "Размытие под мини-плеером и навигацией. При экономии энергии остаётся прозрачность."
            appearance.reduceMotion && LocalPowerSave.current -> "Размытие отключено режимом производительности и энергосбережением"
            appearance.reduceMotion -> "Размытие отключено режимом производительности"
            LocalPowerSave.current -> "Размытие отключено энергосбережением"
            else -> "Размытие под мини-плеером и нижней навигацией"
        }
        SettingSwitch("Стеклянные панели", glassNote, appearance.glass, onGlass)
        if (compact) ProfileDivider(0.dp)
        SettingSwitch("Атмосферный фон", "Цвет обложки на главной и в плеере", appearance.background, onBackground)
}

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
