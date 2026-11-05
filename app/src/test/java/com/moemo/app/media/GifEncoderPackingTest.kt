package com.moemo.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import javax.imageio.ImageReader
import javax.imageio.metadata.IIOMetadataNode

/**
 * The packing modes are what make an animated GIF small, so they are tested by decoding the file
 * back the way a player does — frame by frame, onto a canvas that keeps what the previous frame
 * drew and honours its disposal method. Reading one frame in isolation would pass even when a delta
 * frame writes the wrong rectangle or a cropped frame is placed at the wrong offset, because the
 * damage is in the *composition*, not in any single frame.
 *
 * The expected output is always the frame the encoder was handed. That is the contract: cropping and
 * transparent-diff are allowed to change the bytes, never the picture.
 */
class GifEncoderPackingTest {

    @Test
    fun `a delta frame changes only what moved and still decodes as the input`() {
        val background = 0xFF202020.toInt()
        val red = 0xFFFF2020.toInt()
        val blue = 0xFF2020FF.toInt()
        val canvas = { dotX: Int, dotY: Int, speck: Boolean ->
            IntArray(SIZE * SIZE) { index ->
                val x = index % SIZE
                val y = index / SIZE
                when {
                    x in dotX until dotX + 2 && y in dotY until dotY + 2 -> red
                    speck && x == SIZE - 1 && y == 0 -> blue
                    else -> background
                }
            }
        }

        val frames = listOf(
            canvas(0, 0, false) to 100,
            canvas(4, 4, false) to 100,
            // The same picture again: it must lengthen the frame before it, not add one.
            canvas(4, 4, false) to 100,
            canvas(4, 4, true) to 100,
        )

        val decoded = decode(encode(frames, GifEncoder.FramePacking.DELTA))

        assertEquals("the duplicate frame was not merged", 3, decoded.size)
        assertEquals(10, decoded[0].delayCentis)
        assertEquals("the duplicate's delay vanished instead of being merged", 20, decoded[1].delayCentis)
        assertEquals(10, decoded[2].delayCentis)
        assertPixels(frames[0].first, decoded[0].pixels)
        assertPixels(frames[1].first, decoded[1].pixels)
        assertPixels(frames[3].first, decoded[2].pixels)
    }

    @Test
    fun `a delta frame is stored as the changed rectangle, not the whole canvas`() {
        val background = 0xFF202020.toInt()
        val red = 0xFFFF2020.toInt()
        // The second frame keeps the first dot and adds another one, so the *changed* area is one
        // 2x2 box in the corner even though the canvas is full of opaque background.
        val withDots = { dots: List<Int> -> IntArray(SIZE * SIZE) { index ->
            val x = index % SIZE
            val y = index / SIZE
            when {
                dots.any { x in it until it + 2 && y in it until it + 2 } -> red
                else -> background
            }
        } }
        val frames = listOf(withDots(listOf(0)) to 100, withDots(listOf(0, 6)) to 100)

        val reader = reader(encode(frames, GifEncoder.FramePacking.DELTA))
        try {
            // Two 2x2 squares in different corners: the second frame only has to touch a 2x2 box.
            assertEquals(2, reader.getWidth(1))
            assertEquals(2, reader.getHeight(1))
            assertEquals(6, imageDescriptor(reader, 1).getAttribute("imageLeftPosition").toInt())
        } finally {
            reader.dispose()
        }
    }

    @Test
    fun `content packing keeps transparency and erases where the previous frame was`() {
        val red = 0xFFFF2020.toInt()
        val square = { dotX: Int, dotY: Int ->
            IntArray(SIZE * SIZE) { index ->
                val x = index % SIZE
                val y = index / SIZE
                if (x in dotX until dotX + 2 && y in dotY until dotY + 2) red else TRANSPARENT
            }
        }
        val frames = listOf(square(0, 0) to 100, square(5, 5) to 100)

        val decoded = decode(encode(frames, GifEncoder.FramePacking.CONTENT))

        assertEquals(2, decoded.size)
        // The first frame is a cut-out: the second one must not inherit the square's old position.
        assertPixels(frames[0].first, decoded[0].pixels)
        assertPixels(frames[1].first, decoded[1].pixels)
    }

