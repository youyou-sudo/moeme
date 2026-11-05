package com.moemo.app.overlay

import com.moemo.app.AppContainer
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.media.SaveCoordinator
import com.moemo.app.media.SaveMode
import kotlinx.coroutines.flow.first

/**
 * Saves stickers through exactly the same path as the main page: the same [SaveCoordinator], the same
 * save target and the same usage bookkeeping. Extracted so the floating window and the long-press
 * recommendation bubble stay in lockstep.
 */
suspend fun saveStickers(
    container: AppContainer,
    stickers: List<StickerEntity>,
    mode: SaveMode = SaveMode.LOAD,
): SaveCoordinator.Outcome {
    if (stickers.isEmpty()) return SaveCoordinator.Outcome(0, 0, 0, null)
    val target = container.settings.save.first()
    // Same gate as tapping an image on the main page: without a SAF folder, Android 10 and below
    // still need the legacy write permission, which the overlay cannot request itself. Report it as
    // a failed save so callers surface the message instead of the export silently doing nothing.
    if (target.treeUri == null && container.exporter.needsLegacyWritePermission()) {
        return SaveCoordinator.Outcome(
            saved = 0,
            current = 0,
            failed = stickers.size,
            message = "没有存储权限，请先在 moemo 中授权后重试",
        )
    }
    val outcome = container.saveCoordinator.save(
        stickers = stickers,
        target = target,
        mode = mode,
    )
    container.stickers.recordUse(stickers.map { it.id })
    return outcome
}
