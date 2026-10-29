package com.moemo.app.ui.nav

import android.animation.ValueAnimator
import android.os.Build
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import com.moemo.app.ui.theme.DURATION_MEDIUM2_MS
import com.moemo.app.ui.theme.DURATION_SHORT4_MS
import com.moemo.app.ui.theme.EmphasizedAccelerateEasing
import com.moemo.app.ui.theme.EmphasizedDecelerateEasing
import com.moemo.app.ui.theme.TOP_LEVEL_ENTER_DELAY_MS
import com.moemo.app.ui.theme.TOP_LEVEL_ENTER_MS
import com.moemo.app.ui.theme.TOP_LEVEL_EXIT_MS

/**
 * The app's page transitions, as the two M3 patterns the app actually needs.
 *
 * M3 names six transition patterns and pairs each with the move it describes. Two of them cover
 * everything this app does, and using the wrong one is the difference between a screen that feels
 * placed and one that feels flung:
 *
 * - **Top level** — moving between the app's three main places. M3 says this pattern is a quick fade
 *   and is explicit that a lateral slide is wrong here, because a slide "implies you can swipe
 *   between them". The app now *does* let you swipe between them — the tabs are pages of a pager
 *   (see `AppRoot`) — so the pager owns that move and this pattern is not what carries it any more.
 *   What it still carries is the *shape*: the outgoing screen clears before the incoming one starts,
 *   so two half-visible pages never stack.
 * - **Forward and backward** — the M3 name for the shared-axis pattern, used between consecutive
 *   levels of hierarchy (a grid into its detail, 设置 into 外观 or 悬浮球). Here the two pages *slide*
 *   while they fade, and the fade is what keeps the travel from reading as excessive. Every move this
 *   file is asked about is one of these: the pager, not the graph, is what switches tabs.
 *
 * Both use the M3 easing-and-duration system rather than springs. M3's transitions page carries the
 * note that "M3 transitions use the legacy easing and duration system", and warns against "overt
 * style effects like bouncy springs" for common transitions: a full-screen push that overshoots and
 * bounces back reads as a mistake, not as expression. Springs stay for components (see
 * [com.moemo.app.ui.theme.expressiveSpatialSpring]).
 */

/**
 * Which tab a destination belongs to, or null when it is not a tab.
 *
 * The top-level destinations are no longer in the navigation graph (they are the pages of the
 * tab pager beside it — see `AppRoot`), so in practice this is null for everything the host routes
 * and the shared-axis decision below is the only one it reaches. It stays because it is what makes
 * the rule below expressible in terms of *tabs* rather than in terms of graph shape, which is the
 * part worth being able to test.
 */
fun NavDestination?.tabIndex(): Int? {
    val destination = this ?: return null
    return TopLevelDestination.entries
        .firstOrNull { entry -> destination.hierarchy.any { it.hasRoute(entry.route::class) } }
        ?.tabIndex
}

/**
 * True when the move is between two different bottom-bar destinations — M3's **top level** pattern,
 * which fades rather than slides because the two screens have no relationship to express.
 *
 * A detail screen has no tab of its own, so a push into one (or a pop back out of one) is a
 * hierarchical move and falls through to the shared-axis pattern. Tab-to-tab moves no longer come
 * through the host at all — the pager slides the page under the finger, which is the lateral move M3
 * rules out precisely because a slide means "you can swipe between these" and here you can — so this
 * is now the predicate that keeps the rule honest rather than one the navigation still exercises.
 */
internal fun isTopLevelSwitch(fromTab: Int?, toTab: Int?): Boolean =
    fromTab != null && toTab != null && fromTab != toTab

/**
 * True when the arriving page should slide in from the right, i.e. the move reads as going forward.
 *
 * The tab comparison is the same for pushes and for pops; only the untabbed endpoint is treated
 * differently, because on a pop that endpoint is the screen being *left* rather than the one
 * arriving, so the tab underneath comes back in from the left.
 *
 * Keeping the comparison identical is the point, and it is what used to be wrong here: `NavHost`
 * reports a pop whenever the target is already on the back stack, and the bottom bar's
 * `popUpTo(startDestination)` pattern makes that true for every tab to the *left* of the current
 * one. Inverting the comparison for pops reversed exactly those moves, so jumping back to Home slid
 * in from the wrong side.
 */
internal fun slidesForward(fromTab: Int?, toTab: Int?, isPop: Boolean): Boolean =
    if (isPop) fromTab != null && (toTab == null || toTab > fromTab)
    else toTab == null || fromTab == null || toTab > fromTab

/**
 * True when the move between the two destinations should read as going forward.
 *
 * [isPop] selects the endpoint rule for the transition being asked for, mirroring the `NavHost`
 * parameter it feeds.
 */
fun AnimatedContentTransitionScope<NavBackStackEntry>.movesForward(isPop: Boolean): Boolean =
    slidesForward(
        fromTab = initialState.destination.tabIndex(),
        toTab = targetState.destination.tabIndex(),
        isPop = isPop,
    )

