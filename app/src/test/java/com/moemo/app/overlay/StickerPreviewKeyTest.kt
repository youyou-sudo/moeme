package com.moemo.app.overlay

import com.moemo.app.data.db.StickerEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 长按预览到底读哪个文件。
 *
 * A tile is drawn smaller than its 256px poster, so the poster is all a grid ever needs. The preview
 * is drawn several times larger, and settling for the poster there is what makes a peek look soft —
 * so the preview takes the full-resolution original. A GIF or animated WebP is therefore the stored
 * file itself; a WebM is not an image at all, so the preview plays it with the app's own decoder
 * ([com.moemo.app.ui.components.WebmSticker]) and this key only names the poster that stands in until
 * the first frame is ready.
 */
class StickerPreviewKeyTest {

    @Test
    fun `a still previews the original instead of the tile poster`() {
        val sticker = sticker(mime = WEBP, storageKey = ORIGINAL, thumbnailKey = POSTER)
        assertEquals(ORIGINAL, previewImageKey(sticker))
    }

    @Test
    fun `an animation in a container the loader can play previews its own original`() {
        val sticker = sticker(mime = GIF, storageKey = GIF_FILE, thumbnailKey = POSTER)
        assertEquals(GIF_FILE, previewImageKey(sticker))
    }

    @Test
    fun `a webm previews its poster while the player starts`() {
        // The animation itself is decoded by the player; the still half of the peek is the poster.
        val sticker = sticker(mime = WEBM, storageKey = ORIGINAL_WEBM, thumbnailKey = POSTER)
        assertEquals(POSTER, previewImageKey(sticker))
    }

    @Test
    fun `a webm with no poster previews nothing until the first frame decodes`() {
        val sticker = sticker(mime = WEBM, storageKey = ORIGINAL_WEBM, thumbnailKey = null)
        assertNull(previewImageKey(sticker))
    }

    @Test
    fun `a row that never got a poster still previews the original`() {
        val sticker = sticker(mime = WEBP, storageKey = ORIGINAL, thumbnailKey = null)
        assertEquals(ORIGINAL, previewImageKey(sticker))
    }

    /** Only a recorded WebM is unreadable; an empty or unknown type must not fall back to the poster. */
    @Test
    fun `an unrecorded type still previews the original`() {
        val sticker = sticker(mime = "", storageKey = ORIGINAL, thumbnailKey = POSTER)
        assertEquals(ORIGINAL, previewImageKey(sticker))
    }

    @Test
    fun `a row with no files at all has nothing to preview`() {
        val sticker = sticker(mime = WEBP, storageKey = null, thumbnailKey = null)
        assertNull(previewImageKey(sticker))
    }

    private fun sticker(
        mime: String,
        storageKey: String?,
        thumbnailKey: String?,
        animated: Boolean = mime == GIF || mime == WEBM,
    ) = StickerEntity(
        id = "id",
        title = "sticker",
        originalFilename = "sticker",
        storageKey = storageKey,
        thumbnailKey = thumbnailKey,
        animatedKey = null,
        mimeType = mime,
        fileExt = "webp",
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

    private companion object {
        const val WEBM = "video/webm"
        const val GIF = "image/gif"
        const val WEBP = "image/webp"
        const val ORIGINAL = "stickers/id.webp"
        const val ORIGINAL_WEBM = "stickers/id.webm"
        const val GIF_FILE = "stickers/id.gif"
        const val POSTER = "stickers/thumb/id.webp"
    }
}
