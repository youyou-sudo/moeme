package com.moemo.app.ui.nav

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.moemo.app.AppContainer
import com.moemo.app.data.repo.BottomBarStyle
import com.moemo.app.data.repo.TabTransition
import com.moemo.app.data.repo.ThemeSettings
import com.moemo.app.ui.about.AboutScreen
import com.moemo.app.ui.categories.CategoriesScreen
import com.moemo.app.ui.categories.CategoryDetailScreen
import com.moemo.app.ui.components.LocalMessages
import com.moemo.app.ui.components.MessageHost
import com.moemo.app.ui.components.MessagePillHost
import com.moemo.app.ui.components.selection.SelectionActionsBar
import com.moemo.app.ui.theme.DURATION_MEDIUM2_MS
import com.moemo.app.ui.theme.DURATION_SHORT4_MS
import com.moemo.app.ui.theme.EmphasizedDecelerateEasing
import com.moemo.app.ui.theme.MotionSpeed
import com.moemo.app.ui.theme.effects
import com.moemo.app.ui.theme.motionTween
import com.moemo.app.ui.home.HomeScreen
import com.moemo.app.ui.resources.ResourcesScreen
import com.moemo.app.ui.settings.AppearanceScreen
import com.moemo.app.ui.settings.FontScreen
import com.moemo.app.ui.settings.FloatingBallScreen
import com.moemo.app.ui.settings.SettingsScreen
import com.moemo.app.ui.settings.StorageScreen
import com.moemo.app.ui.optimization.ImageOptimizationScreen
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The compact/medium breakpoint: at 600dp the rail can carry navigation beside the content. */
private val WIDE_DP = 600.dp

/**
 * The app's shell.
 *
 * The three top-level destinations are **pages of a horizontal pager**, and they are **kept composed
 * at once** rather than swapped by the NavHost. Both halves are load-bearing:
 *
 * - Paging them is what makes 左右滑动 the way the app moves between 首页 / 分类 / 设置: the finger
 *   travels with the page instead of the page cross-fading in under it, so where a swipe *stops* is
 *   what decides which tab you are on. The bottom bar stays, and tapping an item animates the pager
 *   to that page, so the two triggers are one action with two ways in rather than two behaviours.
 *   `beyondViewportPageCount` ([persistentPageCount]) is what keeps the neighbours composed, which is
 *   the reason the category strip and the settings rows no longer re-animate on every switch: a
 *   screen that stays composed keeps its `ViewModel`, its `remember`ed state, its lazy list's scroll
 *   position and its animations exactly where they were. The textbook `popUpTo(start) { saveState =
 *   true } + restoreState = true` does the opposite — it destroys the popped entry (saving only enough
 *   to restore a scroll position), which re-runs every entrance animation in the app on each switch.
 *
 * Everything below the tabs is a different question: a category grid, 外观, 悬浮球, 资源 or 关于 is a
 * *hierarchical* move onto a stack, so those go through the NavHost and keep the shared-axis push. The
 * NavHost's start destination is the empty [TabsRoute] sentinel; the tab pager is its sibling so it
 * stays composed for the whole session. The host therefore cannot animate the tab layer itself, so
 * the tab-cover animation mirrors the host's shared-axis travel. Predictive back uses the same
 * transition as the explicit back action, keeping the gesture and the arrow visually consistent.
 *
 * A covered detail also takes the bottom bar with it. 首页 / 分类 / 设置 answer "which part of the app
 * am I in", and inside a second- or third-level menu that question has already been answered by the
 * page itself; leaving the three buttons on screen under 悬浮球 or a category grid both crowds the
 * page's own content and offers a sideways exit from a hierarchy you are meant to back out of with
 * the arrow or the system gesture. The selection bar is the exception: it is not navigation, and a
 * grid you cannot act on is a dead end, so entering selection on a detail still brings the actions up.
 */
