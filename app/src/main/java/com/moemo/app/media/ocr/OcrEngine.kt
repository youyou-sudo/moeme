package com.moemo.app.media.ocr

import java.io.File

/**
 * On-device text recognition. Implementations are expected to be slow (hundreds of milliseconds
 * per image) and are only ever driven from background work, one image at a time.
 */
interface OcrEngine {

    /** False when the models could not be loaded; callers should then skip OCR entirely. */
    val available: Boolean

    /**
     * Recognises the text in [file].
     *
     * Returns the recognised text with one line per detected text region, an empty string when the
     * image contains no text, or null when the image could not be read or inference failed. A null
     * result is treated as "not processed yet" so a later pass can retry it.
     */
    suspend fun recognize(file: File): String?

    fun close()
}
