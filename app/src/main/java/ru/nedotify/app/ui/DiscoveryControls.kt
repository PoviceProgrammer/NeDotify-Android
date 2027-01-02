package ru.nedotify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.style.BrandedReveal
import ru.nedotify.app.ui.style.controls.*

@Composable
fun PersonalFlowCard(onStart: () -> Unit) {
    Column(Modifier.fillMaxWidth().glass(18.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AnimatedIcon(AppIcons.Sparkles, null, tint = Blue)
            Text("Мой Flow", style = MaterialTheme.typography.titleLarge)
        }
        Text("Непрерывный микс из вашей коллекции: любимые исполнители, знакомые треки и новые добавления.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        BrandedButton(onStart, Modifier.heightIn(min = 48.dp)) { AnimatedIcon(AppIcons.Play, null); Text("Включить Flow") }
    }
}

@Composable
fun RecommendationSection(state: DiscoveryState, onRefresh: () -> Unit, onPlay: (Track, List<Track>) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(state.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            BrandedIconButton(onRefresh, enabled = !state.loading, contentDescription = "Обновить рекомендации") { AnimatedIcon(AppIcons.Refresh, null) }
        }
        if (state.description.isNotBlank()) Text(state.description, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        BrandedReveal(state.loading) { BrandedLinearProgress(null, Modifier.fillMaxWidth()) }
        BrandedReveal(state.error != null) {
            state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        BrandedReveal(!state.loading && state.tracks.isEmpty()) {
            if (!state.loading && state.tracks.isEmpty()) Text("Отмечайте любимые треки и слушайте музыку — здесь появится персональная подборка.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(state.tracks, key = { it.id }) { track -> BrowseMusicCard(track) { onPlay(track, state.tracks) } }
        }
    }
}

@Composable
fun SmartPlaylistRow(playlist: SmartPlaylist, onOpen: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit, compact: Boolean = false) {
    var menu by remember { mutableStateOf(false) }
    val surface = if (compact) Modifier else Modifier.glass(14.dp).padding(start = 8.dp)
    Row(Modifier.fillMaxWidth().then(surface), verticalAlignment = Alignment.CenterVertically) {
        BrandedTextButton(onOpen, Modifier.weight(1f).heightIn(min = if (compact) 56.dp else 64.dp)) {
            AnimatedIcon(AppIcons.Sparkles, null, tint = Blue); Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(playlist.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("Обновляется по правилам", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Box {
            BrandedIconButton({ menu = true }, contentDescription = "Действия с умным плейлистом ${playlist.name}") { AnimatedIcon(AppIcons.MoreVertical, null) }
            LiquidMenu(menu, { menu = false }) {
                LiquidMenuHeader(playlist.name, "Умный плейлист", icon = AppIcons.Sparkles)
                LiquidMenuAction("Изменить правила", { menu = false; onEdit() }, AppIcons.Edit)
                LiquidMenuDivider()
                LiquidMenuAction("Удалить", { menu = false; onDelete() }, AppIcons.Delete, destructive = true)
            }
        }
    }
}

@Composable
fun SmartPlaylistDialog(initial: SmartPlaylist? = null, onDismiss: () -> Unit, onSave: (String, SmartRules) -> Unit) {
    val parsed = remember(initial?.id, initial?.rulesJson) { runCatching { initial?.let { SmartRules.decode(it.rulesJson) } ?: SmartRules() } }
    val original = parsed.getOrDefault(SmartRules())
    val stateKey = remember(initial?.id, initial?.rulesJson) { "${initial?.id.orEmpty()}:${initial?.rulesJson.orEmpty()}" }
    var name by rememberSaveable(stateKey) { mutableStateOf(initial?.name.orEmpty()) }
    var favorite by rememberSaveable(stateKey) { mutableStateOf(original.favorite?.toString() ?: "all") }
    var source by rememberSaveable(stateKey) { mutableStateOf(original.source ?: "all") }
    var artist by rememberSaveable(stateKey) { mutableStateOf(original.artist) }
    var query by rememberSaveable(stateKey) { mutableStateOf(original.query) }
    var minimum by rememberSaveable(stateKey) { mutableStateOf(if (original.minListenedMs < 60_000L) "" else (original.minListenedMs / 60_000).toString()) }
    var minimumEdited by rememberSaveable(stateKey) { mutableStateOf(false) }
    var days by rememberSaveable(stateKey) { mutableStateOf(original.addedWithinDays?.toString().orEmpty()) }
    var notPlayed by rememberSaveable(stateKey) { mutableStateOf(original.notPlayedDays?.toString().orEmpty()) }
    var limit by rememberSaveable(stateKey) { mutableStateOf(original.limit.toString()) }
    var order by rememberSaveable(stateKey) { mutableStateOf(original.order.name) }
    var downloaded by rememberSaveable(stateKey) { mutableStateOf(original.downloaded?.toString() ?: "all") }
    var unplayed by rememberSaveable(stateKey) { mutableStateOf(original.unplayed?.toString() ?: "all") }
    var availableOnly by rememberSaveable(stateKey) { mutableStateOf(original.availableOnly?.toString() ?: "all") }
    var error by rememberSaveable(stateKey) { mutableStateOf(if (parsed.isFailure) "Старые правила повреждены. Укажите новые условия перед сохранением." else null) }
    fun applyPreset(presetName: String, preset: SmartRules) {
        if (name.isBlank() || name in setOf("Новые по вкусу", "Свежее за месяц", "Давно не слушал", "Скачанное без прослушиваний")) {
            name = presetName
        }
        favorite = preset.favorite?.toString() ?: "all"
        source = preset.source ?: "all"
        artist = preset.artist
        query = preset.query
        minimum = if (preset.minListenedMs < 60_000L) "" else (preset.minListenedMs / 60_000).toString()
        minimumEdited = true
        days = preset.addedWithinDays?.toString().orEmpty()
        notPlayed = preset.notPlayedDays?.toString().orEmpty()
        limit = preset.limit.toString()
        order = preset.order.name
        downloaded = preset.downloaded?.toString() ?: "all"
        unplayed = preset.unplayed?.toString() ?: "all"
        availableOnly = preset.availableOnly?.toString() ?: "all"
        error = null
    }
    fun number(value: String, optional: Boolean, label: String): Int? = if (optional && value.isBlank()) null
        else value.toIntOrNull() ?: throw SourceFailure("Проверьте поле «$label»")
    fun bool(value: String): Boolean? = when (value) { "true" -> true; "false" -> false; else -> null }
    LiquidAlertDialog(onDismissRequest = onDismiss, title = { Text(if (initial == null) "Умный плейлист" else "Изменить правила") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Треки подбираются из библиотеки и, если условия позволяют, дополняются новыми из сети. Все условия действуют вместе.", style = MaterialTheme.typography.bodySmall)
            if (initial == null) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val presets = listOf(
                        "Новые по вкусу" to SmartRules(unplayed = true, limit = 50, order = SmartOrder.RECENT),
                        "Свежее за месяц" to SmartRules(addedWithinDays = 30, limit = 100, order = SmartOrder.RECENT),
                        "Давно не слушал" to SmartRules(favorite = true, notPlayedDays = 30, limit = 100, order = SmartOrder.LEAST_PLAYED),
                        "Скачанное без прослушиваний" to SmartRules(downloaded = true, unplayed = true, limit = 100, order = SmartOrder.RECENT),
                    )
                    items(presets, key = { it.first }) { (presetTitle, presetRules) ->
                        BrandedChip(
                            selected = false,
                            onClick = { applyPreset(presetTitle, presetRules) },
                            label = { Text(presetTitle) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }
            BrandedField(name, { name = it.take(120) }, label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            RuleChoice("Избранное", favorite, listOf("all" to "Все треки", "true" to "Только любимые", "false" to "Кроме любимых")) { favorite = it }
            RuleChoice("Источник", source, listOf("all" to "Любой источник") + librarySourceLabels.toList()) { source = it }
            BrandedField(artist, { artist = it.take(200) }, label = { Text("Исполнитель содержит") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            BrandedField(query, { query = it.take(200) }, label = { Text("Название, альбом или исполнитель") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            RuleChoice("Скачивание", downloaded, listOf("all" to "Любые", "true" to "Скачанные", "false" to "Не скачанные")) { downloaded = it }
            RuleChoice("Доступность", availableOnly, listOf("all" to "Любые", "true" to "Только доступные")) { availableOnly = it }
            RuleChoice("Прослушивания", unplayed, listOf("all" to "Любые", "true" to "Ещё не слушал", "false" to "Уже слушал")) { unplayed = it }
            RuleNumber("Прослушано не меньше минут", minimum) { minimum = it; minimumEdited = true }
            if (!minimumEdited && original.minListenedMs > 0L && original.minListenedMs % 60_000 != 0L) Text(
                "Текущее условие: ${original.minListenedMs / 1_000.0} с", style = MaterialTheme.typography.bodySmall)
            RuleNumber("Добавлены за последние дни", days) { days = it }
            RuleNumber("Не слушал последние дни", notPlayed) { notPlayed = it }
            RuleNumber("Максимум треков (1–1000)", limit) { limit = it }
            RuleChoice("Порядок", order, SmartOrder.entries.map { it.name to when (it) {
                SmartOrder.RECENT -> "Недавно добавленные"; SmartOrder.OLDEST -> "Давно добавленные"; SmartOrder.TITLE -> "По названию"
                SmartOrder.ARTIST -> "По исполнителю"; SmartOrder.MOST_PLAYED -> "Больше слушал"; SmartOrder.LEAST_PLAYED -> "Меньше слушал"
            } }) { order = it }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = { WindowAction({
        try {
            if (name.isBlank()) throw SourceFailure("Введите название")
            val minMinutes = if (minimumEdited) (number(minimum, true, "Прослушано не меньше минут") ?: 0) else null
            if (minMinutes != null && minMinutes > 527_040) throw SourceFailure("Максимум минут: 527040")
            val rules = SmartRules(bool(favorite), source.takeUnless { it == "all" }, artist, query,
                if (minMinutes != null) minMinutes.toLong() * 60_000L else original.minListenedMs,
                number(days, true, "Добавлены за дни"),
                number(limit, false, "Максимум треков")!!, SmartOrder.valueOf(order), bool(downloaded), bool(unplayed),
                number(notPlayed, true, "Не слушал дни"), bool(availableOnly)).requireFilter()
            onSave(name.trim(), rules)
        } catch (failure: Exception) { error = failure.message ?: "Проверьте правила" }
    }, enabled = name.isNotBlank()) { Text("Сохранить") } }, dismissButton = { WindowAction(onDismiss) { Text("Отмена") } })
}

@Composable
private fun RuleNumber(label: String, value: String, onChange: (String) -> Unit) {
    BrandedField(value, { onChange(it.filter(Char::isDigit).take(8)) }, label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun RuleChoice(label: String, value: String, options: List<Pair<String, String>>, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        BrandedOutlinedButton({ open = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("$label: ${options.firstOrNull { it.first == value }?.second.orEmpty()}", Modifier.weight(1f))
            AnimatedIcon(AppIcons.Expand, null)
        }
        LiquidMenu(open, { open = false }) {
            LiquidMenuHeader(label)
            options.forEach { (id, name) ->
                LiquidMenuAction(name, { onSelect(id); open = false }, selected = id == value)
            }
        }
    }
}
