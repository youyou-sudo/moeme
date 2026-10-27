package com.moemo.app.ui.nav

import com.moemo.app.data.repo.TabTransition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 选项卡动效 — the alpha ramp 淡入 is drawn with.
 *
 * The whole setting is this one function, so it is tested as arithmetic rather than through a pager:
 * a pager needs a device, and the property that matters here is that the fade is symmetric and
 * bounded — a page that is fully gone at rest, or that is transparent while it is the one on screen,
 * would both be invisible bugs in a screenshot and obvious here.
 */
class TabTransitionAlphaTest {

    /** At rest the pager is exactly on one page: that page is opaque and its neighbour is not. */
    @Test
    fun `at rest the current page is opaque and the next one is transparent`() {
        assertEquals(1f, tabPageAlpha(1f, page = 1, transition = TabTransition.FADE), 0.001f)
        assertEquals(0f, tabPageAlpha(1f, page = 2, transition = TabTransition.FADE), 0.001f)
        assertEquals(0f, tabPageAlpha(1f, page = 0, transition = TabTransition.FADE), 0.001f)
    }

    /**
     * Half way between two pages both sit at half — the crossfade that makes the pair exchange
     * rather than one fading out under the other.
     */
    @Test
    fun `half way between two pages both are half faded`() {
        assertEquals(0.5f, tabPageAlpha(1.5f, page = 1, transition = TabTransition.FADE), 0.001f)
        assertEquals(0.5f, tabPageAlpha(1.5f, page = 2, transition = TabTransition.FADE), 0.001f)
    }

    /**
     * The crossfade invariant: the two pages either side of the position always sum to one. That is
     * what makes them exchange rather than one dimming under the other — at any moment in the move
     * exactly one screen's worth of opacity is on display, wherever the drag happens to be.
     */
    @Test
    fun `the two pages either side of the position always sum to one`() {
        // Between a pair and only between a pair: with the pager resting on page 0, pages 1 and 2 are
        // both fully transparent, and summing *those* would be asking a question with no answer.
        for (left in 0..2) {
            for (step in 0..20) {
                val position = left + step * 0.05f
                val a = tabPageAlpha(position, page = left, transition = TabTransition.FADE)
                val b = tabPageAlpha(position, page = left + 1, transition = TabTransition.FADE)
                assertEquals(1f, a + b, 0.001f)
            }
        }
    }

    /**
     * Whichever way the drag runs, the page being left fades in the same shape as the one arriving.
     * This is what lets a single expression serve both directions; a ramp that only worked one way
     * round would make 首页 to 分类 fade and 分类 to 首页 not.
     */
    @Test
    fun `the fade is the same in both directions`() {
        // 0.25 of the way from page 1 towards page 2, and the same distance the other way round.
        val forward = tabPageAlpha(1.25f, page = 2, transition = TabTransition.FADE)
        val backward = tabPageAlpha(1.75f, page = 1, transition = TabTransition.FADE)
        assertEquals(forward, backward, 0.001f)
    }

    /** 滑动 is not a formula but the absence of one: the page is opaque the whole time it travels. */
    @Test
    fun `slide keeps every page fully opaque`() {
        for (step in 0..20) {
            val position = step * 0.1f
            for (page in 0..2) {
                assertEquals(1f, tabPageAlpha(position, page, TabTransition.SLIDE), 0.001f)
            }
        }
    }

    /**
     * A page far outside the fade range has to clamp to fully transparent rather than going negative,
     * which would throw at draw time rather than merely look wrong.
     */
    @Test
    fun `alpha never leaves the zero to one range`() {
        for (step in -12..20) {
            val position = step * 0.25f
            for (page in -2..5) {
                val alpha = tabPageAlpha(position, page, TabTransition.FADE)
                assert(alpha in 0f..1f) { "alpha $alpha at position $position page $page" }
            }
        }
    }

    /**
     * The current back-stack entry changes before an outgoing detail has finished leaving. The
     * persistent tabs must remain hidden until the detail is gone, otherwise the old page and the
     * new chrome overlap during a back.
     *
     * The layer's own travel no longer decides this: the layer is back in place before the return
     * has finished, and what is on screen by then is the page that is arriving.
     */
    @Test
    fun `tabs stay covered until the detail is gone`() {
        assertFalse(tabsAreCovered(detailPushed = false, detailVisible = false))
        assertTrue(tabsAreCovered(detailPushed = true, detailVisible = false))
        assertTrue(tabsAreCovered(detailPushed = false, detailVisible = true))
        assertTrue(tabsAreCovered(detailPushed = true, detailVisible = true))
    }
}