@Composable
fun AppRoot(container: AppContainer) {
    val navController = rememberNavController()
    // The window's own container size rather than the device configuration: a foldable or a
    // resized multi-window changes this without the configuration reporting a different device.
    val windowInfo = LocalWindowInfo.current
    val density = LocalDensity.current
    val wide = with(density) { windowInfo.containerSize.width.toDp() } >= WIDE_DP
    val chrome = remember { AppChrome() }
    // The two shell settings the user can reshape while looking at the shell: whether the bar
    // floats, and whether a tab travels or crossfades. Read here, once, so the bar, the rail and the
    // pager cannot disagree about which of the two shapes is in force.
    val themeSettings by container.settings.theme.collectAsStateWithLifecycle(initialValue = ThemeSettings())
    val bottomBarStyle = themeSettings.bottomBarStyle
    val tabTransition = themeSettings.tabTransition
    val scope = rememberCoroutineScope()
    val messages = remember(scope) { MessageHost(scope) }

    // Which tab is on screen — and the pager is what holds it, rather than a separate piece of state
    // beside it. That is what makes the bar and the swipe the same switch: there is no second copy of
    // the tab to fall out of step with a drag, and `rememberPagerState` saves its own page, so a
    // rotation comes back to the tab the user was looking at instead of quietly resetting to 首页.
    val pagerState = rememberPagerState(
        initialPage = TopLevelDestination.Home.tabIndex,
        pageCount = { TopLevelDestination.entries.size },
    )
    // `settledPage`, not `currentPage`: the bar should follow the tab the swipe has *landed on*, not
    // flip half way through a drag the user may still cancel. `currentPage` is the majority side of
    // the viewport, which is a different question and the wrong one to answer "am I on 分类 yet" with.
    //
    // On its own that rule makes a tapped tab feel dead. `settledPage` does not move until the
    // animation has finished, so tapping 分类 left the bar reading 首页 for the whole 300ms — the page
    // was already moving but nothing on screen acknowledged the tap, which is what "不灵敏" looks
    // like. So a tap publishes its target immediately in [pendingTab], and the pager keeps the last
    // word: whichever animation is running owns the highlight until it lands or is interrupted.
    var pendingTab by remember { mutableStateOf<TopLevelDestination?>(null) }
    val currentTab = pendingTab
        ?: topLevelAt(pagerState.settledPage)
        ?: TopLevelDestination.Home

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    // A back gesture may return to another detail rather than to the tabs. In that case the tab
    // shell stays covered throughout; only the detail-to-tabs return may reveal it.
    //
    // Read through `previousBackStackEntry` rather than the restricted `currentBackStack` list: it
    // is the same entry — the one under the current destination — and it is re-read on the
    // recomposition that `currentBackStackEntryAsState` schedules when a pop is requested.
    val gestureRevealsTabs =
        navController.previousBackStackEntry?.destination?.coversTabs() != true

    // A screen pushed above the tabs is the only one whose selection the bar reports; with nothing
    // pushed, the bar follows whichever tab is on screen. A hidden tab keeps its own entry, so
    // switching away and back does not clear it.
    val detailPushed = currentDestination.coversTabs()
    // `currentBackStackEntry` changes as soon as a pop is requested, while the outgoing detail is
    // still composed and visible until its exit transition finishes. `visibleEntries` includes that
    // outgoing entry, so it is the state that can tell "the detail has gone" from "the detail is on
    // its way out".
    val visibleEntries by navController.visibleEntries.collectAsState()
    val detailVisible = visibleEntries.any { it.destination.coversTabs() }

    // A tap on the bar moves the pager rather than flipping a flag, so the page travels the same
    // distance and with the same motion as a finger-driven swipe.
    //
    // The motion is an explicit tween rather than the pager's default spring. A spring here is the
    // wrong tool twice over: it is slower to reach the target, and because a spring never really
    // arrives, tapping a third tab mid-flight retargets a curve that is still settling. A decelerate
    // tween lands on a definite frame and can be picked up instantly from wherever it is.
    //
    // Interruption comes from `scroll`'s mutator: the next `animateScrollToPage` cancels the one before
    // it and continues from the current offset, so tapping across two tabs is one continuous move
    // rather than a queue of animations the user waits out. The `finally` hands the highlight back to
    // `settledPage` on every exit — landing, a newer tap, or the user grabbing the pager — so the bar
    // can never be left pointing at a tab the app is not on.
    // M3's **emphasized decelerate** at the published medium-area duration: it starts at peak
    // velocity and comes to a gentle rest, which is what "the new page settles into place" is.
    // Built here rather than inside the lambda because `motionTween` is a composable function and
    // `selectTab` is not one.
    val tabSwitchSpec = motionTween<Float>(
        durationMillis = DURATION_MEDIUM2_MS,
        easing = EmphasizedDecelerateEasing,
    )

    val selectTab: (TopLevelDestination) -> Unit = { destination ->
        if (destination != currentTab) {
            pendingTab = destination
            scope.launch {
                try {
                    pagerState.animateScrollToPage(destination.tabIndex, animationSpec = tabSwitchSpec)
                } finally {
                    if (pendingTab == destination) pendingTab = null
                }
            }
        }
    }

    // The detail layer's motion, owned by the shell rather than the host — see [DetailMotion] for
    // why. The bar, the rail and the tab layer all read `reveal` from it, so the four move as one.
    val detailMotion = rememberDetailMotion(
        detailPushed = detailPushed,
        popDetail = { navController.navigateUp() },
    )

    // A push has to be announced before the navigation, so the layer is already a full width away
    // when the new page is composed into it. A move between two pushed screens stays inside the
    // host (both endpoints cover the tabs, the layer is at rest), so it does not start one.
    // Both are remembered against the two objects they act on rather than recreated per
    // composition: the host builds its graph from the lambdas it is handed, so a new instance here
    // would rebuild the graph — and with it the back stack — on every recomposition.
    val pushDetail: (Any) -> Unit = remember(navController, detailMotion) {
        { route ->
            // Read the controller rather than a captured flag: a second navigation can be requested
            // before this composition catches up, and only the first one starts a push.
            if (navController.currentDestination?.coversTabs() != true) {
                detailMotion.beginPush()
            } else {
                // A row can be tapped again while the page above it is still on its way back out.
                // That return would have popped this composition's page, and the pop would take
                // the one this tap is about to push — see [DetailMotion.cancelReturn].
                detailMotion.cancelReturn()
            }
            navController.navigate(route)
        }
    }

    // The back arrow. It takes the same route as the system gesture: a return that reveals the tabs
    // is the shell's (the pop waits for the layer's exit), while a return to another pushed screen
    // is the host's own pop.
    val latestGestureRevealsTabs by rememberUpdatedState(gestureRevealsTabs)
    val back: () -> Unit = remember(navController, detailMotion) {
        {
            if (latestGestureRevealsTabs) detailMotion.requestBack() else navController.navigateUp()
        }
    }

    // The tabs stay covered while a detail is on top of them. A back request changes the current
    // back-stack entry before the outgoing page has finished its exit animation, so looking only at
    // `currentBackStackEntry` exposes the old tabs (and the top-level chrome) while the detail is
    // still on screen.
    val tabsCovered = tabsAreCovered(detailPushed = detailPushed, detailVisible = detailVisible)
    val selectionActions =
        if (tabsCovered) chrome.actionsFor(ChromeSlot.Detail) else chrome.actionsFor(ChromeSlot.Tab(currentTab))

    Scaffold(
        snackbarHost = { MessagePillHost(messages) },
        bottomBar = {
            if (!wide) {
                // The bar's height is part of the Scaffold's content padding. Removing or restoring
                // it in one frame would resize every grid while the page is moving, so its size and
                // opacity change together with the hierarchy transition — and, during a predictive
                // back gesture, with the finger.
                AppBottomBarSlot(
                    style = bottomBarStyle,
                    currentTab = currentTab,
                    onSelect = selectTab,
                    selectionActions = selectionActions,
                    reveal = detailMotion.reveal,
                    // The selection bar belongs to the screen that is selecting rather than to the
                    // tabs, so it leaves with that screen: during a gesture it fades out as the
                    // screen goes.
                    gestureProgress = detailMotion.gesture,
                )
            }
        },
    ) { innerPadding ->
        // What a *pushed* page is laid out for: the status bar, plus the system bars at the bottom.
        //
        // 首页 / 分类 / 设置 own the bottom bar, so their content is padded by it and that padding
        // follows the bar as it leaves. A page stacked above them owns no part of the bar — by the
        // time it has arrived the bar is gone — so padding it against the *animating* value resized
        // its whole body underneath it while it slid in: the 添加表情 button hangs off the bottom
        // corner and the empty state is centred in its area, so one travelled the full height of the
        // bar and the other half of it, and both then came back by the 22dp the bar had overshot by
        // when its slot collapsed to nothing on its way to the navigation-bar inset. This is the
        // settled value, so nothing about the arrived page changes — only the frames before it.
        val systemBottom = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()
        // The selection bar is the one piece of chrome that genuinely lies over a pushed page, and
        // the page does not resize for it either. Making room would mean following a boolean that
        // flips a frame before the bar's own animation starts: the body would grow the instant the
        // last sticker was deselected, while the bar was still drawing over it for the length of its
        // exit. A detail's grid keeps 96dp of bottom content padding (STICKER_GRID_PADDING), so no
        // tile ends a scroll underneath the bar.
        val detailPadding = PaddingValues(
            top = innerPadding.calculateTopPadding(),
            bottom = systemBottom,
        )
        // The tab layer's own padding, floored at the navigation-bar inset. The bar's slot does not
        // shrink to its resting value when it leaves, it shrinks to *nothing*: the Scaffold only
        // falls back to the system inset once the leaving bar has been removed altogether, so the
        // padding dips through 0dp and comes back up to 22dp. Anything hanging off the bottom of a
        // tab page (分类's 新建分类 button, for one) followed that dip and sprang back. Flooring it
        // at the inset the bar can never cover leaves at worst a bar-height gap, never a bounce.
        val tabPadding = PaddingValues(
            top = innerPadding.calculateTopPadding(),
            bottom = maxOf(innerPadding.calculateBottomPadding(), systemBottom),
        )
        Row(Modifier.fillMaxSize()) {
            // The rail hides with the bar, on the same reasoning: at 600dp it is the *only* way back to
            // another top-level destination, so leaving it up would be the one layout where a
            // second-level page kept a visible way sideways out of itself.
            if (wide) {
                AppNavigationRailSlot(
                    style = bottomBarStyle,
                    currentTab = currentTab,
                    onSelect = selectTab,
                    reveal = detailMotion.reveal,
                )
            }
            CompositionLocalProvider(
                LocalChrome provides chrome,
                LocalMessages provides messages,
            ) {
                Box(Modifier.weight(1f)) {
                    // The host is composed unconditionally, and that is a correctness requirement
                    // rather than a style choice: `NavHost` is what installs the graph on the
                    // controller — `setGraph` runs inside its composition — while `navigate()` throws
                    // `IllegalStateException: You must call setGraph() before calling getGraph()`
                    // when it runs against a controller with no graph. Gating the host on
                    // `detailPushed` made a cycle with no entry point: the back stack could only
                    // become non-empty through `navigate()`, and the host that would have made
                    // `navigate()` legal was composed only once it was.

                    // The tab layer is a sibling rather than a destination, which is what keeps every
                    // tab composed for the whole session — `NavHost` composes only the current
                    // destination and those mid-transition, so a tab pushed *into* the graph would be
                    // disposed the moment a detail covered it and rebuilt on the way back, losing its
                    // scroll offset and replaying every entrance animation. The price is that the host
                    // cannot animate it, so the shell does: the same shared-axis travel the empty
                    // [TabsRoute] destination would have had, in both directions.
                    SwipeableTabs(
                        container = container,
                        pagerState = pagerState,
                        transition = tabTransition,
                        covered = tabsCovered,
                        currentTab = currentTab,
                        reveal = detailMotion.reveal,
                        onOpenCategory = { categoryId, initiallyEmpty ->
                            pushDetail(CategoryDetailRoute(categoryId, initiallyEmpty))
                        },
                        onOpenSettings = { selectTab(TopLevelDestination.Settings) },
                        onOpenAppearance = { pushDetail(AppearanceRoute) },
                        onOpenFloatingBall = { pushDetail(FloatingBallRoute) },
                        onOpenStorage = { pushDetail(StorageRoute) },
                        onOpenResources = { pushDetail(ResourcesRoute) },
                        onOpenAbout = { pushDetail(AboutRoute) },
                        // The bar's space is this layer's business, because these three are the
                        // pages the bar belongs to: it is their bottom edge that moves as it leaves.
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(tabPadding),
                    )
                    // The detail layer: everything the host routes, drawn as one layer the shell
                    // moves. The host itself no longer transitions the tab-to-detail moves — it
                    // swaps its content and this Box is what animates, which is what lets a gesture
                    // that interrupts a push carry on from where the page is instead of finishing
                    // the push first.
                    //
                    // Read inside the layer block so a frame of the motion repaints the layer rather
                    // than recomposing the whole page.
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                translationX = detailMotion.offset.floatValue * size.width
                                alpha = detailMotion.alpha.floatValue
                            },
                    ) {
                        NavHost(
                            navController = navController,
                            startDestination = TabsRoute,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(detailPadding),
                            // The host only animates moves *between* two pushed screens; a move that
                            // crosses the tab layer is the shell's, and the builders return no
                            // transition for it so the swap is instant under the layer's motion.
                            enterTransition = { if (movesForward(isPop = false)) forwardEnter() else backwardEnter() },
                            exitTransition = { if (movesForward(isPop = false)) forwardExit() else backwardExit() },
                            popEnterTransition = { if (movesForward(isPop = true)) forwardEnter() else backwardEnter() },
                            popExitTransition = { if (movesForward(isPop = true)) forwardExit() else backwardExit() },
                            // Without these, Navigation Compose 2.10 uses its default predictive-back
                            // scale (to 70%), which would leave the page shrinking in the middle of
                            // the screen for the one gesture the host still handles: a return to
                            // another pushed screen.
                            predictivePopEnterTransition = { backwardEnter() },
                            predictivePopExitTransition = { backwardExit() },
                        ) {
                            composable<TabsRoute> {
                                // Never drawn: the tabs are a sibling layer (see [SwipeableTabs] for why
                                // they cannot be a destination here), and this exists only so the graph has
                                // somewhere to be "at" for the details to be pushed over and popped to.
                            }
                            composable<CategoryDetailRoute> { entry ->
                                val route = entry.toRoute<CategoryDetailRoute>()
                                DetailLayer {
                                    CategoryDetailScreen(
                                        container = container,
                                        categoryId = route.categoryId,
                                        initiallyEmpty = route.initiallyEmpty,
                                        onBack = back,
                                        chromeSlot = ChromeSlot.Detail,
                                    )
                                }
                            }
                            composable<AppearanceRoute> {
                                DetailLayer {
                                    AppearanceScreen(
                                        container = container,
                                        onOpenFont = { pushDetail(FontRoute) },
                                        onBack = back,
                                    )
                                }
                            }
                            composable<FontRoute> {
                                DetailLayer {
                                    FontScreen(
                                        container = container,
                                        onBack = back,
                                    )
                                }
                            }
                            composable<FloatingBallRoute> {
                                DetailLayer {
                                    FloatingBallScreen(
                                        container = container,
                                        onBack = back,
                                    )
                                }
                            }
                            composable<StorageRoute> {
                                DetailLayer {
                                    StorageScreen(
                                        onBack = back,
                                        onOpenImageOptimization = {
                                            pushDetail(ImageOptimizationRoute)
                                        },
                                    )
                                }
                            }
                            composable<ImageOptimizationRoute> {
                                DetailLayer {
                                    ImageOptimizationScreen(container = container, onBack = back)
                                }
                            }
                            composable<ResourcesRoute> {
                                DetailLayer {
                                    ResourcesScreen(
                                        container = container,
                                        onBack = back,
                                    )
                                }
                            }
                            composable<AboutRoute> {
                                DetailLayer { AboutScreen(onBack = back) }
                            }
                        }
                        // The system's back gesture, taken before the host sees it so that the pop
                        // can wait for the layer's exit. Enabled only for a return that reveals the
                        // tabs: a return to another pushed screen stays the host's, and letting this
                        // handler take it would animate the wrong layer.
                        PredictiveBackHandler(enabled = detailPushed && gestureRevealsTabs) { events ->
                            detailMotion.gestureStarted()
                            try {
                                events.collect { event -> detailMotion.gestureProgressed(event.progress) }
                            } catch (cancellation: CancellationException) {
                                detailMotion.gestureCancelled()
                                throw cancellation
                            }
                            detailMotion.gestureCommitted()
                        }
                    }
                }
            }
        }
    }
}

