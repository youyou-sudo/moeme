package com.moemo.app.ui.components

import com.moemo.app.data.repo.GridSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A pinch has to feel like a detented slider, not a twitchy one: the column count is the reciprocal
 * of the finger spacing, so putting the fingers back where they started puts the grid back on the
 * count it started from.
 *
 * That is what the gesture promises the user — bigger or smaller tiles, in exchange for a whole
 * number of columns — and it is why the count is derived from the total zoom rather than counted up
 * per step: a rate accumulates rounding error and hands back a grid a column or two off what the
 * fingers say. The count also has to stay inside the grid's own range — 3..9 for the main list,
 * 2..9 for the floating window — because a grid asked to lay out 0 or 10 columns is not a grid the
 * lazy layout can draw at all, and one column is not a grid at all.
 */
class PinchColumnsTest {

    @Test
    fun `spreading the fingers draws fewer columns`() {
        // Bigger tiles, so fewer of them fit.
        assertEquals(3, columnsForZoom(columns = 6, zoom = 2f))
        assertEquals(4, columnsForZoom(columns = 8, zoom = 2f))
        // Two is below the main list's floor; the grid stops at three columns, not two.
        assertEquals(3, columnsForZoom(columns = 4, zoom = 2f))
    }

    @Test
    fun `squeezing the fingers together draws more columns`() {
        assertEquals(8, columnsForZoom(columns = 4, zoom = 0.5f))
        assertEquals(6, columnsForZoom(columns = 3, zoom = 0.5f))
        // Starting from the floor still moves: 3 / 0.4 = 7.5, which rounds to 8.
        assertEquals(8, columnsForZoom(columns = 3, zoom = 0.4f))
    }

    @Test
    fun `returning to the starting spacing returns the starting count`() {
        for (columns in GridSettings.MIN_COLUMNS..GridSettings.MAX_COLUMNS) {
            assertEquals(
                "zoom back to 1 after starting on $columns",
                columns,
                columnsForZoom(columns = columns, zoom = 1f),
            )
        }
    }

    @Test
    fun `the count never leaves the range the grid can lay out`() {
        // From a hard squeeze to a yank apart, and every plausible spacing in between.
        val zooms = listOf(
            0.1f, 0.25f, 0.5f, 0.75f, 0.9f, 1f, 1.1f, 1.5f,
            2f, 3f, 5f, 10f, 50f, 100f, 1000f,
        )
        for (columns in GridSettings.MIN_COLUMNS..GridSettings.MAX_COLUMNS) {
            for (zoom in zooms) {
                val drawn = columnsForZoom(columns = columns, zoom = zoom)
                assertTrue(
                    "columnsForZoom($columns, $zoom) = $drawn is outside 3..9",
                    drawn in GridSettings.MIN_COLUMNS..GridSettings.MAX_COLUMNS,
                )
            }
        }
    }

    @Test
    fun `a wobble worth less than half a column leaves the count alone`() {
        // Fingers never hold perfectly still, and a re-flow costs a haptic tick and a relayout, so
        // drift that does not add up to half a column must not move the count. Half a column is
        // exactly where rounding flips — that deadband is the detent — so three percent of drift
        // has to stay inside it at every count, widest grid included (0.27 of a column at 9).
        for (columns in GridSettings.MIN_COLUMNS..GridSettings.MAX_COLUMNS) {
            for (zoom in listOf(1.03f, 0.97f)) {
                assertEquals(
                    "a wobble to zoom $zoom moved the count from $columns columns",
                    columns,
                    columnsForZoom(columns = columns, zoom = zoom),
                )
            }
        }
    }

    @Test
    fun `a window may pinch down to two columns, the main list may not`() {
        // The two surfaces have different floors: the floating window is small enough that two
        // columns still read, the list is not.
        val window = 2..9
        assertEquals(2, columnsForZoom(columns = 4, zoom = 4f, minColumns = window.first, maxColumns = window.last))
        assertEquals(2, columnsForZoom(columns = 3, zoom = 2f, minColumns = window.first, maxColumns = window.last))
        assertEquals(3, columnsForZoom(columns = 4, zoom = 4f))
    }

    @Test
    fun `squeezing and then spreading returns to the count it started from`() {
        // Halving doubles the count, so both steps are whole numbers while the halved count still
        // fits under the floor-to-ceiling range: starting at 3 or 4, 6 and 8 are exact.
        for (columns in 3..4) {
            val squeezed = columnsForZoom(columns = columns, zoom = 0.5f)
            assertEquals("$columns squeezed by half", columns * 2, squeezed)
            assertEquals(
                "$squeezed spread back by double",
                columns,
                columnsForZoom(columns = squeezed, zoom = 2f),
            )
        }
    }

    @Test
    fun `spreading and then squeezing returns to a count the zoom divides whole`() {
        // Halving an odd count lands between two columns and the zoom legitimately rounds it away,
        // so only even starts come back; and the halved count must not hit the 3-column floor, which
        // rules out 4 (it would halve to 2). 6 and 8 round-trip exactly.
        for (columns in 6..8 step 2) {
            val spread = columnsForZoom(columns = columns, zoom = 2f)
            assertEquals("$columns spread by double", columns / 2, spread)
            assertEquals(
                "$spread squeezed back by half",
                columns,
                columnsForZoom(columns = spread, zoom = 0.5f),
            )
        }
    }
}

// I have nothing but my burger and I want nothing more
