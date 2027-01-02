package ru.nedotify.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import ru.nedotify.app.R
import ru.nedotify.app.ui.style.brandedShimmer
import ru.nedotify.app.ui.tokens.DesignTokens

internal enum class StartupRevealPhase {
    SPLASH,
    SPLASH_EXIT,
    SKELETON,
    REVEALING,
    CONTENT,
}

internal val LocalStartupRevealPhase = staticCompositionLocalOf { StartupRevealPhase.CONTENT }
internal val LocalStartupContentAlpha = staticCompositionLocalOf<State<Float>?> { null }
internal val LocalStartupShowSkeleton = staticCompositionLocalOf { false }

internal val SplashEaseOut = CubicBezierEasing(0.0f, 0.0f, 0.2f, 1.0f)
internal val SplashExitEase = CubicBezierEasing(0.42f, 0.0f, 0.58f, 1.0f)

internal const val SPLASH_LETTER_WIDTH_FRACTION = 0.22f
internal const val SPLASH_LETTER_ASPECT_HEIGHT_OVER_WIDTH = 386f / 306f
internal const val SPLASH_SLIDE_FRACTION_OF_LETTER = 0.13f
internal const val SPLASH_PART_DURATION_MS = 260
internal const val SPLASH_DELAY_TOP_MS = 0L
internal const val SPLASH_DELAY_MIDDLE_MS = 80L
internal const val SPLASH_DELAY_BOTTOM_MS = 160L
internal const val SPLASH_HOLD_MS = 600L
internal const val SPLASH_LOGO_EXIT_MS = 200
internal const val SPLASH_EXIT_FADE_MS = 460
internal const val SPLASH_CONTENT_REVEAL_MS = 200

/**
 * Cold-start splash screen: pure black background, centered white 3-part S ribbon (~22% screen width).
 * Top, middle, and bottom parts stagger in at 0 / 80 / 160 ms with alpha 0->1 and left slide 13% of letter width
 * over 260 ms ease-out, then hold for 600 ms while app data loads in parallel.
 */
@Composable
internal fun StartupSplashOverlay(
    dataReady: Boolean,
    logoExitAlpha: State<Float>,
    backdropExitAlpha: State<Float>,
    onAnimationSettled: () -> Unit = {},
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val topProgress = remember { Animatable(0f) }
    val middleProgress = remember { Animatable(0f) }
    val bottomProgress = remember { Animatable(0f) }
    var animationCompleted by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val spec = tween<Float>(durationMillis = SPLASH_PART_DURATION_MS, easing = SplashEaseOut)
        val topJob = async {
            if (SPLASH_DELAY_TOP_MS > 0L) delay(SPLASH_DELAY_TOP_MS)
            topProgress.animateTo(1f, spec)
        }
        val middleJob = async {
            delay(SPLASH_DELAY_MIDDLE_MS)
            middleProgress.animateTo(1f, spec)
        }
        val bottomJob = async {
            delay(SPLASH_DELAY_BOTTOM_MS)
            bottomProgress.animateTo(1f, spec)
        }
        awaitAll(topJob, middleJob, bottomJob)
        onAnimationSettled()
        delay(SPLASH_HOLD_MS)
        animationCompleted = true
    }

    LaunchedEffect(animationCompleted, dataReady) {
        if (animationCompleted && dataReady) {
            onFinished()
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val a = backdropExitAlpha.value.coerceIn(0f, 1f)
                if (a > 0f) drawRect(Color.Black.copy(alpha = a))
            }
            .pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent() }
            }
            .testTag("cold-start-splash"),
        contentAlignment = Alignment.Center,
    ) {
        val letterWidth = maxWidth * SPLASH_LETTER_WIDTH_FRACTION
        val letterHeight = letterWidth * SPLASH_LETTER_ASPECT_HEIGHT_OVER_WIDTH
        val slidePx = with(LocalDensity.current) { (letterWidth * SPLASH_SLIDE_FRACTION_OF_LETTER).toPx() }

        Box(
            modifier = Modifier
                .size(letterWidth, letterHeight)
                .graphicsLayer {
                    val logoAlpha = logoExitAlpha.value.coerceIn(0f, 1f)
                    alpha = logoAlpha
                    val s = 1f + 0.06f * (1f - logoAlpha)
                    scaleX = s
                    scaleY = s
                }
                .testTag("cold-start-splash-logo"),
        ) {
            SplashLogoPart(
                resId = R.drawable.ic_splash_logo_top,
                progress = topProgress.asState(),
                slidePx = slidePx,
                tag = "splash-part-top",
            )
            SplashLogoPart(
                resId = R.drawable.ic_splash_logo_middle,
                progress = middleProgress.asState(),
                slidePx = slidePx,
                tag = "splash-part-middle",
            )
            SplashLogoPart(
                resId = R.drawable.ic_splash_logo_bottom,
                progress = bottomProgress.asState(),
                slidePx = slidePx,
                tag = "splash-part-bottom",
            )
        }
    }
}