/**
 * A destination's bar glyph: filled while it is the one on screen, outlined for the rest.
 *
 * Shared between the bar and the rail so the two cannot drift — the same destination must not be
 * filled in one and outlined in the other.
 *
 * The two vectors are **crossfaded rather than swapped**. Swapping them made the glyph change shape
 * in a single frame at the same moment `NavigationBarItem` was animating its own selection, so the
 * icon had two states in it at once: the outgoing outline still on screen while the incoming fill
 * had already replaced it, and the indicator pill growing underneath. Stacking both and animating
 * one alpha gives a single continuous change of weight, which is what "selected" should look like.
 *
 * It rides the **effects** spring rather than a spatial one: opacity never overshoots in M3, and an
 * icon that bounces past fully opaque and comes back would read as two states again.
 */
@Composable
private fun tabIcon(destination: TopLevelDestination, selected: Boolean): @Composable () -> Unit = {
    val filled by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = effects<Float>(MotionSpeed.Fast),
        label = "tabIconFilled",
    )
    Box(
        modifier = Modifier.size(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Outlined first, so the filled glyph is painted over it rather than under it.
        Icon(
            imageVector = destination.unselectedIcon,
            contentDescription = null,
            modifier = Modifier.alpha(1f - filled),
        )
        Icon(
            imageVector = destination.selectedIcon,
            contentDescription = null,
            modifier = Modifier.alpha(filled),
        )
    }
}

