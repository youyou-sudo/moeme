package com.moemo.app.overlay

/**
 * Which side of the screen a docked floating ball hangs off.
 *
 * Physical sides, not START/END: the ball's window is laid out in screen coordinates, and the
 * screen's left edge is the left edge even when the interface is RTL.
 */
internal enum class BallEdge { LEFT, RIGHT }

/**
 * How close to an edge the ball has to rest before it may be docked half out.
 *
 * Not zero, because the ball's default anchor sits 16 dp inside the screen; with a zero tolerance
 * the half-hidden state would only ever appear after the user had dragged the ball, which is the
 * behaviour this setting exists to avoid.
 */
internal const val BALL_EDGE_TOLERANCE_DP = 24

/** How long the ball has to stand untouched, with the window closed, before it docks. */
internal const val BALL_DOCK_DELAY_MS = 2_000L

/** Sub-pixel slack for comparing a position read back from the window with the screen bounds. */
internal const val BALL_EDGE_EPSILON_PX = 0.5f

/**
 * Material's minimum touch target: the ball's window never shrinks below this, however small the
 * ball is drawn. The two boxes only coincide at 48dp and above.
 */
internal const val BALL_TOUCH_TARGET_DP = 48

/** The window's side for a ball drawn at [ballSizeDp]: the ball's size, floored at the touch target. */
internal fun ballTouchTargetDp(ballSizeDp: Int): Int = ballSizeDp.coerceAtLeast(BALL_TOUCH_TARGET_DP)

/**
 * Transparent ring between the drawn ball and its window, per side, in pixels: none for a ball at
 * or above the touch target, half the difference for a smaller ball centred in the window.
 */
internal fun ballTouchInsetPx(ballSizePx: Float, touchTargetPx: Float): Float =
    ((touchTargetPx - ballSizePx) / 2f).coerceAtLeast(0f)

/**
 * Left position of a ball's window as it first appears: the drawn ball sits [marginPx] inside the
 * screen's right edge, with the window's transparent ring eating into that margin behind it.
 * Measuring on the drawn ball keeps a small one within [BALL_EDGE_TOLERANCE_DP] of the edge.
 */
internal fun initialBallWindowLeft(
    screenWidthPx: Int,
    touchTargetPx: Int,
    insetPx: Float,
    marginPx: Int,
): Float = screenWidthPx - touchTargetPx - marginPx + insetPx

/**
 * The edge [left] is docked to, or null when the ball is too far from both sides for a half-hide to
 * make sense. A ball parked in the middle of the screen is deliberately not a candidate: pulling it
 * to an edge by itself would move something the user placed on purpose.
 */
internal fun ballEdgeAt(
    left: Float,
    width: Float,
    screenLeft: Float,
    screenRight: Float,
    tolerance: Float,
): BallEdge? = when {
    left <= screenLeft + tolerance -> BallEdge.LEFT
    left + width >= screenRight - tolerance -> BallEdge.RIGHT
    else -> null
}

/** The side the ball is nearer to, used when a half-hidden ball is brought back on screen. */
internal fun nearestBallEdge(
    left: Float,
    width: Float,
    screenLeft: Float,
    screenRight: Float,
): BallEdge = if (left + width / 2f <= (screenLeft + screenRight) / 2f) BallEdge.LEFT else BallEdge.RIGHT

/**
 * Left position of a docked ball's window: exactly half of the window hangs outside the screen.
 *
 * [width] is the window — the touch target — and the ball is centred inside it, so half of the
 * window is also half of the drawn ball, whatever the size slider says.
 */
internal fun halfHiddenBallLeft(
    edge: BallEdge,
    width: Float,
    screenLeft: Float,
    screenRight: Float,
): Float = when (edge) {
    BallEdge.LEFT -> screenLeft - width / 2f
    BallEdge.RIGHT -> screenRight - width / 2f
}

/** Left position of a fully visible ball, flush against its edge. */
internal fun fullyVisibleBallLeft(
    edge: BallEdge,
    width: Float,
    screenLeft: Float,
    screenRight: Float,
): Float = when (edge) {
    BallEdge.LEFT -> screenLeft
    BallEdge.RIGHT -> screenRight - width
}

// I have nothing but my burger and I want nothing more
