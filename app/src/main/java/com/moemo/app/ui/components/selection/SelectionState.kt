package com.moemo.app.ui.components.selection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Multi-select state. Selection is owned by the screen so the header, the action bar and the grid
 * all read the same source, and so backing out of a sheet never drops it.
 */
class SelectionState {

    var selectedIds: Set<String> by mutableStateOf(emptySet())
        private set

    val selecting: Boolean get() = selectedIds.isNotEmpty()

    val count: Int get() = selectedIds.size

    fun select(id: String) {
        selectedIds = selectedIds + id
    }

    fun toggle(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    fun setAll(ids: Collection<String>) {
        selectedIds = ids.toSet()
    }

    fun setSelection(ids: Set<String>) {
        selectedIds = ids
    }

    fun clear() {
        selectedIds = emptySet()
    }

    /** Drops ids that are no longer visible after a search or a category change. */
    fun retain(visibleIds: Set<String>) {
        if (selectedIds.isEmpty()) return
        val kept = selectedIds intersect visibleIds
        if (kept.size != selectedIds.size) selectedIds = kept
    }
}