/**
 * A pushed destination, laid on the app's own background.
 *
 * A detail is drawn *over* the persistent tabs rather than replacing them, and none of the pushed
 * screens paints a background of its own: a category grid is all background while it is still
 * showing its skeletons, and 关于 is background top to bottom. Without this the tabs underneath stay
 * legible through a screen that is supposed to have covered them, which reads as a translucent sheet
 * rather than as a page placed on top. `background` is the same colour the Scaffold paints, so the
 * cover is invisible until something is actually pushed over it.
 */
@Composable
private fun DetailLayer(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // A pushed page covers the tabs, so it has to *be* the page under the finger: it did
            // not, and Compose only routes pointer input to nodes that ask for it, so a tap on the
            // blank part of an empty category found no target in this page and travelled through to
            // the category row behind it, opening a category from under the page covering it.
            //
            // This is a hit target, not a consumer — it never touches a change. That is the part
            // that has to be right: consuming here would make the layer opaque at the cost of every
            // gesture inside it, because a scroll or a swipe that has already been claimed by the
            // grid is cancelled the moment another node consumes the same event. Being touched is
            // enough to stop the search from reaching the layer below, so the page keeps its own
            // input and the tabs get none.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Final)
                    }
                }
            },
    ) {
        content()
    }
}

/**
 * The three top-level destinations as pages of a swipeable pager.
 *
 * **Every page stays composed for the whole session**, once it has been visited: [persistentPageCount]
 * asks the pager for the pages outside the viewport as well, so nothing here is ever unmounted and a
 * grid keeps its scroll position, its selection and its loaded stickers, and a screen full of
 * `remember`ed animation state never restarts. A pager that composed only what it showed would throw
 * all of that away on every swipe — the same regression the crossfade this replaced had to be careful
 * about, and for the same reason.
 *
 * No `key` is needed here, and that is a difference from the crossfade rather than an omission.
 * Compose remembers state per *slot*, so re-ordering the layers without a key handed one tab's
 * remembered state to a different tab — which is what reset the grid to the top and replayed every
 * entrance animation while each tab was still nominally "composed". A pager has no such hazard: page
 * `n` is always the same destination for the life of the graph, so a slot never changes hands and
 * there is nothing to key against.
 *
 * One consequence is worth stating, because it is the one place the swipe could fight the content:
 * the home screen's category strip is a horizontal `LazyRow`. Nested scroll settles it — the strip
 * takes the drag first and the pager only receives what is left over at its edge — so a swipe on the
 * strip scrolls the strip, and the same swipe past its end turns the page.
 */
