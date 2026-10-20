package com.moemo.app.media

import com.moemo.app.core.InteractionTracker
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.StickerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Builds the poster a sticker is missing. A tile without a poster has to fall back to decoding
 * its full-size original the first time it scrolls into view, which is what makes the first pass
 * over a freshly opened library stutter. The previous implementation filled these in on demand;
 * here it happens in the background and only once the user has stopped touching the screen.
 */
class ThumbnailBackfill(
    private val images: ImageStore,
    private val stickers: StickerRepository,
    private val interactions: InteractionTracker,
) {

    suspend fun run(): Int = withContext(Dispatchers.IO) {
        val pending = runCatching { stickers.findMissingThumbnails() }.getOrNull().orEmpty()
        var created = 0
        for (sticker in pending) {
            awaitQuiet()
            if (generate(sticker)) created++
            delay(YIELD_MS)
        }
        created
    }

    /** Holds off while the user is touching the screen, so decoding never competes with scrolling. */
    private suspend fun awaitQuiet() {
        while (interactions.idleMs() < QUIET_MS) delay(POLL_MS)
    }

    private suspend fun generate(sticker: StickerEntity): Boolean {
        // BitmapFactory cannot decode SVG, so those keep their original until something renders it.
        if (MimeTypes.isSvg(sticker.mimeType)) return false
        val storageKey = sticker.storageKey ?: return false
        val source = images.file(storageKey)
        if (!source.exists()) return false

        val thumbKey = images.thumbnailKey(sticker.id)
        val target = images.file(thumbKey)
        val ready = target.exists() || runCatching {
            // A WebM's first frame has no file BitmapFactory could open, so it is decoded through
            // the native VP9 decoder; every other container keeps the plain path.
            if (MimeTypes.isWebm(sticker.mimeType)) {
                decodeFirstFrame(source, sticker.mimeType)?.let {
                    Thumbnailer.createFromRgba(it.rgba, it.width, it.height, target) != null
                } ?: false
            } else {
                Thumbnailer.create(source, target) != null
            }
        }.getOrDefault(false)
        if (!ready) return false

        runCatching { stickers.setThumbnail(sticker.id, thumbKey) }
        return true
    }

    private companion object {
        const val QUIET_MS = 4_000L
        const val POLL_MS = 400L
        const val YIELD_MS = 20L
    }
}
