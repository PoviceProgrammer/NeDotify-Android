package ru.nedotify.app.gallery

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.layout.positionInRoot
import ru.nedotify.app.ui.LiquidEase
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch
import ru.nedotify.app.ui.AppIcons
import ru.nedotify.app.ui.LocalBackdrop
import ru.nedotify.app.ui.LocalGlass
import ru.nedotify.app.ui.LocalReduceMotion
import ru.nedotify.app.ui.NeDotifyTheme
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.controls.BrandedChip
import ru.nedotify.app.ui.style.controls.LocalTopNotifications
import ru.nedotify.app.ui.style.controls.TopNotificationHost
import ru.nedotify.app.ui.style.controls.TopNotificationLayer
import ru.nedotify.app.ui.style.controls.TopNotificationTimeout
import ru.nedotify.app.ui.tokens.DesignTokens
import kotlin.math.roundToInt

/** Gallery shell: theme + kit providers, fixed header, one scrolling sheet, toast island on top. */
@Composable
internal fun GalleryApp() {
    var dark by rememberSaveable { mutableStateOf(true) }
    var branded by rememberSaveable { mutableStateOf(true) }
    val activity = LocalContext.current.unwrapActivity()
    LaunchedEffect(dark) {
        val bars = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        activity?.enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
    }
    val backdrop = remember { HazeState() }
    NeDotifyTheme(dark = dark, accent = "neutral", uiStyle = if (branded) UiStyle.Branded else UiStyle.Classic) {
        CompositionLocalProvider(
            LocalUiStyle provides if (branded) UiStyle.Branded else UiStyle.Classic,
            LocalBackdrop provides backdrop,
            LocalReduceMotion provides false,
            LocalGlass provides true,
        ) {
            GallerySheet(dark, branded, onDark = { dark = it }, onBranded = { branded = it })
        }
    }
}

@Composable
private fun GallerySheet(dark: Boolean, branded: Boolean, onDark: (Boolean) -> Unit, onBranded: (Boolean) -> Unit) {
    val reduced = LocalReduceMotion.current
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    // Screen-space tops of sections/prototypes, kept fresh by onGloballyPositioned during scroll.
    val anchors = remember { mutableStateMapOf<String, Float>() }
    var viewportTop by remember { mutableFloatStateOf(0f) }
    val snackbar = remember { SnackbarHostState() }
    fun jump(id: String) {
        val top = anchors[id] ?: return
        scope.launch {
            scroll.animateScrollTo((top - viewportTop).roundToInt() + scroll.value,
                if (reduced) snap() else tween(DesignTokens.MotionBranded.screen, easing = LiquidEase))
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize()) {
            GalleryHeader(dark, branded, onDark, onBranded = onBranded, onJump = ::jump)
            Column(
                Modifier.weight(1f)
                    .onGloballyPositioned { viewportTop = it.positionInRoot().y }
                    .verticalScroll(scroll)
                    .padding(horizontal = DesignTokens.Spacing.lg.dp)
                    .navigationBarsPadding(),
            ) {
                GallerySection("controls", "Контролы", anchors) {
                    ControlsSection(onShowToast = {
                        scope.launch { snackbar.showSnackbar("Следующим: она как будто сериал", actionLabel = "Отменить") }
                    })
                }
                GallerySection("states", "Состояния", anchors) { StatesSection() }
                GallerySection("screens", "Экраны", anchors) { ScreensSection(::jump, anchors) }
                Spacer(Modifier.height(DesignTokens.Spacing.section.dp))
            }
        }
        val notifications = remember(snackbar) { TopNotificationLayer(snackbar) }
        TopNotificationTimeout(snackbar)
        CompositionLocalProvider(LocalTopNotifications provides notifications) {
            TopNotificationHost(Modifier.align(Alignment.TopCenter))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GalleryHeader(
    dark: Boolean,
    branded: Boolean,
    onDark: (Boolean) -> Unit,
    onBranded: (Boolean) -> Unit,
    onJump: (String) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().statusBarsPadding()
            .padding(horizontal = DesignTokens.Spacing.lg.dp, vertical = DesignTokens.Spacing.md.dp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xs.dp)) {
            Text("Дизайн-система NeDotify", style = MaterialTheme.typography.headlineSmall)
            Text("Галерея кита и прототипы экранов", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            GalleryToggleChip("Светлая", !dark) { onDark(false) }
            GalleryToggleChip("Тёмная", dark) { onDark(true) }
            Spacer(Modifier.width(DesignTokens.Spacing.lg.dp))
            GalleryToggleChip("Branded", branded) { onBranded(true) }
            GalleryToggleChip("Classic", !branded) { onBranded(false) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
            GalleryNavChip("controls", "Контролы", AppIcons.Equalizer, onJump)
            GalleryNavChip("states", "Состояния", AppIcons.CheckCircle, onJump)
            GalleryNavChip("screens", "Экраны", AppIcons.PlayCircle, onJump)
        }
    }
}

@Composable
private fun GalleryToggleChip(label: String, selected: Boolean, onClick: () -> Unit) {
    BrandedChip(selected, onClick, label = { Text(label, style = MaterialTheme.typography.labelLarge) })
}

@Composable
private fun GalleryNavChip(id: String, label: String, icon: ImageVector, onJump: (String) -> Unit) {
    BrandedChip(false, { onJump(id) }, label = { Text(label, style = MaterialTheme.typography.labelLarge) },
        leadingIcon = icon)
}

@Composable
private fun GallerySection(id: String, title: String, anchors: MutableMap<String, Float>, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().onGloballyPositioned { anchors[id] = it.positionInRoot().y }
            .padding(top = DesignTokens.Spacing.section.dp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

/** Caption over a demo subject; the label names the state the control is in. */
@Composable
internal fun GalleryDemo(label: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xs.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

/** Quiet title of a group inside a section. */
@Composable
internal fun GalleryBlockTitle(text: String) {
    Text(text, Modifier.padding(top = DesignTokens.Spacing.md.dp), style = MaterialTheme.typography.titleSmall)
}

/** Single-select row of kit chips; pass a negative `selected` for none picked. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GalleryChipRow(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm.dp)) {
        options.forEachIndexed { index, option ->
            BrandedChip(index == selected, { onSelect(index) }, label = { Text(option, style = MaterialTheme.typography.labelLarge) })
        }
    }
}

private tailrec fun Context.unwrapActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext?.unwrapActivity()
    else -> null
}