@Composable
private fun SwipeableTabs(
    container: AppContainer,
    pagerState: PagerState,
    // 滑动 or 淡入: see [tabPageAlpha].
    transition: TabTransition,
    // True while a pushed detail is sitting on top of this layer.
    covered: Boolean,
    // The tab the user is actually on. Passed down so the page that is *not* on screen can stop its
    // grids' animations while the pager keeps it composed (see StickerGrid's `active`).
    currentTab: TopLevelDestination,
    // How much of the tab shell is visible: 0 while a detail covers it, 1 when it is back.
    reveal: FloatState,
    onOpenCategory: (categoryId: String, initiallyEmpty: Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenFloatingBall: () -> Unit,
    onOpenStorage: () -> Unit,
    onOpenResources: () -> Unit,
    onOpenAbout: () -> Unit,
    // No default: this is the layer's only size source, so an omitted modifier would collapse the
    // whole shell to 0x0. Requiring it makes that a compile error instead of a blank screen.
    modifier: Modifier,
) {
    HorizontalPager(
        state = pagerState,
        modifier = modifier
            // The shared-axis travel, driven from outside because this layer is not one of the two
            // destinations the host animates. It moves the same fraction of its own width that the
            // detail layer gives up, so the pair reads as one motion: the tabs are pushed aside
            // as the detail arrives, and slide back in exactly as far as the detail slides away.
            //
            // Read inside the layer block so a frame of the return repaints the layer rather than
            // recomposing three grids.
            .graphicsLayer {
                translationX = tabLayerOffsetFraction(reveal.floatValue) * size.width
            }
            .then(
                // A covered tab layer is out of the accessibility tree. The crossfade needed this
                // too, but for a stronger reason: it was keeping a *visible* page out of the tree so
                // the covered one could not be swiped to by mistake. Here the detail is opaque and on
                // top, so touches cannot reach the pager at all — this only stops a screen reader from
                // walking into 首页's grid while 关于 is the page the user is on.
                if (covered) Modifier.clearAndSetSemantics { } else Modifier,
            ),
        // The whole point of the pager over a crossfade: the neighbours stay alive, so a grid's
        // scroll offset and remembered image requests survive a swipe in either direction.
        beyondViewportPageCount = persistentPageCount,
    ) { page ->
        val screen: @Composable () -> Unit = {
        when (topLevelAt(page)) {
            TopLevelDestination.Home -> HomeScreen(
                container = container,
                chromeSlot = ChromeSlot.Tab(TopLevelDestination.Home),
                onOpenSettings = onOpenSettings,
                // Only the page the user is on, and only while no detail covers it, may animate:
                // the pager keeps all three composed, so this is what stops 首页's grid decoding
                // while the user sits on 设置.
                active = currentTab == TopLevelDestination.Home && !covered,
            )

            TopLevelDestination.Categories -> CategoriesScreen(
                container = container,
                onOpenCategory = onOpenCategory,
                onOpenSettings = onOpenSettings,
                // 与 首页 同一条理由：三页始终 composed，只有用户正看着的这一页（且没有被详情盖住）
                // 才允许分类头像播动图，否则停设置页时这里仍在解码。
                active = currentTab == TopLevelDestination.Categories && !covered,
            )

            TopLevelDestination.Settings -> SettingsScreen(
                container = container,
                // Only the tab the user is on may measure: the pager keeps all three composed, and
                // a total measured on first launch would describe a library that has changed since.
                active = currentTab == TopLevelDestination.Settings && !covered,
                onOpenAppearance = onOpenAppearance,
                onOpenFloatingBall = onOpenFloatingBall,
                onOpenStorage = onOpenStorage,
                onOpenResources = onOpenResources,
                onOpenAbout = onOpenAbout,
            )

            // `topLevelAt` returns null only for a page past the end of the enum, which pageCount
            // rules out. Rendering nothing is the safe reading of a state that cannot happen.
            null -> Unit
            }
        }
        // 淡入 is a property of how a page is *drawn*, never of whether it is kept: turning the
        // animation off must not dispose anything, or a grid would lose its scroll offset and replay
        // every entrance animation.
        //
        // The layer is installed only when it can change anything. A `graphicsLayer` block is a
        // draw-phase read of the pager's position, so leaving one in place in 滑动 mode invalidated it
        // on every scroll frame and re-drew the whole grid page to produce a constant 1f. On a screen
        // of bitmaps that is the difference between a drag that tracks the finger and one that does
        // not — the same complaint as the tap handling, arriving from the other direction.
        if (transition == TabTransition.FADE) {
            Box(
                Modifier.graphicsLayer {
                    val position = pagerState.currentPage + pagerState.currentPageOffsetFraction
                    alpha = tabPageAlpha(position, page, transition)
                },
            ) { screen() }
        } else {
            screen()
        }
    }
}

/**
 * 淡入 — how opaque one page of the tab pager is, given where the pager currently sits.
 *
 * A crossfade is the linear complement of a page's distance from the snap position: the page the
 * pager is on is fully opaque, the page one step away is fully transparent, and half way between
 * the two both sit at half — which is what makes them exchange, rather than one dimming under the
 * other. Reading it as a *distance* rather than as a direction is what lets the same expression
 * serve a finger-driven swipe and a tapped bar item: the pager's scroll position is the one
 * continuous value either way, so the fade is correct during the drag and after it.
 *
 * SLIDE is not a different formula but the absence of one, and that is its honest shape: 滑动 means
 * the page is at full strength the whole time it travels. Fading the outgoing page during a
 * slide is M3's top-level pattern, which M3 rules out for exactly this case — a slide already
 * says the pages are swipable, and dimming as well says the two things at once.
 *
 * Takes the continuous position rather than a PagerState so it can be tested without a pager, and
 * so the one piece of arithmetic that can be off by a fraction stays out of the draw path.
 */
internal fun tabPageAlpha(scrollPosition: Float, page: Int, transition: TabTransition): Float {
    if (transition == TabTransition.SLIDE) return 1f
    val distance = kotlin.math.abs(page - scrollPosition)
    return 1f - distance.coerceIn(0f, 1f)
}

/**
 * Whether the persistent tab layer must remain hidden from the user.
 *
 * A back request changes the current back-stack entry before the outgoing page has finished its
 * exit animation, so the tabs stay covered until the detail is no longer on screen at all. The
 * layer's own travel no longer decides this: the layer is back in place before the return has
 * finished, and the page that is arriving is the one that is on screen.
 */
internal fun tabsAreCovered(
    detailPushed: Boolean,
    detailVisible: Boolean,
): Boolean = detailPushed || detailVisible

// I have nothing but my burger and I want nothing more

// ---------------------------------------------------------------------------------------------
// 底栏 — floating or fixed.
//
// One component, two shapes, and the choice is a real one rather than a decoration. FIXED is the
// platform bar: full width, flush with the bottom edge, furniture bolted to the window. FLOATING
// pulls the same items in off the edges onto a rounded card, which on a sticker grid is worth more
// than it looks — a full-width opaque bar hides the bottom row of stickers on a short screen, and
// this app's grids are the content.
//
// The nav-bar inset is the fiddly part. NavigationBar normally pads itself for the system gesture
// bar; when it is inset into a card, that padding is re-asked of the card instead, so the items sit
// optically centred in the card rather than pushed up by an inset that no longer describes anything.
// Passing zero insets to the bar and letting the wrapper's padding do the work is what keeps the two
// from being added together.
// ---------------------------------------------------------------------------------------------

/**
 * The bottom bar, and the selection bar that can stand in for it.
 *
 * The bar belongs to the tabs, so it is uncovered as far as the return has come: during a
 * predictive back gesture that is exactly as far as the finger, and the bar arrives with the page
 * it belongs to instead of after it. Its height is part of the Scaffold's content padding, so the
 * reveal has to be a height as well as an opacity — a bar that is on screen and a bar that is not
 * are two different layouts, and changing between them in one frame would resize every grid while
 * the page is moving.
 *
 * The selection bar is the exception: it is not navigation, and a grid you cannot act on is a dead
 * end, so entering selection on a detail brings the actions up even while the bar is away. It
 * belongs to the screen doing the selecting rather than to the tabs, so it leaves with that screen:
 * a gesture back fades it out with the page.
 *
 * The two are drawn one over the other rather than swapped, because they do not have the same
 * height: the floating bar's card sits in a padded box, so swapping would change the height of the
 * slot — and with it the padding under every grid — for as long as the selection lasted.
 */
@Composable
private fun AppBottomBarSlot(
    style: BottomBarStyle,
    currentTab: TopLevelDestination,
    onSelect: (TopLevelDestination) -> Unit,
    selectionActions: SelectionActions?,
    reveal: FloatState,
    gestureProgress: FloatState,
) {
    // The actions of the selection that is showing, kept so the bar can finish leaving. The
    // selection is over the moment the actions go, and an exit with nothing left to animate would
    // take the bar with it rather than let it shrink away.
    var shownActions by remember { mutableStateOf<SelectionActions?>(null) }
    LaunchedEffect(selectionActions) {
        if (selectionActions != null) shownActions = selectionActions
    }

    Box(Modifier.fillMaxWidth()) {
        // The app's own bar. Its height is the bar's own height times the reveal, so the Scaffold's
        // content padding follows the bar out of the way, and it is invisible while the selection
        // bar stands in for it.
        Box(
            Modifier
                .revealHeight(reveal)
                .graphicsLayer {
                    alpha = reveal.floatValue * if (selectionActions != null) 0f else 1f
                },
        ) {
            AppBottomBar(
                style = style,
                currentTab = currentTab,
                onSelect = onSelect,
            )
        }
        AnimatedVisibility(
            visible = selectionActions != null,
            enter = expandVertically(
                animationSpec = motionTween(DURATION_MEDIUM2_MS),
                expandFrom = Alignment.Bottom,
            ) + slideInVertically(
                animationSpec = motionTween(DURATION_MEDIUM2_MS),
            ) { height -> height } + fadeIn(motionTween(DURATION_MEDIUM2_MS)),
            exit = shrinkVertically(
                animationSpec = motionTween(DURATION_SHORT4_MS),
                shrinkTowards = Alignment.Bottom,
            ) + slideOutVertically(
                animationSpec = motionTween(DURATION_SHORT4_MS),
            ) { height -> height } + fadeOut(motionTween(DURATION_SHORT4_MS)),
        ) {
            val actions = shownActions
            if (actions != null) {
                SelectionActionsBar(
                    onTags = actions.onTags,
                    onCategory = actions.onCategory,
                    onLoad = actions.onLoad,
                    onMore = actions.onMore,
                    modifier = Modifier.graphicsLayer {
                        alpha = 1f - gestureProgress.floatValue
                    },
                )
            }
        }
    }
}

/**
 * The wide-window rail.
 *
 * The rail hides with the bar, on the same reasoning: at 600dp it is the *only* way back to another
 * top-level destination, so leaving it up would be the one layout where a second-level page kept a
 * visible way sideways out of itself. Its width is part of the row's layout, so it is revealed
 * rather than added and removed — the destination changes width with it, instead of changing width
 * in the middle of a push or a pop.
 */
@Composable
private fun AppNavigationRailSlot(
    style: BottomBarStyle,
    currentTab: TopLevelDestination,
    onSelect: (TopLevelDestination) -> Unit,
    reveal: FloatState,
) {
    Box(
        Modifier
            .revealWidth(reveal)
            .graphicsLayer { alpha = reveal.floatValue },
    ) {
        AppNavigationRail(
            style = style,
            currentTab = currentTab,
            onSelect = onSelect,
        )
    }
}

/**
 * A modifier that shows only [fraction] of its child's height, uncovering it from the bottom.
 *
 * The bar's height is part of the Scaffold's content padding, so the bar cannot simply fade: a bar
 * that is on screen and a bar that is not are two different layouts. Revealing the bar by its
 * height as well as its opacity is what lets it arrive *with* the page it belongs to instead of
 * after it — and, during a predictive back gesture, with the finger.
 *
 * The fraction is a [FloatState] read inside the layout block, not a Float read in composition:
 * the value changes every frame of the motion, and reading it here invalidates layout instead of
 * recomposing this slot — and with it the bar — on each of those frames.
 */
private fun Modifier.revealHeight(fraction: FloatState): Modifier = this
    .clipToBounds()
    .layout { measurable, constraints ->
        val placeable = measurable.measure(
            constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity),
        )
        val height = (placeable.height * fraction.floatValue.coerceIn(0f, 1f)).roundToInt()
        layout(placeable.width, height) {
            // The child keeps its own height and hangs off the bottom of the revealed strip, so the
            // bar is uncovered from the bottom up rather than squashed.
            placeable.place(0, height - placeable.height)
        }
    }

