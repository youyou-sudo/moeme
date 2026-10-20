package com.moemo.app.overlay

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs

/**
 * Which edge or corner of the floating window is being dragged. [keepLeft]/[keepTop] name the sides
 * that must stay put, so the library grows the window from the opposite, actively dragged edge.
 */
enum class ResizeHandle(val keepLeft: Boolean, val keepTop: Boolean) {
    LEFT(keepLeft = false, keepTop = true),
    RIGHT(keepLeft = true, keepTop = true),
    BOTTOM(keepLeft = false, keepTop = true),
    TOP_LEFT(keepLeft = false, keepTop = false),
    TOP_RIGHT(keepLeft = true, keepTop = false),
    BOTTOM_LEFT(keepLeft = false, keepTop = true),
    BOTTOM_RIGHT(keepLeft = true, keepTop = true),
}

/**
 * Which resize zone a touch landed in, or null when it belongs to the content. The zones stay on the
 * window's real borders and corners: a corner is where people reach for one, so relocating it would
 * hide it. A drag that begins over the tab strip is arbitrated by direction instead — see
 * [swipeAlongStrip].
 */
internal fun resizeHandleAt(
    position: Offset,
    width: Float,
    height: Float,
    edgePx: Float,
    cornerPx: Float,
    topPx: Float,
): ResizeHandle? = when {
    position.x <= cornerPx && position.y <= topPx -> ResizeHandle.TOP_LEFT
    position.x >= width - cornerPx && position.y <= topPx -> ResizeHandle.TOP_RIGHT
    position.x <= cornerPx && position.y >= height - cornerPx -> ResizeHandle.BOTTOM_LEFT
    position.x >= width - cornerPx && position.y >= height - cornerPx -> ResizeHandle.BOTTOM_RIGHT
    position.x <= edgePx -> ResizeHandle.LEFT
    position.x >= width - edgePx -> ResizeHandle.RIGHT
    position.y >= height - edgePx -> ResizeHandle.BOTTOM
    else -> null
}

/**
 * How much vertical travel, per unit of horizontal travel, a drag needs before it counts as a
 * resize rather than a swipe. 0.6 is ~31° off horizontal: a deliberate corner pull clears it
 * easily, while a thumb dragged along the row to browse tabs does not.
 */
private const val SWIPE_LEAN = 0.6f

/**
 * Whether a drag that began on the tab strip belongs to the strip rather than to the window.
 *
 * The strip is the only thing in the window's bottom band that scrolls, so a swipe along it has to
 * reach it; but the band also holds the bottom edge and both bottom corners, so a drag that leans
 * up past [SWIPE_LEAN] is still a resize. Reading the finger this way keeps the corners exactly
 * where they look like they are, and keeps the tabs browsable.
 */
internal fun swipeAlongStrip(dx: Float, dy: Float): Boolean = abs(dy) < abs(dx) * SWIPE_LEAN

