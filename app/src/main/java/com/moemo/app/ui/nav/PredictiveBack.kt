package com.moemo.app.ui.nav

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventTransitionState
import com.moemo.app.ui.theme.DURATION_MEDIUM2_MS
import com.moemo.app.ui.theme.DURATION_SHORT4_MS
import com.moemo.app.ui.theme.EmphasizedAccelerateEasing
import com.moemo.app.ui.theme.EmphasizedDecelerateEasing
import com.moemo.app.ui.theme.LocalReduceMotion
import kotlin.math.roundToInt

/**
 * The system back gesture, as the shell sees it.
 *
 * The gesture itself belongs to the window: the platform hands it to the activity, the activity's
 * dispatcher hands it to whichever handler is enabled, and Navigation Compose hands it to the
 * host, which seeks its own transition with the gesture's progress. Everything the host does not
 * own — the tab layer beside it, the bottom bar, the rail — has to be told separately, or it
 * stands still while the page above it follows the finger.
 */
@Stable
class BackGestureState internal constructor() {

    /** How far the gesture has come: 0f when it starts, 1f when the system commits it. */
    var progress by mutableFloatStateOf(0f)
        internal set

    /** Which edge the gesture came from. */
    var edge by mutableIntStateOf(NavigationEvent.EDGE_NONE)
        internal set

    /** Whether a gesture is in flight right now. */
    var active by mutableStateOf(false)
        internal set
}

/**
 * Watches the window for a back gesture in flight.
 *
 * Navigation Compose keeps the gesture's progress to itself: it seeks its own transition with it
 * and hands nothing to the layers it does not own. The shell reads the progress from the same
 * place the host reads it — the dispatcher that owns the window's back events, whose
 * `transitionState` carries the latest event of whichever handler is currently in progress.
 *
 * Returns null when the window has no such dispatcher, which is the case for a preview or a test
 * host without one; the shell then falls back to the ordinary push and pop motion.
 */
@Composable
internal fun rememberBackGestureState(): BackGestureState? {
    val dispatcher = (LocalOnBackPressedDispatcherOwner.current as? NavigationEventDispatcherOwner)
        ?.navigationEventDispatcher
    val state = remember { BackGestureState() }
    LaunchedEffect(dispatcher) {
        dispatcher?.transitionState?.collect { transition ->
            val inProgress = transition as? NavigationEventTransitionState.InProgress
            if (inProgress != null &&
                inProgress.direction == NavigationEventTransitionState.TRANSITIONING_BACK
            ) {
                state.progress = inProgress.latestEvent.progress
                state.edge = inProgress.latestEvent.swipeEdge
                state.active = true
            } else {
                state.active = false
            }
        }
    }
    return state
}

/**
 * The shell's return motion: how far the return has come, and which way it travels.
 *
 * Three things move when the app comes back from a pushed screen: the detail page (the host's own
 * transition), the tab layer underneath it (which the host cannot animate, because the layer is a
 * sibling of the host rather than a destination in it) and the bottom bar and the rail. They have
 * to travel as one, and during a predictive back gesture they have to travel with the finger.
 *
 * The host's half of that is Navigation Compose's: it seeks its own transition with the gesture's
 * progress, so the detail page already follows the finger. This class is the other half — the
 * layers the host does not own, driven from the same progress, and finished on the same curve the
 * host finishes on, so the two halves do not drift apart when the gesture ends.
 */
@Stable
class ReturnMotion internal constructor(
    /**
     * How far the return has come: 0f while a detail covers the tabs, 1f when the tabs are back.
     *
     * This is the host's own fraction — the one it seeks its transition with — so the two move at
     * the same speed by construction rather than by coincidence.
     */
    val fraction: FloatState,
    /** Which edge the return travels from: [NavigationEvent.EDGE_NONE] until a gesture says. */
    val edge: IntState,
)

/**
 * Remembers the shell's return motion and keeps it in step with the host's transition.
 *
 * @param detailPushed whether a screen is currently pushed over the tabs.
 * @param gesture the gesture in flight, if any.
 */