/**
 * A modifier that shows only [fraction] of its child's width, uncovering it from the start.
 *
 * The rail's width is part of the row's layout, so it has to be revealed rather than shown and
 * hidden: the destination beside it changes width as the rail goes.
 *
 * As with [revealHeight], the value is read in the layout block so a moving rail does not
 * recompose its slot on every frame.
 */
private fun Modifier.revealWidth(fraction: FloatState): Modifier = this
    .clipToBounds()
    .layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val width = (placeable.width * fraction.floatValue.coerceIn(0f, 1f)).roundToInt()
        layout(width, placeable.height) {
            placeable.place(0, 0)
        }
    }

/**
 * The navigation bar, in whichever of the two shapes 底栏 currently names.
 *
 * [FIXED] is the stock bar, untouched — a settings change must be able to leave the platform
 * component exactly as the platform ships it, or turning 悬浮 off would not really turn it off.
 */
@Composable
private fun AppBottomBar(
    style: BottomBarStyle,
    currentTab: TopLevelDestination,
    onSelect: (TopLevelDestination) -> Unit,
) {
    // Declared with the RowScope receiver the bar's own content slot takes, so the same lambda can be
    // handed to both branches of the `when` below. A receiver-less composable lambda would not
    // convert, and declaring it twice would let the two shapes drift apart.
    val items: @Composable RowScope.() -> Unit = {
        TopLevelDestination.entries.forEach { destination ->
            val selected = currentTab == destination
            NavigationBarItem(
                selected = selected,
                onClick = { onSelect(destination) },
                icon = tabIcon(destination, selected),
                label = { Text(stringResource(destination.labelRes)) },
            )
        }
    }

    when (style) {
        BottomBarStyle.FIXED -> NavigationBar(content = items)

        BottomBarStyle.FLOATING -> Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 6.dp,
            ) {
                NavigationBar(
                    // Transparent so the card's own tone is what shows; see the inset note above.
                    containerColor = Color.Transparent,
                    windowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
                    content = items,
                )
            }
        }
    }
}

