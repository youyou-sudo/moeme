package com.moemo.app.ui.library

/**
 * What a library grid area is showing. The three are mutually exclusive by construction, which is
 * what lets the grid cross-fade between them instead of snapping.
 *
 * Shared by the home tab and a category's detail so the two cannot disagree about what "not loaded
 * yet" looks like — one enum per screen (one of them inline) is how the category page came to paint
 * 「这里还是空的」 over fourteen stickers.
 */
internal enum class LibraryBody { Loading, Empty, Content }

/**
 * Chooses the body from a count that is null until the database has answered.
 *
 * A null count is not "no rows": it is "no answer", and the skeleton is the honest shape for it. An
 * empty state is only reachable from an actual answer.
 */
internal fun libraryBodyState(stickerCount: Int?): LibraryBody = when {
    stickerCount == null -> LibraryBody.Loading
    stickerCount > 0 -> LibraryBody.Content
    else -> LibraryBody.Empty
}
