package com.moemo.app.ui.components

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import com.moemo.app.ui.theme.DURATION_MEDIUM2_MS
import com.moemo.app.ui.theme.DURATION_SHORT4_MS
import com.moemo.app.ui.theme.EmphasizedAccelerateEasing
import com.moemo.app.ui.theme.EmphasizedDecelerateEasing
import com.moemo.app.ui.theme.LocalReduceMotion
import com.moemo.app.ui.theme.MotionSpeed
import com.moemo.app.ui.theme.TOP_LEVEL_ENTER_DELAY_MS
import com.moemo.app.ui.theme.TOP_LEVEL_ENTER_MS
import com.moemo.app.ui.theme.TOP_LEVEL_EXIT_MS
import com.moemo.app.ui.theme.motionTween
import com.moemo.app.ui.theme.spatial

/**
 * The app's content motion, as the three shapes every screen here actually needs.
 *
 * These are the verbs of the app's motion vocabulary: the finger gets an answer
 * ([rememberPressFeedback]), a placeholder says the content is on its way ([skeletonPulse]), and a
 * screen swaps what it is showing ([fadeThroughTransform]) or what its corner is offering
 * ([cornerActionTransform]).
 *
 * What this file deliberately does *not* have is a fourth verb. There is no "content arrives with a
 * slide and a delay" helper, because none of M3 or NIA has one: M3 publishes no stagger values and
 * no per-screen entrance choreography, and NIA's screens simply render. A screen that assembles
 * itself row by row reads as slow rather than as deliberate, and it is the first thing to feel
 * hand-rolled. Content that genuinely changes arrives by swapping in place, or fades through.
 *
 * Every component-level spring is read from `MaterialTheme.motionScheme`, so the whole app shares
 * one tempo with the Material components, and all of it honours the platform's reduced-motion
 * setting — which is what lets the rest of the app use these without a second thought.
 */

/**
 * Press feedback for a surface that is not a Material button: the content shrinks a little under the
 * finger and springs back on release.
 *
 * Scale is *spatial*, so it takes a spatial spring and may overshoot on the way back — that overshoot
 * is what makes a tap feel answered rather than merely registered. It is the `fast` speed because the
 * thing moving is a single tile under one finger.
 *
 * Pass the same [interactionSource] the surface's `clickable` uses, so the press is the real press
 * and not a second gesture detector layered on top of it.
 *
 * The read of the animated value happens inside the `graphicsLayer` block, so a press re-draws the
 * tile instead of recomposing it.
 */
@Composable
fun Modifier.rememberPressFeedback(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.96f,
    /**
     * The shape to clip the surface to, for a caller that would otherwise follow this modifier with
     * its own `clip()`.
     *
     * A `clip` is a graphics layer of its own, so a grid tile that draws into this modifier and then
     * clips was carrying two layers where one does the same job: the clip goes inside the scale, and
     * the tile is still clipped before it is scaled. That matters where it is multiplied by the
     * number of tiles on screen — see [StickerGrid], which carries one of these per tile.
     */
    clipShape: Shape? = null,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spatial<Float>(MotionSpeed.Fast),
        label = "pressScale",
    )
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
        if (clipShape != null) {
            shape = clipShape
            clip = true
        }
    }
}

/**
 * The pulse a placeholder wears while the real content is on its way: skeleton loaders breathe so a
 * screen that is waiting reads as busy rather than broken.
 *
 * M3 asks for the pulse to be *subtle* — this dips to 45% and back over 900ms, which is slow enough
 * to read as breathing and not as a blink. Under reduced motion the placeholder holds still.
 *
 * Like the press feedback, this writes `alpha` from inside the draw block so the pulse never
 * recomposes the grid it sits in.
 */
@Composable
fun Modifier.skeletonPulse(): Modifier {
    if (LocalReduceMotion.current) return this
    val transition = rememberInfiniteTransition(label = "skeleton")
    val pulse = transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "skeletonAlpha",
    )
    return this.graphicsLayer { alpha = pulse.value }
}

