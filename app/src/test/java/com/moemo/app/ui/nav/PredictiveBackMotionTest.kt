package com.moemo.app.ui.nav

import androidx.navigationevent.NavigationEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 预测返回 — the shell's half of the return.
 *
 * The host animates the two destinations and Navigation Compose seeks that transition with the
 * gesture's progress. The tab layer, the bottom bar and the rail are not destinations, so nothing
 * moves them unless the shell does it from the same number — and the numbers here are what make
 * that possible without a device: which way the return travels, how far the layer is displaced
 * while it is covered, and how long the rest of the return takes.
 *
 * The property that matters in each case is the same one: the layer has to end up where the host
 * ends up, at the same time, in the same direction.
 */
class PredictiveBackMotionTest {

    /**
     * The direction the return travels, which is the direction the gesture implies.
     *
     * A gesture from the right edge drags the page leftwards, so the return travels left; a gesture
     * from the left edge travels right. The arrow button has no edge and travels the way a return
     * has always travelled.
     */
    @Test
    fun `the return travels the way the edge implies`() {
        assertTrue(returnTravelsRight(NavigationEvent.EDGE_LEFT))
        assertFalse(returnTravelsRight(NavigationEvent.EDGE_RIGHT))
        assertTrue(returnTravelsRight(NavigationEvent.EDGE_NONE))
    }

    /**
     * The screen underneath comes back from the side the return left, so that the page leaving and
     * the page arriving travel together. One arriving from the left while the other leaves to the
     * left would read as two pages crossing rather than as one movement.
     */
    @Test
    fun `the screen underneath comes back from the side the return left`() {
        assertFalse(returnComesFromRight(NavigationEvent.EDGE_LEFT))
        assertTrue(returnComesFromRight(NavigationEvent.EDGE_RIGHT))
        assertFalse(returnComesFromRight(NavigationEvent.EDGE_NONE))
    }

    /**
     * While a detail covers the tabs, the layer sits pushed aside by the same third of the screen
     * the host's shared-axis transition gives up — so the pair reads as one movement rather than
     * two.
     */
    @Test
    fun `a covered layer is pushed aside by the shared-axis distance`() {
        val covered = tabLayerOffsetFraction(returnFraction = 0f, edge = NavigationEvent.EDGE_LEFT)
        assertEquals(-1f / SHARED_AXIS_EXIT_DIVISOR, covered, 0.001f)
    }

    /**
     * The layer comes back from the side the return came from: pushed to the left for a left-edge
     * return, to the right for a right-edge one. A return that came from the right and a layer
     * that slid in from the left would be two motions rather than one.
     */
    @Test
    fun `the layer comes back from the side the return came from`() {
        assertTrue(tabLayerOffsetFraction(0f, NavigationEvent.EDGE_LEFT) < 0f)
        assertTrue(tabLayerOffsetFraction(0f, NavigationEvent.EDGE_RIGHT) > 0f)
    }

    /**
     * The return's end state is the layer's resting place: nothing left of the travel, whichever
     * way the return went.
     */
    @Test
    fun `the layer is in place once the return is over`() {
        assertEquals(0f, tabLayerOffsetFraction(1f, NavigationEvent.EDGE_LEFT), 0.001f)
        assertEquals(0f, tabLayerOffsetFraction(1f, NavigationEvent.EDGE_RIGHT), 0.001f)
    }

    /**
     * The layer travels steadily: half way through the return it is half way back. A layer that
     * jumped would not read as the reverse of the push that covered it.
     */
    @Test
    fun `the layer is half way back half way through the return`() {
        val covered = tabLayerOffsetFraction(0f, NavigationEvent.EDGE_LEFT)
        val half = tabLayerOffsetFraction(0.5f, NavigationEvent.EDGE_LEFT)
        assertEquals(covered / 2f, half, 0.001f)
    }

    /**
     * The rest of the return takes the fraction of the transition's whole duration that is left.
     *
     * This is the host's own rule — the fraction it has left is played over the fraction of the
     * time it has left — and the layer has to be given the same number, or it would still be
     * travelling when the page above it had stopped.
     */
    @Test
    fun `the rest of the return takes the fraction of the duration that is left`() {
        assertEquals(0, settleDurationMillis(0f))
        assertEquals(150, settleDurationMillis(0.5f))
        assertEquals(300, settleDurationMillis(1f))
    }

    /** A fraction outside the range is clamped rather than played out as a negative or endless wait. */
    @Test
    fun `the settle duration is clamped to the range of a transition`() {
        assertEquals(0, settleDurationMillis(-0.5f))
        assertEquals(300, settleDurationMillis(1.5f))
    }
}
