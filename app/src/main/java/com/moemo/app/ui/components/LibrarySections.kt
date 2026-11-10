package com.moemo.app.ui.components

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.moemo.app.data.db.StickerEntity

/**
 * One titled run of the library list: 最近使用, 未分类, or a category.
 *
 * The home screen and the floating window draw the library as one long scroll rather than as one
 * tab's slice of it, and this is that scroll's unit: the title row, then the stickers filed under
 * it. [id] is the id of the strip tab that jumps here, so a tab and the run it opens can never name
 * different things.
 */
data class StickerSection(
    /** [RECENT_ID], [UNCATEGORIZED_ID], or a category id. */
    val id: String,
    /** The run's name, drawn above it — the same word its tab answers to. */
    val title: String,
    val stickers: List<StickerEntity>,
)

/**
 * The library as one long sectioned list: one run per strip tab, in the strip's order.
 *
 * Every tab gets a run even when it holds nothing. The strip is the list's table of contents, so a
 * tab pointing at no title row would be a button that does nothing; an empty category is therefore
 * drawn as its title row over no tiles, which is also the honest answer to "what is in this one".
 *
 * 最近使用 arrives in its own order (the order [com.moemo.app.data.repo.StickerRepository.observeRecentlyUsed]
 * settles, so a tap cannot re-order it under the finger); every other run keeps the order of [all],
 * which is the newest-first order a category's grid has always had.
 */
internal fun librarySections(
    tabs: List<CategoryTab>,
    recent: List<StickerEntity>,
    all: List<StickerEntity>,
): List<StickerSection> {
    val byCategory = all.groupBy { it.categoryId }
    return tabs.map { tab ->
        StickerSection(
            id = tab.id,
            title = tab.name,
            stickers = when (tab.id) {
                RECENT_ID -> recent
                UNCATEGORIZED_ID -> byCategory[null].orEmpty()
                else -> byCategory[tab.id].orEmpty()
            },
        )
    }
}

/**
 * One item of a sectioned grid's lazy list: a section's title row, or one of its tiles.
 *
 * A lazy grid measures a flat stream of items, so the two kinds share one index space — which is
 * what makes [key] and the mapping below necessary. Keys are section-scoped because 最近使用 repeats
 * stickers that also appear under their own category, and a bare sticker id would collide there.
 */
internal sealed interface SectionEntry {
    /** The lazy list's key: unique across every section, stable while the data is. */
    val key: String

    data class Header(
        val sectionIndex: Int,
        val sectionId: String,
        val title: String,
        val count: Int,
    ) : SectionEntry {
        override val key: String get() = "section:$sectionId"
    }

    data class Tile(
        /** The index into the flattened sticker list — what a gesture hit test needs back. */
        val stickerIndex: Int,
        val sectionIndex: Int,
        val sectionId: String,
        val sticker: StickerEntity,
    ) : SectionEntry {
        override val key: String get() = "sticker:$sectionId:${sticker.id}"
    }
}

/** [sections] flattened into the lazy list's items, each section opened by its title row. */
internal fun sectionEntries(sections: List<StickerSection>): List<SectionEntry> {
    var stickerIndex = 0
    return buildList(sections.sumOf { it.stickers.size } + sections.size) {
        sections.forEachIndexed { index, section ->
            add(SectionEntry.Header(index, section.id, section.title, section.stickers.size))
            section.stickers.forEach { sticker ->
                add(SectionEntry.Tile(stickerIndex++, index, section.id, sticker))
            }
        }
    }
}

/** The section the lazy item at [itemIndex] belongs to, or null past the end of the list. */
internal fun sectionIndexOfItem(entries: List<SectionEntry>, itemIndex: Int): Int? =
    when (val entry = entries.getOrNull(itemIndex)) {
        is SectionEntry.Header -> entry.sectionIndex
        is SectionEntry.Tile -> entry.sectionIndex
        null -> null
    }

/** The sticker the lazy item at [itemIndex] draws, or null when that item is a title row. */
internal fun stickerIndexOfItem(entries: List<SectionEntry>, itemIndex: Int): Int? =
    (entries.getOrNull(itemIndex) as? SectionEntry.Tile)?.stickerIndex

/**
 * The lazy item index a tap on a strip tab scrolls to: the section's title row.
 *
 * -1 when the section is not in the list at all — the strip and the data can disagree for one frame
 * while a category is deleted.
 */
internal fun sectionHeaderItem(entries: List<SectionEntry>, sectionIndex: Int): Int =
    entries.indexOfFirst { it is SectionEntry.Header && it.sectionIndex == sectionIndex }

/**
 * The long library list as a screen draws it: the runs the strip's tabs open, and which run the grid
 * is showing right now.
 *
 * Home and the floating window ask the same question of the same inputs, so the answer is derived
 * here once instead of in both screens (see [rememberLibraryList]).
 */
internal class LibraryList(
    /** The runs, or null while a search is running — its hits are one flat list with no titles. */
    val sections: List<StickerSection>?,
    private val entries: List<SectionEntry>?,
    private val sectionIndex: Int,
) {
    /** The run the grid is on, or null while searching. */
    val section: StickerSection? get() = sections?.getOrNull(sectionIndex)

    /** The lazy item a tab pointing at [id] scrolls to, or -1 when there is no such section. */
    fun headerItem(id: String): Int {
        val index = sections?.indexOfFirst { it.id == id } ?: return -1
        return entries?.let { sectionHeaderItem(it, index) } ?: -1
    }
}

/**
 * [LibraryList] for the library as [tabs] name it, recomputed only when its inputs change.
 *
 * The on-screen run is read from the grid's own first visible item, so the strip's plate follows the
 * finger as surely as it follows a tap. [searching] drops the runs: a search is one flat list of
 * hits, with nothing to jump to.
 */
@Composable
internal fun rememberLibraryList(
    tabs: List<CategoryTab>,
    all: List<StickerEntity>,
    recent: List<StickerEntity>,
    searching: Boolean,
    gridState: LazyGridState,
): LibraryList {
    val sections = remember(tabs, all, recent, searching) {
        if (searching) null else librarySections(tabs, recent, all)
    }
    val entries = remember(sections) { sections?.let(::sectionEntries) }
    val sectionIndex by remember(gridState, entries) {
        derivedStateOf {
            entries?.let { sectionIndexOfItem(it, gridState.firstVisibleItemIndex) } ?: -1
        }
    }
    return remember(sections, sectionIndex) {
        LibraryList(sections = sections, entries = entries, sectionIndex = sectionIndex)
    }
}

// I have nothing but my burger and I want nothing more
