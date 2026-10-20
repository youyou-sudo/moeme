package com.moemo.app.media.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CtcDecoderTest {

    private val characters = listOf("a", "b", "c", " ")

    @Test
    fun `collapses repeats and drops blanks`() {
        // classes: 0 blank, 1 a, 2 b, 3 c, 4 space
        val output = FloatArray(5 * 5)
        set(output, steps = 5, classes = 5, t = 0, index = 1)
        set(output, steps = 5, classes = 5, t = 1, index = 1)
        set(output, steps = 5, classes = 5, t = 2, index = 0)
        set(output, steps = 5, classes = 5, t = 3, index = 2)
        set(output, steps = 5, classes = 5, t = 4, index = 3)

        val line = CtcDecoder.decode(output, longArrayOf(1, 5, 5), characters).single()

        assertEquals("abc", line.text)
        assertTrue(line.confidence in 0.9f..1.0f)
    }

    @Test
    fun `maps class index to dictionary offset by one`() {
        val output = FloatArray(1 * 1 * 5)
        set(output, steps = 1, classes = 5, t = 0, index = 4) // space

        val line = CtcDecoder.decode(output, longArrayOf(1, 1, 5), characters).single()

        assertEquals(" ", line.text)
    }

    @Test
    fun `all blanks produce empty text`() {
        val output = FloatArray(1 * 3 * 5)
        val lines = CtcDecoder.decode(output, longArrayOf(1, 3, 5), characters)

        assertEquals("", lines.single().text)
        assertEquals(0f, lines.single().confidence, 0f)
    }

    private fun set(output: FloatArray, steps: Int, classes: Int, t: Int, index: Int) {
        for (c in 0 until classes) output[t * classes + c] = 0.01f
        output[t * classes + index] = 1f
    }
}
