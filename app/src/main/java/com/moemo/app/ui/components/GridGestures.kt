package com.moemo.app.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.moemo.app.data.repo.GridSettings
import com.moemo.app.ui.components.selection.SelectionState
import kotlin.math.abs
import kotlinx.coroutines.withTimeoutOrNull

private const val SWEEP_HOLD_MS = 110L
private const val SWEEP_DRIFT_PX = 12f
private const val SWEEP_SLOP_PX = 5f
private const val SWEEP_EDGE_RATIO = 0.18f
private const val SWEEP_MIN_EDGE_PX = 72f
private const val SWEEP_MAX_EDGE_PX = 144f
private const val SWEEP_SCROLL_PX = 22f
private const val SWEEP_TICK_MS = 16L

/**
 * A grid's gesture layer: the column count to draw, and the modifier that answers the fingers.
 *
 * Both gestures share one modifier because they share the same grid and the same fingers. The pinch
 * watches the touch on the Initial pass, so a two-finger gesture is never also read as a sweep; the
 * sweep only arms once the selection it paints into or erases exists. A caller that built them separately
 * would have to restate that ordering, and the content-padding arithmetic the sweep's hit test
 * depends on. See [rememberGridGestures].
 */
class GridGestures(val columns: Int, val modifier: Modifier)

/**
 * The two gestures of a sticker grid, wired to the settings that own its column count.
 *
 * [storedColumns] is the count in settings and [onColumnsChange] receives the one a pinch settles
 * on. A null [onColumnsChange] means this grid has nowhere to write a count, so its pinch is off:
 * a grid that cannot save what the fingers choose has no business moving under them.
 *
 * [selection] owns the sweep: with none, a single finger is scrolling, tapping or peeking and none
 * of that belongs to a sweep. [ids] is the grid's rows in display order — the sweep names the run
 * between the anchor and the finger with it, and reads it afresh for every step so a list that
 * changed mid-gesture cannot hand back an id that is no longer on screen.
 *
 * The count previews under the fingers and is written once, when they lift; see
 * [rememberPinchedColumns] for why.
 */
@Composable
fun rememberGridGestures(
    storedColumns: Int,
    selection: SelectionState?,
    state: LazyGridState,
    ids: () -> List<String>,
    contentPadding: PaddingValues,
    onColumnsChange: ((Int) -> Unit)? = null,
    columnRange: IntRange = GridSettings.MIN_COLUMNS..GridSettings.MAX_COLUMNS,
    /**
     * Maps a lazy item index to the index of the sticker it draws, or null when the item is not a
     * sticker. Identity on a flat grid; the sectioned long list interleaves title rows with tiles,
     * so its two index spaces differ and the hit test has to translate.
     */
    itemToSticker: (Int) -> Int? = { it },
): GridGestures {
    val pinch = if (onColumnsChange != null) {
        rememberPinchedColumns(
            stored = storedColumns,
            enabled = selection?.selecting != true,
            onColumnsChange = onColumnsChange,
            minColumns = columnRange.first,
            maxColumns = columnRange.last,
        )
    } else {
        null
    }

    // A pointer position is in the grid's own coordinates, but an item's offset is measured from the
    // content area: the content padding is applied when the item is placed, not baked into its
    // offset. Hit testing therefore has to step over the padding itself — see [gridIndexAt].
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val startPaddingPx = with(density) { contentPadding.calculateStartPadding(layoutDirection).toPx() }
    val topPaddingPx = with(density) { contentPadding.calculateTopPadding().toPx() }

    // The list changes under a live selection all the time — a filter, a row saved away — and the
    // gesture's coroutine is not torn down for it: read the ids through updated state instead.
    val currentIds = rememberUpdatedState(ids)
    // The mapping is read through updated state as well: the sweep's coroutine outlives the
    // recomposition that started it, and the long list can re-group under a live gesture.
    val currentItem = rememberUpdatedState(itemToSticker)
    val sweep = Modifier.sweepSelect(
        gridState = state,
        selectionState = selection,
        idsProvider = { currentIds.value() },
        startPaddingPx = startPaddingPx,
        topPaddingPx = topPaddingPx,
        itemToSticker = { index -> currentItem.value(index) },
    )

    return GridGestures(
        columns = pinch?.columns ?: storedColumns.coerceIn(columnRange.first, columnRange.last),
        modifier = (pinch?.modifier ?: Modifier).then(sweep),
    )
}

