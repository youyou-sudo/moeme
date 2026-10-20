package com.moemo.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Animatable
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.BitmapImage
import coil3.DrawableImage
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.moemo.app.data.db.StickerEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * A sticker that is an animation has to reach the screen as something that can move.
 *
 * [AnimatedDisplayCopiesTest] proves the copy on disk is a multi-frame WebP; that is only half the
 * promise. A container is played only when the image loader has a decoder that hands back an
 * animatable drawable. Coil's core decoders always return a single still bitmap, so this pins the
 * animated decoder being on the classpath: without it every "animated" tile is a motionless first
 * frame, which is exactly how a library of animations sits still while the files themselves are
 * perfectly good.
 */
@RunWith(AndroidJUnit4::class)
class AnimatedStickerPlaybackTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sandbox = File(context.cacheDir, "playback-test")
    private lateinit var images: ImageStore
    private var loader: ImageLoader? = null

    @Before
    fun setUp() {
        sandbox.deleteRecursively()
        check(sandbox.mkdirs() || sandbox.isDirectory) { "cannot create test root $sandbox" }
        images = ImageStore(context, sandbox)
    }

    @After
    fun tearDown() {
        loader?.shutdown()
        sandbox.deleteRecursively()
    }

    @Test
    fun theCopyOfAnAnimationDecodesIntoARunningDrawable() = runBlocking {
        assumeTrue(WebmTranscoder.isSupported())
        assumeTrue(AnimatedTranscoder.isSupported())
        val copy = animatedCopy()

        val image = decode(copy)

        // A still decode is a BitmapImage; only an animated decode is backed by a Drawable.
        assertTrue("the copy decoded as a still bitmap, so nothing can move", image is DrawableImage)
        val drawable = (image as DrawableImage).drawable
        assertTrue("the decoded drawable cannot animate: $drawable", drawable is Animatable)
        // An animated image is inherently stateful and must not be handed out as a shared value.
        assertTrue("an animated decode must not be shareable", !image.shareable)
    }

    @Test
    fun aStillStickerStaysAStill() = runBlocking {
        val still = File(sandbox, "still.webp")
        val pixels = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.MAGENTA)
        }
        still.outputStream().use { pixels.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, it) }
        pixels.recycle()

        val image = decode(still)

        assertTrue("a still must not be turned into an animation", image is BitmapImage)
    }

    @Test
    fun aGifOriginalDecodesIntoARunningDrawable() = runBlocking {
        // A category mark whose newest sticker is a picked GIF plays the GIF itself — no copy is
        // involved until one is built — so this is the decode a moving category avatar depends on.
        // It also pins the animated decoder for the container an import now stores most often.
        val gif = File(sandbox, "mark.gif")
        val writer = GifEncoder.Writer(SOURCE_SIZE, SOURCE_SIZE)
        writer.addFrame(IntArray(SOURCE_SIZE * SOURCE_SIZE) { Color.RED }, 100)
        writer.addFrame(IntArray(SOURCE_SIZE * SOURCE_SIZE) { Color.BLUE }, 100)
        gif.writeBytes(writer.finish())

        val image = decode(gif)

        assertTrue("a GIF must decode as an animation, not a still", image is DrawableImage)
        val drawable = (image as DrawableImage).drawable
        assertTrue("the decoded GIF drawable cannot animate: " + drawable, drawable is Animatable)
        assertTrue("an animated decode must not be shareable", !image.shareable)
    }

    @Test
    fun anAnimatedWebpOriginalDecodesIntoARunningDrawable() = runBlocking {
        // Animated WebP keeps its own container on import too, so a category mark can be one as well.
        assumeTrue(AnimatedTranscoder.isSupported())
        val gif = File(sandbox, "src.gif")
        val writer = GifEncoder.Writer(SOURCE_SIZE, SOURCE_SIZE)
        writer.addFrame(IntArray(SOURCE_SIZE * SOURCE_SIZE) { Color.RED }, 100)
        writer.addFrame(IntArray(SOURCE_SIZE * SOURCE_SIZE) { Color.BLUE }, 100)
        gif.writeBytes(writer.finish())
        val webp = File(sandbox, "mark.webp")
        AnimatedTranscoder.run(gif, webp, maxSide = SOURCE_SIZE, quality = 90)

        val image = decode(webp)

        assertTrue("an animated WebP must decode as an animation", image is DrawableImage)
        assertTrue((image as DrawableImage).drawable is Animatable)
    }

    private suspend fun decode(file: File) = run {
        val imageLoader = loader ?: ImageLoader.Builder(context).build().also { loader = it }
        val request = ImageRequest.Builder(context)
            .data(file)
            .size(AnimatedDisplayCopies.MAX_SIDE)
            .build()
        val result = imageLoader.execute(request)
        assertTrue("decode failed: $result", result is SuccessResult)
        (result as SuccessResult).image
    }

    /** The animated copy exactly as the grid would obtain it for a WebM sticker. */
    private suspend fun animatedCopy(): File {
        val id = UUID.randomUUID().toString()
        val source = File(sandbox, "source.webm")
        WebmTranscoder.Encoder(SOURCE_SIZE, SOURCE_SIZE).use { encoder ->
            check(encoder.addFrame(frame(Color.RED), 100))
            check(encoder.addFrame(frame(Color.BLUE), 100))
            source.writeBytes(checkNotNull(encoder.finish()))
        }
        val key = images.stickerKey(id, "webm")
        val stored = images.file(key)
        stored.parentFile?.mkdirs()
        source.copyTo(stored, overwrite = true)

        val row = StickerEntity(
            id = id,
            title = "test",
            originalFilename = "test.webm",
            storageKey = key,
            thumbnailKey = null,
            animatedKey = null,
            mimeType = MimeTypes.WEBM,
            fileExt = "webm",
            fileSize = null,
            width = null,
            height = null,
            isAnimated = true,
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
        val copyKey = AnimatedDisplayCopies.ensure(images, row) ?: error("no animated copy was produced")
        return images.file(copyKey)
    }

    /** One opaque square frame: enough for two distinct frames to survive encoding. */
    private fun frame(color: Int): ByteArray {
        val out = ByteArray(SOURCE_SIZE * SOURCE_SIZE * 4)
        for (i in 0 until SOURCE_SIZE * SOURCE_SIZE) {
            val at = i * 4
            out[at] = ((color shr 16) and 0xFF).toByte()
            out[at + 1] = ((color shr 8) and 0xFF).toByte()
            out[at + 2] = (color and 0xFF).toByte()
            out[at + 3] = (color ushr 24).toByte()
        }
        return out
    }

    private companion object {
        const val SOURCE_SIZE = 64
    }
}