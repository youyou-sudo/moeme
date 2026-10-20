package com.moemo.app.media.ocr

import com.moemo.app.core.BackfillCounter
import com.moemo.app.core.InteractionTracker
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.StickerRepository
import com.moemo.app.media.ImageStore
import com.moemo.app.media.MimeTypes
import com.moemo.app.media.StillWebpEncoder
import com.moemo.app.media.decodeFirstFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Runs the OCR pass over stickers whose `ocr_text` has not been filled yet.
 *
 * [process] is used right after an import so the just-added images are recognised immediately;
 * [run] sweeps whatever is still pending (fresh installs, imports that were interrupted, or images
 * that only failed transiently) in batches, holding off while the user is touching the screen.
 * Both share one lock so inference never runs twice.
 *
 * A sticker whose OCR fails is left with a null `ocr_text` and retried by a later sweep; one that
 * contains no text gets an empty string so it is not scanned again.
 */
class OcrBackfill(
    private val images: ImageStore,
    private val stickers: StickerRepository,
    private val interactions: InteractionTracker,
    private val engine: () -> OcrEngine?,
    /** Reports how much work is left so the UI can show that OCR is still catching up. */
    private val counter: BackfillCounter = BackfillCounter(),
) {

    /** Exposed so the container can surface this pass's progress. */
    val progress: BackfillCounter get() = counter

    private val mutex = Mutex()

    /** Drains the pending queue, one batch per idle window, until there is nothing left to do. */
    suspend fun run() {
        while (true) {
            awaitQuiet()
            if (runPending(pauseWhenActive = true) == 0) return
        }
    }

    /** Recognises up to [limit] pending stickers. Returns how many rows were updated. */
    suspend fun runPending(
        limit: Int = DEFAULT_LIMIT,
        pauseWhenActive: Boolean = false,
    ): Int = mutex.withLock {
        // 可用性先于 publishPending()。否则在模型缺失（或加载失败）时，计数照样被发布成
        // 「还差 N 张」，界面就会一直转「正在建立搜索索引 N」——而这个 N 永远不会变小，
        // 因为根本没有 OCR 在跑。诚实的信号是「OCR 没在跑」，不是「OCR 排了 N 个」。
        val ocr = engine()?.takeIf { it.available }
        if (ocr == null) {
            counter.setPending(0)
            counter.setRunning(false)
            return@withLock 0
        }

        counter.setRunning(true)
        try {
            publishPending()
            val pending = runCatching { stickers.findMissingOcr(limit) }.getOrNull().orEmpty()
            if (pending.isEmpty()) return@withLock 0

            var updated = 0
            for (sticker in pending) {
                if (pauseWhenActive && interactions.idleMs() < QUIET_MS) break
                if (recognize(ocr, sticker)) updated++
                delay(YIELD_MS)
            }
            updated
        } finally {
            publishPending()
            counter.setRunning(false)
        }
    }

    /** Recognises exactly the given stickers, skipping any that already have OCR text. */
    suspend fun process(ids: Collection<String>): Int = mutex.withLock {
        if (ids.isEmpty()) return@withLock 0

        val ocr = engine()?.takeIf { it.available } ?: return@withLock 0

        counter.setRunning(true)
        try {
            val candidates = runCatching { stickers.findAll(ids) }.getOrNull().orEmpty()
                .filter { it.ocrText == null && it.storageKey != null && !MimeTypes.isSvg(it.mimeType) }

            var updated = 0
            for (sticker in candidates) {
                if (recognize(ocr, sticker)) updated++
                delay(YIELD_MS)
            }
            updated
        } finally {
            publishPending()
            counter.setRunning(false)
        }
    }

    /** Refreshes the advertised backlog without failing the pass if the count query does. */
    private suspend fun publishPending() {
        val remaining = runCatching { stickers.countMissingOcr() }.getOrNull()
        if (remaining != null) counter.setPending(remaining)
    }

    private suspend fun recognize(ocr: OcrEngine, sticker: StickerEntity): Boolean {
        val storageKey = sticker.storageKey ?: return false
        val file: File = images.file(storageKey)
        if (!file.exists()) return false

        // PaddleOCR decodes with BitmapFactory, which has no VP9 decoder: handing it a .webm would
        // read nothing at all. A WebM sticker is recognised from its poster instead, or from a
        // one-frame copy when the poster has not been built yet. The copy is deleted on the way out.
        val target = if (MimeTypes.isWebm(sticker.mimeType)) {
            webmSource(sticker, file) ?: return false
        } else {
            file
        }
        try {
            val text = withContext(Dispatchers.Default) { ocr.recognize(target) } ?: return false
            return runCatching { stickers.setOcrText(sticker.id, text) }.isSuccess
        } finally {
            if (target !== file) target.delete()
        }
    }

    /**
     * The image OCR should read for a WebM sticker: its poster when there is one, else the first
     * frame written next to the sticker as a throw-away WebP. The text is painted into each frame of
     * a sticker, so the first one carries it just as well.
     */
    private fun webmSource(sticker: StickerEntity, source: File): File? {
        val posterKey = sticker.thumbnailKey
        if (posterKey != null) {
            val poster = images.file(posterKey)
            if (poster.exists()) return poster
        }
        val frame = decodeFirstFrame(source, MimeTypes.WEBM) ?: return null
        val bytes = StillWebpEncoder.encode(frame.rgba, frame.width, frame.height, lossless = true)
            ?: return null
        val temp = File(source.parentFile, "${sticker.id}-ocr.webp")
        return runCatching {
            temp.writeBytes(bytes)
            temp
        }.getOrNull()
    }

    /** Holds off while the user is touching the screen, so inference never competes with scrolling. */
    private suspend fun awaitQuiet() {
        while (interactions.idleMs() < QUIET_MS) delay(POLL_MS)
    }

    private companion object {
        const val DEFAULT_LIMIT = 64
        const val QUIET_MS = 4_000L
        const val POLL_MS = 400L
        const val YIELD_MS = 20L
    }
}
