package com.moemo.app.media

import com.moemo.app.data.repo.StickerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Fills in hashes and dimensions for rows imported before those fields existed (and for rows the
 * one-shot legacy import could not complete).
 */
class MetadataBackfill(
    private val images: ImageStore,
    private val stickers: StickerRepository,
) {

    suspend fun run(): Int = withContext(Dispatchers.IO) {
        val pending = stickers.findMissingMetadata()
        var updated = 0
        for (sticker in pending) {
            val key = sticker.storageKey ?: continue
            val file = images.file(key)
            if (!file.exists()) continue

            val hash = sticker.sha256 ?: runCatching { sha256Hex(file) }.getOrNull()
            val size = if (MimeTypes.isWebm(sticker.mimeType)) webmSize(file) else Thumbnailer.sourceSize(file)
            stickers.save(
                sticker.copy(
                    sha256 = hash,
                    fileSize = sticker.fileSize ?: file.length(),
                    width = sticker.width ?: size?.width,
                    height = sticker.height ?: size?.height,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            updated++
            delay(YIELD_MS)
        }
        updated
    }

    /**
     * A WebM's dimensions come from its container, falling back to its first frame. BitmapFactory
     * has no VP9 decoder, so it answers null for every WebM and the row would stay sizeless.
     */
    private fun webmSize(file: File): Thumbnailer.Size? {
        WebmTranscoder.Decoder.open(file)?.use { decoder ->
            return Thumbnailer.Size(decoder.info.width, decoder.info.height)
        }
        val frame = decodeFirstFrame(file, MimeTypes.WEBM) ?: return null
        return Thumbnailer.Size(frame.width, frame.height)
    }

    private companion object {
        const val YIELD_MS = 10L
    }
}
