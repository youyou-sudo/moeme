package com.moemo.app.media

import java.io.File

/** Facts about an animated WebM file, read from its container. */
data class WebmInfo(
    val width: Int,
    val height: Int,
    val frameCount: Int,
    val durationMs: Long,
)

/**
 * Reads and writes animated WebM stickers, the animated half of the library's canonical formats.
 *
 * VP9 carries the colour planes and a separate lossless VP9 stream carries alpha, muxed as WebM
 * BlockAdditions (`AlphaMode = 1`). The platform has no alpha-aware video encoder, so the encoder
 * and decoder are libvpx (see `jni/libvpx`, `jni/libwebm`).
 *
 * A device without the native library (only arm64-v8a ships it) gets [isSupported] == false and the
 * caller keeps the source file instead of converting it.
 */
object WebmTranscoder {

    /**
     * VP9 quantiser for the colour stream: lower is better quality. 20 is visually transparent.
     *
     * The native encoder now runs its deadline at VPX_DL_REALTIME, which makes it about three times
     * faster but spends roughly 37% more bytes on the same quantiser (measured on a 512x512
     * 50-frame sticker: 13623 bytes at 51.98dB against 9940 bytes at 52.27dB). At this quantiser the
     * extra bytes are free in practice — the copy a fill writes is a cache file, and 4 KB on a
     * sticker is nothing — so the default stays where the picture is.
     */
    const val DEFAULT_QUALITY = 20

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
                System.loadLibrary("moemo_webm")
                libraryLoaded = true
                true
            } catch (error: UnsatisfiedLinkError) {
                libraryMissing = true
                false
            }
        }
    }

    /** One animated WebM being encoded, fed frame by frame to keep memory flat. */
    class Encoder(width: Int, height: Int, quality: Int = DEFAULT_QUALITY) : AutoCloseable {
        private var handle: Long = if (isSupported()) nativeCreate(width, height, quality) else 0L
        private var finished = false

        val isValid: Boolean get() = handle != 0L

        /** Adds one full RGBA_8888 frame. Returns false once the encoder has failed. */
        fun addFrame(rgba: ByteArray, durationMs: Int): Boolean {
            if (handle == 0L) return false
            return nativeAddFrame(handle, rgba, durationMs)
        }

        /** Finishes the stream and returns the WebM bytes, or null when nothing was encoded. */
        fun finish(): ByteArray? {
            if (handle == 0L) return null
            finished = true
            val bytes = nativeFinish(handle)
            handle = 0L
            return bytes
        }

        override fun close() {
            if (!finished && handle != 0L) nativeRelease(handle)
            handle = 0L
        }
    }

    /**
     * An animated WebM opened for reading. Frames come out as fully composited RGBA, straight alpha
     * unless [Decoder.nextFrame] is asked for premultiplied pixels.
     *
     * [close] is idempotent because an [AnimatedFrames] walk releases the decoder when it ends and
     * the caller's `use` closes it once more. Calling the native close twice would free the
     * decoder state twice, and that corruption surfaced far away from here — as a SIGSEGV inside
     * the platform's `Movie` decoder while a GIF was being drawn.
     */
    class Decoder private constructor(
        handle: Long,
        val info: WebmInfo,
    ) : AutoCloseable {

        /** Native handles are not thread-safe; one frame or close at a time. */
        private val lock = Any()

        private var handle: Long = handle

        /**
         * Decodes the next frame into [out] (width * height * 4 bytes). Returns its timestamp in
         * milliseconds, -1 at the end, or -2 on error. A closed decoder reports the end.
         *
         * [premultiplied] asks the native side to multiply colour by alpha before handing the frame
         * over. A GIF or WebP encoder wants straight alpha; a frame on its way into an Android
         * `Bitmap` that `Canvas` will draw must be premultiplied, or the draw is refused outright.
         */
        fun nextFrame(out: ByteArray, premultiplied: Boolean = false): Int {
            val current = synchronized(lock) { handle }
            return if (current == 0L) {
                END_TIMESTAMP
            } else {
                nativeNextFrame(current, out, premultiplied)
            }
        }

        /** Releases the native decoder once; later calls are no-ops. */
        override fun close() {
            val current = synchronized(lock) {
                val value = handle
                handle = 0L
                value
            }
            if (current != 0L) nativeClose(current)
        }

        companion object {
            /** Mirror of the native decoder's end-of-stream timestamp. */
            private const val END_TIMESTAMP = -1

            /** Opens [file], or null when it is not a readable WebM. */
            fun open(file: File): Decoder? = open(file.readBytes())

            fun open(bytes: ByteArray): Decoder? {
                if (!isSupported()) return null
                val handle = nativeOpen(bytes)
                if (handle == 0L) return null
                val raw = nativeInfo(handle) ?: run {
                    nativeClose(handle)
                    return null
                }
                if (raw.size < 4 || raw[0] <= 0 || raw[1] <= 0) {
                    nativeClose(handle)
                    return null
                }
                return Decoder(handle, WebmInfo(raw[0], raw[1], raw[2], raw[3].toLong()))
            }
        }
    }

    private external fun nativeCreate(width: Int, height: Int, quality: Int): Long

    private external fun nativeAddFrame(handle: Long, rgba: ByteArray, durationMs: Int): Boolean

    private external fun nativeFinish(handle: Long): ByteArray?

    private external fun nativeRelease(handle: Long)

    private external fun nativeOpen(bytes: ByteArray): Long

    private external fun nativeInfo(handle: Long): IntArray?

    private external fun nativeNextFrame(handle: Long, rgbaOut: ByteArray, premultiply: Boolean): Int

    private external fun nativeClose(handle: Long)
}

// I have nothing but my burger and I want nothing more
