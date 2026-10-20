package com.moemo.app.media

/**
 * Where a save lands under the user's chosen directory.
 *
 * [LOAD] is the "装填" slot: one replaceable batch, so the next load clears the previous one.
 * [DOWNLOAD] accumulates into its own folder and never deletes earlier downloads.
 */
enum class SaveMode(val folder: String) {
    LOAD("Load"),
    DOWNLOAD("save"),
}

/** The save sub-directory for [mode], e.g. `DCIM/moemo/Load`. */
fun saveRelativeDir(base: String, mode: SaveMode): String =
    base.trim('/') + "/" + mode.folder
