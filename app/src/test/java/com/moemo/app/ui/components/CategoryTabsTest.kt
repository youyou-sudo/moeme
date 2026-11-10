package com.moemo.app.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Schedule
import com.moemo.app.data.db.CategoryEntity
import com.moemo.app.data.db.CategoryPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The strip is the long library list's table of contents, so the tabs it draws are exactly the
 * sections that list has: 最近使用 once anything has been used, the unfiled bucket while it holds
 * something, then the categories in their saved order.
 *
 * There is no 全部 tab. The list the strip sits over already is the whole library, so a tab for
 * "everything" would have to point at the top of the list — which is the first section's own title
 * row, two tabs claiming one place.
 */
class CategoryTabsTest {

    @Test
    fun `the whole library has no tab of its own`() {
        val tabs = tabsOf(category("cat"))

        assertEquals(listOf("cat"), tabs.map { it.id })
        assertTrue(tabs.none { it.id == ALL_STICKERS_ID })
    }

    @Test
    fun `an empty library draws no tab at all`() {
        assertEquals(emptyList<CategoryTab>(), tabsOf())
    }

    @Test
    fun `a category is one tab, in the order the categories are saved in`() {
        assertEquals(
            listOf("first", "second"),
            tabsOf(category("first"), category("second")).map { it.id },
        )
    }

    @Test
    fun `the unfiled bucket is left out while nothing is unfiled`() {
        assertEquals(listOf("cat"), tabsOf(category("cat")).map { it.id })
    }

    @Test
    fun `the unfiled bucket leads the categories, once it holds something`() {
        val ids = tabsOf(uncategorized = 2, categories = arrayOf(category("cat"))).map { it.id }

        assertEquals(listOf(UNCATEGORIZED_ID, "cat"), ids)
    }

    @Test
    fun `a category tab is drawn as its own newest sticker`() {
        val preview = preview("cat")

        val tab = tabsOf(category("cat"), previews = mapOf("cat" to preview)).single()

        assertEquals(preview, tab.preview)
    }

    /** A category holding nothing drawable keeps the folder glyph rather than a blank tab. */
    @Test
    fun `a category with no sticker behind it has no preview`() {
        assertNull(tabsOf(category("cat")).single().preview)
    }

    @Test
    fun `recently used leads, once a sticker has been used`() {
        assertEquals(
            listOf(RECENT_ID, "cat"),
            tabsOf(category("cat"), used = 2).map { it.id },
        )
    }

    /** A recent tab with nothing behind it is a door that never opens, so it is not drawn. */
    @Test
    fun `recently used has no tab while nothing has ever been used`() {
        assertEquals(listOf("cat"), tabsOf(category("cat"), used = 0).map { it.id })
    }

    @Test
    fun `recently used comes before the unfiled bucket`() {
        val ids = tabsOf(category("cat"), uncategorized = 3, used = 2).map { it.id }

        assertEquals(listOf(RECENT_ID, UNCATEGORIZED_ID, "cat"), ids)
    }

    /** The clock is 最近使用's own glyph: it is not a category and has no sticker to be drawn as. */
    @Test
    fun `recently used wears a clock glyph and no preview`() {
        val tab = tabsOf(used = 1).single { it.id == RECENT_ID }

        assertEquals(Icons.Outlined.Schedule, tab.icon)
        assertNull(tab.preview)
    }

    /** 未分类 is a bucket rather than a category, so it wears the plain folder glyph. */
    @Test
    fun `the unfiled bucket wears the folder glyph and no preview`() {
        val tab = tabsOf(uncategorized = 1).single { it.id == UNCATEGORIZED_ID }

        assertEquals(Icons.Outlined.Folder, tab.icon)
        assertNull(tab.preview)
    }

    private fun tabsOf(
        vararg categories: CategoryEntity,
        uncategorized: Int = 0,
        used: Int = 0,
        previews: Map<String, CategoryPreview> = emptyMap(),
    ) = categoryTabs(categories.toList(), previews, uncategorized, used)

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

// I have nothing but my burger and I want nothing more
