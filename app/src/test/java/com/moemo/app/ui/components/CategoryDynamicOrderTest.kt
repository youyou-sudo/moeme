package com.moemo.app.ui.components

import com.moemo.app.data.db.CategoryEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 分类动态顺序 sorts categories by how often they are used, and it is a *view*: with the setting
 * off the saved order must come back untouched, and with it on ties must not shuffle what the user
 * arranged by hand. Both halves are why the ordering is a pure function — the feature is worthless
 * if turning it off cannot restore the manual order, and it is infuriating if enabling it with an
 * empty library reshuffles a list that was already correct.
 */
class CategoryDynamicOrderTest {

    private fun category(id: String) = CategoryEntity(
        id = id,
        name = id,
        color = null,
        icon = null,
        sortOrder = 0,
        createdAt = 0L,
        updatedAt = null,
    )

    @Test
    fun `off leaves the saved order exactly as it was`() {
        val categories = listOf(category("first"), category("second"), category("third"))

        val ordered = categoriesInDisplayOrder(
            categories,
            usage = mapOf("first" to 1L, "second" to 100L, "third" to 50L),
            dynamicOrder = false,
        )

        assertEquals(listOf("first", "second", "third"), ordered.map { it.id })
    }

    @Test
    fun `on puts the most used category first`() {
        val categories = listOf(category("first"), category("second"), category("third"))

        val ordered = categoriesInDisplayOrder(
            categories,
            usage = mapOf("first" to 3L, "second" to 100L, "third" to 50L),
            dynamicOrder = true,
        )

        assertEquals(listOf("second", "third", "first"), ordered.map { it.id })
    }

    @Test
    fun `a category that was never used counts as zero and keeps its relative place`() {
        val categories = listOf(category("neverA"), category("used"), category("neverB"))

        val ordered = categoriesInDisplayOrder(
            categories,
            usage = mapOf("used" to 1L),
            dynamicOrder = true,
        )

        // The used one moves to the front; the two unused keep the saved order between them.
        assertEquals(listOf("used", "neverA", "neverB"), ordered.map { it.id })
    }

    @Test
    fun `equal usage keeps the saved order`() {
        val categories = listOf(category("a"), category("b"), category("c"))

        val ordered = categoriesInDisplayOrder(
            categories,
            usage = mapOf("a" to 5L, "b" to 5L, "c" to 5L),
            dynamicOrder = true,
        )

        assertEquals(listOf("a", "b", "c"), ordered.map { it.id })
    }
}

// I have nothing but my burger and I want nothing more
