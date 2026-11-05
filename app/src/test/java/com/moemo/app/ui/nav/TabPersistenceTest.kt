package com.moemo.app.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule behind keeping every top-level destination composed.
 *
 * The regression this guards is the one that made the category strip and the settings rows
 * re-animate on every tab switch: routing tab changes through the navigation graph with
 * `popUpTo(start) { saveState = true } + restoreState = true`. `saveState` destroys the popped
 * `NavBackStackEntry` — it saves only enough to restore a scroll position — so the screen's
 * `ViewModel`, its `remember`ed animation state and its composed children were all rebuilt from
 * scratch on each switch, and every entrance animation in the app replayed.
 *
 * The fix moved tab switching out of the graph entirely — the tabs are pages of a pager in [AppRoot]
 * — so the invariants worth locking down are that a tab is plain UI state representable without a
 * navigation entry, that the pager holds every page rather than just the visible one, and that a
 * pushed sub-page is counted as covering the tabs.
 */
class TabPersistenceTest {

    /** Tabs are the enum the shell switches on — no back stack, so nothing can be popped away. */
    @Test
    fun `every tab is addressable without a navigation entry`() {
        assertEquals(3, TopLevelDestination.entries.size)
        assertEquals(listOf(0, 1, 2), TopLevelDestination.entries.map { it.tabIndex })
    }

    /**
     * A tab's `route` is kept only so the enum can describe itself (its icons and label); nothing
     * navigates to it any more. Asserting the sentinel is not one of them keeps the graph's actual
     * routes — the empty tabs host plus the details — distinct from the tabs.
     */
    @Test
    fun `the sentinel is not one of the tab routes`() {
        val routes = TopLevelDestination.entries.map { it.route }
        assertEquals(3, routes.size)
        assertTrue(routes.none { it == TabsRoute })
    }

    /**
     * A page *is* a tab: page `n` is `tabIndex == n`, so the pager, the bottom bar and the chrome
     * slot cannot disagree about which destination is on screen.
     *
     * Asserted over the whole enum rather than as three spot checks, because the mapping is the thing
     * being relied on and it is defined by the enum's own order — adding a destination in the middle
     * has to keep it true without touching [topLevelAt].
     */
    @Test
    fun `every page is its tab and every tab is a page`() {
        TopLevelDestination.entries.forEach { tab ->
            assertEquals("page ${tab.tabIndex} must be ${tab.name}", tab, topLevelAt(tab.tabIndex))
        }
    }

    /** A page past either end has no tab, which is what lets the pager's content degrade to nothing. */
    @Test
    fun `a page outside the enum has no tab`() {
        assertNull(topLevelAt(-1))
        assertNull(topLevelAt(TopLevelDestination.entries.size))
    }

    /**
     * The pager keeps the pages outside the viewport composed — which is the whole of the guarantee
     * this file is about, and the reason it is expressed relative to the number of tabs rather than
     * as a constant.
     *
     * A `HorizontalPager` composes only what it shows by default. That is fine for most apps and
     * wrong for this one: a disposed tab comes back with its grid scrolled to the top, its remembered
     * Coil requests dropped and its entrance animations replayed, so every swipe would re-animate the
     * app. A fourth destination has to keep this true without anyone editing a number.
     */
    @Test
    fun `the pager keeps every other tab composed`() {
        assertEquals(TopLevelDestination.entries.size - 1, persistentPageCount)
        assertTrue(
            "beyondViewportPageCount must cover every non-visible tab",
            persistentPageCount >= TopLevelDestination.entries.size - 1,
        )
    }

    /**
     * The chrome slot is what keeps two screens' selections apart now that both are alive: the bar
     * reports the slot of whichever screen is actually on top, and a hidden tab's entry survives.
     */
    @Test
    fun `chrome slots are distinct per tab and for the detail layer`() {
        val home = ChromeSlot.Tab(TopLevelDestination.Home)
        val settings = ChromeSlot.Tab(TopLevelDestination.Settings)
        assertEquals(home, ChromeSlot.Tab(TopLevelDestination.Home))
        assertNotEquals(home as Any, settings as Any)
        assertNotEquals(home as Any, ChromeSlot.Detail as Any)
    }

    /**
     * A pushed page covers the tabs, and covering them means the top-level navigation goes away.
     *
     * 外观 and 悬浮球 are here because they are the second-level pages that came out of the
     * settings hub: leaving them out of this list would not break anything visibly — the bar would
     * simply keep drawing 首页 / 分类 / 设置 underneath a page that has already covered them, which is
     * exactly the state the shell is meant to be able to recognise. The same goes for a category
     * detail, 资源 and 关于.
     */
    @Test
    fun `every second-level page is counted as covering the tabs`() {
        listOf(
            CategoryDetailRoute::class,
            AppearanceRoute::class,
            FloatingBallRoute::class,
            StorageRoute::class,
            FontRoute::class,
            ResourcesRoute::class,
            AboutRoute::class,
        ).forEach { route ->
            assertTrue(
                "${route.simpleName} must hide the top-level navigation",
                COVERING_ROUTES.contains(route),
            )
        }
    }

    /**
     * And the sentinel must not be on that list: it *is* the "nothing is pushed" state, so counting
     * it would hide the bar on every screen.
     */
    @Test
    fun `the empty tabs sentinel does not cover the tabs`() {
        assertTrue(COVERING_ROUTES.none { it == TabsRoute::class })
    }
}
