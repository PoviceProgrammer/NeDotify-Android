package ru.nedotify.app.ui

import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.brandedContourColor
import kotlin.math.abs

internal const val HomeTracksPerPage = 5

@Composable
internal fun HomeTracksCard(
    tracks: List<Track>,
    trackRow: @Composable (Track) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pages = remember(tracks) { tracks.chunked(HomeTracksPerPage) }
    val pager = rememberPagerState(pageCount = { pages.size })
    val palette = MaterialTheme.colorScheme
    val dark = palette.background.luminance() < 0.5f
    val containerColor = palette.surfaceContainerLow.copy(alpha = if (dark) 0.55f else 0.72f)
    val contour = brandedContourColor()
    val reducedMotion = LocalReduceMotion.current
    val shape = RoundedCornerShape(20.dp)
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Треки", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            HomeTrackPageIndicator(pager)
        }
        HorizontalPager(
            state = pager,
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(containerColor)
                .border(1.dp, contour, shape)
                .testTag("home-tracks-pager"),
            userScrollEnabled = pages.size > 1,
            beyondViewportPageCount = if (pages.size > 1) 1 else 0,
            verticalAlignment = Alignment.Top,
            flingBehavior = PagerDefaults.flingBehavior(
                state = pager,
                snapAnimationSpec = if (reducedMotion) snap() else BrandedMotion.runner(),
            ),
        ) { page ->
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                pages[page].forEach { track -> key(track.id) { trackRow(track) } }
            }
        }
    }
}

@Composable
private fun HomeTrackPageIndicator(pager: PagerState) {
    val count = pager.pageCount
    val dot = 6.dp
    val capsule = 18.dp
    val spacing = 7.dp
    val width = capsule + (dot + spacing) * (count - 1).coerceAtLeast(0)
    val ink = MaterialTheme.colorScheme.onBackground
    val muted = ink.copy(alpha = .25f)
    Canvas(
        Modifier.size(width, 24.dp).testTag("home-tracks-page-indicator").semantics {
            stateDescription = "Страница ${(pager.settledPage + 1).coerceAtMost(count)} из $count"
        },
    ) {
        // The signed page offset stays continuous when Compose changes the closest page.
        val position = pager.currentPage + pager.currentPageOffsetFraction
        val diameter = dot.toPx()
        val radius = CornerRadius(diameter / 2)
        val top = center.y - diameter / 2
        var start = 0f
        for (page in 0 until count) {
            val focus = (1f - abs(position - page)).coerceIn(0f, 1f)
            val length = diameter + (capsule.toPx() - diameter) * focus
            val left = if (layoutDirection == LayoutDirection.Rtl) size.width - start - length else start
            drawRoundRect(lerp(muted, ink, focus), Offset(left, top), Size(length, diameter), radius)
            start += length + spacing.toPx()
        }
    }
}
