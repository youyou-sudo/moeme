package com.moemo.app.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import com.moemo.app.data.db.CategoryEntity
import com.moemo.app.data.db.CategoryPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The tab strip is the app's answer to "which pack am I looking at": everything first, the unfiled
 * bucket only while it holds something, then the categories in their saved order.
 */
class CategoryTabsTest {

    @Test
    fun `everything is the first tab, whatever else is there`() {
        assertEquals(ALL_STICKERS_ID, tabsOf().first().id)
        assertEquals("全部", tabsOf(category("cat")).first().name)
    }

    @Test
    fun `a category is one tab, in the order the categories are saved in`() {
        val ids = tabsOf(category("first"), category("second")).map { it.id }

        assertEquals(listOf(ALL_STICKERS_ID, "first", "second"), ids)
    }

    @Test
    fun `the unfiled bucket is left out while nothing is unfiled`() {
        assertEquals(listOf(ALL_STICKERS_ID), tabsOf().map { it.id })
    }

    @Test
    fun `the unfiled bucket appears as the tab after everything, once it holds something`() {
        val ids = tabsOf(uncategorized = 2, categories = arrayOf(category("cat"))).map { it.id }

        assertEquals(listOf(ALL_STICKERS_ID, UNCATEGORIZED_ID, "cat"), ids)
    }

    @Test
    fun `a category tab is drawn as its own newest sticker`() {
        val preview = preview("cat")

        val tab = tabsOf(category("cat"), previews = mapOf("cat" to preview)).last()

        assertEquals(preview, tab.preview)
    }

    /** A category holding nothing drawable keeps the folder glyph rather than a blank tab. */
    @Test
    fun `a category with no sticker behind it has no preview`() {
        assertNull(tabsOf(category("cat")).last().preview)
    }

    /** 全部 is not a category, so it must not wear the glyph a category without artwork wears. */
    @Test
    fun `everything carries a glyph of its own`() {
        assertNotSame(Icons.Outlined.Folder, tabsOf().first().icon)
    }

    private fun tabsOf(
        vararg categories: CategoryEntity,
        uncategorized: Int = 0,
        previews: Map<String, CategoryPreview> = emptyMap(),
    ) = categoryTabs(categories.toList(), previews, uncategorized)

    private fun category(id: String) = CategoryEntity(
        id = id,
        name = id,
        color = null,
        icon = null,
        sortOrder = 0,
        createdAt = 0L,
        updatedAt = null,
    )

    private fun preview(categoryId: String) = CategoryPreview(
        stickerId = "sticker-" + categoryId,
        categoryId = categoryId,
        thumbnailKey = "stickers/thumb/" + categoryId + ".webp",
        storageKey = "stickers/" + categoryId + ".gif",
        isAnimated = false,
        mimeType = "image/gif",
    )
}
