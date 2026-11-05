package com.moemo.app.media

import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.SaveSettings
import com.moemo.app.data.repo.SettingsRepository
import kotlinx.coroutines.flow.first

/**
 * Saves a batch of stickers and remembers what it wrote. For [SaveMode.LOAD] the files the previous
 * load produced are deleted first, so the load folder always holds only the latest batch; downloads
 * accumulate and are never removed.
 */
class SaveCoordinator(
    private val exporter: StickerExporter,
    private val settings: SettingsRepository,
) {

    data class Outcome(
        val saved: Int,
        val current: Int,
        val failed: Int,
        val message: String?,
    ) {
        val total: Int get() = saved + current
    }

    /** Saves [stickers] in [mode]. A fill converts each sticker into [SaveSettings.fillFormat]. */
    suspend fun save(
        stickers: List<StickerEntity>,
        target: SaveSettings,
        mode: SaveMode,
    ): Outcome {
        if (stickers.isEmpty()) return Outcome(0, 0, 0, null)

        // Load is a single slot: clear the previous load first. Download accumulates, so it keeps
        // every earlier download and never touches the load record.
        if (mode == SaveMode.LOAD) {
            val previous = settings.lastLoadRefs.first()
            if (previous.isNotEmpty()) exporter.delete(previous)
            // The previous slot is gone either way; clearing the record keeps a stale reference
            // from being deleted a second time on the next load.
            settings.setLastLoadRefs(emptyList())
        }

        var saved = 0
        var current = 0
        var failed = 0
        var firstError: String? = null
        val refs = mutableListOf<String>()
        stickers.forEach { sticker ->
            when (val result = exporter.export(sticker, target, mode)) {
                is StickerExporter.Result.Saved -> {
                    saved++
                    result.ref?.let(refs::add)
                }

                is StickerExporter.Result.AlreadyCurrent -> {
                    current++
                    result.ref?.let(refs::add)
                }

                is StickerExporter.Result.Failed -> {
                    failed++
                    if (firstError == null) firstError = result.message
                }
            }
        }

        if (mode == SaveMode.LOAD) settings.setLastLoadRefs(refs)
        return Outcome(saved = saved, current = current, failed = failed, message = firstError)
    }
}