@Composable
internal fun rememberReturnMotion(
    detailPushed: Boolean,
    gesture: BackGestureState?,
): ReturnMotion {
    val fraction = remember { mutableFloatStateOf(if (detailPushed) 0f else 1f) }
    val edge = remember { mutableIntStateOf(NavigationEvent.EDGE_NONE) }
    // Whether the last thing that happened was a gesture, which decides how the motion finishes:
    // a gesture is wound back to where it started, an ordinary pop plays out.
    var afterGesture by remember { mutableStateOf(false) }
    val reduceMotion = LocalReduceMotion.current

    // The gesture owns the value while it is in flight. The layers the host cannot animate have to
    // move with the finger, and the only honest way to do that is to use the gesture's own
    // progress rather than an animation that happens to run at the same time.
    LaunchedEffect(gesture) {
        if (gesture == null) return@LaunchedEffect
        snapshotFlow { gesture.progress to gesture.active }.collect { (progress, active) ->
            if (active) {
                edge.intValue = gesture.edge
                fraction.floatValue = progress
            }
        }
    }

    LaunchedEffect(detailPushed, gesture?.active) {
        if (gesture?.active == true) {
            // The gesture is driving the value; this effect only has to remember that the next
            // change is the end of a gesture rather than an ordinary push or pop.
            afterGesture = true
            return@LaunchedEffect
        }
        if (afterGesture) {
            afterGesture = false
            val progress = fraction.floatValue
            if (detailPushed) {
                // Cancelled. The host winds its transition back to where it started over the same
                // fraction of the same duration, and the layer winds back with it.
                animateFraction(
                    fraction = fraction,
                    target = 0f,
                    durationMillis = settleDurationMillis(progress),
                    easing = FastOutSlowInEasing,
                    reduceMotion = reduceMotion,
                )
            } else {
                // Committed. The host plays out the rest of its transition linearly, and the layer
                // finishes on the same line.
                animateFraction(
                    fraction = fraction,
                    target = 1f,
                    durationMillis = settleDurationMillis(1f - progress),
                    easing = LinearEasing,
                    reduceMotion = reduceMotion,
                )
            }
            return@LaunchedEffect
        }
        if (detailPushed) {
            // A new screen was pushed over the tabs: the return starts again from the top, and it
            // travels the way a return always travels until a gesture says otherwise.
            edge.intValue = NavigationEvent.EDGE_NONE
            animateFraction(
                fraction = fraction,
                target = 0f,
                durationMillis = DURATION_SHORT4_MS,
                easing = EmphasizedAccelerateEasing,
                reduceMotion = reduceMotion,
            )
        } else {
            animateFraction(
                fraction = fraction,
                target = 1f,
                durationMillis = DURATION_MEDIUM2_MS,
                easing = EmphasizedDecelerateEasing,
                reduceMotion = reduceMotion,
            )
        }
    }

    return remember(fraction, edge) { ReturnMotion(fraction, edge) }
}

/**
 * How long the rest of a return takes to finish.
 *
 * The host plays out the fraction it has left over the fraction of the transition's whole
 * duration — a gesture released at a tenth of the way through has a tenth of the transition left,
 * and it plays that tenth over a tenth of the time. The layer has to be given the same number, or
 * it would still be travelling when the page above it has stopped.
 */
internal fun settleDurationMillis(remainingFraction: Float): Int =
    (remainingFraction.coerceIn(0f, 1f) * TOTAL_RETURN_MS).roundToInt()

/**
 * Whether a return that started at [edge] travels to the right.
 *
 * A gesture from the right edge drags the page leftwards, so the page leaves to the left and the
 * layer underneath sits displaced to the right while it is covered. A gesture from the left edge —
 * and the arrow button, which has no edge at all — is the other way round.
 */
internal fun returnTravelsRight(edge: Int): Boolean = edge != NavigationEvent.EDGE_RIGHT

/**
 * Whether the screen underneath comes back from the right.
 *
 * A return that travels left leaves the screen underneath to arrive from the right, and the two
 * have to agree: the page that is leaving and the page that is arriving travel together, so one
 * arriving from the left while the other leaves to the left would read as two pages crossing
 * rather than as one movement.
 */
internal fun returnComesFromRight(edge: Int): Boolean = edge == NavigationEvent.EDGE_RIGHT

/**
 * How far the tab layer is displaced, as a fraction of its own width.
 *
 * The layer is pushed aside when a screen goes over it and comes back when the screen leaves, and
 * it travels the same third of the screen the host's shared-axis transition gives up, so the two
 * read as one movement.
 */
internal fun tabLayerOffsetFraction(returnFraction: Float, edge: Int): Float {
    val direction = if (returnTravelsRight(edge)) -1f else 1f
    return direction * (1f - returnFraction.coerceIn(0f, 1f)) / SHARED_AXIS_EXIT_DIVISOR
}

/**
 * The host's whole transition duration: the longer of the two halves, which is the entering
 * screen's.
 */
private const val TOTAL_RETURN_MS = DURATION_MEDIUM2_MS

private suspend fun animateFraction(
    fraction: MutableFloatState,
    target: Float,
    durationMillis: Int,
    easing: Easing,
    reduceMotion: Boolean,
) {
    animate(
        initialValue = fraction.floatValue,
        targetValue = target,
        animationSpec = tween(
            durationMillis = if (reduceMotion) 0 else durationMillis,
            easing = easing,
        ),
    ) { value, _ -> fraction.floatValue = value }
}
