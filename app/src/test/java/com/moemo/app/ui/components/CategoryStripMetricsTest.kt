package com.moemo.app.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The strip's measurements are all derived from one plate, so a smaller strip stays proportional
 * instead of being squeezed — and a nested corner is never the same value as the one around it.
 */
class CategoryStripMetricsTest {

    @Test
    fun `the artwork is inset from its plate and keeps a nested corner`() {
        val icon = CATEGORY_STRIP_METRICS.icon
        val padding = (CATEGORY_STRIP_METRICS.plate - icon) / 2

        assertEquals(CATEGORY_AVATAR_SIZE, icon + padding * 2)
        assertEquals(CATEGORY_AVATAR_CORNER - padding, CATEGORY_STRIP_METRICS.iconCorner)
    }

    @Test
    fun `a tab's plate fits inside the touch target it offers`() {
        assertTrue(CATEGORY_STRIP_METRICS.plate < CATEGORY_STRIP_METRICS.slot)
        assertTrue(COMPACT_STRIP_METRICS.plate < COMPACT_STRIP_METRICS.slot)
    }

    /** The floating window's bottom bar: smaller artwork, shorter bar, still a usable target. */
    @Test
    fun `the compact strip is smaller than a full screen's`() {
        assertTrue(COMPACT_STRIP_METRICS.plate < CATEGORY_STRIP_METRICS.plate)
        assertTrue(COMPACT_STRIP_METRICS.height < CATEGORY_STRIP_METRICS.height)
        assertTrue(COMPACT_STRIP_METRICS.slot >= 44.dp)
    }
}
