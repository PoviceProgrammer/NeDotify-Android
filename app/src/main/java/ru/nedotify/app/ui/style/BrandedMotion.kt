package ru.nedotify.app.ui.style

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import ru.nedotify.app.ui.LiquidEase
import ru.nedotify.app.ui.tokens.DesignTokens

/**
 * Single source of durations for the Branded kit (§7): press reacts fast, state changes stay
 * calm. Components never hardcode milliseconds - they pull a spec from here, so a token edit
 * retunes the whole kit. Reduced-motion callers receive snap() so values land instantly and
 * nothing re-plays; springs carry no ms, so call sites gate them with snap() themselves.
 */
internal object BrandedMotion {
    // FiniteAnimationSpec so the specs also feed enter/exit transitions, not just animate*AsState.
    private fun <T> spec(duration: Int, reduced: Boolean, easing: Easing = LiquidEase): FiniteAnimationSpec<T> =
        if (reduced) snap() else tween(duration, easing = easing)

    fun <T> press(reduced: Boolean): FiniteAnimationSpec<T> = spec(DesignTokens.MotionBranded.press, reduced)
    fun <T> switch(reduced: Boolean): FiniteAnimationSpec<T> = spec(DesignTokens.MotionBranded.switch, reduced)
    fun <T> menu(reduced: Boolean): FiniteAnimationSpec<T> = spec(DesignTokens.MotionBranded.menu, reduced)
    fun <T> dialog(reduced: Boolean): FiniteAnimationSpec<T> = spec(DesignTokens.MotionBranded.dialog, reduced)
    fun <T> state(reduced: Boolean): FiniteAnimationSpec<T> = spec(DesignTokens.MotionBranded.state, reduced)
    fun <T> screen(reduced: Boolean): FiniteAnimationSpec<T> = spec(DesignTokens.MotionBranded.screen, reduced)
    fun <T> palette(reduced: Boolean): FiniteAnimationSpec<T> = spec(DesignTokens.MotionBranded.palette, reduced)

    /** Runner/thumb physics: damped, no overshoot - the kit never bounces. */
    fun <T> runner(): SpringSpec<T> = spring(dampingRatio = .9f, stiffness = 400f)
    fun <T> select(): SpringSpec<T> = spring(dampingRatio = .9f, stiffness = 500f)
    fun <T> damped(): SpringSpec<T> = spring(dampingRatio = .88f, stiffness = 420f)
    /** Slight expressive overshoot reserved for celebratory micro-interactions such as FavoriteButton. */
    fun <T> expressive(): SpringSpec<T> = spring(dampingRatio = .52f, stiffness = 440f)

    /** Press feedback magnitudes from the Interaction token group. */
    val PressScale = DesignTokens.Interaction.pressedScale / 100f
    val PressTintAlpha = DesignTokens.Interaction.pressedTint / 100f

    const val CoverCrossfade = DesignTokens.MotionBranded.state
    const val PlayerOpen = 380
    const val PlayerClose = 300
    const val PlayerEnterFade = 280
    const val PlayerExitFade = 200
    /** Deliberately slow atmospheric transitions for full-screen player backdrops. */
    const val Atmospheric = 650
    const val MeshEnergy = 750

    // Indeterminate loops are derived from tokens rather than raw milliseconds.
    val IndeterminateLoop = DesignTokens.MotionBranded.palette * 4
    val SpinnerLoop = DesignTokens.MotionBranded.palette * 3
}
