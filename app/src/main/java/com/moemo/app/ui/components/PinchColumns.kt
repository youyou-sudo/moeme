package com.moemo.app.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import com.moemo.app.data.repo.GridSettings
import kotlin.math.roundToInt

/**
 * The column count a pinch [zoom] asks for, given the count the pinch started on.
 *
 * Spreading the fingers (zoom above 1) makes the tiles bigger and so fits fewer of them; squeezing
 * them together fits more. The tile size is what scales with the fingers and the count is its
 * reciprocal — not a rate like "one more column per 20% of travel" — because only the reciprocal
 * comes back to the count it started from when the fingers return to their starting spacing. A rate
 * accumulates rounding error and leaves the grid a step or two away from what the fingers say.
 *
 * Zoom is total, not per-frame: the gesture multiplies it up across the movement.
 */
internal fun columnsForZoom(
    columns: Int,
    zoom: Float,
    minColumns: Int = GridSettings.MIN_COLUMNS,
    maxColumns: Int = GridSettings.MAX_COLUMNS,
): Int = (columns / zoom).roundToInt().coerceIn(minColumns, maxColumns)

/**
 * A grid's column count and the gesture that changes it: [columns] is what to draw, [modifier] the
 * two-finger pinch to hang on the grid (or on the box it sits in).
 */
class PinchedColumns(val columns: Int, val modifier: Modifier)

/**
 * Pinch to change a grid's column count.
 *
 * [stored] is the count in settings and [onColumnsChange] receives the one to write back. Between
 * the two the fingers are answered locally: the pinch previews every count it passes through so the
 * grid re-flows under the fingers, and the write happens once, when they lift. Writing per step
 * would put a datastore round-trip between the finger and the layout on every step, and the grid
 * would trail the gesture it is supposed to be following.
 *
 * The preview outlives the gesture: it is dropped only when the stored count arrives, not when the
 * fingers lift, so the grid never snaps back to the old count for the frames the write is in flight.
 *
 * [enabled] is false while a selection is being made: sweeping a range, tapping tiles and pinching
 * a column count are three claims on the same finger, and only one of them can be listened to.
 */
@Composable
fun rememberPinchedColumns(
    stored: Int,
    enabled: Boolean = true,
    onColumnsChange: (Int) -> Unit,
    minColumns: Int = GridSettings.MIN_COLUMNS,
    maxColumns: Int = GridSettings.MAX_COLUMNS,
): PinchedColumns {
    val storedColumns = stored.coerceIn(minColumns, maxColumns)
    var preview by remember { mutableStateOf<Int?>(null) }

    // A count written from anywhere else — the appearance slider, the other grid — wins over a
    // preview still standing from the last pinch.
    LaunchedEffect(storedColumns) { preview = null }

    val commit = rememberUpdatedState(onColumnsChange)
    val haptics = LocalHapticFeedback.current
    val gesture = Modifier.pinchColumns(
        enabled = enabled,
        minColumns = minColumns,
        maxColumns = maxColumns,
        drawn = { preview ?: storedColumns },
        onStep = { columns ->
            preview = columns
            // One tick per column, the same detent the reorderable list gives a row that moves:
            // the grid re-flowing is the visual answer, and this is the tactile one.
            haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        },
        onSettle = { columns ->
            preview = columns
            if (columns != storedColumns) commit.value(columns)
        },
    )
    return PinchedColumns(columns = preview ?: storedColumns, modifier = gesture)
}

/**
 * The two-finger gesture itself.
 *
 * A single finger is left completely alone — it is scrolling, tapping or sweeping, and all of those
 * already have owners. The pinch starts on the frame the second finger lands, with the count and the
 * spacing of that frame as its baseline, and from then on it consumes the moves. It does that on the
 * Initial pass, which is what settles the race with the lazy grid: a scrollable claims moves on the
 * Main pass, so a handler that waits for its turn has already lost the frame it was meant to stop.
 *
 * [drawn] is read at the start of each pinch rather than passed in, so a second pinch continues from
 * where the previous one left the grid instead of from the stored count.
 */
@Composable
private fun Modifier.pinchColumns(
    enabled: Boolean,
    minColumns: Int,
    maxColumns: Int,
    drawn: () -> Int,
    onStep: (Int) -> Unit,
    onSettle: (Int) -> Unit,
): Modifier {
    val currentDrawn = rememberUpdatedState(drawn)
    val currentStep = rememberUpdatedState(onStep)
    val currentSettle = rememberUpdatedState(onSettle)
    // Read through the updated state rather than keyed into pointerInput: a selection starting
    // mid-pinch must not tear the gesture's coroutine down, or the count it had reached would stay
    // on screen without ever being written.
    val currentEnabled = rememberUpdatedState(enabled)
    // The range is fixed for the life of a screen — the list's is 3..9, the window's 2..9 — so the
    // parameters are captured once with the gesture instead of being tracked like [enabled].
    return pointerInput(Unit) {
        awaitEachGesture {
            var start = 0
            var zoom = 1f
            var columns = 0
            var pinching = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.count { it.pressed }
                if (pressed == 0) break
                if (!pinching) {
                    if (pressed < 2 || !currentEnabled.value) continue
                    // An ancestor that already claimed this frame — the floating window's border
                    // resize is one — keeps the gesture: resizing a window and re-columning its
                    // tiles at the same time is two changes for one pair of hands.
                    if (event.changes.any { it.isConsumed }) continue
                    pinching = true
                    start = currentDrawn.value()
                    columns = start
                    zoom = 1f
                    // Claimed on this frame too, and not only on the ones after it: two fingers
                    // held still emit no further events, so a tile's pending press would otherwise
                    // turn into a long press 450ms into the pinch and start a selection under it.
                    event.changes.forEach { change -> if (change.pressed) change.consume() }
                    // The spacing of this frame is the one next frame's zoom is measured against,
                    // so the count does not jump on the first move of the gesture.
                    continue
                }
                if (pressed < 2) break
                zoom *= event.calculateZoom()
                val next = columnsForZoom(start, zoom, minColumns, maxColumns)
                if (next != columns) {
                    columns = next
                    currentStep.value(next)
                }
                event.changes.forEach { change -> if (change.pressed) change.consume() }
            }
            if (pinching) currentSettle.value(columns)
        }
    }
}

// I have nothing but my burger and I want nothing more
