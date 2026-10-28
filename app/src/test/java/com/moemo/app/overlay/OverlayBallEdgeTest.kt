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

    /** The smallest ball and the 48dp window it sits in, at 3x. */
    private val smallBall = 72f
    private val touchWindow = 144f
    private val smallBallInset get() = ballTouchInsetPx(smallBall, touchWindow)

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

    /** The window keeps Material's 48dp touch target; at 48dp and above it is the ball's own size. */
    @Test
    fun `the window keeps a 48dp touch target and catches up with the ball at that size`() {
        assertEquals(48, ballTouchTargetDp(24))
        assertEquals(48, ballTouchTargetDp(47))
        assertEquals(48, ballTouchTargetDp(48))
        assertEquals(72, ballTouchTargetDp(72))
    }

    /** A smaller ball still hides exactly half of itself when docked: it is centred in the window. */
    @Test
    fun `a small ball in a larger window still docks exactly half of itself`() {
        assertEquals(36f, smallBallInset, 0.01f)
        for (edge in listOf(BallEdge.LEFT, BallEdge.RIGHT)) {
            val ballLeft = halfHiddenBallLeft(edge, touchWindow, screenLeft, screenRight) + smallBallInset
            val hidden = when (edge) {
                BallEdge.LEFT -> screenLeft - ballLeft
                BallEdge.RIGHT -> ballLeft + smallBall - screenRight
            }
            assertEquals(edge.name, smallBall / 2f, hidden, 0.01f)
        }
    }

    /** Tapping restores the drawn ball, not the transparent window around it, flush with the edge. */
    @Test
    fun `a restored small ball is flush with its edge`() {
        val left = fullyVisibleBallLeft(BallEdge.LEFT, smallBall, screenLeft, screenRight) - smallBallInset
        assertEquals(screenLeft, left + smallBallInset, 0.01f)
        val right = fullyVisibleBallLeft(BallEdge.RIGHT, smallBall, screenLeft, screenRight) - smallBallInset
        assertEquals(screenRight, right + smallBallInset + smallBall, 0.01f)
    }

    /**
     * A freshly placed small ball still reads as at the edge: the 16dp margin is measured on the
     * drawn ball, so the idle countdown docks it instead of leaving it outside the 24dp tolerance.
     */
    @Test
    fun `a freshly placed small ball still counts as docked`() {
        val marginPx = 16 * 3 // 16dp at 3x
        val windowLeft = initialBallWindowLeft(
            screenWidthPx = screenRight.toInt(),
            touchTargetPx = touchWindow.toInt(),
            insetPx = smallBallInset,
            marginPx = marginPx,
        )
        assertEquals(screenRight - marginPx, windowLeft + touchWindow - smallBallInset, 0.01f)
        assertEquals(BallEdge.RIGHT, edge(windowLeft + smallBallInset, smallBall))
    }

    private fun edge(left: Float, width: Float = ballWidth) = ballEdgeAt(
        left = left,
        width = width,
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