    @Test
    fun `content packing crops a transparent margin away`() {
        val red = 0xFFFF2020.toInt()
        val pixels = IntArray(SIZE * SIZE) { index ->
            val x = index % SIZE
            val y = index / SIZE
            if (x in 3 until 5 && y in 4 until 6) red else TRANSPARENT
        }
        val reader = reader(encode(listOf(pixels to 100), GifEncoder.FramePacking.CONTENT))
        try {
            assertEquals(2, reader.getWidth(0))
            assertEquals(2, reader.getHeight(0))
            assertEquals(3, imageDescriptor(reader, 0).getAttribute("imageLeftPosition").toInt())
            assertEquals(4, imageDescriptor(reader, 0).getAttribute("imageTopPosition").toInt())
        } finally {
            reader.dispose()
        }
    }

    @Test
    fun `delta packing refuses a frame that would have to erase a pixel`() {
        val red = 0xFFFF2020.toInt()
        val covered = IntArray(SIZE * SIZE) { red }
        val cutOut = IntArray(SIZE * SIZE) { index ->
            if (index % SIZE < 2 && index / SIZE < 2) TRANSPARENT else red
        }

        // GIF cannot draw "nothing" over a pixel the previous frame painted, so the writer has to
        // refuse instead of quietly leaving a trail behind the animation.
        assertThrows(GifEncoder.TransparentFrameException::class.java) {
            encode(listOf(covered to 100, cutOut to 100), GifEncoder.FramePacking.DELTA)
        }
    }

    @Test
    fun `the palette cap is honoured`() {
        val pixels = IntArray(SIZE * SIZE) { index ->
            val step = index % 8
            (0xFF shl 24) or (step * 32 shl 16) or (step * 24 shl 8) or (255 - step * 32)
        }
        val gif = encode(listOf(pixels to 100), GifEncoder.FramePacking.FULL, maxColors = 4)
        val image = reader(gif).let { reader ->
            try {
                reader.read(0)
            } finally {
                reader.dispose()
            }
        }
        val colours = HashSet<Int>()
        for (y in 0 until image.height) {
            for (x in 0 until image.width) colours.add(image.getRGB(x, y))
        }
        assertTrue("palette cap ignored: $colours", colours.size <= 4)
    }

    @Test
    fun `delta packing is what makes a mostly-still animation small`() {
        // A gradient background stays put while a small square moves across it — the shape almost
        // every screen recording and most sticker packs have. This is the mechanism the whole
        // feature exists for, so the test asserts the *size*, not only the pixels.
        val width = 48
        val height = 48
        val frames = (0 until 16).map { step ->
            IntArray(width * height) { index ->
                val x = index % width
                val y = index / width
                if (x in step * 2 until step * 2 + 4 && y in 20 until 24) {
                    0xFFFF2020.toInt()
                } else {
                    (0xFF shl 24) or ((x * 4) shl 16) or ((y * 4) shl 8) or ((x + y) * 2)
                }
            } to 100
        }
        val full = encodeAt(frames, GifEncoder.FramePacking.FULL, width, height)
        val delta = encodeAt(frames, GifEncoder.FramePacking.DELTA, width, height)
        assertTrue(
            "delta packing saved nothing: full=${full.size} delta=${delta.size}",
            delta.size < full.size * 0.8,
        )
    }

    @Test
    fun `content packing is what makes a cut-out sticker small`() {
        // A transparent canvas with a small subject: the empty margin is the bulk of every frame,
        // and crop-and-dispose makes the file roughly subject-sized.
        val width = 64
        val height = 64
        val frames = (0 until 12).map { step ->
            IntArray(width * height) { index ->
                val x = index % width
                val y = index / width
                if (x in 24 + step until 32 + step && y in 28 until 36) {
                    0xFF20C020.toInt()
                } else {
                    TRANSPARENT
                }
            } to 100
        }
        val full = encodeAt(frames, GifEncoder.FramePacking.FULL, width, height)
        val content = encodeAt(frames, GifEncoder.FramePacking.CONTENT, width, height)
        // Measured on this fixture: 2682 -> 1377 bytes, so roughly half the file. The exact ratio
        // depends on how well the transparent margin compresses (a flat index-0 run is cheap even
        // inside a full frame), which is why the assertion is a budget rather than an equality.
        assertTrue(
            "content packing saved nothing: full=${full.size} content=${content.size}",
            content.size < full.size * 0.6,
        )
    }

