package com.moemo.app.media

/**
 * Encodes one still frame as WebP through the vendored libwebp encoder.
 *
 * [Bitmap.compress] only gained a lossless WebP mode on API 30, so a phone on API 24-29 could not
 * store a PNG smoothly as WebP without this path. Lossless is the default because that is what the
 * canonical format promises; lossy is used only for sources that were already lossy (JPEG/HEIC).
 */
object StillWebpEncoder {

    @Volatile
    private var libraryLoaded = false

    @Volatile
    private var libraryMissing = false

    fun isSupported(): Boolean {
        if (libraryLoaded) return true
        if (libraryMissing) return false
        synchronized(this) {
            if (libraryLoaded) return true
            if (libraryMissing) return false
            return try {
                System.loadLibrary("moemo_webp")
                libraryLoaded = true
                true
            } catch (error: UnsatisfiedLinkError) {
                libraryMissing = true
                false
            }
        }
    }

    /**
     * Encodes [rgba] (width * height * 4 bytes, alpha included) as WebP bytes.
     *
     * [quality] is libwebp's 0..100 scale for lossy output and its effort level for lossless output.
     * Returns null when the encoder is unavailable or the frame is malformed.
     */
    fun encode(
        rgba: ByteArray,
        width: Int,
        height: Int,
        lossless: Boolean,
        quality: Int = if (lossless) 90 else 95,
    ): ByteArray? {
        if (width <= 0 || height <= 0 || !isSupported()) return null
        if (rgba.size < width * height * 4) return null
        return try {
            nativeEncode(rgba, width, height, lossless, quality)
        } catch (error: UnsatisfiedLinkError) {
            // The library loaded but this build was compiled without the still encoder, so the
            // symbol is missing. That is the same situation as a missing library: the caller keeps
            // the source bytes, instead of an import failing on a device that cannot encode.
            synchronized(this) { libraryMissing = true }
            null
        }
    }

    private external fun nativeEncode(
        rgba: ByteArray,
        width: Int,
        height: Int,
        lossless: Boolean,
        quality: Int,
    ): ByteArray?
}
