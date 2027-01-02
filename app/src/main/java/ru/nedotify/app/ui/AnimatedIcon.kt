package ru.nedotify.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.LayoutDirection
import ru.nedotify.app.ui.tokens.DesignTokens
import kotlin.math.hypot
import kotlin.math.sin

@Composable
internal fun AnimatedIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    selected: Boolean? = null,
    stateKey: Any? = null,
    enabled: Boolean = true,
    animateOnTap: Boolean = false,
) {
    val name = imageVector.name.substringAfterLast('.').removePrefix("App").removePrefix("Liquid")
    AnimatedIcon(
        rememberVectorPainter(imageVector), contentDescription, modifier, tint, name,
        selected = selected, stateKey = stateKey, enabled = enabled,
        mirror = imageVector.autoMirror, animateOnTap = animateOnTap,
    )
}

@Composable
internal fun AnimatedIcon(
    painter: Painter,
    contentDescription: String?,
    modifier: Modifier,
    tint: Color,
    motion: String,
    selected: Boolean? = null,
    stateKey: Any? = null,
    enabled: Boolean = true,
    mirror: Boolean = false,
    animateOnTap: Boolean = false,
) {
    if (LocalReduceMotion.current || !enabled || (selected == null && stateKey == null && !animateOnTap)) {
        Icon(painter, contentDescription, modifier, tint)
        return
    }
    // Start settled unless explicitly transitioning into selected = true so list scrolling never replays icon entrances.
    val progress = remember(motion) { Animatable(1f) }
    val maskPath = remember { Path() }
    val sweepPath = remember { Path() }
    var press by remember { mutableIntStateOf(0) }
    var previousPress by remember { mutableIntStateOf(0) }
    var previousSelected by remember { mutableStateOf(selected) }
    var previousStateKey by remember { mutableStateOf(stateKey) }
    LaunchedEffect(motion, selected, stateKey, press) {
        val requested = animateOnTap && press != previousPress
        val becameSelected = selected == true && previousSelected != true
        val stateChanged = stateKey != null && previousStateKey != stateKey
        previousPress = press
        previousSelected = selected
        previousStateKey = stateKey
        if (requested || becameSelected || stateChanged) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(DesignTokens.MotionBranded.state, easing = LiquidEase))
        } else {
            progress.snapTo(1f)
        }
    }
    val tapBehavior = if (animateOnTap) {
        Modifier.pointerInput(Unit) {
            val touchSlop = viewConfiguration.touchSlop
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var exceededSlop = false
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    val dist = hypot(change.position.x - down.position.x, change.position.y - down.position.y)
                    if (dist > touchSlop) exceededSlop = true
                    if (!change.pressed) {
                        if (!exceededSlop) press++
                        break
                    }
                }
            }
        }
    } else {
        Modifier
    }
    val behavior = tapBehavior.drawWithContent {
        val content = this
        val phase = progress.value
        if (phase >= 1f) drawContent()
        else clipRect {
            content.drawIconMotion(motion, phase, mirror && layoutDirection == LayoutDirection.Rtl, maskPath, sweepPath)
        }
    }
    Icon(painter, contentDescription, modifier.then(behavior), tint)
}