/**
 * The transition for swapping what a screen is showing — its skeleton, its empty state, its content.
 *
 * This is M3's **top level** pattern, applied inside one screen: the outgoing shape is fully gone
 * before the incoming one appears, because M3 calls out that overlapping two partially transparent
 * layouts produces "distracting, messy frames". The incoming fade is therefore *delayed by exactly
 * the outgoing fade's duration*, so the two never share the screen even though they are separate
 * animations on separate clocks.
 *
 * The incoming shape is given the longer duration and the decelerate curve, the outgoing one the
 * short accelerate — M3's rule that what is leaving needs less of the user's attention than what is
 * arriving.
 *
 * There is no slide and no scale here. Top level is "a quick fade; top-level destinations aren't
 * necessarily related, so the motion intentionally does not create a connection between screens",
 * and M3 warns against turning a frequent transition into a stylized one — the shape that reads as
 * "nice" in isolation (a 0.92 scale-up, a sideways drift) is exactly what makes a tab switch feel
 * decorative rather than instant.
 *
 * Sizes are not animated between the shapes: every branch of these screens fills the same box, so a
 * size transform would only have the chance to lag behind the frames. That is not a preference —
 * `enter togetherWith exit` installs one by default, and it *did* lag: the grid area of a pushed
 * category is inside the Scaffold, so its height grows while the bottom bar collapses, the size
 * animation chased that change for ~200ms, and because it places its children against the *animated*
 * container size they were drawn up to 31px too high and slid into place afterwards. On screen that
 * is a list that visibly settles as it arrives. Passing `sizeTransform = null` makes the box resize
 * with the layout it is in, so the content stays where it is drawn.
 */
@Composable
fun fadeThroughTransform(): ContentTransform {
    val enter = fadeIn(
        motionTween<Float>(
            durationMillis = TOP_LEVEL_ENTER_MS,
            delayMillis = TOP_LEVEL_ENTER_DELAY_MS,
            easing = EmphasizedDecelerateEasing,
        ),
    )
    val exit = fadeOut(
        motionTween<Float>(durationMillis = TOP_LEVEL_EXIT_MS, easing = EmphasizedAccelerateEasing),
    )
    return ContentTransform(enter, exit, sizeTransform = null)
}

/**
 * What a screen's bottom-trailing corner is offering right now. One value rather than several
 * booleans, so the corner can only ever be showing one thing and the swap between any two of them is
 * a single transition.
 */
enum class CornerAction { Progress, Hidden, Action }

/**
 * The transition for the corner action, which is the one place M3's *enter and exit* pattern applies
 * to a single component: the action grows out of the bottom edge of the screen and collapses back
 * into it.
 *
 * Direction follows position — M3's rule is that a component enters from the edge nearest it, which
 * for a button in the bottom corner is the bottom. It expands along the y axis rather than scaling,
 * because on Android a scale implies a change of elevation and M3's elevation model is flat.
 *
 * The travel is half the component's own height: enough to read as "up from the edge" without the
 * button appearing to fly in from the bottom of the screen.
 */
@Composable
fun cornerActionTransform(): ContentTransform {
    val enter = fadeIn(
        motionTween<Float>(durationMillis = DURATION_SHORT4_MS, easing = EmphasizedDecelerateEasing),
    ) + slideInVertically(
        motionTween(durationMillis = DURATION_MEDIUM2_MS, easing = EmphasizedDecelerateEasing),
    ) { height -> height / 2 }

    val exit = fadeOut(
        motionTween<Float>(durationMillis = DURATION_SHORT4_MS, easing = EmphasizedAccelerateEasing),
    ) + slideOutVertically(
        motionTween(durationMillis = DURATION_SHORT4_MS, easing = EmphasizedAccelerateEasing),
    ) { height -> height / 2 }

    return enter togetherWith exit
}

// I have nothing but my burger and I want nothing more
