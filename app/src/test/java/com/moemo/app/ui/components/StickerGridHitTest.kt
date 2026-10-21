package com.moemo.app.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 长按预览取的是哪一格。
 *
 * A pointer arrives in the grid's own coordinates, but [androidx.compose.foundation.lazy.grid.LazyGridItemInfo.offset]
 * is measured from the content area — the content padding is applied when the item is placed, not
 * baked into the offset. Skip that padding in the hit test and every press lands about one row
 * lower: the floating window's grid has a search bar's worth of top padding (~46dp) against a ~58dp
 * row pitch, which is exactly the "long press shows the next row, same column" report. The floating
 * window's search field is the padding that exposed it; the home screen has no top padding, which is
 * why the same lookup looked fine there.
 */
class StickerGridHitTest {

    /** Two columns of 100px tiles, 4px apart, drawn under a 16x46 content padding. */
    private val tiles = listOf(
        tile(index = 0, x = 0f, y = 0f),
        tile(index = 1, x = PITCH, y = 0f),
        tile(index = 2, x = 0f, y = PITCH),
        tile(index = 3, x = PITCH, y = PITCH),
    )

    /** The regression: pressing the lower part of the first row must not report the row below. */
    @Test
    fun `a press in the first drawn row hits the first row`() {
        assertEquals(0, indexAt(x = START + 50f, y = TOP + 90f))
    }

    @Test
    fun `a press in the second drawn row hits the second row`() {
        assertEquals(2, indexAt(x = START + 50f, y = TOP + PITCH + 50f))
    }

    /** The padding above the first row is not content: a press there is on no sticker. */
    @Test
    fun `a press on the top padding hits nothing`() {
        assertNull(indexAt(x = START + 50f, y = TOP - 26f))
    }

    @Test
    fun `a press on the start padding hits nothing`() {
        assertNull(indexAt(x = START - 8f, y = TOP + 50f))
    }

    @Test
    fun `a press on the second column hits the second column`() {
        assertEquals(1, indexAt(x = START + PITCH + 50f, y = TOP + 50f))
    }

    /** A tile ends at its size: the gap after it belongs to no sticker. */
    @Test
    fun `the gap after a tile hits nothing`() {
        assertNull(indexAt(x = START + 50f, y = TOP + TILE))
    }

    private fun indexAt(x: Float, y: Float) = gridIndexAt(
        position = Offset(x, y),
        startPaddingPx = START,
        topPaddingPx = TOP,
        tiles = tiles,
    )

    private fun tile(index: Int, x: Float, y: Float) = GridTileBounds(
        index = index,
        offset = IntOffset(x.toInt(), y.toInt()),
        size = IntSize(TILE.toInt(), TILE.toInt()),
    )

    private companion object {
        const val TILE = 100f
        const val PITCH = 104f
        const val START = 16f
        const val TOP = 46f
    }
}
