package com.moemo.app.ui.nav

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import com.moemo.app.ui.theme.EmphasizedDecelerateEasing
import com.moemo.app.ui.theme.LocalReduceMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The detail layer's motion, owned by the shell.
 *
 * A pushed screen used to be animated by the NavHost: `AnimatedContent` ran the shared-axis
 * transition, and the shell mirrored it from the host's parent timeline. That held until the
 * transition was *interrupted* — a back gesture started while the push was still playing. Compose
 * finishes the transition it interrupted before it runs the next one, so the page slid back into
 * place (travelling the way the push was travelling) and only then left; and the shell could not
 * follow it there, because it had no access to the interrupted values. On a right-edge swipe that
 * first motion is with the finger, which reads as "the direction follows the gesture".
 *
 * So the shell owns the detail layer now, and the return is built to read as the push's counterpart:
 *
 * - **the same distance** — the page leaves over the full width the push brought it in over, not
 *   M3's shorter third;
 * - **the same duration** — a settled return takes the push's whole duration, not a shorter exit
 *   inside it;
 * - **the same shape** — the page moves out fast and settles, exactly as it came in fast and
 *   settled. The curve lives in the animation, not in the geometry, so a gesture can still track the
 *   finger linearly: dragging is the value the release then decelerates from.
 *
 * The direction is the arrow button's and only that: the detail leaves to the right, the shell comes
 * back from the left, and a gesture does not change it — it only drives the progress.
 *
 * @param scope the composition's scope, for the animations this class runs.
 * @param popDetail the navigation to perform once the detail has finished leaving.
 */
