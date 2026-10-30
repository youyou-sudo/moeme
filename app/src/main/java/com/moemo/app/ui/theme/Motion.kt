package com.moemo.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.MotionDurationScale

// ---------------------------------------------------------------------------------------------
// Motion tokens.
//
// M3 splits motion in two, and the split decides what a caller reaches for:
//
// - **Components** animate on the *physics system*. Those springs are no longer defined here:
//   material3 ships them as `MotionScheme`, and the app installs the expressive scheme at the theme
//   (see `MoemoMaterialTheme` in Theme.kt). Every component therefore reads its spring from
//   `MaterialTheme.motionScheme` — see [spatial] and [effects] below — so changing the app's tempo
//   is one line at the theme and nothing else moves. It also keeps the hand-written components and
//   the Material components on the same tempo: two hand-maintained copies of the same constants
//   drift apart the first time either one is tuned.
// - **Screen transitions** are still on the *easing and duration* system. M3's transitions page
//   notes that "M3 transitions use the legacy easing and duration system" and that they will move
//   to the physics system later. It also warns against "overt style effects like bouncy springs"
//   for common transitions, which is why the easings below — not springs — drive them.
//
// The values in this file are the published `md.sys.motion.*` tokens, not numbers picked here.
// ---------------------------------------------------------------------------------------------

/**
 * The spatial spring for geometry — position, size, rotation, corner radius.
 *
 * Spatial springs overshoot slightly and bounce into place, which is what makes a move feel
 * physical. Read from the theme rather than hard-coded, so a retargeted animation keeps the
 * scheme's velocity and a change of tempo reaches every component at once.
 */
@Composable
fun <T> spatial(speed: MotionSpeed = MotionSpeed.Default): FiniteAnimationSpec<T> =
    MaterialTheme.motionScheme.specFor<T>(spatial = true, speed = speed).whenMotionEnabled()

/**
 * The effects spring for colour and opacity.
 *
 * Damped at 1.0 in every scheme, so a tone change or a fade can never bounce: an overshooting
 * fade reads as a glitch rather than as expression.
 */
@Composable
fun <T> effects(speed: MotionSpeed = MotionSpeed.Default): FiniteAnimationSpec<T> =
    MaterialTheme.motionScheme.specFor<T>(spatial = false, speed = speed).whenMotionEnabled()

/** Which of the scheme's three speeds a component animates at, chosen by the size of what moves. */
enum class MotionSpeed {
    /** Small components: a switch's handle, a tile under the finger. */
    Fast,

    /** The app's default: things that cover part of the screen. */
    Default,

    /** Full-screen content. */
    Slow,
}

/**
 * The scheme's spring for one axis of motion. `MotionScheme` is the six-slot interface material3
 * exposes, so this is a lookup rather than a second copy of the numbers.
 */
@Suppress("UNCHECKED_CAST")
private fun <T> MotionScheme.specFor(
    spatial: Boolean,
    speed: MotionSpeed,
): FiniteAnimationSpec<T> {
    val spec: FiniteAnimationSpec<Any?> = when ((spatial to speed)) {
        true to MotionSpeed.Fast -> fastSpatialSpec<Any?>()
        true to MotionSpeed.Default -> defaultSpatialSpec<Any?>()
        true to MotionSpeed.Slow -> slowSpatialSpec<Any?>()
        false to MotionSpeed.Fast -> fastEffectsSpec<Any?>()
        false to MotionSpeed.Default -> defaultEffectsSpec<Any?>()
        false to MotionSpeed.Slow -> slowEffectsSpec<Any?>()
        // Unreachable: `spatial to speed` is a Pair<Boolean, MotionSpeed> and the six cases above
        // cover it. Listed so the compiler treats the expression as exhaustive.
        else -> error("unreachable motion spec: spatial=$spatial speed=$speed")
    }
    return spec as FiniteAnimationSpec<T>
}

/**
 * `md.sys.motion.spring.default.spatial`, for the overlay surfaces that animate one value and are
 * system windows rather than composables sitting under a `MaterialTheme`.
 *
 * A system window cannot inherit the app's scheme, so this one place reads the token values
 * directly. They are the same springs `MotionScheme` carries — the overlay is deliberately kept on
 * the scheme's default tempo rather than inventing a third one.
 */
internal fun <T> expressiveSpatialSpring(): FiniteAnimationSpec<T> =
    androidx.compose.animation.core.spring(dampingRatio = 0.8f, stiffness = 380f)