/**
 * Press-and-sweep selection: a press sets an anchor and dragging grows the run between the anchor
 * and the finger, like selecting text — whichever way the finger goes. Moving back towards the
 * anchor retracts the run, and the rows it gives up lose their mark even when they were already
 * selected before the sweep began, so a reversal feels like undoing the same drag instead of
 * growing a second run. Holding near an edge scrolls the grid.
 *
 * A press that lands on an already-selected tile sweeps the other way: the run under the finger is
 * erased from the selection, and dragging back restores it. One gesture therefore both adds and
 * removes, so a selection made earlier can be trimmed without tapping every tile it should lose.
 *
 * The sweep listens even on a grid that is not selecting. There the tile's own long press opens the
 * selection under the finger and this gesture picks the hold up from the selection state: the run
 * the finger already covers is applied the moment the sweep arms, so a hold that grows into a drag
 * selects straight away instead of asking for a second press. That is also why the gesture is keyed
 * on [SelectionState] and not on its `selecting` flag — a flag would tear the coroutine down on the
 * very frame the long press fires.
 */
private fun Modifier.sweepSelect(
    gridState: LazyGridState,
    selectionState: SelectionState?,
    idsProvider: () -> List<String>,
    startPaddingPx: Float,
    topPaddingPx: Float,
    itemToSticker: (Int) -> Int?,
): Modifier = this.pointerInput(selectionState, startPaddingPx, topPaddingPx) {
    val selection = selectionState ?: return@pointerInput
    // A title row is not a tile: hit testing names a lazy item, and only a sticker item can be
    // swept or scrolled into. Null ends the gesture where it began.
    fun stickerAt(position: Offset): Int? =
        gridState.indexAt(position, startPaddingPx, topPaddingPx)?.let(itemToSticker)

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val startIndex = stickerAt(down.position) ?: return@awaitEachGesture
        val idsAtDown = idsProvider()
        if (startIndex !in idsAtDown.indices) return@awaitEachGesture

        // A press inside a selection sweeps at once; a press on a bare grid waits for the tile's
        // long press, the only thing that can open a selection there.
        val selectingAtDown = selection.selecting
        // Which way this sweep runs is decided by the tile the press landed on: a selected one is
        // erased, a bare one is painted. Read from the selection at the press rather than at the
        // arm — a long press on a bare grid selects its tile halfway through the gesture, and that
        // is still a paint.
        val base = selection.selectedIds
        val pressedId = idsAtDown.getOrNull(startIndex)
        val erasing = selectingAtDown && pressedId != null && pressedId in base
        var anchor = startIndex
        var focus = startIndex
        var painted = base
        var armed = false
        var scrollDirection = 0
        var lastPosition = down.position
        val holdUntil = down.uptimeMillis + SWEEP_HOLD_MS

        fun arm() {
            armed = true
            anchor = stickerAt(down.position) ?: startIndex
            val ids = idsProvider()
            focus = stickerAt(lastPosition) ?: anchor
            painted = if (erasing) {
                // A press that has not left its tile has not asked for anything to be erased yet;
                // [erasedRange] keeps the run empty while the finger sits on the anchor.
                erasedRange(base, ids, anchor, focus)
            } else {
                // The anchor joins the sweep: pressing a tile inside a selection picks that tile,
                // and the long press that opened the selection picked it already. A run step alone
                // would not do it — while the finger is still on the anchor the run is empty — so
                // the press makes it selected here.
                sweepRange(base + listOfNotNull(ids.getOrNull(anchor)), ids, anchor, anchor, focus)
            }
            selection.setSelection(painted)
        }

        while (true) {
            val event = withTimeoutOrNull(SWEEP_TICK_MS) { awaitPointerEvent() }
            if (event == null) {
                // A quiet tick: the long press that opens a selection sends no event of its own, so
                // this is where a hold that has turned into a sweep is noticed.
                if (!armed && !selectingAtDown && selection.selecting) arm()
                if (armed && scrollDirection != 0) {
                    gridState.dispatchRawDelta(scrollDirection * SWEEP_SCROLL_PX)
                }
                continue
            }

            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            lastPosition = change.position

            if (!armed) {
                if (!selectingAtDown && selection.selecting) {
                    arm()
                } else {
                    // A consumed event means the grid already owns the gesture and is scrolling.
                    if (change.isConsumed) break
                    if (selectingAtDown) {
                        // Inside a selection a vertical drag is still a way to scroll the grid. On a
                        // bare grid it must not be read that way: the long press that opens the
                        // selection ignores the drift, so ending here would lose the gesture the
                        // hold is about to give us.
                        val moved = change.position - down.position
                        val looksVertical =
                            abs(moved.y) > SWEEP_DRIFT_PX && abs(moved.y) > abs(moved.x) * 1.4f
                        if (looksVertical) break
                        val held = change.uptimeMillis >= holdUntil
                        if (abs(moved.x) > SWEEP_SLOP_PX || held) arm()
                    }
                }
            }

            if (armed) {
                event.changes.forEach { it.consume() }
                val index = stickerAt(change.position)
                if (index != null && index != focus) {
                    painted = if (erasing) {
                        erasedRange(base, idsProvider(), anchor, index)
                    } else {
                        sweepRange(painted, idsProvider(), anchor, focus, index)
                    }
                    focus = index
                    selection.setSelection(painted)
                }
                scrollDirection = edgeDirection(change.position.y, size.height)
            }
        }
    }
}

