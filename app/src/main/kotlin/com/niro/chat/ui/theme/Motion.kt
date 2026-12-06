package com.niro.chat.ui.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * Motion tokens and physics presets calibrated for 120Hz flagship Android displays.
 *
 * [reduceMotion] mirrors `AppSettings.reduceMotion`; `NiroTheme` writes it before content composes.
 * It is snapshot state so turning the preference on immediately snaps every spring and stops loops
 * without requiring an app restart.
 */
object NiroMotion {
    var reduceMotion by mutableStateOf(false)

    const val instantMs = 80
    const val quickMs = 160
    const val standardMs = 240
    const val emphasisMs = 400
    const val navDurationMs = 260
    const val shimmerPeriodMs = 1350
    const val copyFeedbackMs = 1500L

    val standard = FastOutSlowInEasing
    val decelerate = LinearOutSlowInEasing
    val accelerate = FastOutLinearInEasing
    val linear = LinearEasing

    const val streamPulseMs = 1100
    const val typingDotPeriodMs = 1200
    const val typingDotPhaseMs = 120

    const val springDampingFast = 0.82f
    const val springStiffnessFast = 700f
    const val springDampingStandard = 0.86f
    const val springStiffnessStandard = 420f
    const val springDampingExpressive = 0.72f
    const val springStiffnessExpressive = 340f

    /**
     * Auto-scroll settle duration. Routed through [duration] so it cannot reintroduce motion when the
     * preference is on.
     */
    val autoScrollSettleMs: Long get() = duration(120).toLong()

    /** Duration to hand to a finite animation, collapsing to 0 ms when reduce-motion is enabled. */
    fun duration(baseMs: Int): Int = if (reduceMotion) 0 else baseMs

    /** Snappy spring for tactile press states, pill sliding indicators, and control morphs. */
    fun <T> spatialFast(): FiniteAnimationSpec<T> = if (reduceMotion) {
        snap()
    } else {
        spring(dampingRatio = springDampingFast, stiffness = springStiffnessFast)
    }

    /** Balanced spring for containers, composer growth, split-pane resizing, and accordions. */
    fun <T> spatialStandard(): FiniteAnimationSpec<T> = if (reduceMotion) {
        snap()
    } else {
        spring(dampingRatio = springDampingStandard, stiffness = springStiffnessStandard)
    }

    /** Subtle expressive spring for starter cards, jump-to-latest pill, and celebratory states. */
    fun <T> spatialExpressive(): FiniteAnimationSpec<T> = if (reduceMotion) {
        snap()
    } else {
        spring(dampingRatio = springDampingExpressive, stiffness = springStiffnessExpressive)
    }

    /** Effects timing (opacity / color crossfade - never bounces). */
    fun <T> effectsStandard(): FiniteAnimationSpec<T> = if (reduceMotion) {
        snap()
    } else {
        tween(durationMillis = 220, easing = FastOutSlowInEasing)
    }

    /** Quick effects timing for subtle inline state transitions. */
    fun <T> effectsQuick(): FiniteAnimationSpec<T> = if (reduceMotion) {
        snap()
    } else {
        tween(durationMillis = quickMs, easing = FastOutSlowInEasing)
    }

    /** Spring spec for layout size animations. */
    fun sizeSpring(): FiniteAnimationSpec<IntSize> = if (reduceMotion) {
        snap()
    } else {
        spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        )
    }

    /** Offset spring for shared-axis route slides. */
    fun offsetSpring(): FiniteAnimationSpec<IntOffset> = if (reduceMotion) {
        snap()
    } else {
        spring(dampingRatio = springDampingStandard, stiffness = springStiffnessStandard)
    }
}

/** Hierarchical & top-level navigation transitions honoring [NiroMotion.reduceMotion]. */
object NiroNavTransitions {
    private val pillarRoutes = setOf("chat", "projects", "files", "tasks", "agent-brain")

    fun isPillarRoute(route: String?): Boolean = route in pillarRoutes

    fun pillarEnter(): EnterTransition = if (NiroMotion.reduceMotion) {
        EnterTransition.None
    } else {
        fadeIn(tween(NiroMotion.quickMs, easing = NiroMotion.decelerate)) +
            scaleIn(
                initialScale = FlagshipAlpha.navScalePop,
                animationSpec = NiroMotion.spatialFast(),
            )
    }

    fun pillarExit(): ExitTransition = if (NiroMotion.reduceMotion) {
        ExitTransition.None
    } else {
        fadeOut(tween(NiroMotion.instantMs, easing = NiroMotion.accelerate))
    }

    fun pushEnter(): EnterTransition = if (NiroMotion.reduceMotion) {
        EnterTransition.None
    } else {
        slideInHorizontally(animationSpec = NiroMotion.offsetSpring()) { fullWidth -> fullWidth / 4 } +
            fadeIn(tween(NiroMotion.navDurationMs, easing = NiroMotion.decelerate))
    }

    fun pushExit(): ExitTransition = if (NiroMotion.reduceMotion) {
        ExitTransition.None
    } else {
        slideOutHorizontally(animationSpec = NiroMotion.offsetSpring()) { fullWidth -> -fullWidth / 8 } +
            fadeOut(tween(NiroMotion.quickMs, easing = NiroMotion.accelerate))
    }

    fun popEnter(): EnterTransition = if (NiroMotion.reduceMotion) {
        EnterTransition.None
    } else {
        slideInHorizontally(animationSpec = NiroMotion.offsetSpring()) { fullWidth -> -fullWidth / 8 } +
            fadeIn(tween(NiroMotion.navDurationMs, easing = NiroMotion.decelerate))
    }

    fun popExit(): ExitTransition = if (NiroMotion.reduceMotion) {
        ExitTransition.None
    } else {
        slideOutHorizontally(animationSpec = NiroMotion.offsetSpring()) { fullWidth -> fullWidth / 4 } +
            fadeOut(tween(NiroMotion.quickMs, easing = NiroMotion.accelerate))
    }
}

/** Pulsing value used by live indicators; static when motion is reduced. */
@Composable
fun rememberStreamPulse(): Float {
    if (NiroMotion.reduceMotion) return 1f
    val transition = rememberInfiniteTransition(label = "streamPulse")
    val value by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(NiroMotion.streamPulseMs, easing = NiroMotion.linear),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "streamPulseAlpha",
    )
    return value
}

/** Normalized 0f..1f horizontal sweep phase for active tonal shimmer; static -1f when disabled. */
@Composable
fun rememberNiroShimmerPhase(active: Boolean): Float {
    if (!active || NiroMotion.reduceMotion) return -1f
    val transition = rememberInfiniteTransition(label = "niroShimmer")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = NiroMotion.shimmerPeriodMs, easing = NiroMotion.linear),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerPhase",
    )
    return phase
}

/** Loop with a per-dot phase offset for the three-dot indicator. */
@Composable
fun rememberTypingDotPhase(index: Int): Float {
    if (NiroMotion.reduceMotion) return 1f
    val transition = rememberInfiniteTransition(label = "typingDot$index")
    val value by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = NiroMotion.typingDotPeriodMs,
                delayMillis = index * NiroMotion.typingDotPhaseMs,
                easing = NiroMotion.linear,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "typingDotAlpha$index",
    )
    return value
}
