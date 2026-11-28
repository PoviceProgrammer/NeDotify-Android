package ru.nedotify.app.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.AppIcons
import ru.nedotify.app.ui.style.BrandedSurfaceLevel
import ru.nedotify.app.ui.style.brandedSurface
import ru.nedotify.app.ui.style.controls.BrandedButton
import ru.nedotify.app.ui.style.controls.BrandedChip
import ru.nedotify.app.ui.style.controls.BrandedField
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.controls.BrandedLinearProgress
import ru.nedotify.app.ui.style.controls.BrandedOutlinedButton
import ru.nedotify.app.ui.style.controls.BrandedSlider
import ru.nedotify.app.ui.style.controls.BrandedSpinner
import ru.nedotify.app.ui.style.controls.BrandedSwitch
import ru.nedotify.app.ui.style.controls.BrandedTextButton
import ru.nedotify.app.ui.tokens.DesignTokens

/** Every kit control, each labelled and shown in the states it actually has. */
@Composable
internal fun ControlsSection(onShowToast: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var genres by rememberSaveable { mutableIntStateOf(0) }
    var volume by rememberSaveable { mutableFloatStateOf(.4f) }
    var stepped by rememberSaveable { mutableFloatStateOf(.6f) }
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
        GalleryBlockTitle("Кнопки")
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            GalleryDemo("Активна", Modifier.weight(1f)) { BrandedButton({}) { Text("Включить") } }
            GalleryDemo("Недоступна", Modifier.weight(1f)) { BrandedButton({}, enabled = false) { Text("Включить") } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            GalleryDemo("Удаление", Modifier.weight(1f)) { BrandedButton({}, destructive = true) { Text("Удалить") } }
            GalleryDemo("Недоступна", Modifier.weight(1f)) {
                BrandedButton({}, destructive = true, enabled = false) { Text("Удалить") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            GalleryDemo("Контурная", Modifier.weight(1f)) { BrandedOutlinedButton({}) { Text("Открыть") } }
            GalleryDemo("Недоступна", Modifier.weight(1f)) { BrandedOutlinedButton({}, enabled = false) { Text("Открыть") } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            GalleryDemo("Текстовая", Modifier.weight(1f)) { BrandedTextButton({}) { Text("Отменить") } }
            GalleryDemo("Недоступна", Modifier.weight(1f)) { BrandedTextButton({}, enabled = false) { Text("Отменить") } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            GalleryDemo("Иконка", Modifier.weight(1f)) {
                BrandedIconButton({}, contentDescription = "Слушать") { Icon(AppIcons.Play, null, Modifier.size(20.dp)) }
            }
            GalleryDemo("Недоступна", Modifier.weight(1f)) {
                BrandedIconButton({}, enabled = false, contentDescription = "Слушать") {
                    Icon(AppIcons.Play, null, Modifier.size(20.dp))
                }
            }
        }

        GalleryBlockTitle("Поле ввода")
        GalleryDemo("Живое поле") {
            BrandedField(search, { search = it },
                label = { Text("Поиск") },
                placeholder = { Text("Трек, артист или плейлист") },
                supportingText = { Text("Ищет по названию и исполнителю") },
                trailingIcon = {
                    Icon(AppIcons.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                },
            )
        }
        GalleryDemo("С текстом") {
            BrandedField("она как будто сериал", {}, label = { Text("Название трека") })
        }
        GalleryDemo("Ошибка") {
            BrandedField("", {}, isError = true,
                label = { Text("Название трека") },
                supportingText = { Text("Введите название трека") },
            )
        }
        GalleryDemo("Недоступно") {
            BrandedField("Дорога домой", {}, enabled = false, label = { Text("Плейлист") })
        }

        GalleryBlockTitle("Переключатели")
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            GalleryDemo("Включён", Modifier.weight(1f)) {
                var on by rememberSaveable { mutableStateOf(true) }
                BrandedSwitch(on, { on = it })
            }
            GalleryDemo("Выключен", Modifier.weight(1f)) {
                var on by rememberSaveable { mutableStateOf(false) }
                BrandedSwitch(on, { on = it })
            }
            GalleryDemo("Недоступен", Modifier.weight(1f)) { BrandedSwitch(true, {}, enabled = false) }
        }

        GalleryBlockTitle("Чипы")
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            GalleryDemo("Выбран", Modifier.weight(1f)) { GalleryStateChip(true) }
            GalleryDemo("Не выбран", Modifier.weight(1f)) { GalleryStateChip(false) }
            GalleryDemo("Недоступен", Modifier.weight(1f)) { BrandedChip(false, {}, enabled = false, label = ChipLabel) }
        }
        GalleryDemo("Одиночный выбор") { GalleryChipRow(Genres, genres, { genres = it }) }

        GalleryBlockTitle("Прогресс")
        GalleryDemo("30%") { BrandedLinearProgress(.3f) }
        GalleryDemo("70%") { BrandedLinearProgress(.7f) }
        GalleryDemo("Неопределённый") { BrandedLinearProgress(null) }
        GalleryDemo("Спиннер") {
            Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp),
                verticalAlignment = Alignment.CenterVertically) {
                BrandedSpinner()
                BrandedSpinner(16.dp)
            }
        }

        GalleryBlockTitle("Слайдеры")
        GalleryDemo("Непрерывный") { BrandedSlider(volume, { volume = it }) }
        GalleryDemo("С шагами") { BrandedSlider(stepped, { stepped = it }, steps = 4) }
        GalleryDemo("Недоступен") { BrandedSlider(.3f, {}, enabled = false) }

        GalleryBlockTitle("Тост")
        GalleryDemo("Сообщение с действием") {
            BrandedOutlinedButton(onShowToast) { Text("Показать пример") }
        }

        GalleryBlockTitle("Поверхности")
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            SurfaceDemo("Плоская", BrandedSurfaceLevel.Flat, Modifier.weight(1f))
            SurfaceDemo("Матовая", BrandedSurfaceLevel.Matte, Modifier.weight(1f))
            SurfaceDemo("Приподнятая", BrandedSurfaceLevel.Raised, Modifier.weight(1f))
            SurfaceDemo("Стекло", BrandedSurfaceLevel.Glass, Modifier.weight(1f))
        }
    }
}

private val Genres = listOf("Инди", "Рок 80-х", "Электроника", "Джаз")
private val ChipLabel: @Composable () -> Unit = { Text("Рок 80-х", style = MaterialTheme.typography.labelLarge) }

@Composable
private fun GalleryStateChip(selected: Boolean) {
    BrandedChip(selected, {}, label = ChipLabel)
}

@Composable
private fun SurfaceDemo(name: String, level: BrandedSurfaceLevel, modifier: Modifier = Modifier) {
    GalleryDemo(name, modifier) { Box(Modifier.fillMaxWidth().height(88.dp).brandedSurface(level)) }
}
