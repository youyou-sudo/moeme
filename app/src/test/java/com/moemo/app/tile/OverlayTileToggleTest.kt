package com.moemo.app.tile

import com.moemo.app.overlay.OverlayService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tile used to repaint itself from `OverlayService.isRunning` immediately after asking the
 * service to start or stop, but both calls are asynchronous: that read always returned the state
 * the user had just left, so the tile never appeared to respond.
 *
 * It also used to switch on only the floating ball, so the floating window the tile represents was
 * never opened at all.
 */
class OverlayTileToggleTest {

    /** The reported bug: the tile could not put the floating window on screen. */
    @Test
    fun `tapping an inactive tile opens the floating window`() {
        val toggle = overlayTileToggle(overlayRunning = false)
        assertEquals(OverlayService.ACTION_SHOW_WINDOW, toggle.action)
        assertTrue(toggle.activeAfter)
    }

    @Test
    fun `tapping an active tile closes the overlay`() {
        val toggle = overlayTileToggle(overlayRunning = true)
        assertEquals(OverlayService.ACTION_HIDE, toggle.action)
        assertFalse(toggle.activeAfter)
    }

    /** Whatever the tap paints must be the state it asked for, never a stale service read. */
    @Test
    fun `the painted state is the one the tap asked for`() {
        assertTrue(overlayTileToggle(overlayRunning = false).activeAfter)
        assertFalse(overlayTileToggle(overlayRunning = true).activeAfter)
    }
}
