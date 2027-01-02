package ru.nedotify.app.ui

import android.graphics.Color as AndroidColor
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import ru.nedotify.app.data.AudioToolsSettings
import ru.nedotify.app.ui.state.LyricsViewModel
import ru.nedotify.app.ui.state.SettingsViewModel
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.tokens.DesignTokens

private val LyricsBase = Color(0xFF161416)
internal val LyricsInk = Color(0xFFFAF9F3)
internal val LyricsMeasure = 688.dp
private const val LyricsControlsIdleMillis = 4_000L

private class LyricsBackgroundCache(
    var tone: Color = Color.Unspecified,
    var height: Float = Float.NaN,
    var brush: Brush? = null,
)

private class LyricsScrimCache(
    var nearEdge: Color = Color.Unspecified,
    var height: Float = Float.NaN,
    var atTop: Boolean = false,
    var brush: Brush? = null,
)

@Composable
internal fun LyricsPanel(
    now: NowPlaying,
    lyrics: LyricsState,
    position: State<Long>,
    autoScroll: Boolean,
    artworkColor: Color?,
    onBack: () -> Unit,
    onQueue: () -> Unit,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onSeek: (Long) -> Unit,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onAutoScroll: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    insets: PaddingValues = PaddingValues(0.dp),
    soundSettings: SettingsViewModel? = null,
    lyricsModel: LyricsViewModel? = null,
    active: Boolean = true,
    trackActions: TrackActions = TrackActions(),
    externalDialogOpen: Boolean = false,
) {
    val reduced = LocalReduceMotion.current
    var soundOpen by remember { mutableStateOf(false) }
    val menu = remember { MutableTransitionState(false) }
    LaunchedEffect(active) { if (!active) menu.targetState = false }
    val menuPresent = menu.currentState || menu.targetState
    var idle by remember { mutableStateOf(false) }
    var activityCount by remember { mutableIntStateOf(0) }
    var pointerDown by remember { mutableStateOf(false) }
    var wakeOnlyGesture by remember { mutableStateOf(false) }
    val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        LyricsControlsIdleMillis, containsIcons = true, containsText = true, containsControls = true,
    ) ?: LyricsControlsIdleMillis
    fun wakeControls() {
        idle = false
        activityCount++
    }
    LaunchedEffect(now.id, active) {
        if (active) wakeControls()
    }
    LaunchedEffect(active, activityCount, pointerDown, menuPresent, soundOpen, externalDialogOpen, timeout) {
        if (active && !pointerDown && !menuPresent && !soundOpen && !externalDialogOpen) {
            delay(timeout)
            idle = true
        }
    }
    BackHandler(enabled = active && (soundOpen || menu.targetState)) {
        if (menu.targetState) menu.targetState = false else soundOpen = false
    }
    val fallbackAccent = MaterialTheme.colorScheme.primary
    val toneTarget = remember(artworkColor, fallbackAccent) {
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV((artworkColor ?: lerp(LyricsBase, fallbackAccent, .25f)).toArgb(), hsv)
        Color.hsv(hsv[0], (hsv[1] * 1.5f).coerceAtMost(.72f), .40f)
    }
    val tone = animateColorAsState(
        toneTarget,
        if (reduced) snap() else tween(DesignTokens.MotionBranded.palette, easing = LiquidEase),
        label = "lyrics-palette",
    )
    val palette = remember(toneTarget) {
        val upper = lerp(LyricsBase, toneTarget, .62f)
        val lower = lerp(LyricsBase, toneTarget, .14f)
        darkColorScheme(
            primary = lerp(toneTarget, LyricsInk, .76f), onPrimary = LyricsBase,
            background = lower, surface = lower,
            onBackground = LyricsInk, onSurface = LyricsInk,
            onSurfaceVariant = lerp(LyricsInk, upper, .21f),
            surfaceContainerLow = lower, surfaceContainer = lerp(lower, upper, .48f), surfaceContainerHigh = upper,
            outlineVariant = LyricsInk.copy(alpha = .19f),
        )
    }
    val backgroundCache = remember { LyricsBackgroundCache() }
    val seek = remember(now.id) { PlaybackSeekState() }
    ObservePlaybackSeek(seek) { position.value }
    val displayPosition = rememberPlaybackDisplayPosition(
        now.id, { position.value }, now.playing && !now.buffering, now.playbackSpeed, now.duration, seek,
    )

    MaterialTheme(colorScheme = palette) {
        CompositionLocalProvider(LocalContentColor provides palette.onSurface) {
            BoxWithConstraints(
                modifier.fillMaxSize().drawBehind {
                    val h = size.height
                    if (h <= 0f) return@drawBehind
                    val t = tone.value
                    val brush = backgroundCache.brush?.takeIf { backgroundCache.tone == t && backgroundCache.height == h }
                        ?: run {
                            val upper = lerp(LyricsBase, t, .62f)
                            val lower = lerp(LyricsBase, t, .14f)
                            val mid = lerp(lower, upper, .48f)
                            Brush.verticalGradient(0f to upper, .67f to mid, 1f to lower, endY = h).also {
                                backgroundCache.tone = t
                                backgroundCache.height = h
                                backgroundCache.brush = it
                            }
                        }
                    drawRect(brush)
                }.padding(insets).testTag("lyrics-panel")
                    .onPreviewKeyEvent {
                        wakeControls()
                        false
                    }
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val pressed = event.changes.any { it.pressed }
                                if (pressed && !pointerDown) {
                                    wakeOnlyGesture = idle
                                    wakeControls()
                                } else if (event.type == PointerEventType.Scroll) {
                                    wakeControls()
                                }
                                pointerDown = pressed
                                if (!pressed && wakeOnlyGesture) {
                                    // Let the lyric row handle this up event before clearing the guard.
                                    awaitPointerEvent(PointerEventPass.Final)
                                    wakeOnlyGesture = false
                                }
                            }
                        }
                    }
                    .semantics {
                        if (idle) customActions = listOf(CustomAccessibilityAction("Показать управление") {
                            wakeControls()
                            true
                        })
                    },
            ) {
                val compact = maxWidth < 340.dp || maxHeight < 440.dp
                val audioHeight = (maxHeight - if (compact) 150.dp else 190.dp).coerceIn(0.dp, 520.dp)
                Box(
                    Modifier.fillMaxSize().then(
                        if (menuPresent) Modifier.semantics { hideFromAccessibility() } else Modifier,
                    ),
                ) {
                    LyricsContent(
                        state = lyrics, trackId = now.id, position = 0, duration = now.duration,
                        autoScroll = autoScroll, modifier = Modifier.fillMaxSize(),
                        onSeek = onSeek, onRetry = onRetry, playing = now.playing && !now.buffering,
                        sharedSeek = seek, displayPosition = displayPosition,
                        showBrowseControl = !idle, topChromeInset = 60.dp,
                        bottomChromeInset = if (compact) 118.dp else 144.dp,
                        canSeekLine = { !wakeOnlyGesture },
                        onDismissTranslationStatus = { lyricsModel?.dismissTranslationStatus() },
                    )
                    LyricsChrome(!idle, atTop = true, toneState = tone, modifier = Modifier.align(Alignment.TopCenter)) {
                        LyricsHeader(now, onBack, onMenu = { menu.targetState = true })
                    }
                    LyricsChrome(!idle, atTop = false, toneState = tone, modifier = Modifier.align(Alignment.BottomCenter)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            AnimatedVisibility(
                                soundOpen, Modifier.weight(1f, fill = false).padding(horizontal = 12.dp),
                                enter = if (reduced) EnterTransition.None else expandVertically(
                                    BrandedMotion.dialog(reduced), expandFrom = Alignment.Bottom,
                                ) + fadeIn(BrandedMotion.dialog(reduced)),
                                exit = if (reduced) ExitTransition.None else shrinkVertically(
                                    BrandedMotion.menu(reduced), shrinkTowards = Alignment.Bottom,
                                ) + fadeOut(BrandedMotion.menu(reduced)),
                            ) {
                                val panel = Modifier.widthIn(max = 512.dp).fillMaxWidth().heightIn(max = audioHeight)
                                val closeSound = { soundOpen = false }
                                if (soundSettings != null) {
                                    LyricsAudioTools(soundSettings, autoScroll, now.id.isNotBlank(), panel, closeSound, lyricsModel = lyricsModel)
                                } else {
                                    LyricsAudioToolsContent(AudioToolsSettings(), null, autoScroll, now.id.isNotBlank(),
                                        onAutoScroll, onChange = {}, modifier = panel, onClose = closeSound)
                                }
                            }
                            LyricsControls(
                                now, displayPosition, seek, compact, soundOpen, { soundOpen = !soundOpen }, onSeek,
                                onQueue, onPrevious, onToggle, onNext,
                            )
                        }
                    }
                }
                TrackActionSheet(
                    menu, now, trackActions, onShuffle, onRepeat, onClose,
                    onRetryLyrics = onRetry, lyricsLoading = lyrics.loading,
                )
            }
        }
    }
}

