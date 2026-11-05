package com.moemo.app.media

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * The import rule, exercised on a device through the real [MediaConverter].
 *
 * **An import keeps the file the user picked.** These tests pin the two things that can silently
 * break when that is true. First, the bytes: a picked file must come out of an import bit-for-bit
 * identical, including a GIF and a PNG, because "we re-encoded it a little" is exactly the bug this
 * design exists to prevent. Second, the row: the stored extension and the animation facts are read
 * off the content, not the file name, so a mislabelled share does not produce a sticker nothing can
 * find.
 *
 * What is deliberately no longer asserted here is that an import converts anything. It does not: the
 * fill path ([FillConverter]) is the only place that encodes, and the grid plays the stored file as it
 * is — a WebM through the app's own decoder, a GIF or animated WebP through Coil.
 */
@RunWith(AndroidJUnit4::class)
class MediaConverterDeviceTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sandbox = File(context.cacheDir, "media-converter-test")

    @Before
    fun setUp() {
        sandbox.deleteRecursively()
        check(sandbox.mkdirs() || sandbox.isDirectory) { "cannot create test root $sandbox" }
    }

    @After
    fun tearDown() {
        sandbox.deleteRecursively()
    }

    @Test
    fun aPickedPngIsStoredByteForByte() {
        // The import is a copy. A lossless re-encode would also keep the pixels, so the assertion is
        // on the bytes: nothing was decoded and nothing was re-encoded.
        val source = png("still.png", alpha = false)

        val stored = store(source, "image/png", "still.png")

        assertEquals("image/png", stored.mimeType)
        assertEquals("png", stored.extension)
        assertIdentical(source, stored.file)
    }

    @Test
    fun aTransparentPngKeepsItsExactPixels() {
        // Alpha is the part a round trip through an encoder damages easiest.
        val source = png("alpha.png", alpha = true)

        val stored = store(source, "image/png", "alpha.png")

        assertIdentical(source, stored.file)
        // A byte-identical copy already implies identical pixels; this states it in the form the
        // transparent case cares about, so a future change to copy-then-encode cannot slip past.
        assertTrue(
            "the transparent pixels must come through untouched",
            pixelList(source).contentEquals(pixelList(stored.file)),
        )
    }

    @Test
    fun aJpegKeepsItsBytes() {
        // A JPEG used to be re-encoded to WebP at q95. That cost a second generation of loss on a
        // file the user already had, and 923ms of an import; now it is copied.
        val source = jpeg("photo.jpg")

        val stored = store(source, "image/jpeg", "photo.jpg")

        assertEquals("image/jpeg", stored.mimeType)
        assertEquals("jpg", stored.extension)
        assertIdentical(source, stored.file)
    }

    @Test
    fun anAnimatedGifKeepsItsFramesAndTiming() {
        // The animation facts the database row needs are read from the GIF's own structure, because
        // nothing decodes it any more. If that walk breaks, the sticker stops animating in the grid.
        val source = animatedGif("anim.gif")

        val stored = store(source, "image/gif", "anim.gif")

        assertEquals("image/gif", stored.mimeType)
        assertEquals("gif", stored.extension)
        assertIdentical(source, stored.file)
        assertEquals("the frame count the row records", GIF_FRAMES, stored.frameCount)
        assertEquals("the duration the row records", (GIF_FRAMES * FRAME_MS).toLong(), stored.durationMs)
        assertTrue("an animated GIF must be marked animated", stored.animated)
        assertEquals("the size the row records", WIDTH, stored.width)
        assertEquals("the size the row records", HEIGHT, stored.height)
    }

    @Test
    fun aOneFrameGifIsNotAnimated() {
        // A GIF that does not move is a still picture: the row must not claim an animation, or the
        // grid builds a display copy for a file that has nothing to play.
        val source = stillGif("still.gif")

        val stored = store(source, "image/gif", "still.gif")

        assertEquals("image/gif", stored.mimeType)
        assertTrue("a one-frame GIF must not be marked animated", !stored.animated)
    }

    @Test
    fun aFileAlreadyInACanonicalContainerIsUntouched() {
        val source = stillWebp("stored.webp")

        val stored = store(source, "image/webp", "stored.webp")

        assertEquals("image/webp", stored.mimeType)
        assertEquals("webp", stored.extension)
        assertIdentical(source, stored.file)
    }

    @Test
    fun theStoredExtensionFollowsTheContentNotTheName() {
        // A share can arrive with any name at all. Storing a WebP under a .bin name would make it
        // invisible to every extension-based reader in the app.
        val source = stillWebp("clip.bin")

        val stored = store(source, "application/octet-stream", "clip.bin")

        assertEquals("image/webp", stored.mimeType)
        assertEquals("webp", stored.extension)
    }

    @Test
    fun anUnreadableFileStillImports() {
        // The one thing an import must never do is lose the user's file because it could not be
        // described. A row with no dimensions is recoverable; a dropped import is not.
        val source = File(sandbox, "mystery.dat").apply { writeBytes(ByteArray(64) { 0x00 }) }

        val stored = store(source, "application/octet-stream", "mystery.dat")

        assertIdentical(source, stored.file)
        assertEquals("dat", stored.extension)
    }

    // region fixtures

    private fun png(name: String, alpha: Boolean): File {
        val file = File(sandbox, name)
        val bitmap = artwork(withAlpha = alpha)
        try {
            FileOutputStream(file).use { sink ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, sink))
            }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    private fun jpeg(name: String): File {
        val file = File(sandbox, name)
        val bitmap = artwork(withAlpha = false)
        try {
            FileOutputStream(file).use { sink ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, sink))
            }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    private fun stillWebp(name: String): File {
        val file = File(sandbox, name)
        val bitmap = artwork(withAlpha = false)
        try {
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSLESS
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            FileOutputStream(file).use { sink -> check(bitmap.compress(format, 100, sink)) }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    private fun stillGif(name: String): File {
        val file = File(sandbox, name)
        file.writeBytes(GifEncoder.encode(WIDTH, HEIGHT, listOf(GifEncoder.Frame(gradientPixels(0), FRAME_MS))))
        return file
    }

    private fun animatedGif(name: String): File {
        val file = File(sandbox, name)
        val writer = GifEncoder.Writer(WIDTH, HEIGHT)
        for (frame in 0 until GIF_FRAMES) {
            writer.addFrame(gradientPixels(frame), FRAME_MS)
        }
        file.writeBytes(writer.finish())
        return file
    }

    private fun artwork(withAlpha: Boolean): Bitmap {
        val pixels = IntArray(WIDTH * HEIGHT)
        for (y in 0 until HEIGHT) {
            for (x in 0 until WIDTH) {
                val r = x * 255 / (WIDTH - 1)
                val g = y * 255 / (HEIGHT - 1)
                val b = 128 + (x + y) % 96
                val a = if (withAlpha) 32 + x * 224 / (WIDTH - 1) else 255
                pixels[y * WIDTH + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    }

    private fun gradientPixels(frame: Int): IntArray {
        val pixels = IntArray(WIDTH * HEIGHT)
        for (y in 0 until HEIGHT) {
            for (x in 0 until WIDTH) {
                val r = (x * 255 / (WIDTH - 1) + frame * 40) % 256
                val g = (y * 255 / (HEIGHT - 1) + frame * 20) % 256
                val b = (128 + frame * 17) % 256
                pixels[y * WIDTH + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return pixels
    }

    // endregion

    // region helpers

    private class Stored(
        val file: File,
        val mimeType: String,
        val extension: String,
        val animated: Boolean,
        val frameCount: Int?,
        val durationMs: Long?,
        val width: Int?,
        val height: Int?,
    )

    /** Runs the real converter and writes what it would store, exactly as the import engine does. */
    private fun store(source: File, declaredMime: String, name: String): Stored {
        val media = MediaConverter.convert(source, declaredMime, name)
        val file = File(sandbox, "stored-" + name.substringBeforeLast('.').replace('.', '_') + "." + media.extension)
        file.parentFile?.mkdirs()
        runCatching { file.delete() }
        media.writeTo(file)
        return Stored(
            file = file,
            mimeType = media.mimeType,
            extension = media.extension,
            animated = media.animated,
            frameCount = media.frameCount,
            durationMs = media.durationMs,
            width = media.width,
            height = media.height,
        )
    }

    /** The import contract: the stored file is the picked file, byte for byte. */
    private fun assertIdentical(source: File, stored: File) {
        val before = source.readBytes()
        val after = stored.readBytes()
        assertEquals("the stored file must be the source's bytes", before.size, after.size)
        assertTrue("the stored file must be the source's bytes", before.contentEquals(after))
    }

    /** Every pixel of the file, decoded at full size, for an exact comparison. */
    private fun pixelList(file: File): IntArray {
        val bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
            ?: error("cannot decode " + file.name)
        return try {
            IntArray(bitmap.width * bitmap.height).also {
                bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val WIDTH = 96
        const val HEIGHT = 96
        const val GIF_FRAMES = 6
        const val FRAME_MS = 100
    }

    // endregion
}