@Stable
class DetailMotion internal constructor(
    private val scope: CoroutineScope,
    private val popDetail: () -> Unit,
) {

    private val offsetState = mutableFloatStateOf(0f)
    private val alphaState = mutableFloatStateOf(1f)
    private val revealState = mutableFloatStateOf(0f)
    private val gestureState = mutableFloatStateOf(0f)

    /**
     * How far the detail layer sits to the right, as a fraction of its own width.
     *
     * A push starts a full width away and ends in place; a return gives that whole width back.
     */
    val offset: FloatState get() = offsetState

    /** The detail layer's opacity: it fades in on a push and out on a return. */
    val alpha: FloatState get() = alphaState

    /**
     * How much of the tab shell is visible: 0f while the detail covers it, 1f when it is back.
     *
     * The bar, the rail and the tab layer all read this one value, which is what keeps them on the
     * same frame as the page — and, during a gesture, on the same frame as the finger.
     */
    val reveal: FloatState get() = revealState

    /** How far the back gesture in flight has come: 0f idle, 1f when the system commits it. */
    val gesture: FloatState get() = gestureState

    private enum class Phase {
        /** No detail is over the tabs. */
        Revealed,

        /** The detail is at rest, covering the tabs. */
        Covered,

        /** A push is playing: the detail is coming in, the shell is leaving. */
        Pushing,

        /** A return is playing: the detail is leaving, the shell is coming back. */
        Returning,

        /** A back gesture owns the layer right now. */
        Gesture,
    }

    private var phase = Phase.Revealed

    /** The push's timeline: 0f before a push, 1f once the detail has arrived. */
    private var timeline = 0f

    /** Where the layer was when the return began; the return blends out of it. */
    private var origin = DetailVisuals(offset = 0f, alpha = 1f, reveal = 0f)

    /** How far the return has come: 0f at [origin], 1f once the page has left. */
    private var exit = 0f

    /**
     * The timeline of the push this return interrupted, or null when it interrupted none.
     *
     * It belongs to the return rather than to the gesture that may have started it: both the arrow
     * button and the system's gesture can call a return off, and a return that is called off has to
     * finish the push it cut short or the layer would stop half way between the two pages.
     */
    private var resumesPush: Float? = null

    private var job: Job? = null

    /** Whether the system's animation setting asks for no motion; a snap instead of a tween. */
    internal var reduceMotion = false

    /** Parks the layer at its resting position for the state the app starts in. */
    internal fun reset(detailPushed: Boolean) {
        job?.cancel()
        timeline = if (detailPushed) 1f else 0f
        phase = if (detailPushed) Phase.Covered else Phase.Revealed
        gestureState.floatValue = 0f
        applyPush()
    }

    /**
     * Starts a push. Called *before* the navigation, so the layer is already a full width away when
     * the new page is composed into it — otherwise the first frame would show the detail in place
     * and the animation would begin by jumping.
     */
    fun beginPush() {
        job?.cancel()
        phase = Phase.Pushing
        timeline = 0f
        applyPush()
        job = scope.launch {
            runPush(0f)
            phase = Phase.Covered
        }
    }

    /**
     * Starts a return: the page leaves over the width the push gave it, and the pop happens when it
     * has finished rather than before it.
     *
     * The pop is deferred because the layer is the only thing drawing the page now: popping first
     * would take the content away while the layer was still moving it, which is a cut rather than
     * an animation.
     */
    fun requestBack() {
        if (phase == Phase.Returning || phase == Phase.Revealed) return
        job?.cancel()
        startReturn()
        // The arrow starts the same return the gesture does, so it has to leave the layer in the
        // same state: [Phase.Returning] for as long as the page is on its way out. Without it the
        // layer claims to be at rest while it is leaving, and everything that asks "is a return
        // playing" — a gesture that arrives mid-way, a navigation that would otherwise be popped
        // from under itself — is told no.
        phase = Phase.Returning
        job = scope.launch { runReturn(0f) }
    }

    /**
     * The system's back gesture started.
     *
     * Whatever is on screen — a settled page, or a push that has not finished — becomes the point
     * the return blends out of. That is the whole point of owning the layer: a gesture that
     * interrupts a push continues from where the page actually is, in the app's one direction,
     * instead of finishing the push first.
     */
    fun gestureStarted() {
        if (phase == Phase.Returning || phase == Phase.Revealed) return
        job?.cancel()
        startReturn()
        phase = Phase.Gesture
        gestureState.floatValue = 0f
    }

    /** The gesture moved. The page tracks the finger; the curve is saved for the release. */
    fun gestureProgressed(progress: Float) {
        if (phase != Phase.Gesture) return
        val travelled = progress.coerceIn(0f, 1f)
        gestureState.floatValue = travelled
        exit = travelled
        applyReturn()
    }

    /** The system committed the gesture: finish the exit, then pop. */
    fun gestureCommitted() {
        if (phase != Phase.Gesture) return
        phase = Phase.Returning
        job = scope.launch { runReturn(exit) }
    }

    /**
     * The system cancelled the gesture: wind the page back to where it started, and finish whatever
     * it interrupted. A push that was still playing picks up from the timeline it had reached.
     */
    fun gestureCancelled() {
        if (phase != Phase.Gesture) return
        windBack()
    }

    /**
     * A navigation arrived while the return was still playing.
     *
     * The return is there to pop the screen it plays out, and the pop takes whatever is on top of
     * the stack — which, once a tap has navigated, is the screen that tap just pushed. The return
     * therefore has to be called off: left running, it pops the new entry and then parks the layer
     * in its *revealed* position while a covering destination is still current, and from there the
     * shell believes the tabs are covered (bar gone, grid inert, everything hidden from a screen
     * reader) while the page that would justify it is not drawn at all — every menu row then pushes
     * a page nobody can see.
     *
     * Winding back rather than finishing is what keeps that mismatch from ever existing: the stack
     * still has this screen on it, so the layer returns to covering it and the push plays on top as
     * a move between two pushed pages.
     */
    fun cancelReturn() {
        if (phase != Phase.Returning && phase != Phase.Gesture) return
        windBack()
    }

    /**
     * Takes the layer back to the covering position from wherever the return got to, for a return
     * that is no longer wanted. Shared by the cancelled gesture and the interrupted return so the
     * two cannot drift apart: both end with the layer at rest over the tabs, and both finish the
     * push they cut short.
     */
    private fun windBack() {
        job?.cancel()
        phase = Phase.Returning
        job = scope.launch {
            animateExit(exit, 0f, durationFor(exit * widthLeft()), FastOutSlowInEasing)
            gestureState.floatValue = 0f
            resumesPush?.let { runPush(it) }
            phase = Phase.Covered
        }
    }

    /** Captures where the layer is; the return blends out of it. */
    private fun startReturn() {
        origin = DetailVisuals(offsetState.floatValue, alphaState.floatValue, revealState.floatValue)
        // Read the phase before the return takes the layer over.
        resumesPush = if (phase == Phase.Pushing) timeline else null
        exit = 0f
    }

    /** The share of the width the page still has to travel before it has left. */
    private fun widthLeft(): Float = 1f - origin.offset

    private fun applyPush() = apply(detailVisuals(timeline))

    private fun applyReturn() = apply(blendReturn(origin, exit))

    private fun apply(visuals: DetailVisuals) {
        offsetState.floatValue = visuals.offset
        alphaState.floatValue = visuals.alpha
        revealState.floatValue = visuals.reveal
    }

    /** Runs the push's timeline from [from] to its end, on the push's own duration. */
    private suspend fun runPush(from: Float) {
        animate(
            initialValue = from,
            targetValue = 1f,
            animationSpec = tween<Float>(
                durationMillis = duration(settleDurationMillis(1f - from)),
                easing = LinearEasing,
            ),
        ) { value, _ ->
            timeline = value
            applyPush()
        }
        timeline = 1f
        applyPush()
    }

    private suspend fun animateExit(from: Float, to: Float, durationMillis: Int, easing: Easing) {
        animate(
            initialValue = from,
            targetValue = to,
            animationSpec = tween<Float>(durationMillis = duration(durationMillis), easing = easing),
        ) { value, _ ->
            exit = value
            applyReturn()
        }
    }

    /** Runs the rest of a return from [from] and pops once the page has left. */
    private suspend fun runReturn(from: Float) {
        animateExit(from, 1f, durationFor((1f - from) * widthLeft()), returnEasing)
        finishReturn()
    }

    private fun finishReturn() {
        resumesPush = null
        popDetail()
        phase = Phase.Revealed
        timeline = 0f
        applyPush()
        gestureState.floatValue = 0f
    }

    /** How long the rest of a return takes: the push's duration over the share of it left to travel. */
    private fun durationFor(remaining: Float): Int =
        duration(settleDurationMillis(remaining.coerceIn(0f, 1f)))

    private fun duration(millis: Int): Int = if (reduceMotion) 0 else millis
}