@Composable
private fun LyricsChrome(
    visible: Boolean,
    atTop: Boolean,
    toneState: State<Color>,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val reduced = LocalReduceMotion.current
    val direction = if (atTop) -1 else 1
    val scrimCache = remember { LyricsScrimCache() }
    AnimatedVisibility(
        visible, modifier,
        enter = if (reduced) EnterTransition.None else fadeIn(BrandedMotion.state(false)) +
            slideInVertically(BrandedMotion.select()) { direction * it / 7 },
        exit = if (reduced) ExitTransition.None else fadeOut(BrandedMotion.menu(false)) +
            slideOutVertically(BrandedMotion.menu(false)) { direction * it / 7 },
    ) {
        Box(
            Modifier.fillMaxWidth().then(if (visible) Modifier else Modifier.semantics { hideFromAccessibility() }),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.matchParentSize().drawBehind {
                    val h = size.height
                    if (h <= 0f) return@drawBehind
                    val nearEdge = if (atTop) lerp(LyricsBase, toneState.value, .62f)
                        else lerp(LyricsBase, toneState.value, .14f)
                    val brush = scrimCache.brush?.takeIf {
                        scrimCache.nearEdge == nearEdge && scrimCache.height == h && scrimCache.atTop == atTop
                    } ?: run {
                        val edge = nearEdge.copy(alpha = .94f)
                        (if (atTop) Brush.verticalGradient(0f to edge, .72f to edge, 1f to Color.Transparent, endY = h)
                        else Brush.verticalGradient(0f to Color.Transparent, .42f to edge, 1f to edge, endY = h)).also {
                            scrimCache.nearEdge = nearEdge
                            scrimCache.height = h
                            scrimCache.atTop = atTop
                            scrimCache.brush = it
                        }
                    }
                    drawRect(brush)
                },
            )
            content()
        }
    }
}

