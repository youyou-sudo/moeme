package com.moemo.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 长按滑动选择：滑出去选中的是一段，滑回来就把这段收回去，收回来的格子取消选择。
 *
 * The same gesture runs the other way when the press starts on an already-selected tile: the run is
 * taken out of the selection, and sliding back restores it. That is what lets a selection be trimmed
 * by dragging over it instead of tapping each tile.
 *
 * The run is between the anchor and the finger in either direction, which is why the first drag may
 * go up-left as well as down-right; and it is recomputed against the selection it was given, which
 * is what lets a reversal retract rows that were already selected before the sweep began. The anchor
 * is the one row that never leaves the run — a sweep that emptied the selection would drop the grid
 * out of selection mode while the finger is still down, ending the gesture it was drawing.
 */
class SweepSelectionTest {

    private val ids = (0 until 12).map { "s$it" }

    @Test
    fun `dragging away from the anchor selects the run between them`() {
        assertEquals(
            setOf("s5", "s6", "s7", "s8"),
            sweepRange(setOf("s5"), ids, anchor = 5, from = 5, to = 8),
        )
    }

    @Test
    fun `the first drag may go either way`() {
        // A hold on a lower tile plus an upwards drag must select the run above it, not read the
        // upwards move as a retraction of a run that does not exist yet.
        assertEquals(
            setOf("s2", "s3", "s4", "s5"),
            sweepRange(setOf("s5"), ids, anchor = 5, from = 5, to = 2),
        )
    }

    @Test
    fun `sliding back retracts the run`() {
        assertEquals(
            setOf("s5", "s6"),
            sweepRange(setOf("s5", "s6", "s7", "s8"), ids, anchor = 5, from = 8, to = 6),
        )
    }

    @Test
    fun `a row selected before the sweep loses its mark when the run retracts over it`() {
        // s7 was selected by a tap, not by this sweep; it still leaves with the rest of the run.
        assertEquals(
            setOf("s5", "s6"),
            sweepRange(setOf("s5", "s6", "s7"), ids, anchor = 5, from = 7, to = 6),
        )
    }

    @Test
    fun `the anchor is never dropped`() {
        assertEquals(
            setOf("s5"),
            sweepRange(setOf("s5", "s6"), ids, anchor = 5, from = 6, to = 5),
        )
    }

    @Test
    fun `crossing the anchor flips the run instead of emptying it`() {
        // The run is always anchor-to-finger, so a step past the anchor trades the row behind it
        // for the one ahead of it rather than leaving nothing selected.
        assertEquals(
            setOf("s5", "s6"),
            sweepRange(setOf("s4", "s5"), ids, anchor = 5, from = 4, to = 6),
        )
    }

    @Test
    fun `the run marks the anchor even when it was not selected before the move`() {
        // Pressing a tile inside a selection picks it first; later moves must keep it in the run.
        assertEquals(
            setOf("s5", "s6"),
            sweepRange(setOf("s4"), ids, anchor = 5, from = 4, to = 6),
        )
    }

    @Test
    fun `retracting and dragging out again re-selects the rows`() {
        val retracted = sweepRange(setOf("s5", "s6", "s7"), ids, anchor = 5, from = 7, to = 5)
        assertEquals(
            setOf("s5", "s6", "s7"),
            sweepRange(retracted, ids, anchor = 5, from = 5, to = 7),
        )
    }

    @Test
    fun `a jump across several rows covers every row in the run`() {
        assertEquals(
            setOf("s5", "s6", "s7", "s8", "s9"),
            sweepRange(setOf("s5"), ids, anchor = 5, from = 5, to = 9),
        )
    }

    @Test
    fun `rows beyond the run keep their marks`() {
        assertEquals(
            setOf("s4", "s9"),
            sweepRange(setOf("s4", "s5", "s9"), ids, anchor = 4, from = 5, to = 4),
        )
    }

    @Test
    fun `a finger that stays on its row changes nothing`() {
        assertEquals(setOf("s3"), sweepRange(setOf("s3"), ids, anchor = 3, from = 3, to = 3))
    }

    @Test
    fun `a sweep that starts on a selected tile erases the run`() {
        assertEquals(
            setOf("s1"),
            erasedRange(setOf("s1", "s3", "s4", "s5"), ids, anchor = 3, to = 5),
        )
    }

    @Test
    fun `erasing takes only the rows in the run`() {
        // s4 was not selected before the sweep; the eraser neither adds nor invents a change for it.
        assertEquals(
            setOf("s2"),
            erasedRange(setOf("s2", "s5"), ids, anchor = 5, to = 3),
        )
    }

    @Test
    fun `a finger that has not left its tile erases nothing`() {
        assertEquals(setOf("s3"), erasedRange(setOf("s3"), ids, anchor = 3, to = 3))
    }

    @Test
    fun `dragging back restores the erased run`() {
        val base = setOf("s5", "s6", "s7", "s8")
        assertEquals(setOf("s8"), erasedRange(base, ids, anchor = 5, to = 7))
        assertEquals(base, erasedRange(base, ids, anchor = 5, to = 5))
    }

    @Test
    fun `an erasing sweep may cross the anchor`() {
        assertEquals(
            setOf("s0", "s6", "s8"),
            erasedRange(setOf("s0", "s4", "s5", "s6", "s8"), ids, anchor = 5, to = 4),
        )
    }

    @Test
    fun `a drag past the last row erases every row in between`() {
        assertEquals(
            setOf("s0"),
            erasedRange(setOf("s0", "s9", "s10", "s11"), ids, anchor = 9, to = 20),
        )
    }
}
