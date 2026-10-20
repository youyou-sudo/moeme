package com.moemo.app.media

import android.content.Context
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moemo.app.data.db.StickerEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * The grid has to be able to make an animation move.
 *
 * A tile plays a small animated WebP built beside the original, and since an import keeps whatever
 * container the user picked, that copy is now the *only* format conversion a browsed library does.
 * It therefore has to work from every container an animation can arrive in — a GIF (the common
 * case), an animated WebP, and the WebM that older imports and fills still produce — and it has to
 * be an animation rather than a still, at the tile-sized resolution rather than the original's.
 */
@RunWith(AndroidJUnit4::class)
class AnimatedDisplayCopiesTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sandbox = File(context.cacheDir, "display-copies-test")

    private lateinit var images: ImageStore

    @Before
    fun setUp() {
        sandbox.deleteRecursively()
        check(sandbox.mkdirs() || sandbox.isDirectory) { "cannot create test root \$sandbox" }
        images = ImageStore(context, sandbox)
    }

    @After
    fun tearDown() {
        sandbox.deleteRecursively()
    }

    @Test
    fun aWebmStickerGainsAPlayableCopyOnDemand() = runBlocking {
        // This is the path that used to leave a WebM tile on its poster: the row has no animatedKey,
        // so the caller asks, and a moving file has to come back.
        assumeTrue(WebmTranscoder.isSupported())
        assumeTrue(AnimatedTranscoder.isSupported())
        val sticker = webmSticker()

        val key = AnimatedDisplayCopies.ensure(images, sticker)

        assertNotNull("a copy must be produced for an animation", key)
        assertEquals(images.animatedKey(sticker.id), key)
        val copy = images.file(checkNotNull(key))
        assertTrue(copy.exists() && copy.length() > 0)

        // It has to be an animation, not the first frame of one — and a tile-sized copy of the
        // sticker, rather than the sticker re-encoded at its own resolution.
        val frames = openAnimatedFrames(copy, MimeTypes.WEBP)
        assertNotNull("the copy must be readable as an animation", frames)
        var count = 0
        val width = frames!!.width
        val height = frames.height
        frames.use {
            it.forEach { _, _ -> count++; true }
        }
        assertEquals(2, count)
        val longest = maxOf(width, height)
        assertTrue(
            "expected a copy at most " + AnimatedDisplayCopies.MAX_SIDE + "px, got " + longest,
            longest <= AnimatedDisplayCopies.MAX_SIDE,
        )
    }

    @Test
    fun aGifOriginalGainsAPlayableCopyOnDemand() = runBlocking {
        // The case that matters after the import stopped converting: a picked GIF is stored as a
        // GIF, so the tile's only route to a moving picture is this copy.
        assumeTrue(AnimatedTranscoder.isSupported())
        val sticker = gifSticker()

        val key = AnimatedDisplayCopies.ensure(images, sticker)

        assertNotNull("a GIF animation must get a playable copy", key)
        val copy = images.file(checkNotNull(key))
        assertTrue(copy.exists() && copy.length() > 0)
        // The copy has to be an animated WebP at tile size, not a still and not the original size.
        val frames = openAnimatedFrames(copy, MimeTypes.WEBP)
        assertNotNull("the copy must be readable as an animation", frames)
        var count = 0
        var longest = 0
        frames!!.use {
            longest = maxOf(it.width, it.height)
            it.forEach { _, _ -> count++; true }
        }
        assertEquals("every frame of the GIF must survive", GIF_FRAMES, count)
        assertTrue(
            "expected a copy at most " + AnimatedDisplayCopies.MAX_SIDE + "px, got " + longest,
            longest <= AnimatedDisplayCopies.MAX_SIDE,
        )
    }

    @Test
    fun anAnimatedWebpOriginalGainsAPlayableCopyOnDemand() = runBlocking {
        // Animated WebP keeps its own container on import too, so the copy has to come from it.
        assumeTrue(AnimatedTranscoder.isSupported())
        val sticker = animatedWebpSticker()

        val key = AnimatedDisplayCopies.ensure(images, sticker)

        assertNotNull("an animated WebP must get a playable copy", key)
        val frames = openAnimatedFrames(images.file(checkNotNull(key)), MimeTypes.WEBP)
        assertNotNull("the copy must be readable as an animation", frames)
        var count = 0
        frames!!.use { it.forEach { _, _ -> count++; true } }
        assertEquals(GIF_FRAMES, count)
    }

    @Test
    fun aSecondRequestReusesTheCopyAlreadyOnDisk() = runBlocking {
        assumeTrue(WebmTranscoder.isSupported())
        assumeTrue(AnimatedTranscoder.isSupported())
        val sticker = webmSticker()

        val first = checkNotNull(AnimatedDisplayCopies.ensure(images, sticker))
        val written = images.file(first).lastModified()
        val second = AnimatedDisplayCopies.ensure(images, sticker)

        assertEquals(first, second)
        // Unchanged mtime: the second call found the copy rather than encoding it again.
        assertEquals(written, images.file(first).lastModified())
    }

    @Test
    fun aStillIsNotGivenAnAnimation() = runBlocking {
        val still = File(sandbox, "still.webp").apply {
            writeBytes(ByteArray(32))
        }

        assertEquals(
            null,
            AnimatedDisplayCopies.ensure(
                images,
                stickerRow(mime = MimeTypes.WEBP, animated = false, storageKey = "stickers/still.webp"),
            ),
        )
        assertTrue(still.exists())
    }

    /** A GIF stored the way an import now stores one: as itself. */
    private fun gifSticker(): StickerEntity {
        val id = UUID.randomUUID().toString()
        val writer = GifEncoder.Writer(SOURCE_SIZE, SOURCE_SIZE)
        for (frame in 0 until GIF_FRAMES) {
            writer.addFrame(gifFramePixels(frame), FRAME_MS)
        }
        val key = images.stickerKey(id, "gif")
        val stored = images.file(key)
        stored.parentFile?.mkdirs()
        stored.writeBytes(writer.finish())
        return stickerRow(mime = "image/gif", animated = true, storageKey = key, id = id, ext = "gif")
    }

    /** An animated WebP stored the way an import now stores one: as itself. */
    private fun animatedWebpSticker(): StickerEntity {
        val id = UUID.randomUUID().toString()
        val gif = File(sandbox, "src-for-webp.gif")
        val writer = GifEncoder.Writer(SOURCE_SIZE, SOURCE_SIZE)
        for (frame in 0 until GIF_FRAMES) {
            writer.addFrame(gifFramePixels(frame), FRAME_MS)
        }
        gif.writeBytes(writer.finish())
        val webp = File(sandbox, "src-for-webp.webp")
        AnimatedTranscoder.run(gif, webp, maxSide = SOURCE_SIZE, quality = 90)
        val key = images.stickerKey(id, "webp")
        val stored = images.file(key)
        stored.parentFile?.mkdirs()
        webp.copyTo(stored, overwrite = true)
        return stickerRow(mime = "image/webp", animated = true, storageKey = key, id = id, ext = "webp")
    }

    /** Opaque frames of a moving gradient: GIF has no alpha here, which keeps the fixture simple. */
    private fun gifFramePixels(frame: Int): IntArray {
        val pixels = IntArray(SOURCE_SIZE * SOURCE_SIZE)
        for (y in 0 until SOURCE_SIZE) {
            for (x in 0 until SOURCE_SIZE) {
                val r = (x * 255 / (SOURCE_SIZE - 1) + frame * 30) % 256
                val g = (y * 255 / (SOURCE_SIZE - 1) + frame * 15) % 256
                val b = (64 + frame * 40) % 256
                pixels[y * SOURCE_SIZE + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return pixels
    }

    private fun webmSticker(): StickerEntity {
        val id = UUID.randomUUID().toString()
        val file = File(sandbox, "source.webm")
        WebmTranscoder.Encoder(SOURCE_SIZE, SOURCE_SIZE).use { encoder ->
            check(encoder.addFrame(frame(Color.RED), 100))
            check(encoder.addFrame(frame(Color.BLUE), 100))
            file.writeBytes(checkNotNull(encoder.finish()))
        }
        // Stored where the library stores it, so the reader path is the production one.
        val key = images.stickerKey(id, "webm")
        val stored = images.file(key)
        stored.parentFile?.mkdirs()
        file.copyTo(stored, overwrite = true)
        return stickerRow(mime = MimeTypes.WEBM, animated = true, storageKey = key, id = id)
    }

    private fun stickerRow(
        mime: String,
        animated: Boolean,
        storageKey: String,
        id: String = UUID.randomUUID().toString(),
        ext: String = "webm",
    ) = StickerEntity(
        id = id,
        title = "test",
        originalFilename = "test." + ext,
        storageKey = storageKey,
        thumbnailKey = null,
        animatedKey = null,
        mimeType = mime,
        fileExt = ext,
        fileSize = null,
        width = null,
        height = null,
        isAnimated = animated,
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

    /** A source bigger than the copy's cap, so the test can tell the two apart. */
    private fun frame(color: Int): ByteArray {
        val out = ByteArray(SOURCE_SIZE * SOURCE_SIZE * 4)
        val inner = SOURCE_SIZE / 4
        for (y in 0 until SOURCE_SIZE) {
            for (x in 0 until SOURCE_SIZE) {
                val inside = x in inner until (SOURCE_SIZE - inner) && y in inner until (SOURCE_SIZE - inner)
                val argb = if (inside) color else Color.TRANSPARENT
                val at = (y * SOURCE_SIZE + x) * 4
                out[at] = ((argb shr 16) and 0xFF).toByte()
                out[at + 1] = ((argb shr 8) and 0xFF).toByte()
                out[at + 2] = (argb and 0xFF).toByte()
                out[at + 3] = (argb ushr 24).toByte()
            }
        }
        return out
    }

    private companion object {
        const val SOURCE_SIZE = 512
        const val GIF_FRAMES = 4
        const val FRAME_MS = 80
    }
}