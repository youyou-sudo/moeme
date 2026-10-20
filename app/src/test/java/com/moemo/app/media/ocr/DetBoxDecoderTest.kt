package com.moemo.app.media.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetBoxDecoderTest {

    @Test
    fun `finds one box per connected text region`() {
        val size = 32
        val pred = FloatArray(size * size)
        // A solid high-probability block from (8,8) to (23,15): one horizontal text line.
        for (y in 8..15) {
            for (x in 8..23) pred[y * size + x] = 0.9f
        }

        val boxes = DetBoxDecoder.decode(pred, longArrayOf(1, 1, size.toLong(), size.toLong()), size, size)

        assertEquals(1, boxes.size)
        val box = boxes.single()
        assertTrue(box.left < 8f)
        assertTrue(box.top < 8f)
        assertTrue(box.right > 24f)
        assertTrue(box.bottom > 16f)
    }

    @Test
    fun `splits two separated lines`() {
        val size = 32
        val pred = FloatArray(size * size)
        for (y in 4..7) for (x in 4..27) pred[y * size + x] = 0.9f
        for (y in 20..23) for (x in 4..27) pred[y * size + x] = 0.9f

        val boxes = DetBoxDecoder.decode(pred, longArrayOf(1, 1, size.toLong(), size.toLong()), size, size)

        assertEquals(2, boxes.size)
        // Sorted top-to-bottom in reading order.
        assertTrue(boxes[0].top < boxes[1].top)
    }

    @Test
    fun `ignores regions below the box confidence threshold`() {
        val size = 16
        val pred = FloatArray(size * size)
        for (y in 4..11) for (x in 4..11) pred[y * size + x] = 0.4f // above binary threshold, below box threshold

        val boxes = DetBoxDecoder.decode(pred, longArrayOf(1, 1, size.toLong(), size.toLong()), size, size)

        assertTrue(boxes.isEmpty())
    }
}
