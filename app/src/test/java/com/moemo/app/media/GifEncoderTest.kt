package com.moemo.app.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import javax.imageio.ImageReader
import javax.imageio.metadata.IIOMetadataNode

/**
 * The fill path has no other GIF encoder to lean on, so these tests read the produced bytes back
 * with the JDK's GIF decoder: frames, delays, dimensions and, most importantly, transparency.
 */
class GifEncoderTest {

    @Test
    fun `a still image keeps its transparent pixels`() {
        val pixels = intArrayOf(
            TRANSPARENT, RED, GREEN,
            BLUE, TRANSPARENT, 0xFFFFFFFF.toInt(),
        )
        val gif = GifEncoder.encode(3, 2, listOf(GifEncoder.Frame(pixels, 100)))

        val reader = reader(gif)
        try {
            assertEquals(1, reader.getNumImages(true))
            assertEquals(3, reader.getWidth(0))
            assertEquals(2, reader.getHeight(0))

            val image = reader.read(0)
            assertEquals(0, image.getRGB(0, 0) ushr 24)
            assertEquals(0, image.getRGB(1, 1) ushr 24)
            assertEquals(RED, image.getRGB(1, 0))
            assertEquals(GREEN, image.getRGB(2, 0))
            assertEquals(BLUE, image.getRGB(0, 1))
            assertEquals(0xFFFFFFFF.toInt(), image.getRGB(2, 1))
        } finally {
            reader.dispose()
        }
    }

    @Test
    fun `an animation reports every frame and its delay`() {
        val gif = GifEncoder.encode(
            width = 2,
            height = 2,
            frames = listOf(
                GifEncoder.Frame(solid(RED), 100),
                GifEncoder.Frame(solid(GREEN), 200),
                GifEncoder.Frame(solid(BLUE), 300),
            ),
        )

        val reader = reader(gif)
        try {
            assertEquals(3, reader.getNumImages(true))
            assertEquals(10, delayCentis(reader, 0))
            assertEquals(20, delayCentis(reader, 1))
            assertEquals(30, delayCentis(reader, 2))
        } finally {
            reader.dispose()
        }
    }

    @Test
    fun `animation metadata sees each encoded frame`() {
        val gif = GifEncoder.encode(
            2,
            2,
            listOf(
                GifEncoder.Frame(solid(RED), 100),
                GifEncoder.Frame(solid(GREEN), 200),
                GifEncoder.Frame(solid(BLUE), 300),
            ),
        )
        assertEquals(3, animationInfo(gif)?.frameCount)
        assertEquals(600L, animationInfo(gif)?.durationMs)
        assertEquals(3, AnimatedTranscoder.parseGifDelays(gif).size)
    }

    @Test
    fun `a picture with more than 255 colours is quantised but decodable`() {
        val width = 32
        val height = 32
        val pixels = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            // 32 * 32 * 32 distinct-ish colours, far past a GIF palette.
            (0xFF shl 24) or ((x * 8) shl 16) or ((y * 8) shl 8) or ((x + y) * 4)
        }

        val gif = GifEncoder.encode(width, height, listOf(GifEncoder.Frame(pixels, 100)))
        val reader = reader(gif)
        try {
            assertEquals(1, reader.getNumImages(true))
            assertEquals(width, reader.getWidth(0))
            assertEquals(height, reader.getHeight(0))
            assertEquals(width, reader.read(0).width)
        } finally {
            reader.dispose()
        }
    }

    @Test
    fun `LZW keeps every pixel after the dictionary widens`() {
        // A noisy 16-colour picture crosses the 9→10→11-bit code boundaries repeatedly. The old
        // encoder widened one code too early and only strict decoders noticed; ImageIO reads the
        // header happily, so comparing pixels (not just dimensions) is what catches it.
        val width = 192
        val height = 192
        val palette = intArrayOf(
            RED, GREEN, BLUE, 0xFFFFFFFF.toInt(), 0xFFFFFF00.toInt(), 0xFF00FFFF.toInt(),
            0xFFFF00FF.toInt(), 0xFF808080.toInt(), 0xFF800000.toInt(), 0xFF008000.toInt(),
            0xFF000080.toInt(), 0xFF808000.toInt(), 0xFF008080.toInt(), 0xFF800080.toInt(),
            0xFFC0C0C0.toInt(), TRANSPARENT,
        )
        var seed = 123456789L
        val pixels = IntArray(width * height) {
            seed = seed * 1664525L + 1013904223L
            palette[((seed ushr 16).toInt() and 0x7FFFFFFF) % palette.size]
        }

        val gif = GifEncoder.encode(width, height, listOf(GifEncoder.Frame(pixels, 100)))
        val reader = reader(gif)
        try {
            val image = reader.read(0)
            for (index in pixels.indices) {
                val expected = pixels[index]
                val actual = image.getRGB(index % width, index / width)
                if ((expected ushr 24) == 0) {
                    assertEquals("alpha at " + index, 0, actual ushr 24)
                } else {
                    assertEquals("pixel at " + index, expected, actual)
                }
            }
        } finally {
            reader.dispose()
        }
    }

    @Test
    fun `frames encoded on a worker pool are byte-identical to the synchronous writer`() {
        // The fill path may hand frames to several threads; frames are independent, so the file
        // must still come out byte for byte the same. A reordering bug here would change pixels or
        // corrupt the LZW stream, which is exactly what a decoded comparison would miss.
        val width = 96
        val height = 96
        val frames = (0 until 6).map { frame ->
            val pixels = IntArray(width * height) { index ->
                val x = index % width
                val y = index / width
                if ((x + y + frame) % 17 == 0) {
                    TRANSPARENT
                } else {
                    val r = (x * 255 / width + frame * 5) and 0xFF
                    val g = (y * 255 / height) and 0xFF
                    val b = ((x + y) * 3 + frame * 7) and 0xFF
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            GifEncoder.Frame(pixels, 100 + frame * 10)
        }

        val sequential = GifEncoder.encode(width, height, frames)
        val writer = GifEncoder.Writer(width, height, threads = 3)
        try {
            frames.forEach { writer.addFrame(it.pixels, it.durationMs) }
            val parallel = writer.finish()
            assertArrayEquals("a worker pool must not change a byte of the GIF", sequential, parallel)
        } finally {
            writer.close()
        }
    }

    @Test
    fun `a bad canvas is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            GifEncoder.encode(0, 2, listOf(GifEncoder.Frame(IntArray(0), 100)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GifEncoder.encode(2, 2, listOf(GifEncoder.Frame(IntArray(3), 100)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GifEncoder.encode(2, 2, emptyList())
        }
    }

    private fun solid(colour: Int): IntArray = IntArray(4) { colour }

    private fun reader(gif: ByteArray): ImageReader {
        val input = ImageIO.createImageInputStream(ByteArrayInputStream(gif))
            ?: error("ImageIO gave no input stream")
        val reader = ImageIO.getImageReadersByFormatName("gif").next()
        reader.setInput(input, false, false)
        return reader
    }

    private fun delayCentis(reader: ImageReader, frame: Int): Int {
        val metadata = reader.getImageMetadata(frame)
        val root = metadata.getAsTree("javax_imageio_gif_image_1.0") as IIOMetadataNode
        val control = root.getElementsByTagName("GraphicControlExtension").item(0) as IIOMetadataNode
        return control.getAttribute("delayTime").toInt()
    }

    private companion object {
        const val TRANSPARENT = 0x00000000
        const val RED = 0xFFFF0000.toInt()
        const val GREEN = 0xFF00FF00.toInt()
        const val BLUE = 0xFF0000FF.toInt()
    }
}