private fun ContentDrawScope.drawIconMotion(
    name: String,
    phase: Float,
    mirrored: Boolean,
    maskPath: Path,
    sweepPath: Path,
) {
    val content = this
    val w = size.width
    val h = size.height
    val rest = 1f - phase
    val swing = sin(phase * Math.PI.toFloat())
    val direction = if (mirrored) -1f else 1f

    fun stage(delay: Float) = ((phase - delay) / (1f - delay)).coerceIn(0f, 1f)
    fun part(
        left: Float = 0f, top: Float = 0f, right: Float = 1f, bottom: Float = 1f,
        dx: Float = 0f, dy: Float = 0f, angle: Float = 0f,
        sx: Float = 1f, sy: Float = 1f,
    ) {
        if (left >= right || top >= bottom) return
        val pivot = Offset((left + right) * w / 2, (top + bottom) * h / 2)
        translate(dx * w, dy * h) {
            rotate(angle, pivot) {
                scale(sx, sy, pivot) { clipRect(left * w, top * h, right * w, bottom * h) { content.drawContent() } }
            }
        }
    }
    fun reveal(from: Offset = center, progress: Float = phase) {
        val radius = (w + h) * progress * .56f
        maskPath.rewind()
        maskPath.addOval(Rect(center = from, radius = radius))
        clipPath(maskPath) { content.drawContent() }
    }
    fun sweep(origin: Offset, fraction: Float) {
        val radius = w + h
        sweepPath.rewind()
        sweepPath.moveTo(origin.x, origin.y)
        sweepPath.arcTo(Rect(center = origin, radius = radius), -90f, 360f * fraction, false)
        sweepPath.close()
        clipPath(sweepPath) { content.drawContent() }
    }
    fun bands(count: Int, horizontal: Boolean, drift: Float) {
        repeat(count) { i ->
            val start = i.toFloat() / count
            val end = (i + 1f) / count
            val t = stage(i * .11f)
            if (horizontal) part(top = start, bottom = end, dx = (t - 1f) * drift * direction)
            else part(left = start, right = end, dy = sin(t * Math.PI.toFloat()) * drift)
        }
    }

    when (name) {
        "Home" -> {
            part(top = 0f, bottom = .48f, sx = .22f + .78f * phase)
            part(top = .48f, bottom = .48f + .52f * stage(.23f))
        }
        "Search" -> {
            clipRect(right = .74f * w, bottom = .74f * h) { sweep(Offset(w * .45f, h * .45f), stage(0f)) }
            part(left = .74f, dx = .18f * (stage(.24f) - 1))
            part(right = .74f, top = .74f, dy = .16f * (stage(.24f) - 1))
        }
        "Library" -> {
            part(right = .34f, dy = -.15f * swing)
            part(left = .34f, right = .53f, dy = -.12f * sin(stage(.1f) * Math.PI.toFloat()))
            part(left = .53f, angle = 17f * sin(stage(.22f) * Math.PI.toFloat()))
        }
        "Settings" -> {
            maskPath.rewind()
            maskPath.addOval(Rect(center = center, radius = w * .17f))
            clipPath(maskPath, clipOp = ClipOp.Difference) { rotate(-45f * rest) { content.drawContent() } }
            clipPath(maskPath) { rotate(92f * (1f - stage(.25f))) { content.drawContent() } }
        }
        "Wave" -> bands(4, horizontal = false, drift = -.19f)
        "Play" -> part(right = phase)
        "Pause" -> {
            part(right = .5f, dx = .20f * rest)
            part(left = .5f, dx = -.20f * rest)
        }
        "Next", "FastForward" -> {
            part(right = .5f, dx = -.24f * rest)
            part(left = .5f, dx = -.24f * (1f - stage(.19f)))
        }
        "Previous", "FastRewind" -> {
            part(right = .5f, dx = .24f * (1f - stage(.19f)))
            part(left = .5f, dx = .24f * rest)
        }
        "Shuffle" -> {
            part(bottom = .5f, dy = .22f * rest, angle = 18f * rest)
            part(top = .5f, dy = -.22f * rest, angle = -18f * rest)
        }
        "Repeat" -> part(angle = -165f * rest)
        "RepeatOne" -> {
            part(top = 0f, bottom = .39f, dx = -.16f * rest)
            part(top = .62f, dx = .16f * rest)
            part(top = .39f, bottom = .62f, sx = stage(.43f), sy = stage(.43f))
        }
        "VolumeUp", "VolumeOff" -> {
            val boundary = if (mirrored) .42f else .58f
            val waves = if (name == "VolumeUp") .22f * (1f - stage(.16f)) else -.22f * rest
            if (mirrored) {
                part(left = boundary)
                part(right = boundary, dx = waves, sx = .25f + .75f * phase)
            } else {
                part(right = boundary)
                part(left = boundary, dx = -waves, sx = .25f + .75f * phase)
            }
        }
        "FavoriteFilled", "Favorite" -> reveal(if (name == "FavoriteFilled") center else Offset(w / 2, h * .85f))
        "Queue", "QueueMusic" -> bands(3, horizontal = true, drift = .28f)
        "AddToQueue" -> {
            part(bottom = .61f, dx = -.16f * rest * direction)
            part(top = .61f, dy = -.18f * (1f - stage(.22f)))
        }
        "PlaylistPlay" -> {
            part(top = .38f, dx = -.18f * rest * direction)
            part(bottom = .38f, sy = stage(.27f))
        }
        "PlayCircle" -> {
            part(left = 0f, right = phase)
            if (phase < .6f) part(left = .75f, sx = .7f + .3f * phase)
        }
        "Lyrics" -> bands(4, horizontal = true, drift = .40f)
        "Mic" -> {
            part(bottom = .66f, sx = .42f + .58f * phase)
            part(top = .66f, bottom = .66f + .34f * stage(.32f))
        }
        "Music" -> {
            part(top = .62f, sy = phase)
            part(bottom = .62f, top = .62f * (1f - stage(.2f)))
        }
        "MusicLibrary" -> {
            part(right = .33f, dx = -.15f * rest)
            part(left = .33f, dx = .19f * (1f - stage(.26f)))
        }
        "Back" -> part(dx = .25f * rest * direction, sx = .7f + .3f * phase)
        "ArrowForward" -> part(dx = -.20f * rest * direction, sx = .7f + .3f * phase)
        "Chevron" -> part(dx = -.20f * rest * direction, sy = .38f + .62f * phase)
        "Expand" -> part(angle = 110f * rest)
        "KeyboardArrowDown" -> part(dy = -.16f * rest, sy = .28f + .72f * phase)
        "ArrowUp" -> part(bottom = phase, dy = .14f * rest)
        "ArrowDown" -> part(top = rest, dy = -.14f * rest)
        "More" -> {
            part(right = .39f, dx = .16f * rest)
            part(left = .39f, right = .61f)
            part(left = .61f, dx = -.16f * rest)
        }
        "MoreVertical" -> repeat(3) { i ->
            val dot = stage(i * .18f)
            part(top = i / 3f, bottom = (i + 1) / 3f, sx = dot, sy = dot)
        }
        "Close" -> part(angle = 68f * rest, sx = .25f + .75f * phase, sy = .25f + .75f * phase)
        "ExternalLink" -> part(right = if (mirrored) 1f else phase, left = if (mirrored) rest else 0f,
            dx = -.15f * rest * direction, dy = .15f * rest)
        "Plus" -> {
            part(bottom = .40f, sy = phase)
            part(top = .40f, bottom = .60f)
            part(top = .60f, sy = phase)
        }
        "FolderOpen" -> {
            part(bottom = .45f, sy = .45f + .55f * phase, dy = .13f * rest)
            part(top = .45f)
        }
        "Download" -> {
            part(bottom = .71f, dy = -.32f * rest)
            part(top = .71f, sx = .57f + .43f * phase)
        }
        "Export" -> {
            part(bottom = .77f, dy = -.24f * rest)
            part(top = .77f, right = stage(.28f))
        }
        "Delete" -> {
            part(bottom = .34f, dy = -.17f * swing, angle = -19f * swing)
            part(top = .34f)
        }
        "Remove" -> {
            part(bottom = .39f)
            part(top = .61f)
            part(top = .39f, bottom = .61f, sx = .3f + .7f * phase)
        }
        "Grid" -> repeat(4) { i ->
            val x = (i % 2) * .5f
            val y = (i / 2) * .5f
            val t = stage(i * .12f)
            part(x, y, x + .5f, y + .5f, dx = (x * 2 - .5f) * .26f * (1 - t),
                dy = (y * 2 - .5f) * .26f * (1 - t), sx = t, sy = t)
        }
        "Sort" -> {
            part(right = .5f, dy = .24f * rest)
            part(left = .5f, dy = -.24f * rest)
        }
        "Person" -> {
            part(bottom = .55f, sx = phase)
            part(top = .55f, bottom = .55f + .45f * stage(.24f))
        }
        "Camera" -> {
            part(bottom = .34f)
            part(top = .66f)
            part(top = .34f, bottom = .66f, sx = 1f - .66f * swing)
        }
        "Edit" -> part(dx = -.24f * rest, dy = .17f * rest, right = .38f + .62f * phase)
        "Clock" -> {
            part(left = .26f, right = .74f, top = .26f, bottom = .74f, angle = 75f * rest)
            part(bottom = .26f)
            part(top = .74f)
            part(right = .26f, top = .26f, bottom = .74f)
            part(left = .74f, top = .26f, bottom = .74f)
        }
        "Restore" -> part(angle = 225f * rest)
        "Show" -> part(sy = .15f + .85f * phase)
        "Hide" -> part(sy = 1f - .43f * swing, right = .48f + .52f * phase)
        "Headphones" -> {
            part(bottom = .5f)
            part(top = .5f, right = .5f, angle = -31f * swing)
            part(top = .5f, left = .5f, angle = 31f * swing)
        }
        "Equalizer" -> repeat(5) { i ->
            val response = sin(stage(i * .08f) * Math.PI.toFloat())
            part(left = i / 5f, right = (i + 1) / 5f, sy = 1f - response * (if (i % 2 == 0) .48f else -.24f))
        }
        "Check" -> part(right = phase, bottom = .69f + .31f * phase)
        "CheckCircle" -> {
            maskPath.rewind()
            maskPath.addOval(Rect(center = center, radius = w * .24f))
            clipPath(maskPath, clipOp = ClipOp.Difference) { sweep(center, phase) }
            clipPath(maskPath) { part(right = stage(.34f)) }
        }
        "Circle" -> reveal()
        "Refresh" -> part(angle = -360f * rest)
        "Sparkles" -> {
            part(right = .62f, sx = phase, sy = phase)
            part(left = .62f, sx = stage(.18f), sy = stage(.18f))
        }
        "VK" -> part(right = phase, sx = .77f + .23f * phase)
        "SPOTIFY" -> bands(3, horizontal = true, drift = .24f)
        "YOUTUBE" -> reveal(Offset(w * .4f, h * .5f))
        "YANDEX" -> part(angle = -65f * rest, sx = .4f + .6f * phase, sy = .4f + .6f * phase)
        "SOUNDCLOUD" -> bands(5, horizontal = false, drift = .20f)
        else -> reveal()
    }
}