@Composable
private fun SplashLogoPart(
    resId: Int,
    progress: State<Float>,
    slidePx: Float,
    tag: String,
) {
    Image(
        painter = painterResource(resId),
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val p = progress.value.coerceIn(0f, 1f)
                alpha = p
                translationX = -slidePx * (1f - p)
            }
            .testTag(tag),
    )
}

/**
 * Full-screen skeleton placeholder overlay shown on the Home screen immediately after the cold splash
 * while real content fades in over 200 ms. Matches BrandedHomeContent geometry to avoid layout shift.
 */
@Composable
internal fun HomeStartupSkeletonOverlay(
    gutter: Dp,
    columns: Int,
    topPadding: Dp,
    bottomPadding: Dp,
    alpha: () -> Float,
    modifier: Modifier = Modifier,
) {
    val palette = MaterialTheme.colorScheme
    val cardColor = palette.surfaceContainerHigh.copy(alpha = 0.72f)
    val subtleColor = palette.surfaceContainerHighest.copy(alpha = 0.48f)
    val cardShape = RoundedCornerShape(14.dp)
    val mixShape = RoundedCornerShape(DesignTokens.Radius.medium.dp)
    val shimmer = Modifier.brandedShimmer()

    Column(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha().coerceIn(0f, 1f) }
            .background(palette.background)
            .padding(top = topPadding, bottom = bottomPadding)
            .testTag("home-startup-skeleton"),
    ) {
        // My Wave centerpiece placeholder matching exact MyWaveHero dp geometry
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(126.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(114.dp)
                        .clip(CircleShape)
                        .background(cardColor)
                        .then(shimmer),
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = gutter),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .width(156.dp)
                            .height(24.dp)
                            .clip(CircleShape)
                            .background(cardColor)
                            .then(shimmer),
                    )
                    Box(
                        Modifier
                            .fillMaxWidth(0.92f)
                            .height(14.dp)
                            .clip(CircleShape)
                            .background(subtleColor)
                            .then(shimmer),
                    )
                }
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(cardColor)
                        .then(shimmer),
                )
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(cardColor)
                        .then(shimmer),
                )
            }
        }

        // Quick Access section matching exact HomeQuickAccessGrid dp geometry
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = gutter, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 2.dp)
                    .height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .width(188.dp)
                        .height(22.dp)
                        .clip(CircleShape)
                        .background(cardColor)
                        .then(shimmer),
                )
            }
            val rows = if (columns == 1) 4 else 2
            repeat(rows) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    repeat(columns) {
                        Box(
                            Modifier
                                .weight(1f)
                                .height(64.dp)
                                .clip(cardShape)
                                .background(cardColor)
                                .then(shimmer),
                        )
                    }
                }
            }
        }

        // "Для тебя" header + row matching exact HomeForYouHeader dp geometry
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = gutter, end = gutter, top = 14.dp, bottom = 2.dp)
                .height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                Modifier
                    .width(116.dp)
                    .height(22.dp)
                    .clip(CircleShape)
                    .background(cardColor)
                    .then(shimmer),
            )
            Box(
                Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(subtleColor)
                    .then(shimmer),
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = gutter),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            repeat(2) {
                Box(
                    Modifier
                        .weight(1f)
                        .height(164.dp)
                        .clip(mixShape)
                        .background(cardColor)
                        .then(shimmer),
                )
            }
        }
    }
}
