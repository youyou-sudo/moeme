package com.moemo.app.ui.components

import com.moemo.app.data.db.StickerEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 网格里那张「会动的图」到底读哪个文件。
 *
 * The library stores animated stickers as WebM, which no image decoder here can read, so a tile has
 * to play an animated WebP copy instead. This order is what decides whether a library of animations
 * moves or sits still: the copy recorded on the row, then one just built for the tile, and only then
 * the original — and the original only for containers the loader can play itself.
 */
class StickerAnimatedKeyTest {

    @Test
    fun `a webm animation plays the copy recorded on the row`() {
        val sticker = sticker(mime = WEBM, animated = true, animatedKey = COPY)
        assertEquals(COPY, stickerAnimatedKey(sticker, animate = true, builtKey = null))
    }

    @Test
    fun `a webm with no recorded copy plays the one just built`() {
        // The case that used to show a static poster: the row carried no key, and until the tile
        // built one there was nothing the image loader could read at all.
        val sticker = sticker(mime = WEBM, animated = true, animatedKey = null)
        assertEquals(COPY, stickerAnimatedKey(sticker, animate = true, builtKey = COPY))
    }

    @Test
    fun `a webm with neither copy has nothing to play yet`() {
        // Deliberately not the original: Coil cannot decode a WebM, so handing it over draws nothing.
        val sticker = sticker(mime = WEBM, animated = true, animatedKey = null)
        assertNull(stickerAnimatedKey(sticker, animate = true, builtKey = null))
    }

    @Test
    fun `a gif animation plays its own original while no copy exists`() {
        val sticker = sticker(mime = GIF, animated = true, animatedKey = null)
        assertEquals(GIF_FILE, stickerAnimatedKey(sticker, animate = true, builtKey = null))
    }

    @Test
    fun `an animated webp plays its own original while no copy exists`() {
        val sticker = sticker(mime = WEBP, animated = true, animatedKey = null)
        assertEquals(WEBP_FILE, stickerAnimatedKey(sticker, animate = true, builtKey = null))
    }

    @Test
    fun `a still never plays even with a copy behind it`() {
        val sticker = sticker(mime = WEBP, animated = false, animatedKey = COPY)
        assertNull(stickerAnimatedKey(sticker, animate = true, builtKey = COPY))
    }

    @Test
    fun `pausing or selecting falls back to the poster`() {
        val sticker = sticker(mime = WEBM, animated = true, animatedKey = COPY)
        assertNull(stickerAnimatedKey(sticker, animate = false, builtKey = COPY))
        assertNull(stickerAnimatedKey(sticker, animate = false, builtKey = null))
    }

    @Test
    fun `a row with no original has nothing to play`() {
        val sticker = sticker(mime = GIF, animated = true, animatedKey = null, storageKey = null)
        assertNull(stickerAnimatedKey(sticker, animate = true, builtKey = null))
    }

    private fun sticker(
        mime: String,
        animated: Boolean,
        animatedKey: String?,
        storageKey: String? = "stickers/id." + extensionFor(mime),
    ) = StickerEntity(
        id = "id",
        title = "sticker",
        originalFilename = "sticker." + extensionFor(mime),
        storageKey = storageKey,
        thumbnailKey = "stickers/thumb/id.webp",
        animatedKey = animatedKey,
        mimeType = mime,
        fileExt = extensionFor(mime),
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

    private fun extensionFor(mime: String): String = when (mime) {
        WEBM -> "webm"
        GIF -> "gif"
        else -> "webp"
    }

    private companion object {
        const val WEBM = "video/webm"
        const val GIF = "image/gif"
        const val WEBP = "image/webp"
        const val COPY = "stickers/anim/id.webp"
        const val GIF_FILE = "stickers/id.gif"
        const val WEBP_FILE = "stickers/id.webp"
    }
}
