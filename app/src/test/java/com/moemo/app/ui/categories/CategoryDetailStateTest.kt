package com.moemo.app.ui.categories

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The first state of a category detail.
 *
 * The regression these tests describe is visual rather than structural: an empty category used to
 * show the loading skeleton for one query round before settling on its empty state. The category
 * list already knows the count when the row is tapped, so the detail route carries that fact and
 * the first frame can be correct.
 */
class CategoryDetailStateTest {

    @Test
    fun `a known empty category goes straight to the empty state`() {
        assertEquals(
            CategoryBody.Empty,
            categoryBodyState(ready = false, stickerCount = 0, initiallyEmpty = true),
        )
    }

    @Test
    fun `a category whose count is not known yet keeps the loading state`() {
        assertEquals(
            CategoryBody.Loading,
            categoryBodyState(ready = false, stickerCount = 0, initiallyEmpty = false),
        )
    }

    @Test
    fun `actual stickers replace a stale empty hint`() {
        assertEquals(
            CategoryBody.Content,
            categoryBodyState(ready = false, stickerCount = 1, initiallyEmpty = true),
        )
    }

    @Test
    fun `a loaded empty category is empty`() {
        assertEquals(
            CategoryBody.Empty,
            categoryBodyState(ready = true, stickerCount = 0, initiallyEmpty = false),
        )
    }
}
