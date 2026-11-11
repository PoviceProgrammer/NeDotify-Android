package ru.nedotify.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Real player content, with data/callbacks and a leaf timeline slot for isolated native fixtures. */
@Composable
internal fun LiquidPlayerContent(now: NowPlaying, favorite: Boolean?, onLike: (() -> Unit)?,
    onShuffle: () -> Unit, onPrevious: () -> Unit, onToggle: () -> Unit, onNext: () -> Unit, onRepeat: () -> Unit,
    onQueue: () -> Unit, onLyrics: () -> Unit, onClose: () -> Unit, timeline: @Composable () -> Unit,
    modifier: Modifier = Modifier, artworkPainter: Painter? = null, sourceLabel: String? = null) {
    Column(modifier.fillMaxSize().testTag("liquid-full-player")) {
        PlayerHeader(now, favorite, onLike, onQueue, onLyrics, onClose, sourceLabel)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val availableWidth=maxWidth
            val compact=maxHeight<560.dp
            val artworkHeight=if(compact)(maxHeight*.22f).coerceAtLeast(72.dp) else 300.dp
            val wide = maxWidth >= 560.dp && maxHeight < 600.dp
            if (wide) {
                Row(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                    PlayerArtwork(now, artworkPainter, Modifier.size(minOf(260.dp, availableWidth * .40f)))
                    Column(Modifier.weight(1f)) {
                        PlayerDetails(now, favorite, onLike)
                        Spacer(Modifier.height(12.dp))
                        timeline()
                        PlayerTransport(now, onShuffle, onPrevious, onToggle, onNext, onRepeat)
                        PlayerSecondaryActions(now.id.isNotBlank(), onQueue, onLyrics)
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(if(compact)8.dp else 18.dp))
                    PlayerArtwork(now, artworkPainter, Modifier.size(minOf(300.dp, (availableWidth - 48.dp).coerceAtLeast(72.dp),artworkHeight)))
                    Spacer(Modifier.height(if(compact)8.dp else 22.dp))
                    PlayerDetails(now, favorite, onLike)
                    Spacer(Modifier.height(if(compact)4.dp else 12.dp))
                    timeline()
                    PlayerTransport(now, onShuffle, onPrevious, onToggle, onNext, onRepeat)
                    if(!compact)PlayerSecondaryActions(now.id.isNotBlank(), onQueue, onLyrics)
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
        now.error?.let {message->
            Text(message,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall,
                modifier=Modifier.fillMaxWidth().padding(horizontal=24.dp,vertical=8.dp).semantics {liveRegion=LiveRegionMode.Polite})
        }
    }
}

@Composable
private fun PlayerHeader(now: NowPlaying, favorite: Boolean?, onLike: (() -> Unit)?, onQueue: () -> Unit,
    onLyrics: () -> Unit, onClose: () -> Unit, sourceLabel: String?) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClose, Modifier.size(48.dp)) { Icon(LiquidIcons.Back, "Свернуть плеер", Modifier.size(23.dp)) }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("СЕЙЧАС ИГРАЕТ", style = MaterialTheme.typography.labelSmall, letterSpacing = 1.6.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
            sourceLabel?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box {
            IconButton({ menu = true }, Modifier.size(48.dp)) { Icon(LiquidIcons.More, "Действия с текущим треком", Modifier.size(23.dp)) }
            DropdownMenu(menu, { menu = false }) {
                if (onLike != null) DropdownMenuItem(text = { Text(if (favorite == true) "Убрать из избранного" else "В избранное") },
                    onClick = { menu = false; onLike() }, leadingIcon = { Icon(LiquidIcons.Favorite, null) })
                DropdownMenuItem(text = { Text("Открыть очередь") }, onClick = { menu = false; onQueue() },
                    leadingIcon = { Icon(LiquidIcons.Queue, null) })
                DropdownMenuItem(text = { Text("Текст песни") }, enabled = now.id.isNotBlank(), onClick = { menu = false; onLyrics() },
                    leadingIcon = { Icon(LiquidIcons.Lyrics, null) })
            }
        }
    }
}

@Composable
private fun PlayerArtwork(now: NowPlaying, painter: Painter?, modifier: Modifier) {
    val artwork = modifier.testTag("liquid-full-artwork").shadow(18.dp, RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp))
    if (painter == null) Cover(now.artwork, artwork, now.title)
    else Image(painter, now.title, artwork, contentScale = ContentScale.Crop)
}

@Composable
private fun PlayerDetails(now: NowPlaying, favorite: Boolean?, onLike: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(now.title.ifBlank { "Выберите трек" }, style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (now.artist.isNotBlank()) Text(now.artist, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 5.dp))
        }
        if (onLike != null) IconToggleButton(favorite == true, { onLike() }, Modifier.size(48.dp)) {
            Icon(LiquidIcons.Favorite, if (favorite == true) "Убрать из избранного" else "В избранное",
                tint = if (favorite == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PlayerSecondaryActions(hasTrack: Boolean, onQueue: () -> Unit, onLyrics: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        TextButton(onQueue, Modifier.heightIn(min = 48.dp)) {
            Icon(LiquidIcons.Queue, null, Modifier.size(19.dp)); Spacer(Modifier.width(6.dp)); Text("Очередь")
        }
        Spacer(Modifier.width(20.dp))
        TextButton(onLyrics, Modifier.heightIn(min = 48.dp), enabled = hasTrack) {
            Icon(LiquidIcons.Lyrics, null, Modifier.size(19.dp)); Spacer(Modifier.width(6.dp)); Text("Текст")
        }
    }
}
