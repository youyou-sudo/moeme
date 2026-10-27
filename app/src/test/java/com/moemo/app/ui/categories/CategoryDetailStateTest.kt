package com.moemo.app.ui.categories

import com.moemo.app.ui.library.LibraryBody
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The first state of a category detail.
 *
 * The regressions these tests describe are visual rather than structural. An empty category used to
 * show the loading skeleton for one query round before settling on its empty state; the fix was the
 * count the category list already knows, carried on the route as [CategoryDetailScreen]'s
 * `initiallyEmpty`.
 *
 * Then a populated category did the mirror image of that: it painted 「这里还是空的」 for a third of
 * a second and jumped into its grid. The cause was a second source of truth — a `ready` flag set by
 * its own query — which could arrive before the list it was supposed to describe. [categoryBodyState]
 * now takes a nullable count instead, so "the rows have not arrived" and "there are no rows" cannot
 * be confused: an empty state is only reachable from an actual database answer.
 */
class CategoryDetailStateTest {

    @Test
    fun `a known empty category goes straight to the empty state`() {
        assertEquals(
            LibraryBody.Empty,
            categoryBodyState(stickerCount = null, initiallyEmpty = true),
        )
    }

    @Test
    fun `a category whose count is not known yet keeps the loading state`() {
        assertEquals(
            LibraryBody.Loading,
            categoryBodyState(stickerCount = null, initiallyEmpty = false),
        )
    }

    @Test
    fun `actual stickers replace a stale empty hint`() {
        assertEquals(
            LibraryBody.Content,
            categoryBodyState(stickerCount = 1, initiallyEmpty = true),
        )
    }

    @Test
    fun `a loaded empty category is empty`() {
        assertEquals(
            LibraryBody.Empty,
            categoryBodyState(stickerCount = 0, initiallyEmpty = false),
        )
    }
}
