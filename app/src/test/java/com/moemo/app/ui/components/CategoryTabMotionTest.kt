package com.moemo.app.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tab's selection is one progress, and only the plate is drawn from it. The tab's own size and its
 * artwork's opacity are not part of the answer: a strip that shrinks and fades its unselected tabs
 * reads as a row of disabled controls with one enabled, which is exactly what it must not be.
 *
 * The plate is what is left, so it must be a faithful view of that one value: out at rest, fully in
 * when selected, nothing in between arriving on a different clock, and the spring's overshoot clamped
 * away — an overshooting tone reads as a glitch rather than as expression.
 */
class CategoryTabMotionTest {

    @Test
    fun `an unselected tab keeps only its resting tone`() {
        assertEquals(0f, categoryTabPlate(0f), 0f)
        assertEquals(GLYPH_PLATE_REST_ALPHA, categoryGlyphPlateAlpha(0f), 0f)
    }

    @Test
    fun `a selected tab is fully toned`() {
        assertEquals(1f, categoryTabPlate(1f), 0f)
        assertEquals(1f, categoryGlyphPlateAlpha(1f), 0f)
    }

    @Test
    fun `the transition passes through every in-between value rather than jumping`() {
        val half = 0.5f

        assertTrue(categoryTabPlate(half) > 0f && categoryTabPlate(half) < 1f)
        assertTrue(
            categoryGlyphPlateAlpha(half) > GLYPH_PLATE_REST_ALPHA &&
                categoryGlyphPlateAlpha(half) < 1f,
        )
    }

    /**
     * An unselected glyph tab paints its own plate, and that plate is the selection's tone. If it
     * were painted at full strength at rest it would be the same fill as the selected chip, and a
     * strip of unselected tabs would read as a strip of selected ones — so the disc, and only the
     * disc, carries the rest tone.
     */
    @Test
    fun `an unselected glyph plate stays fainter than the selected one`() {
        assertTrue(categoryGlyphPlateAlpha(0f) < categoryGlyphPlateAlpha(1f))
        assertEquals(1f, categoryGlyphPlateAlpha(1.02f), 0f)
    }

    /**
     * The spatial spring lands with about a percent of overshoot. The tone must stop at its ends
     * instead of carrying that out-of-range value into the frame.
     */
    @Test
    fun `spring overshoot is clamped at the plate's tone`() {
        assertEquals(1f, categoryTabPlate(1.02f), 0f)
    }

    /**
     * The glyph tab's plate is one shape, so its first frame must be exactly the disc the glyph
     * paints for itself and its last must be exactly the selected plate. Only the frames in between
     * are new, which is what keeps the resting look of the strip unchanged.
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
