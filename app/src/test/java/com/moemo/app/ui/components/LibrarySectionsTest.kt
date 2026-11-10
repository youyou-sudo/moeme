package com.moemo.app.ui.components

import com.moemo.app.data.db.StickerEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The library is drawn as one long sectioned scroll, and the strip above (home) or below (floating
 * window) is its table of contents. That shape is what these tests pin: which run each tab opens,
 * what an empty run looks like, and the index bookkeeping the lazy grid and the gesture layer need.
 *
 * The index tests are not decoration. A lazy list measures a flat stream of items, so a title row
 * and a tile take one index each; the press-and-sweep and the hold-to-preview both translate a
 * finger position through that index, and silently picking the tile one place off would select or
 * peek the wrong sticker.
 */
class LibrarySectionsTest {

    @Test
    fun `every tab becomes a section, in the strip's order`() {
        val sections = sectionsOf(
            tabs = tabsOf(RECENT_ID, UNCATEGORIZED_ID, "cat"),
            recent = listOf(sticker("r1", "cat")),
            all = listOf(sticker("a", "cat"), sticker("u", null)),
        )

        assertEquals(listOf(RECENT_ID, UNCATEGORIZED_ID, "cat"), sections.map { it.id })
    }

    @Test
    fun `each section holds only the stickers filed under it`() {
        val sections = sectionsOf(
            tabs = tabsOf(UNCATEGORIZED_ID, "cat"),
            recent = emptyList(),
            all = listOf(sticker("a", "cat"), sticker("u", null), sticker("b", "cat")),
        )

        assertEquals(listOf("u"), sections[0].stickers.map { it.id })
        assertEquals(listOf("a", "b"), sections[1].stickers.map { it.id })
    }

    /** 最近使用 is its own order — the settled one — not the newest-first order of the library. */
    @Test
    fun `recently used keeps the order it was handed in`() {
        val sections = sectionsOf(
            tabs = tabsOf(RECENT_ID),
            recent = listOf(sticker("old", "cat"), sticker("new", "cat")),
            all = listOf(sticker("new", "cat"), sticker("old", "cat")),
        )

        assertEquals(listOf("old", "new"), sections.single().stickers.map { it.id })
    }

    /**
     * An empty category is still a section: its tab has to land on a title row, or the tab is a
     * button that does nothing. The title row alone is the honest answer to "what is in here".
     */
    @Test
    fun `a tab with nothing under it still opens a section`() {
        val sections = sectionsOf(tabs = tabsOf("empty"), recent = emptyList(), all = emptyList())

        assertEquals(1, sections.size)
        assertEquals("empty", sections.single().title)
        assertTrue(sections.single().stickers.isEmpty())
    }

    @Test
    fun `the title rows interleave the tiles, one per section`() {
        val entries = sectionEntries(
            sectionsOf(
                tabs = tabsOf(UNCATEGORIZED_ID, "cat"),
                recent = emptyList(),
                all = listOf(sticker("a", "cat"), sticker("u", null), sticker("b", "cat")),
            ),
        )

        assertEquals(5, entries.size)
        assertTrue(entries[0] is SectionEntry.Header)
        assertTrue(entries[1] is SectionEntry.Tile)
        assertTrue(entries[2] is SectionEntry.Header)
        assertEquals(
            listOf(0, 1, 2),
            entries.filterIsInstance<SectionEntry.Tile>().map { it.stickerIndex },
        )
    }

    @Test
    fun `a lazy item names its section whether it is a title row or a tile`() {
        val entries = entriesOf()

        assertEquals(0, sectionIndexOfItem(entries, 0))
        assertEquals(0, sectionIndexOfItem(entries, 1))
        assertEquals(1, sectionIndexOfItem(entries, 2))
        assertEquals(1, sectionIndexOfItem(entries, 3))
        assertNull(sectionIndexOfItem(entries, entries.size))
    }

    @Test
    fun `a tile maps back to its sticker and a title row to nothing`() {
        val entries = entriesOf()

        assertNull(stickerIndexOfItem(entries, 0))
        assertEquals(0, stickerIndexOfItem(entries, 1))
        assertNull(stickerIndexOfItem(entries, 2))
        assertEquals(1, stickerIndexOfItem(entries, 3))
    }

    @Test
    fun `a tab's jump target is its own title row`() {
        val entries = entriesOf()

        assertEquals(0, sectionHeaderItem(entries, 0))
        assertEquals(2, sectionHeaderItem(entries, 1))
    }

    /** -1, not 0: a section the strip names but the list does not hold must not scroll anywhere. */
    @Test
    fun `a section that is not in the list has no target`() {
        assertEquals(-1, sectionHeaderItem(entriesOf(), 7))
    }

    /**
     * 最近使用 repeats stickers that also appear under their own category, so a bare sticker id
     * would be two items wearing one key — a crash in a lazy list, not a cosmetic bug.
     */
    @Test
    fun `keys stay unique when a sticker appears in two sections`() {
        val cat = sticker("a", "cat")
        val entries = sectionEntries(
            sectionsOf(tabsOf(RECENT_ID, "cat"), recent = listOf(cat), all = listOf(cat)),
        )

        assertEquals(entries.size, entries.map { it.key }.toSet().size)
    }

    /** 未分类's title row, its one tile, 猫's title row, then its tile. */
    private fun entriesOf() = sectionEntries(
        sectionsOf(
            tabs = tabsOf(UNCATEGORIZED_ID, "cat"),
            recent = emptyList(),
            all = listOf(sticker("u", null), sticker("a", "cat")),
        ),
    )

    private fun sectionsOf(
        tabs: List<CategoryTab>,
        recent: List<StickerEntity>,
        all: List<StickerEntity>,
    ) = librarySections(tabs, recent, all)

    private fun tabsOf(vararg ids: String): List<CategoryTab> = ids.map { CategoryTab(it, it, null) }

    private fun sticker(id: String, categoryId: String?) = StickerEntity(
        id = id,
        title = id,
        originalFilename = "$id.png",
        storageKey = "stickers/$id.png",
        thumbnailKey = null,
        animatedKey = null,
        mimeType = "image/png",
        fileExt = "png",
        fileSize = 1024L,
        width = 100,
        height = 100,
        isAnimated = false,
        frameCount = null,
        durationMs = null,
        sha256 = null,
        tags = emptyList(),
        categoryId = categoryId,
        searchText = id,
        ocrText = null,
        isFavorite = false,
        useCount = 0L,
        lastUsedAt = null,
        source = "import",
        createdAt = 1_000L,
        updatedAt = null,
    )
}

// I have nothing but my burger and I want nothing more
