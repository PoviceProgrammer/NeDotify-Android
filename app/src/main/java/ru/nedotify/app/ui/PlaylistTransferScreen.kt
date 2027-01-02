package ru.nedotify.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.state.ConnectionsViewModel
import ru.nedotify.app.ui.state.PlaylistLinkState
import ru.nedotify.app.ui.state.PlaylistReplacementState
import ru.nedotify.app.ui.style.controls.*

private enum class TransferStep { Source, Preview, Progress, Result, Replacement }

@Composable
internal fun PlaylistLinkDialog(
    model: ConnectionsViewModel,
    onOpenPlaylist: ((String) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val state by model.playlistLink.collectAsStateWithLifecycle()
    NeDotifyDialog({ model.leavePlaylistLink(); onDismiss() }, dismissEnabled = !state.submitting, animateInClassic = true) {
        val exit = LocalWindowExit.current
        val leave = {
            val close = { model.leavePlaylistLink(); onDismiss() }
            if (exit == null) close() else exit(close)
        }
        WindowPanel(Modifier.widthIn(max = 500.dp).fillMaxWidth()) {
            PlaylistTransferPanel(model, Modifier.weight(1f, fill = false), leave, onOpenPlaylist, scrollContent = true)
        }
    }
}

@Composable
internal fun PlaylistLinkImport(
    model: ConnectionsViewModel,
    onOpenPlaylist: ((String) -> Unit)? = null,
    onBack: (() -> Unit)? = null,
) {
    val transfer by model.catalogImports.state.collectAsStateWithLifecycle()
    ProfilePage {
        item {
            ProfilePanel {
                PlaylistTransferPanel(model, Modifier, onBack?.let { back -> { model.leavePlaylistLink(); back() } }, onOpenPlaylist)
            }
        }
        if (!transfer.linkTransfer) item { CatalogImportSummary(model, compact = true) }
    }
}

@Composable
private fun PlaylistTransferPanel(
    model: ConnectionsViewModel,
    modifier: Modifier,
    close: (() -> Unit)?,
    openPlaylist: ((String) -> Unit)?,
    scrollContent: Boolean = false,
) {
    val state by model.playlistLink.collectAsStateWithLifecycle()
    val running by model.catalogImports.state.collectAsStateWithLifecycle()
    val savedResult by model.transferResult.collectAsStateWithLifecycle()
    val replacement by model.playlistReplacement.collectAsStateWithLifecycle()
    val id = state.requestId
    val context = LocalContext.current
    val work = if (id == null) null else {
        val flow = remember(context, id) { WorkManager.getInstance(context).getWorkInfoByIdFlow(UUID.fromString(id)) }
        flow.collectAsStateWithLifecycle(initialValue = null).value
    }
    LaunchedEffect(id, work?.state) {
        if (work?.state?.isFinished == true) model.restorePlaylistTransferResult()
    }
    val current = running.takeIf { id != null && it.playlistId == id }
    val result = savedResult?.takeIf { id != null && it.playlistId == id }
        ?: current?.takeIf { !it.importing && !it.paused && (it.total > 0 || it.cancelled) }
    val step = when {
        replacement != null -> TransferStep.Replacement
        state.submitting -> TransferStep.Progress
        state.submitted && (result != null || current?.paused != true && work?.state?.isFinished == true) -> TransferStep.Result
        state.submitted -> TransferStep.Progress
        state.preview != null -> TransferStep.Preview
        else -> TransferStep.Source
    }
    val scroll = rememberScrollState()
    LaunchedEffect(step) { scroll.scrollTo(0) }
    Column(modifier.fillMaxWidth()) {
        TransferHeading(
            title = when (step) {
                TransferStep.Preview -> "Плейлист найден"
                TransferStep.Result -> if (result?.cancelled == true || work?.state == WorkInfo.State.CANCELLED)
                    "Перенос отменён" else if (result == null) "Перенос не завершён" else "Перенос завершён"
                TransferStep.Replacement -> "Подбор трека"
                else -> "Перенос музыки"
            },
            back = when (step) {
                TransferStep.Preview -> model::backToPlaylistLink
                TransferStep.Replacement -> model::closePlaylistReplacement
                else -> null
            },
            close = close,
            enabled = !state.submitting,
        )
        val body = if (scrollContent) Modifier.weight(1f, fill = false).verticalScroll(scroll) else Modifier
        Column(body.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            LiquidSwap(step, Modifier.fillMaxWidth(), label = "playlist-transfer-step",
                motion = { _, _ -> LiquidTransition.Fade }, resize = true) { shown ->
                when (shown) {
                    TransferStep.Source -> PlaylistSourceStep(state, model, Modifier.fillMaxWidth())
                    TransferStep.Preview -> state.preview?.let { PlaylistPreviewStep(it, state.error, model, close) }
                    TransferStep.Progress -> PlaylistProgressStep(
                        state.preview?.title, current, work, state.error, close, model::resumePlaylistTransfer,
                        model::cancelPlaylistTransfer, enabled = !state.submitting,
                    )
                    TransferStep.Result -> PlaylistResultStep(result, state.error, model, openPlaylist?.let { open ->
                        { destination ->
                            model.dismissPlaylistLink()
                            close?.invoke()
                            open(destination)
                        }
                    }, canReopen = work?.state == WorkInfo.State.FAILED && state.preview != null)
                    TransferStep.Replacement -> replacement?.let { PlaylistReplacementStep(it, model) }
                }
            }
        }
    }
}

@Composable
private fun TransferHeading(title: String, back: (() -> Unit)?, close: (() -> Unit)?, enabled: Boolean) {
    Row(Modifier.fillMaxWidth().padding(start = if (back == null) 16.dp else 4.dp, end = 4.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (back != null) BrandedIconButton(back, enabled = enabled, contentDescription = "Назад") {
            AnimatedIcon(AppIcons.Back, null, Modifier.size(22.dp))
        }
        Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
            WindowTitle { Text(title, Modifier.semantics { heading() }) }
        }
        if (close != null) BrandedIconButton(close, enabled = enabled, contentDescription = "Закрыть перенос музыки") {
            AnimatedIcon(AppIcons.Close, null, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun PlaylistSourceStep(state: PlaylistLinkState, model: ConnectionsViewModel, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TransferNote("Перенесите плейлист из другого сервиса в Soneth")
        Text("Источник музыки", style = MaterialTheme.typography.titleSmall)
        val platforms = PlaylistPlatform.importOptions
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            platforms.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { platform ->
                        PlaylistServiceCard(platform, state.platform == platform, Modifier.weight(1f)) {
                            if (state.platform != platform) model.selectPlaylistPlatform(platform)
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        val activePlatform = state.platform?.takeIf { it.importEnabled }
        LiquidReveal(activePlatform != null) {
            activePlatform?.let { platform -> key(platform) { PlaylistSourceFields(platform, state, model) } }
        }
    }
}

@Composable
internal fun PlaylistServiceCard(platform: PlaylistPlatform, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val (icon, accent) = playlistPlatformArtwork.getValue(platform)
    val animation = if (LocalReduceMotion.current) snap<Color>() else tween(180, easing = LiquidEase)
    val border by animateColorAsState(if (selected) accent else colors.outlineVariant, animation, label = "transfer-platform-border")
    val surface by animateColorAsState(if (selected) colors.surfaceContainerHigh else colors.surfaceContainerLow,
        animation, label = "transfer-platform-fill")
    val shape = RoundedCornerShape(10.dp)
    Row(modifier.heightIn(min = 60.dp).clip(shape).background(surface).border(1.dp, border, shape)
        .selectable(selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(28.dp).background(accent.copy(alpha = .14f), RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center) {
            AnimatedIcon(painterResource(icon), null, Modifier.size(19.dp), accent, motion = platform.name, selected = selected)
        }
        Text(platform.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (selected) AnimatedIcon(AppIcons.Check, null, Modifier.size(14.dp), tint = colors.onSurface)
    }
}

@Composable
private fun PlaylistSourceFields(platform: PlaylistPlatform, state: PlaylistLinkState, model: ConnectionsViewModel) {
    var help by rememberSaveable { mutableStateOf(false) }
    var vkTools by rememberSaveable { mutableStateOf(false) }
    var vkText by remember { mutableStateOf("") }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    fun check() { focus.clearFocus(); model.checkPlaylistLink() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BrandedField(state.link, model::editPlaylistLink, Modifier.fillMaxWidth(), label = { Text("Ссылка на плейлист") },
            enabled = !state.checking, singleLine = true, isError = state.error != null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { check() }),
            trailingIcon = {
                BrandedTextButton({
                    scope.launch {
                        val contents = clipboard.getClipEntry()?.clipData
                        if (contents != null && contents.itemCount > 0) {
                            val item = contents.getItemAt(0)
                            (item.text?.toString() ?: item.uri?.toString())?.let(model::editPlaylistLink)
                        }
                    }
                }, enabled = !state.checking) { Text("Вставить") }
            })
        BrandedTextButton({ help = !help }) {
            Text("Где найти ссылку?")
            AnimatedIcon(if (help) AppIcons.ArrowUp else AppIcons.ArrowDown, null, Modifier.padding(start = 4.dp).size(16.dp))
        }
        LiquidReveal(help) { TransferNote(playlistLinkHelp(platform)) }
        state.error?.let { TransferError(it) }
        BrandedButton(::check, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !state.checking && state.link.isNotBlank()) {
            if (state.checking) {
                BrandedSpinner(16.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(when {
                state.extracted > 0 && state.checking -> "Прочитано ${trackCountLabel(state.extracted)}"
                state.checking -> "Читаем плейлист"
                else -> "Найти плейлист"
            })
        }
        if (platform == PlaylistPlatform.VK) {
            BrandedTextButton({ vkTools = !vkTools }) { Text("Список VK или файл M3U / TXT") }
            LiquidReveal(vkTools) {
                VkFallbackImportBlock(state.playlistTitle, model::editVkPlaylistTitle, vkText, { vkText = it.take(65_536) },
                    state.fileName, { model.checkVkTrackList(vkText) }, model::requestPlaylistFilePicker, state.checking, true)
            }
        }
    }
}

internal fun playlistLinkHelp(platform: PlaylistPlatform): String = when (platform) {
    PlaylistPlatform.SPOTIFY -> "Откройте плейлист в Spotify. В меню ⋯ выберите «Поделиться» и «Копировать ссылку»."
    PlaylistPlatform.YANDEX -> "В Яндекс Музыке откройте плейлист, нажмите «Поделиться» и скопируйте ссылку. Проверьте, что у плейлиста открыт доступ."
    PlaylistPlatform.YOUTUBE -> "В YouTube Music откройте плейлист, затем в меню ⋮ нажмите «Поделиться» и «Скопировать ссылку»."
    PlaylistPlatform.SOUNDCLOUD -> "Откройте публичный плейлист SoundCloud. Нажмите Share и скопируйте ссылку."
    PlaylistPlatform.VK -> "В VK Музыке откройте публичный плейлист, нажмите ⋯ и скопируйте ссылку. Можно также вставить список треков или выбрать файл."
    PlaylistPlatform.DEEZER -> "Откройте публичный плейлист в Deezer, нажмите «Поделиться» и скопируйте ссылку."
}

@Composable
private fun PlaylistPreviewStep(preview: ParsedPlaylistPreview, error: String?, model: ConnectionsViewModel, close: (() -> Unit)?) {
    val options by model.transferOptions.collectAsStateWithLifecycle()
    val playlists by model.transferPlaylists.collectAsStateWithLifecycle()
    val linkState by model.playlistLink.collectAsStateWithLifecycle()
    val availabilityMap = linkState.previewAvailability
    var showTracks by rememberSaveable(preview.provider, preview.title, preview.tracks.size) { mutableStateOf(false) }
    val unavailableCount = remember(preview.tracks, availabilityMap) {
        preview.tracks.count { (availabilityMap[it.key] ?: it.availability) == TrackAvailability.UNAVAILABLE }
    }
    val availableCount = remember(preview.tracks, availabilityMap) {
        preview.tracks.count { (availabilityMap[it.key] ?: it.availability) == TrackAvailability.AVAILABLE }
    }
    val cover = preview.coverUrl.ifBlank { preview.tracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty() }
    val service = PlaylistPlatform.entries.firstOrNull { preview.provider.startsWith(it.name.lowercase()) }?.label
        ?: preview.provider
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Cover(cover, Modifier.size(84.dp).clip(RoundedCornerShape(10.dp)), "Обложка ${preview.title}")
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(preview.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (preview.author.isNotBlank()) TransferNote(preview.author)
                TransferNote("$service · ${trackCountLabel(preview.tracks.size)}")
                if (unavailableCount > 0 || availableCount > 0) {
                    val statusSummary = buildList {
                        if (availableCount > 0) add("доступно $availableCount")
                        if (unavailableCount > 0) add("недоступно $unavailableCount")
                    }.joinToString(" · ")
                    Text(
                        statusSummary.replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (unavailableCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        preview.warning?.let { TransferNote(it) }
        if (preview.tracks.isNotEmpty()) {
            BrandedTextButton({ showTracks = !showTracks }) {
                Text(if (showTracks) "Скрыть треки" else "Показать треки")
                AnimatedIcon(
                    if (showTracks) AppIcons.ArrowUp else AppIcons.ArrowDown,
                    null,
                    Modifier.padding(start = 4.dp).size(16.dp),
                )
            }
            LiquidReveal(showTracks) {
                val previewRows = remember(preview.tracks) { preview.tracks.take(100) }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(previewRows, key = { it.key }) { item ->
                        val status = availabilityMap[item.key] ?: item.availability
                        val unavailable = status == TrackAvailability.UNAVAILABLE
                        val badge = when (status) {
                            TrackAvailability.AVAILABLE -> "Доступен"
                            TrackAvailability.UNAVAILABLE -> "Недоступен"
                            TrackAvailability.PENDING -> "Проверяется"
                            else -> null
                        }
                        Row(
                            Modifier.fillMaxWidth().alpha(if (unavailable) 0.56f else 1f).padding(vertical = 4.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                if (item.artist.isNotBlank()) {
                                    Text(item.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            badge?.let { label ->
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (unavailable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("Куда перенести музыку?", style = MaterialTheme.typography.titleSmall)
        val shape = RoundedCornerShape(10.dp)
        Column(Modifier.fillMaxWidth().clip(shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape).selectableGroup()) {
            TransferChoice(PlaylistTransferTarget.NewPlaylist, "Создать плейлист", AppIcons.Plus, options, model)
            TransferChoice(PlaylistTransferTarget.Favorites, "Любимые треки", AppIcons.Favorite, options, model)
            TransferChoice(PlaylistTransferTarget.ExistingPlaylist, "Существующий плейлист", AppIcons.Library, options, model,
                enabled = playlists.isNotEmpty())
        }
        LiquidReveal(options.target == PlaylistTransferTarget.ExistingPlaylist) {
            if (playlists.isEmpty()) TransferNote("Создайте плейлист или выберите другое назначение")
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 180.dp).selectableGroup()) {
                items(playlists, key = { it.playlist.id }) { row ->
                    val selected = options.playlistId == row.playlist.id
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton) {
                        model.setTransferOptions(options.copy(playlistId = row.playlist.id))
                    }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(row.playlist.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TransferSelection(selected)
                    }
                }
            }
        }
        Column {
            TransferOption("Не добавлять дубликаты", options.skipDuplicates) {
                model.setTransferOptions(options.copy(skipDuplicates = it))
            }
            TransferOption("Сохранить порядок треков", options.preserveOrder) {
                model.setTransferOptions(options.copy(preserveOrder = it))
            }
        }
        error?.let { TransferError(it) }
        val ready = options.target != PlaylistTransferTarget.ExistingPlaylist || playlists.any { it.playlist.id == options.playlistId }
        BrandedButton(model::submitPlaylistLink, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = ready) {
            Text("Перенести ${trackCountLabel(preview.tracks.size)}")
        }
        if (preview.provider == "vk") BrandedTextButton({ model.openVkCatalogFromPreview(); close?.invoke() }) {
            Text("Открыть в коллекции")
        }
    }
}

@Composable
private fun TransferChoice(
    target: PlaylistTransferTarget, label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    options: PlaylistTransferOptions, model: ConnectionsViewModel, enabled: Boolean = true,
) {
    val chosen = target == options.target
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(chosen, enabled = enabled, role = Role.RadioButton) {
        model.setTransferOptions(options.copy(target = target))
    }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val colors = MaterialTheme.colorScheme
        val tint = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = .45f)
        AnimatedIcon(icon, null, Modifier.size(18.dp), tint = tint)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = tint)
        TransferSelection(chosen)
    }
}

@Composable
private fun TransferSelection(selected: Boolean) {
    val colors = MaterialTheme.colorScheme
    if (selected) AnimatedIcon(AppIcons.Check, null, Modifier.size(18.dp), tint = colors.primary)
    else Box(Modifier.size(14.dp).border(1.dp, colors.outlineVariant, CircleShape))
}

@Composable
private fun TransferOption(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(4.dp)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(18.dp).border(1.dp, if (checked) colors.primary else colors.outline, shape),
            contentAlignment = Alignment.Center) {
            if (checked) AnimatedIcon(AppIcons.Check, null, Modifier.size(14.dp), tint = colors.primary)
        }
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun PlaylistProgressStep(
    title: String?, progress: CatalogImportState?, work: WorkInfo?, error: String?, close: (() -> Unit)?,
    resume: () -> Unit, cancel: () -> Unit, enabled: Boolean,
) {
    val total = progress?.total ?: work?.progress?.getInt("total", 0) ?: 0
    val processed = progress?.processed ?: work?.progress?.getInt("processed", 0) ?: 0
    val completed = progress?.completed ?: work?.progress?.getInt("completed", 0) ?: 0
    val unavailable = progress?.unavailable ?: work?.progress?.getInt("unavailable", 0) ?: 0
    val duplicates = progress?.duplicates ?: work?.progress?.getInt("duplicates", 0) ?: 0
    var confirming by rememberSaveable { mutableStateOf(false) }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PlaylistProgressRing(processed, total)
        Text(when {
            progress?.paused == true -> "Перенос приостановлен"
            progress?.importing == true -> "Импортируем треки"
            else -> "Готовим перенос"
        }, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        (progress?.title ?: title)?.takeIf(String::isNotBlank)?.let { TransferNote(it) }
        TransferCounters(listOf("Найдено" to (completed + duplicates), "Не найдено" to unavailable,
            "Осталось" to (total - processed).coerceAtLeast(0)))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val currentTrack = progress?.currentTrack.orEmpty()
        if (currentTrack.isNotBlank()) {
            Text(currentTrack, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
        }
        (error ?: progress?.error)?.let { TransferError(it) }
        if (progress?.paused == true) BrandedButton(resume, Modifier.fillMaxWidth(), enabled = enabled) { Text("Продолжить перенос") }
        if (close != null) BrandedOutlinedButton(close, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled) {
            Text("Продолжить в фоне")
        }
        if (!confirming) BrandedTextButton({ confirming = true }, enabled = enabled) { Text("Отменить импорт") }
        else {
            TransferNote("Уже перенесённые треки останутся в библиотеке")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrandedTextButton({ confirming = false }) { Text("Назад") }
                BrandedTextButton({ confirming = false; cancel() }, enabled = enabled) { Text("Остановить перенос") }
            }
        }
    }
}

@Composable
private fun PlaylistProgressRing(processed: Int, total: Int) {
    val colors = MaterialTheme.colorScheme
    val fraction = if (total > 0) (processed.toFloat() / total).coerceIn(0f, 1f) else 0f
    val shown by animatedProgress(fraction)
    Box(Modifier.size(116.dp).semantics {
        progressBarRangeInfo = if (total > 0) ProgressBarRangeInfo(fraction, 0f..1f) else ProgressBarRangeInfo.Indeterminate
    }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = 5.dp.toPx()
            drawCircle(colors.surfaceContainerHighest, radius = (size.minDimension - stroke) / 2, style = Stroke(stroke))
            if (shown > 0f) drawArc(colors.primary, -90f, shown * 360f, false, Offset(stroke / 2, stroke / 2),
                Size(size.width - stroke, size.height - stroke), style = Stroke(stroke, cap = StrokeCap.Round))
        }
        if (total > 0) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${(shown * 100).roundToInt()}%", style = MaterialTheme.typography.headlineMedium)
            TransferNote("$processed из $total")
        } else BrandedSpinner(28.dp)
    }
}

@Composable
private fun TransferCounters(counters: List<Pair<String, Int>>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        counters.forEach { (label, value) ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(value.toString(), style = MaterialTheme.typography.titleLarge)
                TransferNote(label)
            }
        }
    }
}

@Composable
private fun PlaylistResultStep(
    result: CatalogImportState?, error: String?, model: ConnectionsViewModel, openPlaylist: ((String) -> Unit)?,
    canReopen: Boolean,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        error?.let { TransferError(it) }
        if (result == null) {
            TransferNote("Перенос остановлен до завершения")
            if (canReopen) BrandedButton(model::reopenPlaylistPreview, Modifier.fillMaxWidth()) { Text("Вернуться к предпросмотру") }
        }
        else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!result.cancelled && result.completed > 0) AnimatedIcon(AppIcons.Check, null, Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary, selected = true)
                Text(result.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
            TransferCounters(listOf("Перенесено" to result.completed, "Дубликаты" to result.duplicates,
                "Не найдено" to result.unavailable))
            if (result.missing.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("Ненайденные песни", style = MaterialTheme.typography.titleSmall)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 268.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(result.missing, key = { it.key }) { item ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                TransferNote(item.artist)
                            }
                            BrandedTextButton({ model.openPlaylistReplacement(item) }) { Text("Подобрать") }
                        }
                    }
                }
                BrandedOutlinedButton(model::retryPlaylistTransfer, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("Повторить поиск")
                }
            }
            val destination = result.destinationPlaylistId
            if (openPlaylist != null && destination != null && result.completed + result.duplicates > 0) {
                BrandedButton({ openPlaylist(destination) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("Открыть плейлист")
                }
            }
        }
        BrandedTextButton(model::dismissPlaylistLink, Modifier.align(Alignment.CenterHorizontally)) {
            Text("Перенести ещё")
        }
    }
}

@Composable
private fun PlaylistReplacementStep(state: PlaylistReplacementState, model: ConnectionsViewModel) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TransferNote("${state.item.artist} · ${state.item.title}")
        BrandedField(state.query, model::editPlaylistReplacement, Modifier.fillMaxWidth(), label = { Text("Исполнитель или название") },
            singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { model.searchPlaylistReplacement() }))
        BrandedButton(model::searchPlaylistReplacement, Modifier.fillMaxWidth(), enabled = !state.busy && state.query.isNotBlank()) {
            if (state.busy) BrandedSpinner(18.dp) else Text("Найти запись")
        }
        state.error?.let { TransferError(it) }
        if (state.candidates.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().heightIn(max = 292.dp)) {
            items(state.candidates, key = Track::id) { track ->
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(track.coverUrl, Modifier.size(36.dp).clip(RoundedCornerShape(6.dp)))
                    Column(Modifier.weight(1f)) {
                        Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        TransferNote(listOfNotNull(track.artist, clock(track.durationMs).takeIf { track.durationMs > 0 }).joinToString(" · "))
                    }
                    BrandedTextButton({ model.acceptPlaylistReplacement(track) }, enabled = !state.busy) { Text("Выбрать") }
                }
            }
        }
    }
}

@Composable
private fun TransferNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun TransferError(text: String) {
    Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error)
}