/**
 * The wide-window rail, in the same two shapes as [AppBottomBar].
 *
 * It follows the setting rather than staying fixed because the two are the same decision seen from
 * two widths: a person who picked 悬浮 asked for the navigation to read as a layer over the content,
 * and a rail left flush against the window edge is the one layout where that reading would not hold.
 */
@Composable
private fun AppNavigationRail(
    style: BottomBarStyle,
    currentTab: TopLevelDestination,
    onSelect: (TopLevelDestination) -> Unit,
) {
    val items: @Composable ColumnScope.() -> Unit = {
        TopLevelDestination.entries.forEach { destination ->
            val selected = currentTab == destination
            NavigationRailItem(
                selected = selected,
                onClick = { onSelect(destination) },
                icon = tabIcon(destination, selected),
                label = { Text(stringResource(destination.labelRes)) },
            )
        }
    }

    when (style) {
        BottomBarStyle.FIXED -> NavigationRail(content = items)

        BottomBarStyle.FLOATING -> Box(
            Modifier
                .fillMaxHeight()
                .padding(horizontal = 8.dp, vertical = 12.dp)
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 6.dp,
            ) {
                NavigationRail(
                    containerColor = Color.Transparent,
                    content = items,
                )
            }
        }
    }
}

// I have nothing but my burger and I want nothing more

