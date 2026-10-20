package com.moemo.app.ui.nav

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf

/** Which screen the bottom bar is currently reporting the selection of. */
sealed interface ChromeSlot {
    /** One of the three persistent top-level destinations. */
    data class Tab(val tab: TopLevelDestination) : ChromeSlot

    /** A screen pushed above the tabs — a category grid or 关于. */
    data object Detail : ChromeSlot
}

/**
 * Mode-dependent chrome: entering selection swaps the navigation bar for action buttons.
 *
 * The actions are held per [ChromeSlot] rather than in one slot, because every top-level screen now
 * stays composed at once (see `PersistentTabs` in [AppRoot]): the home grid and a category grid can
 * each hold a live selection, and the bar has to offer the actions of whichever one is on screen.
 * Keying them also ends the old flip: a hidden tab is not disposed, so nothing clears its entry
 * behind the user's back when they move to another tab and back.
 */
class AppChrome {

    private val actionsBySlot = mutableStateOf<Map<ChromeSlot, SelectionActions>>(emptyMap())

    /** The actions the bar should offer for [slot], or null when that screen is not selecting. */
    fun actionsFor(slot: ChromeSlot): SelectionActions? = actionsBySlot.value[slot]

    fun setSelectionActions(slot: ChromeSlot, actions: SelectionActions?) {
        val current = actionsBySlot.value
        if (current[slot] == actions) return
        actionsBySlot.value =
            if (actions == null) current - slot else current + (slot to actions)
    }
}

/** The actions a screen is currently offering, for the bar to render. */
data class SelectionActions(
    val onTags: () -> Unit,
    val onCategory: () -> Unit,
    val onLoad: () -> Unit,
    val onMore: () -> Unit,
)

val LocalChrome = staticCompositionLocalOf<AppChrome> {
    error("AppChrome is not available outside AppRoot")
}
