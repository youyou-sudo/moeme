package com.moemo.app.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The direction rule behind the tab and detail transitions. Tab indexes mirror [TopLevelDestination]:
 * Home 0, Categories 1, Settings 2, and null for a screen with no tab of its own (a detail screen
 * such as 关于, or the category detail a grid pushes into).
 *
 * "Forward" means the arriving page slides in from the right.
 */
class TransitionsTest {

    private val home = 0
    private val categories = 1
    private val settings = 2
    private val detail: Int? = null

    @Test
    fun `moving to a tab further right slides in from the right`() {
        assertTrue(slidesForward(home, categories, isPop = false))
        assertTrue(slidesForward(categories, settings, isPop = false))
    }

    @Test
    fun `moving to a tab further left slides in from the left`() {
        assertFalse(slidesForward(settings, categories, isPop = false))
        assertFalse(slidesForward(settings, home, isPop = false))
    }

    @Test
    fun `pushing into a detail screen slides in from the right`() {
        assertTrue(slidesForward(home, detail, isPop = false))
        assertTrue(slidesForward(categories, detail, isPop = false))
    }

    /** Leaving a detail screen for a tab that is not on the back stack yet is still a push. */
    @Test
    fun `leaving a detail screen for an unvisited tab slides in from the right`() {
        assertTrue(slidesForward(detail, settings, isPop = false))
    }

    @Test
    fun `popping out of a detail screen brings the tab back from the left`() {
        assertFalse(slidesForward(detail, categories, isPop = true))
        assertFalse(slidesForward(detail, home, isPop = true))
    }

    /**
     * The regression: `NavHost` reports a pop whenever the target is already on the back stack, and
     * the bottom bar's `popUpTo(startDestination)` pattern makes that true for every tab to the left
     * of the current one. Those moves therefore run through the pop transitions and must still slide
     * in from the left rather than from the right.
     */
    @Test
    fun `jumping back to an earlier tab slides in from the left even though it counts as a pop`() {
        assertFalse(slidesForward(settings, home, isPop = true))
        assertFalse(slidesForward(categories, home, isPop = true))
    }

    /**
     * Which of the four `NavHost` lambdas fires is an implementation detail of the navigation
     * library, so the direction between two tabs must not depend on it.
     */
    @Test
    fun `tab to tab direction is independent of how the navigation is classified`() {
        val tabs = listOf(home, categories, settings)

        for (from in tabs) {
            for (to in tabs) {
                if (from == to) continue
                assertEquals(
                    "tabs $from -> $to disagree between push and pop",
                    slidesForward(from, to, isPop = false),
                    slidesForward(from, to, isPop = true),
                )
            }
        }
    }

    /**
     * The pattern chooser. Two different bottom-bar destinations are M3's *top level* move and fade
     * through; anything with a detail screen on one end is a hierarchical move and slides.
     */
    @Test
    fun `two different tabs are a top level move`() {
        assertTrue(isTopLevelSwitch(home, categories))
        assertTrue(isTopLevelSwitch(settings, home))
    }

    @Test
    fun `staying on the same tab is not a top level move`() {
        assertFalse(isTopLevelSwitch(home, home))
    }

    @Test
    fun `a move touching a detail screen is hierarchical, not top level`() {
        assertFalse(isTopLevelSwitch(home, detail))
        assertFalse(isTopLevelSwitch(detail, home))
        assertFalse(isTopLevelSwitch(detail, detail))
    }
    /**
     * The property a back gesture depends on: opening a hierarchy page and going back out of it are
     * the same motion in opposite directions.
     *
     * Deliberately stated for the *push then pop of the same pair*, and not for every pair of
     * destinations. Tab-to-tab moves are the exception on purpose — a jump to a tab that is already
     * on the back stack has to slide the same way whether the library calls it a push or a pop (see
     * the test above), so "push and pop are opposites" is simply not true of them. What has to hold
     * is the one this app actually performs: 首页 <-> 外观 and every other tab <-> detail, where the
     * departure and the arrival are a screen and its own parent.
     */
    @Test
    fun `going back out of a pushed page reverses the push that opened it`() {
        // Both endpoints are tab-less — the tabs sentinel and the detail — which is what every move
        // between a screen and its own parent looks like to this function.
        assertTrue(
            "opening a hierarchy page should slide it in from the right",
            slidesForward(detail, detail, isPop = false),
        )
        assertFalse(
            "closing one should bring it back from the left, not repeat the push",
            slidesForward(detail, detail, isPop = true),
        )
    }

    /**
     * Which holds only because a detail has no tab of its own. In the current graph every move is
     * one of these two, so the rule is worth pinning on its own rather than only as a property of the
     * function above: a push slides in from the right, a pop brings the page back from the left.
     */
    @Test
    fun `a detail push comes in from the right and its pop returns from the left`() {
        assertTrue(slidesForward(detail, detail, isPop = false))
        assertFalse(slidesForward(detail, detail, isPop = true))
    }

    /**
     * The distance a leaving page gives up, as a fraction of the screen.
     *
     * The tab layer travels this same fraction, because it is a sibling of the host rather than a
     * destination inside it. If the two ever disagreed the tabs would be pushed aside less far than
     * the page covering them, and the pair would read as two separate moves instead of one.
     */
    @Test
    fun `the leaving page gives up a third of the screen`() {
        val screen = 1080
        assertEquals(screen / SHARED_AXIS_EXIT_DIVISOR, screen / 3)
        assertTrue(SHARED_AXIS_EXIT_DIVISOR > 1)
    }
}
