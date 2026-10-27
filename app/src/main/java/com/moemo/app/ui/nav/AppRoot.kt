package com.moemo.app.ui.nav

import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import com.moemo.app.ui.components.selection.SelectionActionsBar
import com.moemo.app.ui.theme.DURATION_MEDIUM2_MS
import com.moemo.app.ui.theme.DURATION_SHORT4_MS
import com.moemo.app.ui.theme.EmphasizedAccelerateEasing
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
import kotlinx.coroutines.launch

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
    val snackbarHostState = remember { SnackbarHostState() }
    // The two shell settings the user can reshape while looking at the shell: whether the bar
    // floats, and whether a tab travels or crossfades. Read here, once, so the bar, the rail and the
    // pager cannot disagree about which of the two shapes is in force.
    val themeSettings by container.settings.theme.collectAsStateWithLifecycle(initialValue = ThemeSettings())
    val bottomBarStyle = themeSettings.bottomBarStyle
    val tabTransition = themeSettings.tabTransition
    val scope = rememberCoroutineScope()
    val messages = remember(snackbarHostState, scope) { MessageHost(snackbarHostState, scope) }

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

    // How far the covering screen has pushed the tabs aside: 0 in place, 1 fully covered.
    //
    // This is what makes a back gesture the reverse of the push that opened it. The host animates the
    // two destinations, and the tab layer is not one of them, so on the way back the detail slid out
    // over a tab layer standing perfectly still: half of every forward transition had no reverse, and
    // a back gesture committed to a slide with nothing to slide back in. Driving this from the same
    // shared-axis distances the host uses gives the pair one motion instead of two.
    // Start uncovered on a normal launch. The old initial value of 1f made the whole tab layer
    // slide in from the left on cold start even though no navigation had happened; when the first
    // state is already a restored detail, start covered instead.
    val tabCover = remember { Animatable(if (detailPushed) 1f else 0f) }
    // Leaving is short and accelerating, arriving is longer and decelerating — the host's own
    // exit/enter pairing, so the two layers agree on when they move rather than merely on where they
    // end up. Built here because `motionTween` is a composable function and `LaunchedEffect`'s block
    // is not one.
    val coverLeavingSpec = motionTween<Float>(DURATION_SHORT4_MS, easing = EmphasizedAccelerateEasing)
    val coverArrivingSpec = motionTween<Float>(DURATION_MEDIUM2_MS, easing = EmphasizedDecelerateEasing)
    LaunchedEffect(detailPushed) {
        tabCover.animateTo(
            targetValue = if (detailPushed) 1f else 0f,
            animationSpec = if (detailPushed) coverLeavingSpec else coverArrivingSpec,
        )
    }

    // Keep the tabs covered until all three parts of a return are complete: the destination is no
    // longer the detail, the outgoing detail has finished leaving the host, and the tab layer has
    // finished sliding back. Looking only at `currentBackStackEntry` exposes the old tabs (and the
    // top-level chrome) while the detail is still on screen.
    val tabsCovered by remember(detailPushed, detailVisible, tabCover) {
        derivedStateOf {
            tabsAreCovered(
                detailPushed = detailPushed,
                detailVisible = detailVisible,
                coverFraction = tabCover.value,
            )
        }
    }
    val selectionActions =
        if (tabsCovered) chrome.actionsFor(ChromeSlot.Detail) else chrome.actionsFor(ChromeSlot.Tab(currentTab))

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (!wide) {
                // The bar's height is part of the Scaffold's content padding. Removing or restoring
                // it in one frame would resize every grid while the page is moving, so its size and
                // opacity change together with the hierarchy transition.
                AnimatedVisibility(
                    visible = selectionActions != null || !tabsCovered,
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
                    when {
                        // Selection comes first: the actions belong to whichever screen is selecting,
                        // and they are not navigation, so they survive the bar being hidden.
                        selectionActions != null -> SelectionActionsBar(
                            onTags = selectionActions.onTags,
                            onCategory = selectionActions.onCategory,
                            onLoad = selectionActions.onLoad,
                            onMore = selectionActions.onMore,
                        )

                        else -> AppBottomBar(
                            style = bottomBarStyle,
                            currentTab = currentTab,
                            onSelect = selectTab,
                        )
                    }
                }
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
                // As with the bottom bar, the rail's width is part of the row's layout. Animating it
                // prevents the destination from changing width in the middle of a push or pop.
                AnimatedVisibility(
                    visible = !tabsCovered,
                    enter = expandHorizontally(
                        animationSpec = motionTween(DURATION_MEDIUM2_MS),
                        expandFrom = Alignment.Start,
                    ) + fadeIn(motionTween(DURATION_MEDIUM2_MS)),
                    exit = shrinkHorizontally(
                        animationSpec = motionTween(DURATION_SHORT4_MS),
                        shrinkTowards = Alignment.Start,
                    ) + fadeOut(motionTween(DURATION_SHORT4_MS)),
                ) {
                    AppNavigationRail(
                        style = bottomBarStyle,
                        currentTab = currentTab,
                        onSelect = selectTab,
                    )
                }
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
                    // cannot animate it, so [TabCover] does: the same shared-axis travel the empty
                    // [TabsRoute] destination would have had, in both directions.
                    SwipeableTabs(
                        container = container,
                        pagerState = pagerState,
                        transition = tabTransition,
                        covered = tabsCovered,
                        coverFraction = tabCover,
                        onOpenCategory = { categoryId, initiallyEmpty ->
                            navController.navigate(CategoryDetailRoute(categoryId, initiallyEmpty))
                        },
                        onOpenAppearance = { navController.navigate(AppearanceRoute) },
                        onOpenFloatingBall = { navController.navigate(FloatingBallRoute) },
                        onOpenResources = { navController.navigate(ResourcesRoute) },
                        onOpenAbout = { navController.navigate(AboutRoute) },
                        // The bar's space is this layer's business, because these three are the
                        // pages the bar belongs to: it is their bottom edge that moves as it leaves.
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(tabPadding),
                    )
                    NavHost(
                        navController = navController,
                        startDestination = TabsRoute,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(detailPadding),
                        enterTransition = { if (movesForward(isPop = false)) forwardEnter() else backwardEnter() },
                        exitTransition = { if (movesForward(isPop = false)) forwardExit() else backwardExit() },
                        popEnterTransition = { if (movesForward(isPop = true)) forwardEnter() else backwardEnter() },
                        popExitTransition = { if (movesForward(isPop = true)) forwardExit() else backwardExit() },
                        // Without these, Navigation Compose 2.10 uses its default predictive-back
                        // scale (to 70%). A gesture back would therefore look unlike an arrow back
                        // and leave the detail shrinking in the middle of the screen. Both gesture
                        // paths now use the same shared-axis return as the explicit back action.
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
                                    onBack = { navController.navigateUp() },
                                    chromeSlot = ChromeSlot.Detail,
                                )
                            }
                        }
                        composable<AppearanceRoute> {
                            DetailLayer {
                                AppearanceScreen(
                                    container = container,
                                    onOpenFont = { navController.navigate(FontRoute) },
                                    onBack = { navController.navigateUp() },
                                )
                            }
                        }
                        composable<FontRoute> {
                            DetailLayer {
                                FontScreen(
                                    container = container,
                                    onBack = { navController.navigateUp() },
                                )
                            }
                        }
                        composable<FloatingBallRoute> {
                            DetailLayer {
                                FloatingBallScreen(
                                    container = container,
                                    onBack = { navController.navigateUp() },
                                )
                            }
                        }
                        composable<ResourcesRoute> {
                            DetailLayer {
                                ResourcesScreen(
                                    container = container,
                                    onBack = { navController.navigateUp() },
                                )
                            }
                        }
                        composable<AboutRoute> {
                            DetailLayer { AboutScreen(onBack = { navController.navigateUp() }) }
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
    // How far the covering screen has pushed this layer aside: 0 in place, 1 fully covered.
    coverFraction: Animatable<Float, AnimationVector1D>,
    onOpenCategory: (categoryId: String, initiallyEmpty: Boolean) -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenFloatingBall: () -> Unit,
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
            // host's leaving page gives up, so the pair reads as one motion: the tabs are pushed aside
            // as the detail arrives, and slide back in exactly as far as the detail slides away.
            //
            // Read inside the layer block so a frame of the cover repaints the layer rather than
            // recomposing three grids.
            .graphicsLayer {
                translationX = -coverFraction.value * size.width / SHARED_AXIS_EXIT_DIVISOR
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
            )

            TopLevelDestination.Categories -> CategoriesScreen(
                container = container,
                onOpenCategory = onOpenCategory,
            )

            TopLevelDestination.Settings -> SettingsScreen(
                container = container,
                onOpenAppearance = onOpenAppearance,
                onOpenFloatingBall = onOpenFloatingBall,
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
 * exit animation. The tabs therefore stay covered until the detail is no longer visible and their
 * own shared-axis return has reached its resting position.
 */
internal fun tabsAreCovered(
    detailPushed: Boolean,
    detailVisible: Boolean,
    coverFraction: Float,
): Boolean = detailPushed || detailVisible || coverFraction > 0f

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
