package ru.nedotify.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import org.json.JSONArray
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.style.controls.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WelcomeWizardScreen(
    model: WelcomeViewModel,
    draft: WelcomeDraft,
    permissions: WelcomePermissions,
    reopened: Boolean = false,
) {
    val dark = appearanceIsDark(draft.appearance, isSystemInDarkTheme())
    val focus = LocalFocusManager.current
    BackHandler {
        if (!draft.submitting) {
            if (draft.step == 0) model.skip() else model.changeStep(-1)
        }
    }
    val wizard: @Composable () -> Unit = {
        val colors = MaterialTheme.colorScheme
        val backdrop = remember { HazeState() }
        Surface(Modifier.fillMaxSize(), color = colors.background) {
            Box {
                Box(Modifier.matchParentSize().background(colors.background).hazeSource(backdrop))
                CompositionLocalProvider(LocalBackdrop provides backdrop) {
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(horizontal = 20.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("NeDotify", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            WindowAction(model::skip, enabled = !draft.submitting) { Text("Пропустить") }
                        }
                        LiquidSwap(draft.step, Modifier.weight(1f).widthIn(max = 600.dp).fillMaxWidth(),
                            label = "welcome-step", direction = { from, to -> to.compareTo(from) }) { step ->
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                when (step) {
                                    0 -> WelcomeIntro(draft.name, model::name)
                                    1 -> WelcomeAppearance(draft.appearance, model)
                                    2 -> WelcomeEffects(draft.appearance, model)
                                    3 -> WelcomeAccess(permissions, draft.scan, model::scan)
                                    ARTIST_WELCOME_STEP -> {
                                        val search by model.artistSearch.collectAsStateWithLifecycle()
                                        WelcomeArtists(draft.artists, search, model::searchArtists, model::toggleArtist)
                                    }
                                    LAST_WELCOME_STEP -> {
                                        var showVkFallback by remember(draft.link) { mutableStateOf(false) }
                                        var vkText by remember(draft.link) { mutableStateOf("") }
                                        PageTitle("Импорт плейлиста", "Перенесите музыку из VK Музыки, YouTube, SoundCloud, Spotify или Яндекс Музыки.")
                                        PlaylistLinkFields(draft.link, model::link, model::checkLink, draft.checkingLink,
                                            draft.preview, draft.linkError, enabled = !draft.submitting)
                                        if (draft.checkingLink && draft.extracted > 0) {
                                            Text("Извлечено треков: ${draft.extracted}", style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        val isVkFailure = draft.linkError != null &&
                                            ("vk" in draft.link.lowercase() || draft.linkError.contains("VK", ignoreCase = true))
                                        val expandedFallback = draft.preview == null && (showVkFallback || isVkFailure || draft.fileName != null)
                                        if (expandedFallback) {
                                            VkFallbackImportBlock(
                                                title = draft.vkTitle,
                                                onTitle = model::vkTitle,
                                                text = vkText,
                                                onText = { vkText = it.take(65_536) },
                                                fileName = draft.fileName,
                                                onReadText = { model.checkVkTrackList(vkText, draft.vkTitle) },
                                                onPickFile = model::requestPlaylistFilePicker,
                                                checking = draft.checkingLink,
                                                enabled = !draft.submitting,
                                            )
                                        } else if (draft.preview == null) {
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                BrandedTextButton({ showVkFallback = true }, enabled = !draft.submitting && !draft.checkingLink) {
                                                    Text("Вставить список треков")
                                                }
                                                BrandedTextButton(model::requestPlaylistFilePicker, enabled = !draft.submitting && !draft.checkingLink) {
                                                    Text("Файл M3U / TXT")
                                                }
                                            }
                                        }
                                        if (draft.link.isNotBlank() || draft.fileName != null || draft.preview != null) BrandedTextButton({
                                            focus.clearFocus()
                                            model.clearPlaylistImport()
                                            model.finish(permissions.audioGranted)
                                        }, enabled = !draft.submitting) {
                                            Text("Завершить без импорта")
                                        }
                                    }
                                }
                            }
                        }
                        draft.submitError?.let {
                            Text(it, Modifier.padding(horizontal = 20.dp), color = colors.error, style = MaterialTheme.typography.bodySmall)
                        }
                        Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Row(Modifier.height(22.dp).semantics { contentDescription = "Шаг ${draft.step + 1} из ${LAST_WELCOME_STEP + 1}" },
                                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                repeat(LAST_WELCOME_STEP + 1) { index ->
                                    val active = index == draft.step
                                    val width by animateDpAsState(if (active) 20.dp else 6.dp,
                                        if (LocalReduceMotion.current) snap() else tween(220), label = "welcome-dot")
                                    Box(Modifier.size(width, 6.dp).background(
                                        if (active) colors.primary else colors.outlineVariant, CircleShape))
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                WindowAction({ focus.clearFocus(); model.changeStep(-1) }, enabled = draft.step > 0 && !draft.submitting) { Text("Назад") }
                                WindowAction({
                                    focus.clearFocus()
                                    if (draft.step == LAST_WELCOME_STEP) model.finish(permissions.audioGranted) else model.changeStep(1)
                                }, primary = true,
                                    enabled = when (draft.step) {
                                        LAST_WELCOME_STEP -> draft.canFinish
                                        ARTIST_WELCOME_STEP -> !draft.submitting && draft.artists.size >= MIN_FAVORITE_ARTISTS
                                        else -> !draft.submitting
                                    }) {
                                    if (draft.submitting) BrandedSpinner(20.dp)
                                    else Text(if (draft.step == LAST_WELCOME_STEP) "Готово" else "Далее")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    NeDotifyTheme(draft.appearance, dark, null) {
        if (reopened) WindowTheme(dark, content = wizard) else wizard()
    }
}

@Composable
private fun WelcomeIntro(name: String, onName: (String) -> Unit) {
    Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.Center) {
        AnimatedIcon(LiquidIcons.Wave, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
    }
    Text("Настройка NeDotify", style = MaterialTheme.typography.headlineMedium,
        modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    Text("Настройте внешний вид, выберите любимых артистов и перенесите свои плейлисты.",
        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
    BrandedField(name, onName, Modifier.fillMaxWidth(), label = { Text("Имя профиля") },
        supportingText = { Text("Можно оставить пустым") }, singleLine = true)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WelcomeAppearance(appearance: Appearance, model: WelcomeViewModel) {
    PageTitle("Внешний вид", "Выберите тему и цвет акцента.")
    val systemDark = isSystemInDarkTheme()
    val activeMode = if (appearance.mode == "light") "light" else "dark"
    val modes = listOf("dark" to "Тёмная", "light" to "Светлая")
    modes.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            row.forEach { (id, title) ->
                val sample = appearance.copy(mode = id)
                val selected = activeMode == id
                val outline = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                val shape = RoundedCornerShape(16.dp)
                Column(Modifier.weight(1f).fillMaxHeight().clip(shape).border(1.dp, outline, shape)
                    .selectable(selected, role = Role.RadioButton, onClick = { model.appearance { sample } }).padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NeDotifyTheme(sample, appearanceIsDark(sample, systemDark), null) {
                        val palette = MaterialTheme.colorScheme
                        Column(Modifier.fillMaxWidth().height(64.dp).background(palette.background, RoundedCornerShape(9.dp)).padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.fillMaxWidth(.55f).height(6.dp).background(palette.primary, CircleShape))
                            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                repeat(3) { Box(Modifier.weight(1f).fillMaxHeight().background(palette.surfaceContainerHigh, RoundedCornerShape(5.dp))) }
                            }
                        }
                    }
                    Text(title, style = MaterialTheme.typography.labelLarge, color = if (selected) outline else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
    Text("Акцент", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("cyan" to "Голубой", "blue" to "Синий", "violet" to "Фиолетовый", "mint" to "Мятный", "system" to "Из системы")
            .forEach { (id, title) ->
                BrandedChip(appearance.accent == id, {
                    model.appearance {
                        it.copy(accent = id, mode = if (it.mode == "light") "light" else "dark")
                    }
                }, label = { Text(title) })
            }
    }
}

@Composable
private fun WelcomeEffects(appearance: Appearance, model: WelcomeViewModel) {
    PageTitle("Эффекты и плеер", "Выберите, какие эффекты использовать в приложении.")
    Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
        SettingSwitch("Стеклянные панели", "Размытие за полупрозрачными панелями", appearance.glass) { value ->
            model.appearance { it.copy(glass = value) }
        }
        SettingSwitch("Атмосферный фон", "Цвета обложки на фоне плеера", appearance.background) { value ->
            model.appearance { it.copy(background = value) }
        }
        SettingSwitch("Режим производительности", "Убирает размытие и упрощает анимации", appearance.reduceMotion) { value ->
            model.appearance { it.copy(reduceMotion = value) }
        }
        SettingSwitch("Следовать тексту песни", "Прокручивать текст к текущей строке", appearance.lyricsAutoScroll) { value ->
            model.appearance { it.copy(lyricsAutoScroll = value) }
        }
    }
}

@Composable
private fun WelcomeAccess(permissions: WelcomePermissions, scan: Boolean, onScan: (Boolean) -> Unit) {
    PageTitle("Доступы Android", "Их можно включить сейчас или позже.")
    Column(Modifier.fillMaxWidth().glass().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Аудиофайлы", style = MaterialTheme.typography.titleMedium)
        Text("Разрешите доступ, чтобы найти музыку на устройстве.")
        LiquidSwap(permissions.audioGranted, label = "welcome-audio-access", motion = { _, _ -> LiquidTransition.Fade }) { granted ->
            if (granted) SettingSwitch("Найти музыку после настройки", "Добавить найденные файлы в библиотеку", scan, onScan)
            else BrandedOutlinedButton(permissions.requestAudio) {
                Text(if (permissions.audioSettings) "Открыть настройки Android" else "Разрешить доступ")
            }
        }
    }
    Column(Modifier.fillMaxWidth().glass().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Уведомления", style = MaterialTheme.typography.titleMedium)
        Text("Для прогресса загрузок и импорта. Уведомление плеера доступно без этого разрешения.")
        LiquidSwap(permissions.notificationsGranted, label = "welcome-notification-access",
            motion = { _, _ -> LiquidTransition.Fade }) { granted ->
            if (granted) Text("Доступ разрешён", color = MaterialTheme.colorScheme.primary)
            else BrandedOutlinedButton(permissions.requestNotifications) {
                Text(if (permissions.notificationSettings) "Открыть настройки Android" else "Разрешить уведомления")
            }
        }
    }
}

private data class ArtistOption(val name: String, val image: String = "")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WelcomeArtists(selected: List<String>, search: WelcomeArtistSearch, onQuery: (String) -> Unit, onToggle: (String) -> Unit) {
    val context = LocalContext.current
    val quick = remember(context) {
        val rows = context.assets.open("onboarding-artists/sources.json").bufferedReader().use { JSONArray(it.readText()) }
        List(rows.length()) { index ->
            ArtistOption(rows.getJSONObject(index).getString("name"), "file:///android_asset/onboarding-artists/$index.jpg")
        }
    }
    PageTitle("Любимые артисты", "Выберите хотя бы $MIN_FAVORITE_ARTISTS артистов для первой подборки.")
    BrandedField(search.query, onQuery, Modifier.fillMaxWidth(), label = { Text("Найти артиста") }, singleLine = true,
        trailingIcon = { if (search.loading) BrandedSpinner(20.dp) })
    Text("Выбрано ${selected.size} из $MAX_FAVORITE_ARTISTS", style = MaterialTheme.typography.labelLarge)
    if (selected.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            selected.forEach { name -> BrandedChip(true, { onToggle(name) }, label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = AppIcons.Close) }
        }
    }
    val term = search.query.trim()
    val options = if (term.isBlank()) quick else (
        quick.filter { it.name.contains(term, true) } + search.artists.map { ArtistOption(it.title, it.artwork) }
    ).distinctBy { artistKey(it.name) }
    if (options.isEmpty() && !search.loading) Text(search.error ?: if (term.length < 2) "Введите хотя бы две буквы для поиска по каталогу." else "Артисты не найдены.")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 300.dp) 2 else if (maxWidth > 470.dp) 4 else 3
        val chosen = selected.mapTo(hashSetOf(), ::artistKey)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            options.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { option ->
                        val checked = artistKey(option.name) in chosen
                        ArtistTile(option, checked, checked || selected.size < MAX_FAVORITE_ARTISTS, Modifier.weight(1f)) { onToggle(option.name) }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun ArtistTile(option: ArtistOption, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    Column(modifier.clip(RoundedCornerShape(16.dp)).toggleable(selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() })
        .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(palette.surfaceContainerHigh)
            .border(if (selected) 3.dp else 1.dp, if (selected) palette.primary else palette.outlineVariant, CircleShape),
            contentAlignment = Alignment.Center) {
            AnimatedIcon(AppIcons.Person, null, tint = palette.onSurfaceVariant)
            if (option.image.isNotBlank()) AsyncImage(option.image, null, Modifier.matchParentSize().padding(3.dp).clip(CircleShape), contentScale = ContentScale.Crop)
            if (selected) Box(Modifier.align(Alignment.BottomEnd).padding(5.dp).size(22.dp).background(palette.primary, CircleShape),
                contentAlignment = Alignment.Center) {
                AnimatedIcon(AppIcons.Check, null, Modifier.size(15.dp), tint = palette.onPrimary)
            }
        }
        Text(option.name, Modifier.padding(horizontal = 2.dp), style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
