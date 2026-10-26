package com.moemo.app.overlay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Whether the floating ball is currently docked half off a screen edge.
 *
 * Owned by the app container because the decision belongs to the service (it is the thing that
 * knows about the window, the timer and the screen edges), while the ball's opacity is drawn by
 * Compose content inside the ball's own window. The state object is the only thread between them.
 */
class OverlayBallState {

    /** True while docked: half the ball is outside the screen and it is drawn at 70% opacity. */
    var collapsed: Boolean by mutableStateOf(false)
}
