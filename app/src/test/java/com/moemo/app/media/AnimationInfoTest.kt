package com.moemo.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnimationInfoTest {

    @Test
    fun `reads frame count and duration from a gif`() {
        val info = animationInfo(gif(5, 5))

        assertEquals(2, info?.frameCount)
        assertEquals(100L, info?.durationMs)
    }

    @Test
    fun `treats a single frame gif as not animated`() {
        val info = animationInfo(gif(5))

        assertEquals(1, info?.frameCount)
    }

    @Test
    fun `gif delays follow the short delay rule`() {
        val delays = AnimatedTranscoder.parseGifDelays(gif(0, 5))

        assertEquals(100, delays[0])
        assertEquals(50, delays[1])
    }

    @Test
    fun `reads animated webp frames and duration`() {
        val info = animationInfo(animatedWebp(2))

        assertEquals(2, info?.frameCount)
        assertEquals(240L, info?.durationMs)
    }

    @Test
    fun `still webp reports one frame`() {
        val still = buildBytes {
            ascii("RIFF")
            zeros(4)
            ascii("WEBP")
            ascii("VP8 ")
            zeros(8)
        }

        val info = animationInfo(still)

        assertEquals(1, info?.frameCount)
        assertEquals(0L, info?.durationMs)
    }

    @Test
    fun `ignores bytes that are neither gif nor webp`() {
        assertNull(animationInfo("not an image at all".toByteArray()))
    }

    /** Minimal GIF: header without a global colour table, a delay per frame, then the trailer. */
    private fun gif(vararg delaysCentis: Int): ByteArray = buildBytes {
        ascii("GIF89a")
        bytes(1, 0, 1, 0) // width, height
        bytes(0, 0, 0) // packed (no colour table), background, aspect
        delaysCentis.forEach { delay ->
            bytes(0x21, 0xF9, 0x04, 0x00) // graphics control extension
            bytes(delay and 0xff, (delay shr 8) and 0xff)
            bytes(0x00, 0x00) // transparent index, block terminator
            bytes(0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0) // image descriptor
            bytes(0x02, 0x02, 0xAA, 0xBB, 0x00) // LZW minimum code size, one sub-block, terminator
        }
        bytes(0x3B) // trailer
    }

    /** Minimal animated WebP: VP8X carrying the animation flag, then ANMF frames of 120ms. */
    private fun animatedWebp(frames: Int): ByteArray = buildBytes {
        ascii("RIFF")
        zeros(4) // file size, not validated
        ascii("WEBP")
        ascii("VP8X")
        bytes(10, 0, 0, 0) // VP8X payload size
        bytes(0x02) // flags: animation
        zeros(9) // reserved
        repeat(frames) {
            ascii("ANMF")
            bytes(16, 0, 0, 0) // frame payload size
            zeros(12) // x, y, width-1, height-1
            bytes(120, 0, 0) // duration in ms, 24 bit little endian
            bytes(0) // keeps the next chunk aligned
        }
    }
}

private class ByteBuilder {
    private val out = ArrayList<Byte>()

    fun bytes(vararg values: Int) {
        values.forEach { out += it.toByte() }
    }

    fun zeros(count: Int) = bytes(*IntArray(count))

    fun ascii(text: String) {
        text.toByteArray(Charsets.US_ASCII).forEach { out += it }
    }

    fun build(): ByteArray = out.toByteArray()
}

private fun buildBytes(block: ByteBuilder.() -> Unit): ByteArray = ByteBuilder().apply(block).build()