// ---------------------------------------------------------------------------------------------
// The four transitions the NavHost asks for.
//
// Each decides its pattern from the two destinations it is bridging, so a tab switch and a detail
// push can differ without the call site knowing which is which. Reduced motion is handled first and
// wins over both patterns: M3 asks for a subtle fade instead of sliding or scaling whenever the
// system's animation setting is off.
// ---------------------------------------------------------------------------------------------

/**
 * How much of the screen the leaving page gives up before its fade has finished with it.
 *
 * M3's own note on this pattern is that Android "uses a fade as screens slide, reducing the amount
 * of motion since screens don't have to slide the full width of the device". Exported rather than
 * written as a literal in two places because the tab layer travels this same distance — it is a
 * sibling of the host rather than a destination in it, so it has to be told the rule instead of
 * reading it.
 */
internal const val SHARED_AXIS_EXIT_DIVISOR = 3

/** The shared-axis enter transition's duration. */
internal const val SHARED_AXIS_ENTER_DURATION_MS = DURATION_MEDIUM2_MS

/** The shared-axis exit transition's duration. */
internal const val SHARED_AXIS_EXIT_DURATION_MS = DURATION_SHORT4_MS

/**
 * The whole transition's duration: the longer of the two halves, which is the entering page's.
 *
 * The shell runs its motion on a timeline of this length, which is what makes the tab layer, the bar
 * and the rail reach the same point at the same time as the page above them.
 */
internal const val SHARED_AXIS_TOTAL_DURATION_MS = SHARED_AXIS_ENTER_DURATION_MS

/**
 * The visible progress of the leaving page at a point on the transition's timeline.
 *
 * The exit is shorter than the whole transition, so a timeline of one is already past the exit's
 * end: this converts through the exit's own duration and easing rather than treating the raw value
 * as the page's visible progress. The shell places the tab layer, the bar and the rail with it.
 */
internal fun sharedAxisExitProgress(transitionProgress: Float): Float {
    val exitProgress = transitionProgress.coerceIn(0f, 1f) *
        SHARED_AXIS_TOTAL_DURATION_MS / SHARED_AXIS_EXIT_DURATION_MS
    return EmphasizedAccelerateEasing.transform(exitProgress.coerceIn(0f, 1f))
}

/**
 * The visible progress of the entering page at a point on the transition's timeline.
 *
 * The enter runs the whole timeline, so this is its easing applied directly. The shell places the
 * detail layer with it during a push.
 */
internal fun sharedAxisEnterProgress(transitionProgress: Float): Float =
    EmphasizedDecelerateEasing.transform(transitionProgress.coerceIn(0f, 1f))

/**
 * True when the move crosses the line between the tab layer and a screen pushed above it.
 *
 * Those are the moves the shell animates itself: the host swaps its content with no transition of
 * its own, and [com.moemo.app.ui.nav.DetailMotion] moves the layer the page is drawn on. Moves
 * *between* two pushed screens stay inside the host — both endpoints cover the tabs, the layer is at
 * rest, and the shared-axis transition is what carries them. Every builder below asks this, so the
 * host's side of the rule lives here rather than at each of the six call sites.
 */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.bridgesTabs(): Boolean =
    initialState.destination.coversTabs() != targetState.destination.coversTabs()

fun AnimatedContentTransitionScope<NavBackStackEntry>.forwardEnter(): EnterTransition =
    if (bridgesTabs()) EnterTransition.None else enter(slidesFromRight = true)

fun AnimatedContentTransitionScope<NavBackStackEntry>.forwardExit(): ExitTransition =
    if (bridgesTabs()) ExitTransition.None else exit(slidesFromRight = true)

/**
 * The backward transition, which travels the app's one way whichever edge the gesture came from.
 *
 * The detail gives up its first third to the right and the screen underneath comes back from the
 * left; a swipe edge used to mirror that, which made one return look like two different moves.
 */
fun AnimatedContentTransitionScope<NavBackStackEntry>.backwardEnter(): EnterTransition =
    if (bridgesTabs()) EnterTransition.None else enter(slidesFromRight = false)

fun AnimatedContentTransitionScope<NavBackStackEntry>.backwardExit(): ExitTransition =
    if (bridgesTabs()) ExitTransition.None else exit(slidesFromRight = false)

private fun AnimatedContentTransitionScope<NavBackStackEntry>.enter(
    slidesFromRight: Boolean,
): EnterTransition = when {
    animatorsDisabled() -> subtleFadeIn()
    isTopLevelSwitch(initialState.destination.tabIndex(), targetState.destination.tabIndex()) ->
        topLevelEnter()

    else -> sharedAxisEnter(slidesFromRight)
}

private fun AnimatedContentTransitionScope<NavBackStackEntry>.exit(
    slidesFromRight: Boolean,
): ExitTransition = when {
    animatorsDisabled() -> subtleFadeOut()
    isTopLevelSwitch(initialState.destination.tabIndex(), targetState.destination.tabIndex()) ->
        topLevelExit()

    else -> sharedAxisExit(slidesFromRight)
}

