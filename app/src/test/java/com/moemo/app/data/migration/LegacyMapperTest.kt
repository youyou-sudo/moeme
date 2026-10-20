package com.moemo.app.data.migration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyMapperTest {

    @Test
    fun `maps snake_case rows and preserves ids`() {
        val raw = """
            {
              "id": "abc-123",
              "title": "笑死",
              "original_filename": "lol.gif",
              "storage_key": "stickers/abc-123.gif",
              "thumbnail_key": "stickers/thumb/abc-123.webp",
              "animated_key": "stickers/anim/abc-123.webp",
              "mime_type": "image/gif",
              "file_ext": "gif",
              "file_size": 12345,
              "width": 320,
              "height": 240,
              "is_animated": true,
              "frame_count": 12,
              "duration_ms": 900,
              "sha256": "deadbeef",
              "tags": ["猫", "搞笑"],
              "category_id": "cat-1",
              "is_favorite": true,
              "use_count": 7,
              "status": "active",
              "source": "local",
              "created_at": 1000
            }
        """.trimIndent()

        val parsed = requireNotNull(LegacyMapper.parseSticker(raw))
        val entity = LegacyMapper.toSticker(parsed, knownCategoryIds = setOf("cat-1"), fallbackCreatedAt = 42)

        assertEquals("abc-123", entity.id)
        assertEquals("笑死", entity.title)
        assertEquals("stickers/abc-123.gif", entity.storageKey)
        assertEquals(12345L, entity.fileSize)
        assertTrue(entity.isAnimated)
        assertEquals(12, entity.frameCount)
        assertEquals(listOf("猫", "搞笑"), entity.tags)
        assertEquals("cat-1", entity.categoryId)
        assertTrue(entity.isFavorite)
        assertEquals(7L, entity.useCount)
        assertEquals(1000L, entity.createdAt)
        assertTrue(entity.searchText.contains("笑死"))
        assertTrue(entity.searchText.contains("搞笑"))
    }

    @Test
    fun `drops unknown category and falls back for missing fields`() {
        val raw = """{"id":"x","name":"旧表情","mimeType":"image/jpeg","categoryId":"missing"}"""

        val parsed = requireNotNull(LegacyMapper.parseSticker(raw))
        val entity = LegacyMapper.toSticker(parsed, knownCategoryIds = emptySet(), fallbackCreatedAt = 77)

        assertNull(entity.categoryId)
        assertEquals("旧表情", entity.title)
        assertEquals("image/jpeg", entity.mimeType)
        assertEquals("jpg", entity.fileExt)
        assertEquals(77L, entity.createdAt)

        val minimal = LegacyMapper.toSticker(
            requireNotNull(LegacyMapper.parseSticker("""{"id":"y"}""")),
            knownCategoryIds = emptySet(),
            fallbackCreatedAt = 1L,
        )
        assertEquals("未命名", minimal.title)
        assertEquals("image/png", minimal.mimeType)
        assertEquals("png", minimal.fileExt)
    }

    @Test
    fun `relative save dir strips volume prefixes`() {
        assertEquals("DCIM/moemo", LegacyPaths.relativeSaveDir("DCIM/moemo"))
        assertEquals("DCIM/moemo", LegacyPaths.relativeSaveDir("/storage/emulated/0/DCIM/moemo"))
        assertEquals("Pictures/moemo", LegacyPaths.relativeSaveDir("file:///sdcard/Pictures/moemo/"))
        assertNull(LegacyPaths.relativeSaveDir("/storage/1234-5678/moemo"))
        assertNull(LegacyPaths.relativeSaveDir(""))
    }
}
