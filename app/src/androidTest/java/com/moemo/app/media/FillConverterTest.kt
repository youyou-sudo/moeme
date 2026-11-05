package com.moemo.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moemo.app.data.db.MoemoDatabase
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.StickerRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.abs

/**
 * Exercises the fill converter on a real device: Android's decoders, the pure-Kotlin GIF encoder,
 * the vendored libwebp encoder/decoder and the native WebM codec all have to agree on the bytes
 * before a fill can be trusted.
 *
 * Imports now live in the canonical containers, so the sources here are built the same way the
 * library stores them: WebM for animations and WebP for stills, alongside legacy GIF/PNG rows that
 * the mixed library still holds. Cases that need a native codec are skipped on a build without it
 * (arm64 only), rather than passing without proving anything.
 *
 * A throw-away cache directory is used, and every source is generated in the test instead of being
 * checked in, so the test says exactly which pixels it expects.
 */
@RunWith(AndroidJUnit4::class)
class FillConverterTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sandbox = File(context.cacheDir, "fill-converter-test")

    private lateinit var converter: FillConverter

    @Before
    fun setUp() {
        sandbox.deleteRecursively()
        check(sandbox.mkdirs() || sandbox.isDirectory) { "cannot create test root $sandbox" }
        File(context.cacheDir, "fill").deleteRecursively()
        File(context.cacheDir, "fill-tmp").deleteRecursively()
        converter = FillConverter(context)
    }

    @After
    fun tearDown() {
        sandbox.deleteRecursively()
        File(context.cacheDir, "fill").deleteRecursively()
        File(context.cacheDir, "fill-tmp").deleteRecursively()
    }

    // region legacy rows

    @Test
    fun transparentPngBecomesOneFrameGifWithAlpha() {
        val source = transparentPng("still.png")

        val prepared = converter.prepare(sticker("still-png", "png"), source, FillFormat.GIF)

        assertEquals("gif", prepared.extension)
        assertEquals("image/gif", prepared.mimeType)
        val bytes = prepared.file.readBytes()
        assertEquals(1, animationInfo(bytes)?.frameCount)

        val decoded = BitmapFactory.decodeFile(prepared.file.absolutePath)
        assertNotNull(decoded)
        assertEquals(32, decoded.width)
        assertEquals(32, decoded.height)
        assertEquals(0, Color.alpha(decoded.getPixel(0, 0)))
        assertEquals(Color.RED, decoded.getPixel(15, 15))
    }

    @Test
    fun largeStillGifKeepsEveryColour() {
        // 192x192 of noise over 16 colours forces the GIF LZW dictionary through several code-size
        // widenings. A wrong widening makes strict decoders produce colour noise or black.
        val width = 192
        val height = 192
        val palette = intArrayOf(
            Color.RED, Color.GREEN, Color.BLUE, Color.WHITE, Color.YELLOW, Color.CYAN,
            Color.MAGENTA, Color.GRAY, 0xFF800000.toInt(), 0xFF008000.toInt(),
            0xFF000080.toInt(), 0xFF808000.toInt(), 0xFF008080.toInt(), 0xFF800080.toInt(),
            0xFFC0C0C0.toInt(), Color.TRANSPARENT,
        )
        var seed = 123456789L
        val pixels = IntArray(width * height) {
            seed = seed * 1664525L + 1013904223L
            palette[((seed ushr 16).toInt() and 0x7FFFFFFF) % palette.size]
        }
        val bitmap = createBitmap(width, height)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        val source = File(sandbox, "large.png")
        FileOutputStream(source).use { sink ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, sink))
        }
        bitmap.recycle()

        val prepared = converter.prepare(sticker("large-still", "png"), source, FillFormat.GIF)
        val decoded = BitmapFactory.decodeFile(prepared.file.absolutePath)
        assertNotNull(decoded)
        val actual = IntArray(width * height)
        decoded.getPixels(actual, 0, width, 0, 0, width, height)
        for (index in pixels.indices) {
            val expected = pixels[index]
            val got = actual[index]
            if (Color.alpha(expected) == 0) {
                assertEquals("alpha at " + index, 0, Color.alpha(got))
            } else {
                assertEquals("pixel at " + index, expected, got)
            }
        }
    }

    @Test
    fun jpegFillsTransparentPixelsWithWhite() {
        val source = transparentPng("still.png")

        val prepared = converter.prepare(sticker("still-jpeg", "png"), source, FillFormat.JPEG)

        assertEquals("jpg", prepared.extension)
        val decoded = BitmapFactory.decodeFile(prepared.file.absolutePath)
        assertNotNull(decoded)
        val corner = decoded.getPixel(0, 0)
        assertTrue("corner should be near white, was " + Integer.toHexString(corner), Color.red(corner) > 200)
        assertTrue(Color.green(corner) > 200)
        assertTrue(Color.blue(corner) > 200)
        val red = decoded.getPixel(15, 15)
        assertTrue("center should stay red, was " + Integer.toHexString(red), Color.red(red) > 180)
        assertTrue(Color.green(red) < 90)
        assertTrue(Color.blue(red) < 90)
    }

    // endregion

    // region canonical still rows

    @Test
    fun stillPngBecomesLosslessWebp() {
        // The canonical still format has to keep the artwork exactly: a transparent sticker that
        // gained a fringe or lost a palette entry would be visibly wrong in every app it fills.
        assumeTrue(StillWebpEncoder.isSupported())
        val source = transparentPng("still.png")

        val prepared = converter.prepare(sticker("still-webp", "png"), source, FillFormat.WEBP)

        assertEquals("webp", prepared.extension)
        assertEquals("image/webp", prepared.mimeType)
        assertNotSame(source, prepared.file)
        val decoded = BitmapFactory.decodeFile(prepared.file.absolutePath)
        assertNotNull(decoded)
        assertEquals(32, decoded.width)
        assertEquals(32, decoded.height)
        assertEquals(0, Color.alpha(decoded.getPixel(0, 0)))
        assertEquals(Color.RED, decoded.getPixel(15, 15))
        decoded.recycle()
    }

    @Test
    fun stillWebpFillIsNotReencoded() {
        // A WebP import is already the requested canonical file: re-encoding it would only lose
        // quality, so the fill must hand the stored bytes through untouched.
        val source = stillWebp("stored.webp")
        val row = sticker("stored-webp", "webp")

        val prepared = converter.prepare(row, source, FillFormat.WEBP)

        assertSame(source, prepared.file)
        assertEquals("image/webp", prepared.mimeType)
        assertEquals("webp", prepared.extension)
        assertTrue(source.readBytes().contentEquals(prepared.file.readBytes()))
    }

    @Test
    fun stillPngFillIsNotReencoded() {
        val source = transparentPng("stored.png")

        val prepared = converter.prepare(sticker("stored-png", "png"), source, FillFormat.PNG)

        assertSame(source, prepared.file)
        assertEquals("image/png", prepared.mimeType)
    }

    @Test
    fun repeatedFillReusesTheCachedConversion() {
        // The cache is what keeps a second tap on the same sticker from paying for the whole
        // encode again; a stale mtime would mean the conversion ran twice.
        val source = transparentPng("cached.png")
        val row = sticker("cached", "png")

        val first = converter.prepare(row, source, FillFormat.GIF)
        check(first.file.setLastModified(CACHED_MTIME))
        val second = converter.prepare(row, source, FillFormat.GIF)

        assertEquals(first.file.absolutePath, second.file.absolutePath)
        assertEquals(CACHED_MTIME, second.file.lastModified())
    }

    // endregion

    // region animations

    @Test
    fun aStoredOriginalGifStillFillsEveryFormat() {
        // This is the workflow the library now depends on. An import keeps the GIF's own bytes, so
        // every format a fill can be asked for has to come out of a plain GIF original — the
        // canonical containers are no longer guaranteed to be what is on disk.
        val source = animatedGif("original.gif")

        val gif = converter.prepare(sticker("orig-gif", "gif"), source, FillFormat.GIF)
        assertEquals("gif", gif.extension)
        // A GIF filling as GIF is the source itself, handed through without a second generation.
        assertSame("a GIF fill of a GIF must not re-encode", source, gif.file)
        assertEquals(2, animationInfo(gif.file.readBytes())?.frameCount)

        val png = converter.prepare(sticker("orig-png", "gif"), source, FillFormat.PNG)
        assertEquals("png", png.extension)
        val first = BitmapFactory.decodeFile(png.file.absolutePath)
        assertNotNull("the fill must decode", first)
        try {
            assertEquals(Color.RED, first.getPixel(0, 0))
        } finally {
            first.recycle()
        }

        // The WEBP/M mode still yields the library's own animated container.
        assumeTrue(WebmTranscoder.isSupported())
        val webm = converter.prepare(sticker("orig-webm", "gif"), source, FillFormat.WEBP)
        assertEquals("webm", webm.extension)
        assertEquals(2, framesOf(webm.file).size)
    }

    @Test
    fun animatedGifBecomesWebm() {
        // The WEBP/M mode follows the source: an animation is filled as WebM (VP9) with every frame
        // and its own duration, instead of being re-wrapped or flattened.
        assumeTrue(WebmTranscoder.isSupported())
        val source = animatedGif("anim.gif")

        val prepared = converter.prepare(sticker("anim-gif-webm", "gif"), source, FillFormat.WEBP)

        assertEquals("webm", prepared.extension)
        assertEquals("video/webm", prepared.mimeType)
        assertTrue(
            "the fill must be encoded as VP9",
            String(prepared.file.readBytes(), Charsets.ISO_8859_1).contains("V_VP9"),
        )
        val frames = framesOf(prepared.file)
        assertEquals(2, frames.size)
        frames.forEach { frame ->
            assertTrue("duration " + frame.durationMs, frame.durationMs in 80..120)
        }
        assertColour("frame 1", frames[0].argbAt(0, 0), Color.RED)
        assertColour("frame 2", frames[1].argbAt(0, 0), Color.GREEN)
    }

    @Test
    fun animatedGifBecomesFirstFramePng() {
        // PNG keeps the first frame of an animation; dropping the rest is intended, but the frame
        // and its transparency must be the real first frame, not a blank canvas.
        val source = animatedGif("anim.gif")

        val prepared = converter.prepare(sticker("anim-png", "gif"), source, FillFormat.PNG)

        assertEquals("png", prepared.extension)
        assertEquals("image/png", prepared.mimeType)
        val decoded = BitmapFactory.decodeFile(prepared.file.absolutePath)
        assertNotNull(decoded)
        assertEquals(4, decoded.width)
        assertEquals(4, decoded.height)
        assertEquals(Color.RED, decoded.getPixel(0, 0))
    }

    @Test
    fun animatedWebpBecomesAnimatedGif() {
        assumeTrue(AnimatedTranscoder.isSupported())
        val gif = animatedGif("anim.gif")
        val webp = File(sandbox, "anim.webp")
        val result = AnimatedTranscoder.run(gif, webp, maxSide = 4, quality = 90)
        assertEquals(2, result.frames)

        val prepared = converter.prepare(sticker("anim-webp-gif", "webp"), webp, FillFormat.GIF)

        assertEquals("gif", prepared.extension)
        val bytes = prepared.file.readBytes()
        assertEquals(2, animationInfo(bytes)?.frameCount)
        assertEquals(2, AnimatedTranscoder.parseGifDelays(bytes).size)
    }

    @Test
    fun animatedWebpFillsAsWebm() {
        // The pair is chosen by kind, not by source container: an animated WebP is an animation, so
        // the WEBP/M mode writes it as WebM (VP9).
        assumeTrue(WebmTranscoder.isSupported())
        assumeTrue(AnimatedTranscoder.isSupported())
        val gif = animatedGif("anim.gif")
        val webp = File(sandbox, "pair.webp")
        AnimatedTranscoder.run(gif, webp, maxSide = 4, quality = 90)

        val prepared = converter.prepare(sticker("anim-webp-pair", "webp"), webp, FillFormat.WEBP)

        assertEquals("webm", prepared.extension)
        assertEquals("video/webm", prepared.mimeType)
        assertEquals(2, framesOf(prepared.file).size)
    }

    @Test
    fun animatedWebmFillsEveryFormat() {
        // The canonical animated sticker is a WebM, and WebM has no platform image decoder: every
        // target format has to be produced from the native frame reader, alpha included.
        assumeTrue(WebmTranscoder.isSupported())
        assumeTrue(AnimatedTranscoder.isSupported())
        val source = animatedWebm("anim.webm")

        val gif = converter.prepare(sticker("webm-gif", "webm"), source, FillFormat.GIF)
        assertEquals("gif", gif.extension)
        assertEquals("image/gif", gif.mimeType)
        val frames = framesOf(gif.file)
        assertEquals(2, frames.size)
        frames.forEach { frame ->
            assertTrue("duration " + frame.durationMs, frame.durationMs in 80..120)
        }
        // The produced GIF may store a frame as a sub-rectangle (transparent-diff / crop), so it is
        // read back with the platform still decoder rather than with `Movie`: the deprecated Movie
        // API stretches each frame to the logical screen, which would report a cropped frame as if
        // it had filled the canvas. BitmapFactory composites the first frame onto that canvas, which
        // is what every gallery and chat app does with the file.
        val firstFrame = BitmapFactory.decodeFile(gif.file.absolutePath)
        assertNotNull("the produced GIF must decode", firstFrame)
        try {
            assertEquals("corner alpha", 0, Color.alpha(firstFrame.getPixel(0, 0)))
            assertColour("gif frame 1", firstFrame.getPixel(8, 8), Color.RED)
        } finally {
            firstFrame.recycle()
        }

        // WEBP/M with a WebM source: already the animated canonical container, so it is handed
        // through byte for byte rather than re-encoded.
        val webm = converter.prepare(sticker("webm-native", "webm"), source, FillFormat.WEBP)
        assertSame(source, webm.file)
        assertEquals("webm", webm.extension)
        assertEquals("video/webm", webm.mimeType)

        val png = converter.prepare(sticker("webm-png", "webm"), source, FillFormat.PNG)
        assertEquals("png", png.extension)
        assertEquals("image/png", png.mimeType)
        val pngBitmap = BitmapFactory.decodeFile(png.file.absolutePath)
        assertNotNull(pngBitmap)
        assertEquals(0, Color.alpha(pngBitmap.getPixel(0, 0)))
        assertColour("png centre", pngBitmap.getPixel(8, 8), Color.RED)
        pngBitmap.recycle()

        val jpeg = converter.prepare(sticker("webm-jpeg", "webm"), source, FillFormat.JPEG)
        assertEquals("jpg", jpeg.extension)
        assertEquals("image/jpeg", jpeg.mimeType)
        val jpegBitmap = BitmapFactory.decodeFile(jpeg.file.absolutePath)
        assertNotNull(jpegBitmap)
        val corner = jpegBitmap.getPixel(0, 0)
        assertTrue(
            "corner should be white, was " + Integer.toHexString(corner),
            Color.red(corner) > 200 && Color.green(corner) > 200 && Color.blue(corner) > 200,
        )
        assertColour("jpeg centre", jpegBitmap.getPixel(9, 9), Color.RED)
        jpegBitmap.recycle()
    }

    // region fixed GIF conversion

    @Test
    fun gifConversionKeepsTheSourceCanvasAndFrameTiming() {
        // The FFmpeg graph the bot uses changes the container and nothing else: same canvas, same
        // number of frames, same total playing time. There is no tier to pick any more, so this is
        // the contract every conversion has to meet.
        assumeTrue(WebmTranscoder.isSupported())
        val source = movingSquareWebm("fixed.webm", size = 96, frames = 6)

        val prepared = converter.prepare(sticker("gif-fixed", "webm"), source, FillFormat.GIF)

        val frames = framesOf(prepared.file)
        assertEquals(6, frames.size)
        assertEquals(96, frames[0].width)
        assertEquals(96, frames[0].height)
        assertEquals(600, frames.sumOf { it.durationMs })
    }

    @Test
    fun gifConversionIsCachedPerSticker() {
        // One conversion per sticker and container: the fill path and the import-time warm-up must
        // land on the same file, and a second tap must not pay for a second FFmpeg run.
        assumeTrue(WebmTranscoder.isSupported())
        val source = movingSquareWebm("fixed-cache.webm", size = 64, frames = 3)
        val row = sticker("gif-fixed-cache", "webm")

        val first = converter.prepare(row, source, FillFormat.GIF)
        check(first.file.setLastModified(CACHED_MTIME))
        val second = converter.prepare(row, source, FillFormat.GIF)

        assertEquals(first.file.absolutePath, second.file.absolutePath)
        assertEquals(CACHED_MTIME, second.file.lastModified())
        assertEquals("gif", second.file.extension)
    }

    @Test
    fun fillingAsPngOrJpegKeepsTheWarmGifAndIsNotCached() {
        // The import warm-up converts animations to GIF ahead of the first fill. Filling the same
        // sticker as PNG once used to delete that file (the cache kept one container per sticker),
        // so switching back to GIF re-encoded a multi-second animation behind a tap.
        assumeTrue(WebmTranscoder.isSupported())
        val source = movingSquareWebm("keep-warm.webm", size = 64, frames = 3)
        val row = sticker("gif-keep-warm", "webm")

        val warm = converter.prepare(row, source, FillFormat.GIF)
        check(warm.file.setLastModified(CACHED_MTIME))

        val png = converter.prepare(row, source, FillFormat.PNG)
        assertTrue("PNG fills are one-off, not cached", png.ephemeral)
        val jpeg = converter.prepare(row, source, FillFormat.JPEG)
        assertTrue("JPEG fills are one-off, not cached", jpeg.ephemeral)
        val pngAgain = converter.prepare(row, source, FillFormat.PNG)
        assertNotEquals("PNG must not reuse a cache entry", png.file.absolutePath, pngAgain.file.absolutePath)

        val again = converter.prepare(row, source, FillFormat.GIF)
        assertEquals(warm.file.absolutePath, again.file.absolutePath)
        assertEquals("the warm GIF was re-encoded", CACHED_MTIME, again.file.lastModified())
    }

    // endregion

    // region import-time conversion

    @Test
    fun importedAnimationsAreConvertedToGifAheadOfTheFirstFill() = runBlocking {
        // The conversion now happens when the file arrives, not on the first tap: this is the pass
        // that makes the tap a copy. It must leave a real GIF in the fill cache, ready for the same
        // cache lookup a fill performs.
        assumeTrue(WebmTranscoder.isSupported())
        val source = animatedWebm("import.webm")
        val databaseName = "fill-warmup-test.db"
        context.deleteDatabase(databaseName)
        val database = MoemoDatabase.build(context, databaseName)
        try {
            val images = ImageStore(context, sandbox)
            val stickers = StickerRepository(database, images)
            val webmId = UUID.randomUUID().toString()
            val webmKey = images.stickerKey(webmId, "webm")
            images.file(webmKey).parentFile?.mkdirs()
            images.file(webmKey).writeBytes(source.readBytes())
            val webmRow = sticker(webmId, "webm").copy(storageKey = webmKey)

            // A GIF needs no conversion: it already is what a fill would write.
            val gifSource = animatedGif("already.gif")
            val gifId = UUID.randomUUID().toString()
            val gifKey = images.stickerKey(gifId, "gif")
            images.file(gifKey).parentFile?.mkdirs()
            images.file(gifKey).writeBytes(gifSource.readBytes())
            val gifRow = sticker(gifId, "gif").copy(storageKey = gifKey)

            stickers.addAll(listOf(webmRow, gifRow))

            convertImportedAnimationsToGif(
                converter = converter,
                imageStore = images,
                stickers = stickers,
                stickerIds = listOf(webmRow.id, gifRow.id),
            )

            val warm = File(context.cacheDir, "fill").listFiles()
                ?.filter { it.name.startsWith(webmRow.id) && it.extension == "gif" }
                .orEmpty()
            assertEquals("the import must leave one GIF in the fill cache", 1, warm.size)
            val gif = warm.single()
            assertTrue("the warmed GIF must not be empty", gif.length() > 0)
            assertEquals("the warmed GIF must still be the animation", 2, framesOf(gif).size)

            // The GIF source is passed through by a fill, so warming it would only encode work that
            // is thrown away.
            val gifWarm = File(context.cacheDir, "fill").listFiles()
                ?.filter { it.name.startsWith(gifRow.id) }
                .orEmpty()
            assertEquals("a GIF import must not be converted again", 0, gifWarm.size)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    // endregion

    // region fixtures

    /** A 32x32 transparent canvas with a 16x16 red square; large enough to survive JPEG's DCT. */
    private fun transparentPng(name: String): File {
        val target = File(sandbox, name)
        val bitmap = artwork()
        try {
            FileOutputStream(target).use { sink ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, sink))
            }
        } finally {
            bitmap.recycle()
        }
        return target
    }

    private fun stillWebp(name: String): File {
        val target = File(sandbox, name)
        val bitmap = artwork()
        try {
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSLESS
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            FileOutputStream(target).use { sink -> check(bitmap.compress(format, 100, sink)) }
        } finally {
            bitmap.recycle()
        }
        return target
    }

    private fun artwork(): Bitmap {
        val bitmap = createBitmap(32, 32)
        bitmap.eraseColor(Color.TRANSPARENT)
        val red = createBitmap(16, 16)
        red.eraseColor(Color.RED)
        Canvas(bitmap).drawBitmap(red, 8f, 8f, null)
        red.recycle()
        return bitmap
    }

    private fun animatedGif(name: String): File {
        val target = File(sandbox, name)
        val red = IntArray(16) { Color.RED }
        val green = IntArray(16) { Color.GREEN }
        target.writeBytes(
            GifEncoder.encode(
                4,
                4,
                listOf(
                    GifEncoder.Frame(red, 100),
                    GifEncoder.Frame(green, 100),
                ),
            ),
        )
        return target
    }

    /**
     * A two-frame WebM the library could have imported: a 16x16 canvas that is transparent except
     * for an 8x8 square, red first and green second, 100ms per frame.
     */
    private fun animatedWebm(name: String): File {
        val target = File(sandbox, name)
        WebmTranscoder.Encoder(WEBM_SIZE, WEBM_SIZE).use { encoder ->
            check(encoder.addFrame(squareFrame(Color.RED), 100)) { "webm frame 1 rejected" }
            check(encoder.addFrame(squareFrame(Color.GREEN), 100)) { "webm frame 2 rejected" }
            val bytes = encoder.finish()
            assertNotNull("webm encoder produced nothing", bytes)
            target.writeBytes(bytes!!)
        }
        return target
    }

    /** An opaque WebM: a gradient background with a bright square that moves each frame. */
    private fun movingSquareWebm(
        name: String,
        size: Int = 64,
        width: Int = size,
        height: Int = size,
        frames: Int,
    ): File {
        val target = File(sandbox, name)
        WebmTranscoder.Encoder(width, height).use { encoder ->
            for (frame in 0 until frames) {
                check(encoder.addFrame(gradientFrame(width, height, frame, noisy = false), 100))
            }
            val bytes = encoder.finish()
            assertNotNull("webm encoder produced nothing", bytes)
            target.writeBytes(bytes!!)
        }
        return target
    }

    /** One opaque RGBA frame: a gradient, a moving bright square, and optionally per-frame noise. */
    private fun gradientFrame(width: Int, height: Int, frame: Int, noisy: Boolean): ByteArray {
        val out = ByteArray(width * height * 4)
        var seed = 0x9E3779B9L + frame * 7919L
        val squareX = (frame * 3) % maxOf(1, width - 4)
        val squareY = (frame * 2) % maxOf(1, height - 4)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var red = x * 255 / maxOf(1, width - 1)
                var green = y * 255 / maxOf(1, height - 1)
                var blue = 96
                if (x in squareX until squareX + 4 && y in squareY until squareY + 4) {
                    red = 255
                    green = 240
                    blue = 40
                }
                if (noisy) {
                    seed = seed * 1664525L + 1013904223L
                    red = (red + (seed ushr 16).toInt()) and 0xFF
                    green = (green + (seed ushr 8).toInt()) and 0xFF
                    blue = (blue + seed.toInt()) and 0xFF
                }
                val at = (y * width + x) * 4
                out[at] = red.toByte()
                out[at + 1] = green.toByte()
                out[at + 2] = blue.toByte()
                out[at + 3] = 0xFF.toByte()
            }
        }
        return out
    }

    /** One RGBA frame: transparent border, opaque [color] square in the middle. */
    private fun squareFrame(color: Int): ByteArray {
        val out = ByteArray(WEBM_SIZE * WEBM_SIZE * 4)
        val inner = WEBM_SIZE / 4
        for (y in 0 until WEBM_SIZE) {
            for (x in 0 until WEBM_SIZE) {
                val inside = x in inner until (WEBM_SIZE - inner) && y in inner until (WEBM_SIZE - inner)
                val argb = if (inside) color else Color.TRANSPARENT
                val at = (y * WEBM_SIZE + x) * 4
                out[at] = ((argb shr 16) and 0xFF).toByte()
                out[at + 1] = ((argb shr 8) and 0xFF).toByte()
                out[at + 2] = (argb and 0xFF).toByte()
                out[at + 3] = (argb ushr 24).toByte()
            }
        }
        return out
    }

    /** Walks a produced animation through the same reader the converter uses, one frame at a time. */
    private fun framesOf(file: File): List<Frame> {
        val frames = mutableListOf<Frame>()
        val animation = openAnimatedFrames(file, MimeTypes.sniffMedia(file))
            ?: error("no animation decoder for " + file.name)
        animation.use {
            it.forEach { rgba, durationMs ->
                frames += Frame(rgba.copyOf(), it.width, it.height, durationMs)
                true
            }
        }
        return frames
    }

    private fun assertColour(label: String, actual: Int, expected: Int) {
        val withinTolerance =
            abs(Color.red(actual) - Color.red(expected)) <= COLOUR_TOLERANCE &&
                abs(Color.green(actual) - Color.green(expected)) <= COLOUR_TOLERANCE &&
                abs(Color.blue(actual) - Color.blue(expected)) <= COLOUR_TOLERANCE
        assertTrue(
            label + ": expected " + Integer.toHexString(expected) + ", got " + Integer.toHexString(actual),
            withinTolerance,
        )
    }

    private class Frame(
        val rgba: ByteArray,
        val width: Int,
        val height: Int,
        val durationMs: Int,
    ) {
        fun alphaAt(x: Int, y: Int): Int = rgba[(y * width + x) * 4 + 3].toInt() and 0xff

        fun argbAt(x: Int, y: Int): Int {
            val at = (y * width + x) * 4
            return ((rgba[at + 3].toInt() and 0xff) shl 24) or
                ((rgba[at].toInt() and 0xff) shl 16) or
                ((rgba[at + 1].toInt() and 0xff) shl 8) or
                (rgba[at + 2].toInt() and 0xff)
        }
    }

    private fun sticker(id: String, ext: String): StickerEntity = StickerEntity(
        id = id + "-" + UUID.randomUUID(),
        title = "test",
        originalFilename = "test." + ext,
        storageKey = null,
        thumbnailKey = null,
        animatedKey = null,
        mimeType = MimeTypes.fromExtension("test." + ext) ?: "image/png",
        fileExt = ext,
        fileSize = null,
        width = null,
        height = null,
        isAnimated = ext == "gif" || ext == "webp" || ext == "webm",
        frameCount = null,
        durationMs = null,
        sha256 = null,
        tags = emptyList(),
        categoryId = null,
        searchText = "",
        isFavorite = false,
        useCount = 0,
        lastUsedAt = null,
        source = "test",
        createdAt = 0,
        updatedAt = null,
    )

    private companion object {
        const val WEBM_SIZE = 16
        const val COLOUR_TOLERANCE = 60
        const val CACHED_MTIME = 1_000_000L
    }
}