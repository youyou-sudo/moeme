package com.moemo.app.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tab's selection is one progress, so its three visual properties must be three views of that one
 * value: out at rest, fully in when selected, and nothing in between arriving on a different clock.
 * Only geometry is allowed to keep the spring's overshoot; opacity and tone are clamped, because an
 * overshooting fade reads as a glitch rather than as expression.
 */
class CategoryTabMotionTest {

    @Test
    fun `an unselected tab keeps its resting scale and opacity`() {
        assertEquals(TAB_UNSELECTED_SCALE, categoryTabScale(0f), 0f)
        assertEquals(TAB_UNSELECTED_ALPHA, categoryTabAlpha(0f), 0f)
        assertEquals(0f, categoryTabPlate(0f), 0f)
    }

    @Test
    fun `a selected tab is at full size, fully opaque and fully toned`() {
        assertEquals(1f, categoryTabScale(1f), 0f)
        assertEquals(1f, categoryTabAlpha(1f), 0f)
        assertEquals(1f, categoryTabPlate(1f), 0f)
    }

    @Test
    fun `the transition passes through every in-between value rather than jumping`() {
        val half = 0.5f

        assertTrue(categoryTabScale(half) > TAB_UNSELECTED_SCALE && categoryTabScale(half) < 1f)
        assertTrue(categoryTabAlpha(half) > TAB_UNSELECTED_ALPHA && categoryTabAlpha(half) < 1f)
        assertTrue(categoryTabPlate(half) > 0f && categoryTabPlate(half) < 1f)
    }

    /**
     * The floating window's strip asks for no scale and no fade. Its tabs are small and are the only
     * way to change scope, so a tab that shrinks and turns half-transparent when it is not chosen
     * reads as a disabled control. Both effects must then be the identity at rest — and stay the
     * identity all the way to selected — while the plate alone still marks the current tab.
     */
    @Test
    fun `a strip asked to neither scale nor fade draws every tab at full size and opacity`() {
        listOf(0f, 0.5f, 1f).forEach { progress ->
            assertEquals(1f, categoryTabScale(progress, rest = 1f), 0f)
            assertEquals(1f, categoryTabAlpha(progress, rest = 1f), 0f)
        }
        // The plate is what is left to answer the selection.
        assertEquals(0f, categoryTabPlate(0f), 0f)
        assertEquals(1f, categoryTabPlate(1f), 0f)
    }

    /**
     * A glyph tab paints its own plate, so when the group stops fading that disc must not come up
     * to the selected chip's strength: it takes the dimming over, and an unselected glyph tab keeps
     * exactly the faint tone it had before. Where the group does fade, the plate stays at full
     * strength and the group's alpha does the dimming — the tone must not be dimmed twice.
     */
    @Test
    fun `a glyph plate carries the fade only when its strip does not`() {
        assertEquals(TAB_UNSELECTED_ALPHA, categoryGlyphPlateAlpha(0f, rest = TAB_UNSELECTED_ALPHA), 0f)
        assertEquals(1f, categoryGlyphPlateAlpha(1f, rest = TAB_UNSELECTED_ALPHA), 0f)

        // The strip that still fades: the plate is painted full and the group dims it.
        assertEquals(1f, categoryGlyphPlateAlpha(0f, rest = 1f), 0f)
        assertEquals(1f, categoryGlyphPlateAlpha(1f, rest = 1f), 0f)
    }

    /**
     * The spatial spring lands with about a percent of overshoot. The chip may dip past full size -
     * that is the press - but the fade and the plate must stop at their ends instead of carrying the
     * spring's out-of-range value into the frame.
     */
    @Test
    fun `spring overshoot reaches the scale but not the fade or the plate`() {
        val overshoot = 1.02f

        assertTrue(categoryTabScale(overshoot) > 1f)
        assertEquals(1f, categoryTabAlpha(overshoot), 0f)
        assertEquals(1f, categoryTabPlate(overshoot), 0f)
    }

    /**
     * The glyph tab's plate is one shape, so its first frame must be exactly the disc the glyph used
     * to paint for itself and its last must be exactly the selected plate. Only the frames in
     * between are new, which is what keeps the resting look of the strip unchanged.
     */
    @Test
    fun `a glyph plate starts as the resting disc and ends as the selected plate`() {
        val metrics = COMPACT_STRIP_METRICS

        assertEquals((metrics.plate - metrics.icon) / 2, categoryGlyphPlateInset(0f, metrics))
        assertEquals(metrics.icon / 2, categoryGlyphPlateCorner(0f, metrics))
        assertEquals(0.dp, categoryGlyphPlateInset(1f, metrics))
        assertEquals(metrics.corner, categoryGlyphPlateCorner(1f, metrics))
    }

    /** Size and squareness move in one direction for the whole transition, overshoot clamped out. */
    @Test
    fun `the glyph plate grows and squares its corners monotonically`() {
        val metrics = CATEGORY_STRIP_METRICS
        val insets = listOf(0f, 0.5f, 1f).map { categoryGlyphPlateInset(it, metrics) }
        val corners = listOf(0f, 0.5f, 1f).map { categoryGlyphPlateCorner(it, metrics) }

        assertTrue(insets[0] > insets[1] && insets[1] > insets[2])
        assertTrue(corners[0] > corners[1] && corners[1] > corners[2])
        // A spring may land past 1; the plate must still end at the selected plate, not past it.
        assertEquals(0.dp, categoryGlyphPlateInset(1.02f, metrics))
        assertEquals(metrics.corner, categoryGlyphPlateCorner(1.02f, metrics))
    }
}
