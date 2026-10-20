package com.moemo.app.overlay

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.mutableStateOf
import com.moemo.app.ui.components.ALL_STICKERS_ID
import com.moemo.app.ui.components.selection.SelectionState

/**
 * UI state of the floating sticker window that outlives the window itself: the search query, the
 * category tab, the multi-select selection and the grid scroll position.
 *
 * It lives on the app container, so closing and reopening the window — or even tearing the overlay
 * down and starting it again in the same process — restores what the user was looking at. The
 * window content reads and writes this holder instead of keeping its own `remember`ed state, and it
 * reuses the same [LazyGridState] so the scroll position comes back exactly where it was.
 */
class OverlayWindowState {

    val queryState = mutableStateOf("")

    /**
     * The category tab the grid is filtered by: [ALL_STICKERS_ID] until the user picks another, a
     * category id, or the uncategorized bucket. Read through the same strip the home screen uses.
     */
    val scopeState = mutableStateOf(ALL_STICKERS_ID)

    val selection: SelectionState = SelectionState()

    val gridState: LazyGridState = LazyGridState()

    /**
     * Whether the window should be on screen. The service flips this around the library's
     * show/hide calls, and the content animates between the two states. Hiding is deliberately
     * two-phase: this goes false first so the window can slide/fade out, and only after the exit
     * animation finishes does the service call the library's hide() and bring the ball back.
     */
    val open = mutableStateOf(false)
}
