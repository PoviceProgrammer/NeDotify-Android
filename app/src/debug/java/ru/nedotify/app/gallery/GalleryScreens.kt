@file:OptIn(ExperimentalLayoutApi::class)

package ru.nedotify.app.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.AppIcons
import ru.nedotify.app.ui.style.BrandedSurfaceLevel
import ru.nedotify.app.ui.style.brandedSurface
import ru.nedotify.app.ui.style.controls.BrandedChip
import ru.nedotify.app.ui.style.controls.BrandedField
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.controls.BrandedLinearProgress
import ru.nedotify.app.ui.style.controls.BrandedOutlinedButton
import ru.nedotify.app.ui.style.controls.BrandedSwitch
import ru.nedotify.app.ui.tokens.DesignTokens

/** Four static screen prototypes, stacked; the chip row above scrolls to each of them. */
@Composable
internal fun ScreensSection(onJump: (String) -> Unit, anchors: MutableMap<String, Float>) {
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            listOf("screen-home" to "Главная", "screen-search" to "Поиск",
                "screen-library" to "Медиатека", "screen-settings" to "Настройки").forEach { (id, name) ->
                BrandedChip(false, { onJump(id) }, label = { Text(name, style = MaterialTheme.typography.labelLarge) })
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.section.dp)) {
            GalleryPrototype("screen-home", "Главная", anchors) { HomePrototype() }
            GalleryPrototype("screen-search", "Поиск", anchors) { SearchPrototype() }
            GalleryPrototype("screen-library", "Медиатека", anchors) { LibraryPrototype() }
            GalleryPrototype("screen-settings", "Настройки", anchors) { SettingsPrototype() }
        }
    }
}

@Composable
private fun GalleryPrototype(id: String, name: String, anchors: MutableMap<String, Float>, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().onGloballyPositioned { anchors[id] = it.positionInRoot().y },
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp),
    ) {
        Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

// Главная -----------------------------------------------------------------

@Composable
private fun HomePrototype() {
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xl.dp)) {
        Text("Добрый вечер, Артур", style = MaterialTheme.typography.headlineSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            QuickCard("Дорога домой")
            QuickCard("Ночная смена")
            QuickCard("Тишина и гул")
        }
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            GalleryBlockTitle("Для тебя")
            GalleryChipRow(listOf("Инди", "Рок 80-х", "Электроника", "Джаз"), -1, {})
        }
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            GalleryBlockTitle("Недавно")
            TrackRow("она как будто сериал", "Синие Краски")
            TrackRow("Дорога домой", "Тихий берег")
            TrackRow("Полночный трамвай", "Марго")
        }
    }
}

@Composable
private fun QuickCard(title: String) {
    Row(Modifier.brandedSurface(BrandedSurfaceLevel.Matte).padding(DesignTokens.Spacing.md.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
        GalleryCover(56.dp)
        Text(title, Modifier.width(120.dp), style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// Поиск -------------------------------------------------------------------

@Composable
private fun SearchPrototype() {
    var query by rememberSaveable { mutableStateOf("рок 80-х") }
    var category by rememberSaveable { mutableIntStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
        BrandedField(query, { query = it }, placeholder = { Text("Трек, артист или плейлист") })
        GalleryChipRow(listOf("Жанры", "Артисты", "Плейлисты"), category, { category = it })
        GalleryBlockTitle("Возможно, вы имели в виду")
        Box(Modifier.fillMaxWidth().brandedSurface(BrandedSurfaceLevel.Matte).padding(DesignTokens.Spacing.lg.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xs.dp)) {
                Text("Рок 90-х", style = MaterialTheme.typography.titleMedium)
                Text("Показать треки жанра", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        GalleryBlockTitle("Результаты")
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            TrackRow("Дорога домой", "Тихий берег")
            TrackRow("Кассета №4", "Синие Краски")
            TrackRow("Последний автобус", "Марго")
            TrackRow("Дождь по асфальту", "Ася Федорова")
        }
    }
}

// Медиатека ----------------------------------------------------------------

@Composable
private fun LibraryPrototype() {
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xs.dp)) {
            Text("Медиатека", style = MaterialTheme.typography.headlineSmall)
            Text("1 248 треков", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
                LibraryTile("Треки", AppIcons.Music, Modifier.weight(1f))
                LibraryTile("Артисты", AppIcons.Person, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
                LibraryTile("Плейлисты", AppIcons.PlaylistPlay, Modifier.weight(1f))
                LibraryTile("Загрузки", AppIcons.Download, Modifier.weight(1f))
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            GalleryBlockTitle("Ваши плейлисты")
            TrackRow("Дорога домой", "24 трека")
            TrackRow("Ночная смена", "18 треков")
            TrackRow("По пути на работу", "31 трек")
        }
        Box(Modifier.fillMaxWidth().brandedSurface(BrandedSurfaceLevel.Matte).padding(DesignTokens.Spacing.xxl.dp),
            contentAlignment = Alignment.Center) {
            Text("Здесь появятся ваши плейлисты", textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RowScope.LibraryTile(name: String, icon: ImageVector, modifier: Modifier = Modifier) {
    Box(modifier.brandedSurface(BrandedSurfaceLevel.Matte).heightIn(min = 104.dp).padding(DesignTokens.Spacing.lg.dp),
        contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
            Text(name, style = MaterialTheme.typography.labelLarge)
        }
    }
}

// Настройки -----------------------------------------------------------------

@Composable
private fun SettingsPrototype() {
    var dark by rememberSaveable { mutableStateOf(true) }
    var glass by rememberSaveable { mutableStateOf(true) }
    var frugal by rememberSaveable { mutableStateOf(false) }
    var accent by rememberSaveable { mutableIntStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
        Text("Настройки", style = MaterialTheme.typography.headlineSmall)
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            SettingRow("Тёмная тема", "Тёмное оформление интерфейса", dark, { dark = it })
            SettingRow("Стеклянные поверхности", "Размытие под тостами и меню", glass, { glass = it })
            SettingRow("Экономный режим", "Меньше анимаций и размытия", frugal, { frugal = it })
        }
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            GalleryBlockTitle("Акцент")
            GalleryChipRow(listOf("Нейтральный", "Циан", "Синий", "Фиолетовый", "Мята"), accent, { accent = it })
        }
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            Text("Импорт медиатеки", style = MaterialTheme.typography.titleMedium)
            Text("412 из 1 024 треков", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            BrandedLinearProgress(.4f)
        }
        BrandedOutlinedButton({}) { Text("Проверить уведомление") }
    }
}

@Composable
private fun SettingRow(title: String, subtitle: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        BrandedSwitch(checked, onChecked)
    }
}

// Общие фикстуры -------------------------------------------------------------

/** Album-art placeholder: the one coloured spot on the screen, drawn from the palette. */
@Composable
internal fun GalleryCover(size: Dp, modifier: Modifier = Modifier) {
    val palette = MaterialTheme.colorScheme
    Box(
        modifier.size(size).clip(RoundedCornerShape(DesignTokens.Radius.small.dp))
            .background(palette.primary.copy(alpha = .18f).compositeOver(palette.surfaceContainerHigh)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(AppIcons.Music, null, Modifier.size(24.dp), tint = palette.primary)
    }
}

@Composable
private fun TrackRow(title: String, subtitle: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
        GalleryCover(48.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        BrandedIconButton({}, contentDescription = "Ещё") { Icon(AppIcons.MoreVertical, null, Modifier.size(20.dp)) }
    }
}
