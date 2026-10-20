package com.moemo.app.ui.components

import com.moemo.app.data.db.CategoryPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 分类图标到底读哪个文件来动。
 *
 * A category is represented by the newest sticker in it, so a category whose newest sticker is an
 * animation has to move the way that sticker moves. The order here is the grid's own order: the
 * downscaled copy first (small, and the thing the tile plays), then the original — and the original
 * only when it is a container the image loader can decode by itself.
 *
 * The WebM case is the one that has to answer `null`: this app has no image decoder for one, so
 * handing it to Coil would draw nothing at all, and the poster is a better answer than a blank mark.
 */
class CategoryAvatarAnimatedKeyTest {

    @Test
    fun `a gif category mark plays its own original`() {
        // The case the feature exists for: a picked GIF is stored as a GIF, so the mark can move
        // without waiting for any copy to be built.
        val avatar = preview(mime = GIF, animated = true, storageKey = GIF_FILE)
        assertEquals(GIF_FILE, categoryAvatarAnimatedKey(avatar, animate = true))
    }

    @Test
    fun `a copy once it exists is preferred over the original`() {
        // The copy is tile-sized, so it is cheaper to decode than a full-size original, and it is
        // what the grid plays for the same sticker.
        val avatar = preview(mime = GIF, animated = true, storageKey = GIF_FILE, animatedKey = COPY)
        assertEquals(COPY, categoryAvatarAnimatedKey(avatar, animate = true))
    }

    @Test
    fun `a copy built for this mark is played before a still is`() {
        // A fresh import has no key on the row yet: the avatar builds the copy itself and must then
        // use it, exactly like a grid tile does.
        val avatar = preview(mime = GIF, animated = true, storageKey = GIF_FILE)
        assertEquals(COPY, categoryAvatarAnimatedKey(avatar, animate = true, builtKey = COPY))
    }

    @Test
    fun `a webm category mark keeps its poster`() {
        // No image decoder reads a WebM here, so the mark cannot play one: a still is honest, a
        // blank square is not.
        val avatar = preview(mime = WEBM, animated = true, storageKey = "stickers/id.webm")
        assertNull(categoryAvatarAnimatedKey(avatar, animate = true))
    }

    @Test
    fun `a webm mark plays its copy once one exists`() {
        // The copy is an animated WebP, which the loader can play — so a WebM category does move,
        // one step behind the sticker.
        val avatar = preview(mime = WEBM, animated = true, storageKey = "stickers/id.webm", animatedKey = COPY)
        assertEquals(COPY, categoryAvatarAnimatedKey(avatar, animate = true))
    }

    @Test
    fun `a still category mark never plays`() {
        val avatar = preview(mime = "image/webp", animated = false, storageKey = "stickers/id.webp")
        assertNull(categoryAvatarAnimatedKey(avatar, animate = true))
    }

    @Test
    fun `a still with a copy behind it still does not play`() {
        // isAnimated is the row's own answer; a leftover copy must not make a still animate.
        val avatar = preview(mime = "image/webp", animated = false, animatedKey = COPY)
        assertNull(categoryAvatarAnimatedKey(avatar, animate = true))
    }

    @Test
    fun `dragging a category falls back to its still`() {
        // Playback is off while the row is under the finger.
        val avatar = preview(mime = GIF, animated = true, storageKey = GIF_FILE, animatedKey = COPY)
        assertNull(categoryAvatarAnimatedKey(avatar, animate = false))
    }

    @Test
    fun `a category with no image has nothing to play`() {
        assertNull(categoryAvatarAnimatedKey(null, animate = true))
        assertNull(categoryAvatarAnimatedKey(preview(mime = null, animated = false, storageKey = null), true))
    }

    @Test
    fun `an animated row whose file is gone has nothing to play`() {
        val avatar = preview(mime = GIF, animated = true, storageKey = null)
        assertNull(categoryAvatarAnimatedKey(avatar, animate = true))
    }

    private fun preview(
        mime: String?,
        animated: Boolean,
        storageKey: String? = "stickers/id.gif",
        animatedKey: String? = null,
    ) = CategoryPreview(
        categoryId = "category",
        thumbnailKey = "stickers/thumb/id.webp",
        storageKey = storageKey,
        isAnimated = animated,
        mimeType = mime,
        animatedKey = animatedKey,
    )

    private companion object {
        const val GIF = "image/gif"
        const val WEBM = "video/webm"
        const val GIF_FILE = "stickers/id.gif"
        const val COPY = "stickers/anim/id.webp"
    }
}
