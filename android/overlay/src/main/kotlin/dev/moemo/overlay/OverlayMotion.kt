package dev.moemo.overlay

/**
 * The panel's motion constants, in one place: the tuning round changes these
 * values only. The ball's own values stay in BallView (they are approved
 * final).
 */
object OverlayMotion {
    /** The ball's spring family, shared by the panel. */
    const val DAMPING = 0.8f
    const val STIFFNESS = 380f

    const val OPEN_MS = 200L
    const val CLOSE_MS = 160L
    const val RISE_DP = 10f
    const val SCALE_FROM = 0.92f

    const val PANEL_W_DP = 320f
    const val PANEL_H_DP = 420f
    const val PANEL_MIN_W_DP = 240f
    const val GAP_DP = 8f
    const val CORNER_DP = 18f
    /** Outer transparent touch band around the panel border used for edge/corner resizing. */
    const val RESIZE_OUTER_BAND_DP = 16f
    /** Inner touch band extending slightly inside the visible panel border for ergonomic resizing. */
    const val RESIZE_INNER_BAND_DP = 12f
}
