package com.moemo.app.overlay

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.mutableStateOf

/**
 * UI state of the floating sticker window that outlives the window itself: the search query and the
 * grid scroll position.
 *
 * It lives on the app container, so closing and reopening the window — or even tearing the overlay
 * down and starting it again in the same process — restores what the user was looking at. The
 * window content reads and writes this holder instead of keeping its own `remember`ed state, and it
 * reuses the same [LazyGridState] so the scroll position comes back exactly where it was.
 *
 * There is no "selected tab" here any more. The window's grid is the whole library as one long
 * sectioned list: which section the user is on is simply where that scroll position is, so the
 * strip's plate is read from the grid rather than stored beside it.
 */
class OverlayWindowState {

    val queryState = mutableStateOf("")

    val gridState: LazyGridState = LazyGridState()

    /**
     * Whether the window should be on screen. The service flips this around the library's
     * show/hide calls, and the content animates between the two states. Hiding is deliberately
     * two-phase: this goes false first so the window can slide/fade out, and only after the exit
     * animation finishes does the service call the library's hide() and bring the ball back.
     */
    val open = mutableStateOf(false)
}
