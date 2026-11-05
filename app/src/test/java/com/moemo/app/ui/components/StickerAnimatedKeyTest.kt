package com.moemo.app.ui.components

import com.moemo.app.data.db.StickerEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 网格里那张「会动的图」到底读哪个文件。
 *
 * The library keeps one file per sticker and shows exactly that file: a GIF or animated WebP is a
 * picture container the image loader plays by itself, so the stored file is what a tile asks for. A
 * WebM is not: no image decoder here reads it, so the tile decodes the stored file through the app's
 * own player ([WebmSticker]) and this key stays null — handing the WebM to the loader would draw
 * nothing at all, which is why the blank-tile case must not come back.
 *
 * A still never plays, and a paused surface (the poster state) asks for nothing.
 */
class StickerAnimatedKeyTest {

    @Test
    fun `a gif plays the stored file itself`() {
        // One file per sticker: the original is the animation, not a downscaled copy of it.
        val sticker = sticker(mime = GIF, animated = true)
        assertEquals("stickers/id.gif", stickerAnimatedKey(sticker, animate = true))
    }

    @Test
    fun `an animated webp plays the stored file itself`() {
        val sticker = sticker(mime = WEBP, animated = true)
        assertEquals("stickers/id.webp", stickerAnimatedKey(sticker, animate = true))
    }

    @Test
    fun `a webm is never handed to the image loader`() {
        // The tile has a player for it (see WebmSticker); Coil cannot decode a WebM, so this answer
        // has to be null or the tile would be blank.
        assertNull(stickerAnimatedKey(sticker(mime = WEBM, animated = true), animate = true))
    }

    @Test
    fun `a still never plays`() {
        assertNull(stickerAnimatedKey(sticker(mime = WEBP, animated = false), animate = true))
        assertNull(stickerAnimatedKey(sticker(mime = PNG, animated = false), animate = true))
    }

    @Test
    fun `pausing falls back to the poster`() {
        assertNull(stickerAnimatedKey(sticker(mime = GIF, animated = true), animate = false))
    }

    @Test
    fun `a row whose file is gone has nothing to play`() {
        val sticker = sticker(mime = GIF, animated = true, storageKey = null)
        assertNull(stickerAnimatedKey(sticker, animate = true))
    }

    private fun sticker(
        mime: String,
        animated: Boolean,
        storageKey: String? = "stickers/id." + extensionFor(mime),
    ) = StickerEntity(
        id = "id",
        title = "sticker",
        originalFilename = "sticker." + extensionFor(mime),
        storageKey = storageKey,
        thumbnailKey = "stickers/thumb/id.webp",
        animatedKey = null,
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
        const val PNG = "image/png"
    }
}