@Composable
private fun LyricsHeader(now: NowPlaying, onBack: () -> Unit, onMenu: () -> Unit) {
    Row(
        Modifier.widthIn(max = LyricsMeasure).fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LyricsButton("К плееру", onBack) {
            AnimatedIcon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(28.dp))
        }
        Box(Modifier.weight(1f).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
            Row(
                Modifier.widthIn(max = 264.dp).fillMaxWidth()
                    .background(LyricsInk.copy(alpha = .15f), CircleShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("lyrics-track-capsule"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(now.artwork, Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f)) {
                    Text(
                        now.title.ifBlank { "Трек не выбран" }, Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (now.artist.isNotBlank()) {
                        Text(
                            now.artist, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        LyricsButton("Действия с текстом песни", onMenu) {
            AnimatedIcon(LiquidIcons.MoreVertical, null, Modifier.size(24.dp))
        }
    }
}

@Composable
private fun LyricsControls(
    now: NowPlaying,
    position: State<Long>,
    seek: PlaybackSeekState,
    compact: Boolean,
    soundOpen: Boolean,
    onSound: () -> Unit,
    onSeek: (Long) -> Unit,
    onQueue: () -> Unit,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val hasTrack = now.id.isNotBlank()
    val pause = now.playing || now.buffering && now.playWhenReady
    Column(
        Modifier.widthIn(max = LyricsMeasure).fillMaxWidth().padding(horizontal = if (compact) 16.dp else 24.dp)
            .padding(bottom = if (compact) 8.dp else 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        now.error?.let { message ->
            Text(
                message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.error, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        PlaybackSeekBar(now.duration, position, seek, onSeek)
        Row(
            Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(top = if (compact) 12.dp else 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
        ) {
            LyricsButton("Открыть очередь", onQueue) {
                AnimatedIcon(AppIcons.Queue, null, Modifier.size(24.dp))
            }
            LyricsButton("Предыдущий трек", onPrevious, enabled = now.canSkipPrevious) {
                AnimatedIcon(LiquidIcons.SkipDouble, null, Modifier.size(30.dp).scale(-1f, 1f))
            }
            LyricsButton(
                toggleLabel(now.playing, now.buffering, now.playWhenReady), onToggle,
                enabled = hasTrack, size = if (compact) 56.dp else 64.dp,
                background = if (hasTrack) colors.primary else colors.onSurface.copy(alpha = .13f),
                modifier = Modifier.semantics { if (now.buffering) stateDescription = "Буферизация" },
            ) {
                TransportGlyph(
                    pause, now.buffering, if (hasTrack) colors.onPrimary else colors.onSurfaceVariant,
                    29.dp, 41.dp, playIcon = AppIcons.Play, pauseIcon = LiquidIcons.Pause,
                )
            }
            LyricsButton("Следующий трек", onNext, enabled = now.canSkipNext) {
                AnimatedIcon(LiquidIcons.SkipDouble, null, Modifier.size(30.dp))
            }
            LyricsButton("Настройки звука", onSound, modifier = Modifier.semantics { selected = soundOpen },
                background = if (soundOpen) colors.primary.copy(alpha = .14f) else Color.Transparent) {
                AnimatedIcon(LiquidIcons.LyricsSettings, null, Modifier.size(24.dp),
                    tint = if (soundOpen) colors.primary else colors.onSurface)
            }
        }
    }
}

@Composable
private fun LyricsButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 48.dp,
    background: Color = Color.Transparent,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val reduce = LocalReduceMotion.current
    val scale = animateFloatAsState(
        if (pressed && !reduce) BrandedMotion.PressScale else 1f,
        if (pressed || reduce) BrandedMotion.press(reduce) else BrandedMotion.select(),
        label = "lyrics-button-press",
    )
    val pressTint = animateFloatAsState(
        if (pressed) BrandedMotion.PressTintAlpha else 0f, BrandedMotion.press(reduce),
        label = "lyrics-button-tint",
    )
    val ink = MaterialTheme.colorScheme.onSurface
    Box(
        modifier.size(size).semantics { contentDescription = label }
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer { scaleX = scale.value; scaleY = scale.value }
                .background(background, CircleShape)
                .drawBehind {
                    val alpha = pressTint.value
                    if (alpha > 0f) drawCircle(ink.copy(alpha = alpha))
                },
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalContentColor provides if (enabled) ink else ink.copy(alpha = .38f), content = content)
        }
    }
}
