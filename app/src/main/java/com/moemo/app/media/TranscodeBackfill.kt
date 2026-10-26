package com.moemo.app.media

import android.graphics.Bitmap
import com.moemo.app.core.ForegroundTracker
import com.moemo.app.core.InteractionTracker
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.SettingsRepository
import com.moemo.app.data.repo.StickerRepository
import kotlinx.coroutines.CancellationException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Downscales animated stickers to smaller animated WebP copies while the app is idle, the way the
 * previous implementation's background pass did: only in the foreground, only after the user has
 * stopped touching the screen, a few files per window.
 *
 * The copies themselves come from [AnimatedDisplayCopies], which the grid also asks for directly; this
 * sweep is what puts their keys on the rows, so a copy is found without being rebuilt. Because of
 * that, a sticker whose copy the grid has already built is recorded here rather than encoded again.
 */
class TranscodeBackfill(
    private val images: ImageStore,
    private val stickers: StickerRepository,
    private val foreground: ForegroundTracker,
    private val interactions: InteractionTracker,
    private val settings: SettingsRepository,
) {

    suspend fun run() {
        invalidateIfNeeded()
        if (!AnimatedTranscoder.isSupported()) return
        while (true) {
            coroutineContext.ensureActive()
            delay(INTERVAL_MS)
            if (!foreground.isForeground) continue
            if (interactions.idleMs() < QUIET_MS) continue

            val pending = runCatching { stickers.findNeedingTranscode(BATCH) }.getOrNull().orEmpty()
            if (pending.isEmpty()) continue

            for (sticker in pending) {
                if (interactions.idleMs() < QUIET_MS) break
                transcodeOne(sticker)
                delay(PER_FILE_MS)
            }
        }
    }

    /**
     * Rebuilds the animated copies when the encoder's output changed. The old files carry the
     * encoder's mistake permanently, so they cannot be repaired in place; the keys are dropped and
     * the pass below regenerates them from the stored originals.
     */
    private suspend fun invalidateIfNeeded() {
        if (settings.transcodeVersion.first() >= AnimatedTranscoder.ENGINE_VERSION) return
        if (runCatching { stickers.invalidateTranscoded() }.isFailure) return
        settings.setTranscodeVersion(AnimatedTranscoder.ENGINE_VERSION)
    }

    /**
     * Records the display copy's key on the row, building the copy when the grid has not already.
     *
     * The build itself is [AnimatedDisplayCopies.ensure], so a copy the grid asked for while the user
     * was scrolling is reused here instead of being encoded a second time.
     */
    private suspend fun transcodeOne(sticker: StickerEntity) {
        val storageKey = sticker.storageKey ?: return
        if (!images.file(storageKey).exists()) return

        val targetKey = images.animatedKey(sticker.id)
        val result = withContext(Dispatchers.Default) {
            runCatching { AnimatedDisplayCopies.ensure(images, sticker) }
        }

        if (result.getOrNull() != null) {
            runCatching {
                stickers.save(sticker.copy(animatedKey = targetKey, updatedAt = System.currentTimeMillis()))
            }
        }
        if (result.exceptionOrNull() is CancellationException) throw result.exceptionOrNull() as CancellationException
    }

    private companion object {
        const val QUIET_MS = 4_000L
        const val INTERVAL_MS = 3_000L
        const val PER_FILE_MS = 200L
        const val BATCH = 4
    }
}