    private fun encodeAt(
        frames: List<Pair<IntArray, Int>>,
        packing: GifEncoder.FramePacking,
        width: Int,
        height: Int,
    ): ByteArray {
        val writer = GifEncoder.Writer(
            width = width,
            height = height,
            threads = 1,
            options = GifEncoder.Options(packing = packing),
        )
        try {
            frames.forEach { (pixels, duration) -> writer.addFrame(pixels, duration) }
            return writer.finish()
        } finally {
            writer.close()
        }
    }

    private fun encode(
        frames: List<Pair<IntArray, Int>>,
        packing: GifEncoder.FramePacking,
        maxColors: Int = 255,
    ): ByteArray {
        val writer = GifEncoder.Writer(
            width = SIZE,
            height = SIZE,
            threads = 1,
            options = GifEncoder.Options(maxColors = maxColors, packing = packing),
        )
        try {
            frames.forEach { (pixels, duration) -> writer.addFrame(pixels, duration) }
            return writer.finish()
        } finally {
            writer.close()
        }
    }

    private class DecodedFrame(val pixels: IntArray, val delayCentis: Int)

    /** Decodes [gif] the way a player does: each frame composited onto the running canvas. */
    private fun decode(gif: ByteArray): List<DecodedFrame> {
        val reader = reader(gif)
        try {
            val canvas = IntArray(SIZE * SIZE)
            val frames = ArrayList<DecodedFrame>()
            for (index in 0 until reader.getNumImages(true)) {
                val image = reader.read(index)
                val descriptor = imageDescriptor(reader, index)
                val left = descriptor.getAttribute("imageLeftPosition").toInt()
                val top = descriptor.getAttribute("imageTopPosition").toInt()
                for (y in 0 until image.height) {
                    for (x in 0 until image.width) {
                        val argb = image.getRGB(x, y)
                        // A transparent index means "leave what is on the canvas".
                        if ((argb ushr 24) == 0) continue
                        canvas[(top + y) * SIZE + (left + x)] = argb
                    }
                }
                frames.add(DecodedFrame(canvas.copyOf(), delayCentis(reader, index)))
                if (disposalMethod(reader, index) == "restoreToBackgroundColor") {
                    for (y in 0 until image.height) {
                        for (x in 0 until image.width) {
                            canvas[(top + y) * SIZE + (left + x)] = TRANSPARENT
                        }
                    }
                }
            }
            return frames
        } finally {
            reader.dispose()
        }
    }

    private fun assertPixels(expected: IntArray, actual: IntArray) {
        for (index in expected.indices) {
            assertEquals(
                "pixel " + (index % SIZE) + "," + (index / SIZE),
                expected[index],
                actual[index],
            )
        }
    }

    private fun reader(gif: ByteArray): ImageReader {
        val input = ImageIO.createImageInputStream(ByteArrayInputStream(gif))
            ?: error("ImageIO gave no input stream")
        val reader = ImageIO.getImageReadersByFormatName("gif").next()
        reader.setInput(input, false, false)
        return reader
    }

    private fun metadataRoot(reader: ImageReader, frame: Int): IIOMetadataNode =
        reader.getImageMetadata(frame)
            .getAsTree("javax_imageio_gif_image_1.0") as IIOMetadataNode

    private fun imageDescriptor(reader: ImageReader, frame: Int): IIOMetadataNode =
        metadataRoot(reader, frame)
            .getElementsByTagName("ImageDescriptor").item(0) as IIOMetadataNode

    private fun control(reader: ImageReader, frame: Int): IIOMetadataNode =
        metadataRoot(reader, frame)
            .getElementsByTagName("GraphicControlExtension").item(0) as IIOMetadataNode

    private fun delayCentis(reader: ImageReader, frame: Int): Int =
        control(reader, frame).getAttribute("delayTime").toInt()

    private fun disposalMethod(reader: ImageReader, frame: Int): String =
        control(reader, frame).getAttribute("disposalMethod")

    private companion object {
        const val SIZE = 8
        const val TRANSPARENT = 0
    }
}
