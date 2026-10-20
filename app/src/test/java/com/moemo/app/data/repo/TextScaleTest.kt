package com.moemo.app.data.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文本缩放 — the custom font-scale multiplier, and the grid of values it snaps to.
 *
 * The interesting property is the top of the range. Defining the scale in floats and deriving the
 * step count by division looks correct and is not: 0.45f / 0.05f is 8.9999998, so truncating gives 8
 * steps and the maximum the picker advertises is one the user can never actually reach.
 */
class TextScaleTest {

    /** The endpoints are reachable, which is the whole reason the range is defined in whole points. */
    @Test
    fun `both ends of the range survive snapping`() {
        assertEquals(85, TextScale.percent(TextScale.MIN_FACTOR))
        assertEquals(130, TextScale.percent(TextScale.MAX_FACTOR))
    }

    /** Values outside the range are pulled in rather than rejected — a slider cannot produce one. */
    @Test
    fun `out of range values clamp to the ends`() {
        assertEquals(TextScale.MIN_FACTOR, TextScale.snap(0.1f), 0.001f)
        assertEquals(TextScale.MAX_FACTOR, TextScale.snap(4f), 0.001f)
    }

    /** A dragged slider lands on a value the picker can put a thumb on. */
    @Test
    fun `an arbitrary value snaps onto the step grid`() {
        assertEquals(90, TextScale.percent(0.92f))
        // Nearest step, not next step up: 87% is a third of the way from 85 to 90, so it lands on 85.
        assertEquals(85, TextScale.percent(0.87f))
        assertEquals(90, TextScale.percent(0.88f))
        assertEquals(125, TextScale.percent(1.26f))
        assertEquals(100, TextScale.percent(1.01f))
    }

    /**
     * The step count a Material slider needs, and the one place a float would have been wrong: the
     * range spans ten positions, so eight intermediate stops.
     */
    @Test
    fun `the slider offers every value in the range`() {
        assertEquals(8, TextScale.STEPS)
        // Stated outright rather than derived: Material's `steps` is the count of *intermediate*
        // stops, so eight of them between the endpoints is ten positions — and the percentages are
        // what the card prints, which is the thing a person can actually check.
        val offered = (0..TextScale.STEPS + 1).map { step ->
            val raw = TextScale.MIN_FACTOR +
                step * (TextScale.MAX_FACTOR - TextScale.MIN_FACTOR) / (TextScale.STEPS + 1)
            TextScale.percent(raw)
        }
        assertEquals(listOf(85, 90, 95, 100, 105, 110, 115, 120, 125, 130), offered)
    }

    /** The percentage is what the card prints, so it has to round rather than truncate. */
    @Test
    fun `the printed percentage is a whole number in range`() {
        for (step in 0..150) {
            val factor = 0.5f + step * 0.01f
            val percent = TextScale.percent(factor)
            assertTrue("percent $percent out of range for $factor", percent in 85..130)
        }
    }
}