package com.moemo.app.ui.detail

import com.moemo.app.data.db.StickerEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The read-only strings the detail sheet renders from a sticker row. They are pure functions of the
 * row, so they are tested here rather than through the sheet.
 */
class StickerDetailTest {

    private fun sticker(
        isAnimated: Boolean = false,
        frameCount: Int? = null,
        durationMs: Long? = null,
        width: Int? = 512,
        height: Int? = 512,
        ocrText: String? = null,
        source: String = "local",
    ) = StickerEntity(
        id = "id-1",
        title = "猫",
        originalFilename = "cat.png",
        storageKey = "stickers/id-1.png",
        thumbnailKey = null,
        animatedKey = null,
        mimeType = "image/png",
        fileExt = "png",
        fileSize = 2048,
        width = width,
        height = height,
        isAnimated = isAnimated,
        frameCount = frameCount,
        durationMs = durationMs,
        sha256 = "abc123",
        tags = emptyList(),
        categoryId = null,
        searchText = "猫",
        ocrText = ocrText,
        isFavorite = false,
        useCount = 0,
        lastUsedAt = null,
        source = source,
        createdAt = 1_700_000_000_000,
        updatedAt = null,
    )

    @Test
    fun `byte sizes step up to the next unit`() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("512 B", formatBytes(512))
        assertTrue(formatBytes(2048).endsWith(" KB"))
        assertTrue(formatBytes(5L * 1024 * 1024).endsWith(" MB"))
    }

    /** A size the import pass never managed to read shows as missing, not as zero. */
    @Test
    fun `an unknown byte size is not zero`() {
        assertEquals(UNSET, formatBytes(null))
        assertEquals(UNSET, formatBytes(-1))
    }

    @Test
    fun `a missing timestamp is not the epoch`() {
        assertEquals(UNSET, formatTimestamp(null))
        assertEquals(UNSET, formatTimestamp(0))
        assertTrue(formatTimestamp(1_700_000_000_000).contains("2023"))
    }

    @Test
    fun `dimensions report megapixels and drop to the placeholder when only one side is known`() {
        assertEquals("512 × 512（0.26 MP）", dimensions(sticker()))
        assertEquals(UNSET, dimensions(sticker(width = null)))
        assertEquals(UNSET, dimensions(sticker(height = null)))
    }

    @Test
    fun `a still image says so rather than listing an empty animation`() {
        assertEquals("静态图片", animation(sticker(isAnimated = false)))
    }

    @Test
    fun `an animation lists whatever the import pass read`() {
        assertEquals("24 帧 · 1200 ms", animation(sticker(isAnimated = true, frameCount = 24, durationMs = 1200)))
        assertEquals("24 帧", animation(sticker(isAnimated = true, frameCount = 24)))
    }

    /**
     * A GIF the reader could not describe is still animated — showing an empty row would read as
     * "no animation", which is the opposite of the truth.
     */
    @Test
    fun `an animation with unread counts is still reported as animated`() {
        assertEquals("是", animation(sticker(isAnimated = true)))
    }

    @Test
    fun `ocr shows the recognised text and admits when there is none`() {
        assertEquals("已识别：hello", ocrStatus(sticker(ocrText = "hello")))
        assertEquals("未识别", ocrStatus(sticker(ocrText = null)))
        assertEquals("未识别", ocrStatus(sticker(ocrText = "   ")))
    }
}
