package com.moemo.app.overlay

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The floating window's resize zones and its tab strip share the bottom band, and the strip covers
 * both bottom corners — which is exactly where a corner drag starts.
 *
 * So the zones stay on the window's real borders and corners (a corner relocated out of sight is a
 * corner nobody finds), and a drag that starts on the strip is told from a resize by how steeply it
 * leans: along the row it browses tabs, leaning up it resizes.
 */
class OverlayResizeTest {

    private val width = 800f
    private val height = 1000f

    /** The regression: the bottom corners used to be pushed above the bottom bar and were lost. */
    @Test
    fun `the bottom corners are the window's own corners`() {
        assertEquals(ResizeHandle.BOTTOM_LEFT, handleAt(x = 4f, y = height - 4f))
        assertEquals(ResizeHandle.BOTTOM_RIGHT, handleAt(x = width - 4f, y = height - 4f))
    }

    @Test
    fun `the bottom edge, the sides and the top corners resize where they are drawn`() {
        assertEquals(ResizeHandle.BOTTOM, handleAt(x = width / 2f, y = height - 4f))
        assertEquals(ResizeHandle.LEFT, handleAt(x = 4f, y = height / 2f))
        assertEquals(ResizeHandle.RIGHT, handleAt(x = width - 4f, y = height / 2f))
        assertEquals(ResizeHandle.TOP_LEFT, handleAt(x = 4f, y = 4f))
    }

    @Test
    fun `the middle of the window belongs to the content`() {
        assertEquals(null, handleAt(x = width / 2f, y = height / 2f))
    }

    /** A thumb dragged along the row browses tabs; it must not resize the window out from under it. */
    @Test
    fun `a drag along the tabs belongs to the strip`() {
        assertTrue(swipeAlongStrip(dx = 220f, dy = 18f))
        assertTrue(swipeAlongStrip(dx = -120f, dy = -20f))
    }

    /** What the bottom corners are for: a diagonal pull, or a straight pull up, still resizes. */
    @Test
    fun `a drag that leans up is a resize`() {
        assertFalse(swipeAlongStrip(dx = 100f, dy = 100f))
        assertFalse(swipeAlongStrip(dx = -60f, dy = 120f))
        assertFalse(swipeAlongStrip(dx = 0f, dy = 90f))
    }

    /** Even a short drag reads as a swipe while it stays flat, so a sloppy tap never resizes. */
    @Test
    fun `a flat drag is a swipe however short it is`() {
        assertTrue(swipeAlongStrip(dx = 24f, dy = 3f))
        assertTrue(swipeAlongStrip(dx = -24f, dy = 3f))
    }

    private fun handleAt(x: Float, y: Float) = resizeHandleAt(
        position = Offset(x, y),
        width = width,
        height = height,
        edgePx = EDGE_TOUCH_DP.toFloat(),
        cornerPx = CORNER_TOUCH_DP.toFloat(),
        topPx = HEADER_ZONE_DP.toFloat(),
    )
}
