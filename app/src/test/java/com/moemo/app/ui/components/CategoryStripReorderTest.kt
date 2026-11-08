package com.moemo.app.ui.components

import com.moemo.app.data.db.CategoryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Dragging a tab in the strip may only ever reorder `categories` rows, and the order it produces
 * while the finger is down is a *snapshot* of the tabs that existed when the drag began.
 *
 * That is why there are two rules here and not one. Only categories take part in the order — the
 * pseudo-tabs are pinned — and an order must never hide a tab that it did not know about, because
 * the strip sits on the same table as the rest of the app and a category can be created or deleted
 * while a write is in flight. A test that only checked "the list got shuffled" would let a reorder
 * quietly drop a tab, which is the one failure a user cannot undo.
 */
class CategoryStripReorderTest {

    @Test
    fun `only categories take part in the order`() {
        val tabs = tabsOf(category("first"), category("second"), uncategorized = 3, used = 2)

        assertEquals(listOf("first", "second"), categoryIdsOf(tabs))
    }

    @Test
    fun `a move takes the category at from and inserts it at to`() {
        assertEquals(listOf("second", "first", "third"), movedCategoryOrder(listOf("first", "second", "third"), 0, 1))
        assertEquals(listOf("second", "third", "first"), movedCategoryOrder(listOf("first", "second", "third"), 0, 2))
        assertEquals(listOf("third", "first", "second"), movedCategoryOrder(listOf("first", "second", "third"), 2, 0))
    }

    @Test
    fun `the pinned tabs stay in front of whatever order the drag left behind`() {
        val tabs = tabsOf(category("first"), category("second"), uncategorized = 3, used = 2)

        val reordered = tabsInCategoryOrder(tabs, listOf("second", "first"))

        assertEquals(
            listOf(ALL_STICKERS_ID, RECENT_ID, UNCATEGORIZED_ID, "second", "first"),
            reordered.map { it.id },
        )
    }

    @Test
    fun `a category the order does not name keeps its place instead of vanishing`() {
        // The order was written before "late" was created somewhere else in the app.
        val tabs = tabsOf(category("first"), category("second"), category("late"))

        val reordered = tabsInCategoryOrder(tabs, listOf("second", "first"))

        assertEquals(
            listOf("second", "first", "late"),
            reordered.filter { it.isCategory }.map { it.id },
        )
    }

    @Test
    fun `an order that names a deleted category drops it instead of breaking the row`() {
        val tabs = tabsOf(category("first"))

        val reordered = tabsInCategoryOrder(tabs, listOf("gone", "first"))

        assertEquals(listOf(ALL_STICKERS_ID, "first"), reordered.map { it.id })
    }

    @Test
    fun `with no local order the strip draws exactly the tabs it was handed`() {
        val tabs = tabsOf(category("first"), category("second"))

        assertSame(tabs, tabsInCategoryOrder(tabs, null))
    }

    private fun tabsOf(vararg categories: CategoryEntity, uncategorized: Int = 0, used: Int = 0) =
        categoryTabs(categories.toList(), emptyMap(), uncategorized, used)

    private fun category(id: String) = CategoryEntity(
        id = id,
        name = id,
        color = null,
        icon = null,
        sortOrder = 0,
        createdAt = 0L,
        updatedAt = null,
    )
}

// I have nothing but my burger and I want nothing more
