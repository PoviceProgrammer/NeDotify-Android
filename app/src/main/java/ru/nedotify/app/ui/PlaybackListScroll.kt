package ru.nedotify.app.ui

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.state.PlaybackConnectionState

internal fun PlaybackConnection.snapshotForScroll(): NowPlaying? =
    playback.value.takeIf { connection.value == PlaybackConnectionState.CONNECTED }

/** A null index waits for data; a negative index preserves the list's own saved position. */
@Composable
internal fun Modifier.restorePlayingRow(
    list: LazyListState,
    active: Boolean,
    rowHeight: Dp,
    bottomObstruction: Dp = 0.dp,
    stickyHeaderKey: String? = null,
    restoreOnEntry: Boolean = false,
    targetIndex: () -> Int?,
): Modifier {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    var pending by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(active, restoreOnEntry) { if (active && restoreOnEntry) pending = true }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { pending = active }
    SideEffect { if (!active && pending) pending = false }
    if (!active || !pending || lifecycleState != Lifecycle.State.RESUMED) return this

    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) pending = false }
    }

    return layout { measurable, constraints ->
        // Request the item before the lazy list is measured with its new data and viewport.
        if (pending && constraints.hasBoundedHeight) {
            val index = targetIndex()
            if (index != null) {
                pending = false
                if (index >= 0 && !list.isScrollInProgress) {
                    val items = list.layoutInfo.visibleItemsInfo
                    val top = items.firstOrNull { it.key == stickyHeaderKey }?.size ?: 0
                    val height = items.firstOrNull { it.index == index }?.size ?: rowHeight.roundToPx()
                    val y = ((constraints.maxHeight - bottomObstruction.roundToPx() - height + top) / 2)
                        .coerceAtLeast(top)
                    list.requestScrollToItem(index, -y)
                }
            }
        }
        val child = measurable.measure(constraints)
        layout(child.width, child.height) { child.placeRelative(0, 0) }
    }
}