/** `md.sys.motion.spring.default.effects`, for the same windows. */
internal fun <T> expressiveEffectsSpring(): FiniteAnimationSpec<T> =
    androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 1600f)

// ---------------------------------------------------------------------------------------------
// Reduced motion.
//
// M3's accessibility rule is that the platform's "remove animations" setting wins over every motion
// decision below it: transitions become subtle fades and decorative movement is dropped. Android
// exposes that setting as the global animator scale, so this composition local carries it and the
// helpers below consult it, instead of every call site remembering to.
// ---------------------------------------------------------------------------------------------

/**
 * True when the platform is running with animations disabled — the accessibility setting for users
 * with motion sensitivity. `snap` is the whole answer for a spring or a tween: the value still
 * arrives, it just arrives instantly.
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

/**
 * The platform's own "remove animations" setting, read live.
 *
 * Compose installs a [MotionDurationScale] in the recomposer's context and keeps its scale in step
 * with the system setting. That scale is snapshot state, so reading it here re-runs this composable
 * when the user flips the setting — which a one-off `remember`ed sample cannot do. The previous
 * implementation sampled [android.animation.ValueAnimator.areAnimatorsEnabled] once per composition
 * root and therefore ignored every change until the app was recreated.
 */
@Composable
internal fun rememberPlatformReduceMotion(): Boolean {
    val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor
        ?: if (
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            !android.animation.ValueAnimator.areAnimatorsEnabled()
        ) {
            0f
        } else {
            1f
        }
    return scale == 0f
}

/**
 * The same spec, collapsed to an instant jump when the platform has animations turned off.
 *
 * Used by every custom component that animates, so honouring the setting is one call at the point of
 * use rather than a check at each call site.
 */
@Composable
fun <T> FiniteAnimationSpec<T>.whenMotionEnabled(): FiniteAnimationSpec<T> =
    if (LocalReduceMotion.current) snap() else this

// ---------------------------------------------------------------------------------------------
// Screen-transition motion — M3 easings and durations.
// ---------------------------------------------------------------------------------------------

/**
 * `md.sys.motion.easing.emphasized.decelerate` — for content *entering* the screen: it starts at
 * peak velocity and comes to a gentle rest, which is what "the new screen settles into place" is.
 */
val EmphasizedDecelerateEasing: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

/**
 * `md.sys.motion.easing.emphasized.accelerate` — for content *exiting* the screen for good: it ends
 * at peak velocity, which reads as "this screen is gone and cannot be pulled back".
 */
val EmphasizedAccelerateEasing: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

/** `md.sys.motion.duration.short4` — the app's default exit: 200ms. */
const val DURATION_SHORT4_MS = 200

/**
 * `md.sys.motion.duration.medium2` — a transition traversing a medium area of the screen: 300ms.
 *
 * M3's duration rule scales with the size of the area a transition covers and gives an entering
 * screen longer than an exiting one, because the thing arriving is where the eye should go.
 */
const val DURATION_MEDIUM2_MS = 300

/**
 * M3's **top level** pattern, in numbers: the leaving shape clears in [TOP_LEVEL_EXIT_MS] and the
 * arriving one waits exactly that long before it starts, so the two are never on screen together.
 *
 * M3 publishes the pattern, not its timings — these are the ones the Android implementation uses,
 * and they are shared here because the pattern is used twice: once between bottom-bar destinations,
 * and once inside a screen that swaps its skeleton, empty and content shapes.
 */
const val TOP_LEVEL_EXIT_MS = 90
const val TOP_LEVEL_ENTER_MS = 210
const val TOP_LEVEL_ENTER_DELAY_MS = TOP_LEVEL_EXIT_MS

/**
 * A `tween` that collapses to an instant jump under reduced motion — for the content animations that
 * are on the easing system rather than the physics one.
 */
@Composable
fun <T> motionTween(
    durationMillis: Int,
    delayMillis: Int = 0,
    easing: Easing = EmphasizedDecelerateEasing,
): TweenSpec<T> = if (LocalReduceMotion.current) {
    // A hard cut is not what "reduced motion" asks for: M3's rule is that transitions become a
    // short, subtle fade. 100ms reads as a crossfade and moves nothing across the screen.
    tween(durationMillis = REDUCED_MOTION_FADE_MS)
} else {
    tween(durationMillis = durationMillis, delayMillis = delayMillis, easing = easing)
}

/** The length of the crossfade that replaces a movement when animation is switched off. */
private const val REDUCED_MOTION_FADE_MS = 100
