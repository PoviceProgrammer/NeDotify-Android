package ru.nedotify.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
            val availableHeight=maxHeight
            val compact=availableHeight<560.dp
            val wide = maxWidth >= 560.dp && availableHeight < 560.dp
            if (wide) {
                Row(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                    PlayerArtwork(now, artworkPainter, Modifier.size(minOf(300.dp, availableWidth * .37f, (availableHeight-24.dp).coerceAtLeast(100.dp))))
                    Column(Modifier.weight(1f)) {
                        PlayerDetails(now, favorite, onLike)
                        Spacer(Modifier.height(12.dp))
                        timeline()
                        PlayerTransport(now, onShuffle, onPrevious, onToggle, onNext, onRepeat)
                        PlayerSecondaryActions(now.id.isNotBlank(), onQueue, onLyrics)
                    }
                }
            } else {
                val artSize=minOf(336.dp, availableWidth * .64f, (availableHeight * .43f).coerceAtLeast(104.dp))
                val gutter=if(availableWidth<350.dp)12.dp else 24.dp
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min=availableHeight)
                    .padding(horizontal=gutter,vertical=16.dp), verticalArrangement=Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    PlayerArtwork(now, artworkPainter, Modifier.size(artSize))
                    Spacer(Modifier.height(if(compact)15.dp else 24.dp))
                    PlayerDetails(now, favorite, onLike)
                    Spacer(Modifier.height(if(compact)4.dp else 12.dp))
                    timeline()
                    PlayerTransport(now, onShuffle, onPrevious, onToggle, onNext, onRepeat)
                    PlayerSecondaryActions(now.id.isNotBlank(), onQueue, onLyrics)
                }
            }
        }
        LiquidReveal(now.error!=null) {
            Text(now.error.orEmpty(),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall,
                modifier=Modifier.fillMaxWidth().padding(horizontal=24.dp,vertical=8.dp).semantics {liveRegion=LiveRegionMode.Polite})
        }
    }
}

@Composable
private fun PlayerHeader(now: NowPlaying, favorite: Boolean?, onLike: (() -> Unit)?, onQueue: () -> Unit,
    onLyrics: () -> Unit, onClose: () -> Unit, sourceLabel: String?) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        PlayerIconButton(onClose) { Icon(LiquidIcons.Back, "Свернуть плеер", Modifier.size(23.dp)) }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("СЕЙЧАС ИГРАЕТ", style = MaterialTheme.typography.labelLarge, letterSpacing = 2.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
            sourceLabel?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box {
            PlayerIconButton({ menu = true }) { Icon(LiquidIcons.More, "Действия с текущим треком", Modifier.size(23.dp)) }
            LiquidMenu(menu, { menu = false }) {
                if (now.id.isNotBlank()) LiquidMenuHeader(now.title, now.artist, artwork = now.artwork)
                if (onLike != null) {
                    LiquidMenuAction(if (favorite == true) "Убрать из избранного" else "В избранное",
                        { menu = false; onLike() }, LiquidIcons.Favorite)
                    LiquidMenuDivider()
                }
                LiquidMenuAction("Открыть очередь", { menu = false; onQueue() }, LiquidIcons.Queue)
                LiquidMenuAction("Текст песни", { menu = false; onLyrics() }, LiquidIcons.Lyrics, enabled = now.id.isNotBlank())
            }
        }
    }
}

@Composable
internal fun PlayerIconButton(onClick:()->Unit, enabled:Boolean=true, content:@Composable ()->Unit) {
    IconButton(onClick,Modifier.size(48.dp).glass(16.dp),enabled=enabled,content=content)
}

@Composable
private fun PlayerArtwork(now: NowPlaying, painter: Painter?, modifier: Modifier) {
    val shape=RoundedCornerShape(23.dp)
    val rim=Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary.copy(alpha=.72f),Color.White.copy(alpha=.21f),
        MaterialTheme.colorScheme.tertiary.copy(alpha=.65f)))
    val artwork = Modifier.sharedPlayerArtwork(now.id).then(modifier).testTag("liquid-full-artwork")
        .shadow(18.dp,shape).clip(shape).border(1.dp,rim,shape)
    if (painter == null) Cover(now.artwork, artwork, now.title)
    else Image(painter, now.title, artwork, contentScale = ContentScale.Crop)
}

@Composable
private fun PlayerDetails(now: NowPlaying, favorite: Boolean?, onLike: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(48.dp))
        LiquidSwap(now.title to now.artist,Modifier.weight(1f).sharedPlayerTitle(now.id),label="player-track") { (title,artist) ->
            Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally) {
                Text(title.ifBlank { "Выберите трек" }, style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                if (artist.isNotBlank()) Text(artist, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 5.dp),textAlign=androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
        if (onLike != null) key(now.id) { FavoriteButton(favorite == true,onLike,Modifier.glass(16.dp)) }
        else Spacer(Modifier.width(48.dp))
    }
}

@Composable
private fun PlayerSecondaryActions(hasTrack: Boolean, onQueue: () -> Unit, onLyrics: () -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(top=6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp,Alignment.CenterHorizontally),
        verticalArrangement=Arrangement.spacedBy(4.dp)) {
        FilledTonalButton(onQueue, Modifier.heightIn(min = 48.dp)) {
            Icon(LiquidIcons.Queue, null, Modifier.size(19.dp)); Spacer(Modifier.width(6.dp)); Text("Очередь")
        }
        FilledTonalButton(onLyrics, Modifier.heightIn(min = 48.dp), enabled = hasTrack) {
            Icon(LiquidIcons.Lyrics, null, Modifier.size(19.dp)); Spacer(Modifier.width(6.dp)); Text("Текст")
        }
    }
}
