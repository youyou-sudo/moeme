package com.moemo.app.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The docking rule on 设置 → 悬浮球: a ball resting against the left or right screen edge is shown
 * half outside it, tapping brings the whole ball back, and the ball only docks again while the
 * floating window is closed.
 *
 * The geometry is separated from the window plumbing because "half hidden" has to mean exactly half
 * of the current ball — not a fixed number of pixels that stops being half as soon as the size
 * slider moves — and because a ball parked in the middle of the screen must never be dragged to an
 * edge behind the user's back.
 */
class OverlayBallEdgeTest {

    private val screenLeft = 0f
    private val screenRight = 1080f
    private val ballWidth = 160f

    /** A ball flush against either side is a docking candidate. */
    @Test
    fun `a ball resting flush against either side is docked`() {
        assertEquals(BallEdge.LEFT, edge(0f))
        assertEquals(BallEdge.RIGHT, edge(screenRight - ballWidth))
    }

    /**
     * The default anchor sits 16 dp inside the screen. If that did not count as the edge, the
     * half-hide would never happen until the user had dragged the ball, which defeats the setting.
     */
    @Test
    fun `the default margin still counts as the edge`() {
        val marginPx = 16f * 3f
        assertEquals(BallEdge.RIGHT, edge(screenRight - ballWidth - marginPx))
    }

    /** A ball in the middle was put there on purpose; docking must not move it. */
    @Test
    fun `a ball in the middle is never docked`() {
        assertNull(edge(screenRight / 2f - ballWidth / 2f))
    }

    /** Half hidden is half the current ball, so the slider cannot change how much is tucked away. */
    @Test
    fun `a docked ball has exactly half of itself outside the screen`() {
        assertEquals(-ballWidth / 2f, halfHiddenLeft(BallEdge.LEFT), 0.01f)
        assertEquals(screenRight - ballWidth / 2f, halfHiddenLeft(BallEdge.RIGHT), 0.01f)
        assertEquals(ballWidth / 2f, screenRight - halfHiddenLeft(BallEdge.RIGHT), 0.01f)
    }

    /** Tapping restores the whole ball, with its edge still against the screen. */
    @Test
    fun `a fully visible ball is flush with its edge`() {
        assertEquals(screenLeft, fullyVisibleLeft(BallEdge.LEFT), 0.01f)
        assertEquals(screenRight - ballWidth, fullyVisibleLeft(BallEdge.RIGHT), 0.01f)
    }

    /** Which edge to restore to is read from the half-hidden ball's own position. */
    @Test
    fun `the nearest edge is the one the ball is coming back from`() {
        assertEquals(BallEdge.LEFT, nearestEdge(x = -ballWidth / 2f))
        assertEquals(BallEdge.RIGHT, nearestEdge(x = screenRight - ballWidth / 2f))
        assertEquals(BallEdge.LEFT, nearestEdge(x = 10f))
        assertEquals(BallEdge.RIGHT, nearestEdge(x = screenRight - ballWidth - 10f))
    }

    private fun edge(left: Float) = ballEdgeAt(
        left = left,
        width = ballWidth,
        screenLeft = screenLeft,
        screenRight = screenRight,
        tolerance = BALL_EDGE_TOLERANCE_DP * 3f,
    )

    private fun halfHiddenLeft(edge: BallEdge) =
        halfHiddenBallLeft(edge, ballWidth, screenLeft, screenRight)

    private fun fullyVisibleLeft(edge: BallEdge) =
        fullyVisibleBallLeft(edge, ballWidth, screenLeft, screenRight)

    private fun nearestEdge(x: Float) = nearestBallEdge(x, ballWidth, screenLeft, screenRight)
}
