package com.moemo.app.ui.components

import com.moemo.app.data.db.CategoryPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 分类图标到底读哪个文件来动。
 *
 * A category is represented by the newest sticker in it, so a category whose newest sticker is an
 * animation has to move the way that sticker moves — from the same file the grid uses. A GIF or
 * animated WebP is therefore the stored original; a WebM answers null because the image loader cannot
 * read one and [WebmSticker] plays it instead.
 *
 * A still never plays, and a dragging row keeps its still: a moving avatar under a finger is noise.
 */
class CategoryAvatarAnimatedKeyTest {

    @Test
    fun `a gif category mark plays the stored file`() {
        val avatar = preview(mime = GIF, animated = true, storageKey = GIF_FILE)
        assertEquals(GIF_FILE, categoryAvatarAnimatedKey(avatar, animate = true))
    }

    @Test
    fun `an animated webp category mark plays the stored file`() {
        val avatar = preview(mime = WEBP, animated = true, storageKey = "stickers/id.webp")
        assertEquals("stickers/id.webp", categoryAvatarAnimatedKey(avatar, animate = true))
    }

    @Test
    fun `a webm category mark is left to the player`() {
        // The mark decodes the WebM itself (see CategoryAvatar); the image loader cannot, so this
        // key must stay null or the avatar would draw nothing.
        val avatar = preview(mime = WEBM, animated = true, storageKey = "stickers/id.webm")
        assertNull(categoryAvatarAnimatedKey(avatar, animate = true))
    }

    @Test
    fun `a still category mark never plays`() {
        val avatar = preview(mime = WEBP, animated = false, storageKey = "stickers/id.webp")
        assertNull(categoryAvatarAnimatedKey(avatar, animate = true))
    }

    @Test
    fun `dragging a category falls back to its still`() {
        val avatar = preview(mime = GIF, animated = true, storageKey = GIF_FILE)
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
    ) = CategoryPreview(
        stickerId = "sticker",
        categoryId = "category",
        thumbnailKey = "stickers/thumb/id.webp",
        storageKey = storageKey,
        isAnimated = animated,
        mimeType = mime,
    )

    private companion object {
        const val GIF = "image/gif"
        const val WEBM = "video/webm"
        const val WEBP = "image/webp"
        const val GIF_FILE = "stickers/id.gif"
    }
}
