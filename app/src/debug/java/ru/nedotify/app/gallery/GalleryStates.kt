package ru.nedotify.app.gallery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.style.controls.BrandedButton
import ru.nedotify.app.ui.style.controls.BrandedChip
import ru.nedotify.app.ui.style.controls.BrandedField
import ru.nedotify.app.ui.style.controls.BrandedSpinner
import ru.nedotify.app.ui.tokens.DesignTokens

/** State matrix: the press cell is live — hold it and the caption follows the interaction source. */
@Composable
internal fun StatesSection() {
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
        GalleryBlockTitle("Кнопка")
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            HoldableDemo("Нажатие", Modifier.weight(1f)) { BrandedButton({}) { Text("Включить") } }
            GalleryDemo("Обычная", Modifier.weight(1f)) { BrandedButton({}) { Text("Включить") } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            GalleryDemo("Недоступна", Modifier.weight(1f)) { BrandedButton({}, enabled = false) { Text("Включить") } }
            GalleryDemo("Загрузка", Modifier.weight(1f)) { LoadingRow("Загружаем…") }
        }

        GalleryBlockTitle("Поле")
        GalleryDemo("Обычное") {
            var name by rememberSaveable { mutableStateOf("") }
            BrandedField(name, { name = it },
                label = { Text("Название трека") },
                placeholder = { Text("Например, «Дорога домой»") },
            )
        }
        GalleryDemo("Ошибка") {
            BrandedField("", {}, isError = true,
                label = { Text("Название трека") },
                supportingText = { Text("Введите название трека") },
            )
        }
        GalleryDemo("Недоступно") {
            BrandedField("Дорога домой", {}, enabled = false, label = { Text("Название трека") })
        }
        GalleryDemo("Загрузка") { LoadingRow("Ищем «рок 80-х»…") }

        GalleryBlockTitle("Чип")
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            GalleryDemo("Выбран", Modifier.weight(1f)) { GenreChip(true) }
            HoldableDemo("Нажатие", Modifier.weight(1f)) { GenreChip(false) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
            GalleryDemo("Не выбран", Modifier.weight(1f)) { GenreChip(false) }
            GalleryDemo("Недоступен", Modifier.weight(1f)) { BrandedChip(false, {}, enabled = false, label = GenreLabel) }
        }
        GalleryDemo("Загрузка") { LoadingRow("Обновляем жанры…") }
    }
}

@Composable
private fun GenreChip(selected: Boolean) {
    BrandedChip(selected, {}, label = GenreLabel)
}

private val GenreLabel: @Composable () -> Unit = { Text("Рок 80-х", style = MaterialTheme.typography.labelLarge) }

@Composable
private fun LoadingRow(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BrandedSpinner(16.dp)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** The wrapper and the control both see the gesture, so `collectIsPressedAsState` can caption it. */
@Composable
private fun HoldableDemo(label: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val held by source.collectIsPressedAsState()
    GalleryDemo(if (held) "Удерживается" else label, modifier) {
        Box(Modifier.clickable(interactionSource = source, indication = null) {}) { content() }
    }
}
