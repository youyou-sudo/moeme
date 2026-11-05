package com.moemo.app.overlay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * What the floating ball is doing right now that its stored settings do not say.
 *
 * Owned by the app container because it is the only thread between the code that decides and the
 * Compose content inside the ball's own window: the service knows about the window, the timer and
 * the screen edges, and the settings slider knows about a drag whose size and corner are not
 * written yet.
 * Nothing here survives the process — the settings store is still the source of truth.
 */
class OverlayBallState {

    /** True while docked: half the ball is outside the screen and it is drawn at 70% opacity. */
    var collapsed: Boolean by mutableStateOf(false)

    /**
     * The size in dp the ball is being dragged to, while the settings slider is under the finger,
     * or null when nothing is being previewed.
     *
     * The slider publishes every step here instead of writing the setting: the store round-trip
     * between the finger and the overlay is what made the ball resize only when it was let go.
     * The setting itself is still written once, on release.
     */
    var previewSizeDp: Float? by mutableStateOf(null)

    /**
     * The corner percentage the slider is dragging to, in the same units as the setting: 0 is a
     * square corner, 100 is a circle. Drawn against the size being previewed, so the shape the
     * user is dragging towards is exactly the shape the ball will keep at that size.
     */
    var previewCornerPercent: Float? by mutableStateOf(null)

    /**
     * The size the ball is drawn at: the live preview while a drag is in flight, the stored setting
     * otherwise. Kept here so the precedence lives in one place rather than at every call site.
     */
    fun drawnSizeDp(storedSizeDp: Int): Float = previewSizeDp ?: storedSizeDp.toFloat()

    /** The corner percentage to draw with: the live preview while a drag is in flight, else the setting. */
    fun drawnCornerPercent(storedPercent: Int): Float =
        previewCornerPercent ?: storedPercent.toFloat()
}

// I have nothing but my burger and I want nothing more
