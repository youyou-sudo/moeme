package com.moemo.app.tile

import com.moemo.app.overlay.OverlayService

/**
 * What a tap on the moemo Quick Settings tile asks the overlay to do.
 *
 * On is the floating sticker window itself, not just the ball it collapses into: the tile used to
 * send [OverlayService.ACTION_SHOW_BALL], so switching it on produced a small ball and nothing else,
 * and the window the tile is meant to control never opened. Off takes every surface away again.
 */
internal enum class OverlayTileToggle(val action: String, val activeAfter: Boolean) {
    SHOW(OverlayService.ACTION_SHOW_WINDOW, true),
    HIDE(OverlayService.ACTION_HIDE, false),
}

/** A tap always flips the overlay, so its target state is whatever the current one is not. */
internal fun overlayTileToggle(overlayRunning: Boolean): OverlayTileToggle =
    if (overlayRunning) OverlayTileToggle.HIDE else OverlayTileToggle.SHOW
