package ru.nedotify.app.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nedotify.app.R
import ru.nedotify.app.data.GestureAction
import ru.nedotify.app.data.GestureSettings
import ru.nedotify.app.data.GestureSlot
import ru.nedotify.app.data.GestureSurface
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.controls.BrandedIconButton

@Composable
internal fun GestureSettingsContent(
    settings: GestureSettings,
    miniPlayerScrub: Boolean = true,
    onMiniPlayerScrub: ((Boolean) -> Unit)? = null,
    onSelect: (GestureSlot, GestureAction) -> Unit,
) {
    val slotsBySurface = remember { GestureSurface.entries.associateWith { s -> GestureSlot.entries.filter { it.surface == s } } }
    ProfilePage(Modifier.testTag("gesture-settings"), keepAboveChrome = true) {
        GestureSurface.entries.forEach { surface ->
            item(key = surface.name) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SoundSettingsCaption(stringResource(gestureSurfaceTitleRes(surface)), Modifier.padding(horizontal = 16.dp))
                    SoundSettingsCard(verticalPadding = 0.dp) {
                        Column {
                            slotsBySurface.getValue(surface).forEachIndexed { index, slot ->
                                if (index > 0) SoundSettingsDivider()
                                GestureChoice(slot, settings[slot], onSelect)
                            }
                            if (surface == GestureSurface.MINI_PLAYER && onMiniPlayerScrub != null) {
                                SoundSettingsDivider()
                                SettingSwitch(
                                    "Перемотка свайпом по полоске",
                                    "Удерживайте палец 0,5 с на полоске мини-плеера, затем проведите",
                                    miniPlayerScrub,
                                    onMiniPlayerScrub,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun GestureSettingsMenu(canReset: Boolean, onReset: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    Box {
        BrandedIconButton({ menuOpen = true }, contentDescription = stringResource(R.string.settings_gestures_menu_cd)) {
            AnimatedIcon(LiquidIcons.More, null, Modifier.size(22.dp))
        }
        LiquidMenu(menuOpen, { menuOpen = false }) {
            LiquidMenuAction(
                stringResource(R.string.settings_gestures_reset_action),
                { menuOpen = false; confirmReset = true },
                AppIcons.Refresh,
                enabled = canReset,
                closeOnClick = true,
            )
        }
    }
    if (confirmReset) {
        LiquidAlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.settings_gestures_reset_dialog_title)) },
            text = { Text(stringResource(R.string.settings_gestures_reset_dialog_message)) },
            confirmButton = {
                WindowAction({ confirmReset = false; onReset() }, closeOnClick = true) {
                    Text(stringResource(R.string.settings_gestures_reset_confirm))
                }
            },
            dismissButton = {
                WindowAction({ confirmReset = false }, closeOnClick = true) {
                    Text(stringResource(R.string.settings_gestures_reset_cancel))
                }
            },
        )
    }
}

@Composable
private fun GestureChoice(slot: GestureSlot, selected: GestureAction, onSelect: (GestureSlot, GestureAction) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val reduced = LocalReduceMotion.current
    val colors = MaterialTheme.colorScheme
    val slotLabel = stringResource(gestureSlotLabelRes(slot))
    val selectedLabel = stringResource(gestureActionLabelRes(selected))
    val chooseActionCd = stringResource(R.string.settings_gestures_choose_action_cd, slotLabel)
    val chevronRotation by animateFloatAsState(
        if (expanded) 180f else 0f,
        BrandedMotion.state(reduced),
        label = "gesture-chevron",
    )
    val chevronTint by animateColorAsState(
        if (expanded) colors.primary else colors.onSurfaceVariant,
        BrandedMotion.state(reduced),
        label = "gesture-chevron-tint",
    )
    val pillBorder by animateColorAsState(
        if (expanded) colors.primary.copy(alpha = .75f) else colors.outlineVariant.copy(alpha = .60f),
        BrandedMotion.switch(reduced),
        label = "gesture-pill-border",
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val pillWidth = maxWidth * .58f
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val tap = slot.surface == GestureSurface.ARTWORK
            Box(Modifier.size(28.dp).background(colors.surfaceContainerHigh, RoundedCornerShape(6.dp)),
                contentAlignment = Alignment.Center) {
                val icon = if (tap) AppIcons.TouchApp else LiquidIcons.ArrowForward
                AnimatedIcon(icon, null, Modifier.size(19.dp).rotate(if (!tap && slot.name.endsWith("LEFT")) 180f else 0f))
            }
            Text(slotLabel, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Box {
                Row(Modifier.widthIn(max = pillWidth).heightIn(min = 48.dp).clip(CircleShape)
                    .testTag("gesture-${slot.name}")
                    .semantics { stateDescription = selectedLabel }
                    .clickable(role = Role.Button, onClickLabel = chooseActionCd, onClick = { expanded = true })
                    .padding(vertical = 6.dp)
                    .background(colors.surfaceContainerHigh, CircleShape)
                    .border(1.dp, pillBorder, CircleShape)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    AnimatedIcon(gestureActionIcon(selected), null, Modifier.size(15.dp))
                    AnimatedContent(
                        targetState = selected,
                        modifier = Modifier.weight(1f, fill = false),
                        transitionSpec = {
                            if (reduced) EnterTransition.None togetherWith ExitTransition.None
                            else fadeIn(BrandedMotion.menu(false)) togetherWith fadeOut(BrandedMotion.press(false))
                        },
                        label = "gesture-caption",
                    ) { action ->
                        Text(
                            stringResource(gestureActionCaptionRes(action)),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    AnimatedIcon(
                        AppIcons.KeyboardArrowDown,
                        null,
                        Modifier.size(16.dp).rotate(chevronRotation),
                        tint = chevronTint,
                    )
                }
                LiquidMenu(expanded, { expanded = false }) {
                    slot.options.forEach { action ->
                        LiquidMenuAction(
                            stringResource(gestureActionLabelRes(action)),
                            {
                                expanded = false
                                if (action != selected) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(slot, action)
                                }
                            },
                            if (action == selected) AppIcons.Check else gestureActionIcon(action),
                            closeOnClick = true,
                        )
                    }
                }
            }
        }
    }
}

@StringRes
private fun gestureSurfaceTitleRes(surface: GestureSurface): Int = when (surface) {
    GestureSurface.LIBRARY -> R.string.settings_gestures_surface_library
    GestureSurface.QUEUE -> R.string.settings_gestures_surface_queue
    GestureSurface.MINI_PLAYER -> R.string.settings_gestures_surface_mini_player
    GestureSurface.FULL_PLAYER -> R.string.settings_gestures_surface_full_player
    GestureSurface.ARTWORK -> R.string.settings_gestures_surface_artwork
}

@StringRes
private fun gestureSlotLabelRes(slot: GestureSlot): Int = when (slot) {
    GestureSlot.LIBRARY_LEFT, GestureSlot.QUEUE_LEFT, GestureSlot.MINI_LEFT, GestureSlot.FULL_LEFT -> R.string.settings_gestures_swipe_left
    GestureSlot.LIBRARY_RIGHT, GestureSlot.QUEUE_RIGHT, GestureSlot.MINI_RIGHT, GestureSlot.FULL_RIGHT -> R.string.settings_gestures_swipe_right
    GestureSlot.DOUBLE_TAP -> R.string.settings_gestures_double_tap
    GestureSlot.TRIPLE_TAP -> R.string.settings_gestures_triple_tap
}

@StringRes
private fun gestureActionLabelRes(action: GestureAction): Int = when (action) {
    GestureAction.NEXT -> R.string.settings_gestures_action_next
    GestureAction.PREVIOUS -> R.string.settings_gestures_action_previous
    GestureAction.ENQUEUE -> R.string.settings_gestures_action_enqueue
    GestureAction.PLAY_NEXT -> R.string.settings_gestures_action_play_next
    GestureAction.FAVORITE -> R.string.settings_gestures_action_favorite
    GestureAction.REMOVE -> R.string.settings_gestures_action_remove
    GestureAction.TOGGLE -> R.string.settings_gestures_action_toggle
    GestureAction.OFF -> R.string.settings_gestures_action_off
}

@StringRes
private fun gestureActionCaptionRes(action: GestureAction): Int = when (action) {
    GestureAction.NEXT -> R.string.settings_gestures_caption_next
    GestureAction.PREVIOUS -> R.string.settings_gestures_caption_previous
    GestureAction.ENQUEUE -> R.string.settings_gestures_caption_enqueue
    GestureAction.PLAY_NEXT -> R.string.settings_gestures_caption_play_next
    GestureAction.FAVORITE -> R.string.settings_gestures_caption_favorite
    GestureAction.REMOVE -> R.string.settings_gestures_caption_remove
    GestureAction.TOGGLE -> R.string.settings_gestures_caption_toggle
    GestureAction.OFF -> R.string.settings_gestures_caption_off
}

internal fun gestureActionIcon(action: GestureAction) = when (action) {
    GestureAction.NEXT -> LiquidIcons.Next
    GestureAction.PREVIOUS -> LiquidIcons.Previous
    GestureAction.ENQUEUE -> AppIcons.Plus
    GestureAction.PLAY_NEXT -> AppIcons.AddToQueue
    GestureAction.FAVORITE -> LiquidIcons.Favorite
    GestureAction.REMOVE -> AppIcons.Delete
    GestureAction.TOGGLE -> LiquidIcons.Play
    GestureAction.OFF -> AppIcons.Close
}