/**
 * M3 **forward and backward**: the pages travel together along one axis while they fade.
 *
 * Enter and exit deliberately take *different* speeds — M3's duration rule is that an entering
 * screen is given longer than an exiting one, because the exiting screen needs less attention than
 * whatever is arriving. Running both at one duration is what makes a push feel heavy: the outgoing
 * page keeps sliding long after the eye has moved on.
 *
 * They also travel *different distances*, which is the part that keeps the push from feeling like a
 * long haul: the arriving page comes in the full width (it is the thing being placed), while the
 * leaving one only gives up the first third of the screen before the fade has finished with it.
 * M3's own note on this pattern is that Android "uses a fade as screens slide, reducing the amount of
 * motion since screens don't have to slide the full width of the device" — the partial exit is that
 *
 * The whole move rides on the emphasized *decelerate* curve for the entering page, which is M3's
 * stated pair for "enter the screen": it starts at peak velocity and comes to a gentle rest.
 */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.sharedAxisEnter(
    slidesFromRight: Boolean,
): EnterTransition {
    val slide = if (slidesFromRight) SlideDirection.Left else SlideDirection.Right
    // Medium2, not long2. The entering page is still given the longer of the two durations — M3's
    // rule that what is arriving is where the eye should go — but 500ms across a full-width push is
    // a lot of travel to sit through, and it is felt hardest on the way back: the forward move and its
    // reverse have to be recognisably the same motion, and a half-second slide in each direction
    // reads as two slow moves rather than one there-and-back. 300ms keeps the asymmetry and loses the
    // drag.
    val spec = tween<IntOffset>(
        durationMillis = SHARED_AXIS_ENTER_DURATION_MS,
        easing = EmphasizedDecelerateEasing,
    )
    return slideIntoContainer(slide, spec) +
        fadeIn(tween(SHARED_AXIS_ENTER_DURATION_MS, easing = EmphasizedDecelerateEasing))
}

private fun AnimatedContentTransitionScope<NavBackStackEntry>.sharedAxisExit(
    slidesFromRight: Boolean,
): ExitTransition {
    val spec = tween<IntOffset>(
        durationMillis = SHARED_AXIS_EXIT_DURATION_MS,
        easing = EmphasizedAccelerateEasing,
    )
    // The leaving page gives up a third of its own width, in the direction the move travels.
    //
    // The distance is taken from the page that is leaving rather than from the container's idea of
    // where the page is going. `slideOutOfContainer` measures the full slide against the *arriving*
    // page, and the destination a return arrives at here is the empty sentinel the tab layer
    // stands in for — so the distance would come out as nothing, and the page would fade where it
    // stood while the layer below it travelled a third of the screen. The pair has to travel
    // together or they read as two movements.
    val sign = if (slidesFromRight) -1 else 1
    return slideOutHorizontally(spec) { width -> sign * width / SHARED_AXIS_EXIT_DIVISOR } +
        fadeOut(tween(SHARED_AXIS_EXIT_DURATION_MS, easing = EmphasizedAccelerateEasing))
}

/**
 * M3 **top level**: a quick fade out, then a fade in. No slide, and no persistent element — the two
 * destinations are peers with no relationship to draw.
 *
 * The enter is delayed until the exit has finished so the two screens are never half-visible on top
 * of each other, which M3 calls out directly: "fully fade out content before fading new content in,
 * to avoid overlap of partially transparent elements producing distracting, messy frames".
 *
 * There is no scale. M3 defines this pattern as "a quick fade" and says the motion "intentionally
 * does not create a connection between screens"; a scale-up on the way in implies the page is
 * coming *toward* the viewer, which is a relationship this transition is specifically meant not to
 * draw between two unrelated destinations — and M3's do/don't list warns against styling a
 * transition that fires every time a tab is tapped. The durations come from the shared top level
 * tokens, because the same pattern also runs inside a screen that swaps its skeleton, empty and
 * content shapes.
 */
private fun topLevelEnter(): EnterTransition {
    val spec = tween<Float>(
        durationMillis = TOP_LEVEL_ENTER_MS,
        delayMillis = TOP_LEVEL_ENTER_DELAY_MS,
        easing = EmphasizedDecelerateEasing,
    )
    return fadeIn(spec)
}

private fun topLevelExit(): ExitTransition {
    val spec = tween<Float>(durationMillis = TOP_LEVEL_EXIT_MS, easing = EmphasizedAccelerateEasing)
    return fadeOut(spec)
}

/**
 * M3 accessibility: with the system's animation setting off, transitions become subtle fades rather
 * than the sliding and scaling above. `areAnimatorsEnabled` is the platform's answer for exactly
 * that setting ("Remove animations" in Developer options, and the animation scale users can zero on
 * some OEM ROMs); it needs API 26, so older devices are treated as animating.
 */
private fun animatorsDisabled(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()

private fun subtleFadeIn(): EnterTransition = fadeIn(tween(DURATION_SHORT4_MS))

private fun subtleFadeOut(): ExitTransition = fadeOut(tween(DURATION_SHORT4_MS))