/**
 * Where the detail layer is during a push, on the push's timeline: 0f = gone, 1f = covering.
 *
 * The page arrives over the full width on the enter curve, fast in and then settling; the shell
 * leaves on its own shorter exit curve.
 */
internal fun detailVisuals(timeline: Float): DetailVisuals {
    val t = timeline.coerceIn(0f, 1f)
    val enter = sharedAxisEnterProgress(t)
    return DetailVisuals(
        offset = 1f - enter,
        alpha = enter,
        reveal = shellReveal(t),
    )
}

/**
 * Places the layer along a return that started from [from] and has come [exit] of the way.
 *
 * The target is a full width out, so the return gives back everything the push took. Blending is
 * what makes an interruption continuous: a settled return starts from rest and a return that
 * interrupts a push starts wherever that push had reached, and both land in the same place.
 */
internal fun blendReturn(from: DetailVisuals, exit: Float): DetailVisuals {
    val e = exit.coerceIn(0f, 1f)
    return DetailVisuals(
        offset = from.offset + e * (1f - from.offset),
        alpha = from.alpha * (1f - e),
        reveal = from.reveal + e * (1f - from.reveal),
    )
}

/**
 * The return's curve: the enter's, not its mirror — fast out, then settling.
 *
 * It is applied to the return's progress, never to the drag: the finger drives the page linearly,
 * and this is what the release finishes with.
 */
internal val returnEasing: Easing = EmphasizedDecelerateEasing

/** Where the detail layer sits at one moment: how far out, how opaque, and how much shell shows. */
internal data class DetailVisuals(val offset: Float, val alpha: Float, val reveal: Float)

/**
 * Remembers the shell's detail motion.
 *
 * @param detailPushed whether a screen is pushed over the tabs; only the starting state depends on
 * it, because everything after that is driven by [DetailMotion] itself.
 * @param popDetail the navigation to run once the detail has finished leaving.
 */
@Composable
internal fun rememberDetailMotion(
    detailPushed: Boolean,
    popDetail: () -> Unit,
): DetailMotion {
    val scope = rememberCoroutineScope()
    val latestPop by rememberUpdatedState(popDetail)
    val reduceMotion = LocalReduceMotion.current
    val motion = remember(scope) {
        DetailMotion(scope) { latestPop() }.also { it.reset(detailPushed) }
    }
    // The setting can change while the app is running; the next animation has to honour it.
    SideEffect { motion.reduceMotion = reduceMotion }
    return motion
}

/**
 * How much of the tab shell is visible at a point on the push's timeline.
 *
 * The shell leaves while the page arrives and comes back while the page leaves, so it reads the
 * exit curve on the same timeline as the page — which is what keeps the bar, the rail and the tab
 * layer on the page's frame, in both directions.
 */
internal fun shellReveal(transitionProgress: Float): Float =
    1f - sharedAxisExitProgress(transitionProgress)

/**
 * How long the rest of a return takes to finish.
 *
 * The return travels the push's whole width in the push's whole duration, so the share of the
 * width still to travel is the share of that duration it gets. A gesture released a tenth of the
 * way out finishes in a tenth of the time.
 */
internal fun settleDurationMillis(remainingFraction: Float): Int =
    (remainingFraction.coerceIn(0f, 1f) * SHARED_AXIS_TOTAL_DURATION_MS).roundToInt()

/**
 * How far the tab layer is displaced, as a fraction of its own width.
 *
 * The layer is pushed aside when a screen goes over it and comes back when the screen leaves, and
 * it travels the same third of the screen the detail layer gives up, so the two read as one
 * movement. The direction is fixed: the page leaves to the right, so the layer sits to the left
 * while it is covered and slides back from the left, whatever the return was asked for.
 */
internal fun tabLayerOffsetFraction(reveal: Float): Float =
    -(1f - reveal.coerceIn(0f, 1f)) / SHARED_AXIS_EXIT_DIVISOR

// I have nothing but my burger and I want nothing more