private fun edgeDirection(y: Float, height: Int): Int {
    if (height <= 0) return 0
    val zone = (height * SWEEP_EDGE_RATIO).coerceIn(SWEEP_MIN_EDGE_PX, SWEEP_MAX_EDGE_PX)
    return when {
        y < zone -> -1
        y > height - zone -> 1
        else -> 0
    }
}

/**
 * One step of a press-and-sweep: [painted] with the run from [anchor] to [to] applied, given that
 * the finger was over [from] before this move.
 *
 * The run is the same however the finger got there — every row between the anchor and the finger is
 * selected, whichever side of the anchor they lie on — so the first drag can go either way. Moving
 * back towards the anchor takes off the rows the run no longer covers, including rows that were
 * already selected before the sweep began; that is what makes a reversal undo the same drag instead
 * of growing a second run. The anchor stays in the run at every step, which is what keeps a sweep
 * from emptying the selection — and so ending the selection mode — halfway through the drag.
 */
internal fun sweepRange(
    painted: Set<String>,
    ids: List<String>,
    anchor: Int,
    from: Int,
    to: Int,
): Set<String> {
    if (ids.isEmpty()) return painted
    val last = ids.lastIndex
    val oldFrom = minOf(anchor, from).coerceIn(0, last)
    val oldTo = maxOf(anchor, from).coerceIn(0, last)
    val newFrom = minOf(anchor, to).coerceIn(0, last)
    val newTo = maxOf(anchor, to).coerceIn(0, last)
    if (oldFrom == newFrom && oldTo == newTo) return painted
    val out = painted.toMutableSet()
    for (index in oldFrom..oldTo) {
        if (index !in newFrom..newTo) out.remove(ids[index])
    }
    for (index in newFrom..newTo) out.add(ids[index])
    return out
}

/**
 * One step of an erasing sweep: the run between [anchor] and [to] taken out of [base], the selection
 * the press landed on.
 *
 * Recomputed from [base] on every step rather than from the previous step, because erasing is a
 * subtraction: dragging back over the run has to put those rows back exactly as they were, where
 * [sweepRange]'s incremental "the run changed" would erase whatever the finger has just moved onto.
 *
 * The anchor's own row stays out of the run while the finger is still on it: arming the gesture is
 * not yet a request to erase anything, so a press that starts on a selected tile and lifts without
 * travelling must leave the selection alone.
 */
internal fun erasedRange(
    base: Set<String>,
    ids: List<String>,
    anchor: Int,
    to: Int,
): Set<String> {
    if (ids.isEmpty() || anchor == to) return base
    val last = ids.lastIndex
    val from = minOf(anchor, to).coerceIn(0, last)
    val until = maxOf(anchor, to).coerceIn(0, last)
    return base - ids.subList(from, until + 1).toSet()
}

/** One visible tile as hit testing sees it: its list index and its bounds in the content area. */
internal data class GridTileBounds(
    val index: Int,
    val offset: IntOffset,
    val size: IntSize,
)

/**
 * The tile under [position], or null when the finger is on the padding between tiles.
 *
 * [position] arrives in the grid's own coordinates, but an item's offset is measured from the start
 * of the *content area*: [androidx.compose.foundation.lazy.grid.LazyGridItemInfo.offset] ignores the
 * content padding, which is applied later, when the item is placed. So the padding has to be
 * subtracted here. Without it, a press anywhere past the top of the first visible row lands one row
 * lower (the padding reads like a row of travel), which is the bug this signature exists for.
 */
internal fun gridIndexAt(
    position: Offset,
    startPaddingPx: Float,
    topPaddingPx: Float,
    tiles: List<GridTileBounds>,
): Int? {
    val x = position.x - startPaddingPx
    val y = position.y - topPaddingPx
    return tiles.firstOrNull { tile ->
        x >= tile.offset.x && x < tile.offset.x + tile.size.width &&
            y >= tile.offset.y && y < tile.offset.y + tile.size.height
    }?.index
}

internal fun LazyGridState.indexAt(
    position: Offset,
    startPaddingPx: Float,
    topPaddingPx: Float,
): Int? = gridIndexAt(
    position = position,
    startPaddingPx = startPaddingPx,
    topPaddingPx = topPaddingPx,
    tiles = layoutInfo.visibleItemsInfo.map {
        GridTileBounds(index = it.index, offset = it.offset, size = it.size)
    },
)

// I have nothing but my burger and I want nothing more
