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

/** Left position of a docked ball: exactly half of it hangs outside the screen. */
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
