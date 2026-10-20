package com.moemo.app.media

import android.util.Log
import java.io.File

/**
 * Frame-by-frame decoder for animated WebP files, backed by libwebp's WebPAnimDecoder.
 *
 * The save-format converter (WebP to GIF) needs every frame as a fully composited RGBA canvas plus
 * the moment it is shown, and libwebp is the only decoder here that produces both. Decoding one
 * frame per call instead of materialising the whole animation keeps memory flat: the caller owns
 * the output buffer, so a frame costs one copy and no allocation once the buffer is warm.
 */
class AnimatedWebpDecoder private constructor(
    private var handle: Long,
    val width: Int,
    val height: Int,
    val frameCount: Int,
) : AutoCloseable {

    /** Bytes one RGBA_8888 canvas occupies; [nextFrame] needs a buffer at least this large. */
    val frameSizeBytes: Int = width * height * 4

    /** Native handles and the decoder itself are not thread-safe; one call at a time. */
    private val lock = Any()

    /**
     * Decodes the next frame into [rgbaOut] and returns its timestamp in milliseconds from the
     * start of the animation. The array must hold at least [frameSizeBytes]; reusing the same array
     * for every frame is the intended use, so nothing is allocated here.
     *
     * Returns -1 when the animation is finished, and also when the decoder has already been closed:
     * a converter loop that outlives its decoder terminates normally instead of throwing. A frame
     * the native decoder cannot produce throws [IllegalStateException], because a corrupt animation
     * must not look like a clean end.
     */
    fun nextFrame(rgbaOut: ByteArray): Int = synchronized(lock) {
        require(rgbaOut.size >= frameSizeBytes) {
            "frame buffer needs $frameSizeBytes bytes, got ${rgbaOut.size}"
        }
        val current = handle
        if (current == 0L) {
            END_TIMESTAMP
        } else {
            val timestamp = nativeAnimNextFrame(current, rgbaOut)
            check(timestamp != ERROR_TIMESTAMP) { "native frame decode failed" }
            timestamp
        }
    }

    /**
     * Releases the native decoder. Idempotent, and safe to call while a frame is being decoded:
     * the handle is cleared first, so a concurrent [nextFrame] either finishes before the free or
     * sees the closed decoder and reports the end.
     */
    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) nativeCloseAnim(current)
    }

    companion object {

        private const val TAG = "MoemoWebpDecode"

        /** Mirrors webp_transcode.c: -1 means the animation is exhausted, -2 a decode error. */
        private const val END_TIMESTAMP = -1
        private const val ERROR_TIMESTAMP = -2

        @Volatile
        private var libraryLoaded = false

        @Volatile
        private var libraryMissing = false

        /**
         * Loading is deliberately lazy and non-fatal, exactly like [AnimatedTranscoder]: the library
         * only ships for some ABIs, and a device without it keeps the converter on its fallback.
         */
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
                    Log.i(TAG, "native WebP decoder unavailable: ${error.message}")
                    false
                }
            }
        }

        /**
         * Opens [file] when it is an animated WebP. Read failures and still images both answer null,
         * so callers only have to distinguish "decoder obtained" from "fall back".
         */
        fun open(file: File): AnimatedWebpDecoder? {
            if (!isSupported()) return null
            val bytes = try {
                file.readBytes()
            } catch (error: Exception) {
                Log.i(TAG, "cannot read ${file.name}: ${error.message}")
                return null
            }
            return open(bytes)
        }

        /**
         * Opens an in-memory animated WebP. Only animations with more than one frame qualify: a
         * still WebP decodes fine but has nothing to convert, and keeping that decision here means
         * every caller does not have to repeat it.
         */
        fun open(bytes: ByteArray): AnimatedWebpDecoder? {
            if (!isSupported()) return null
            val info = animationInfo(bytes) ?: return null
            if (info.frameCount < 2) return null

            val handle = try {
                nativeOpenAnim(bytes)
            } catch (error: UnsatisfiedLinkError) {
                // A .so built before this decoder still loads; the symbol lookup is what fails.
                // Treat it like a missing library so later calls do not pay for the same failure.
                libraryLoaded = false
                libraryMissing = true
                Log.i(TAG, "native WebP decoder missing: ${error.message}")
                return null
            }
            if (handle == 0L) return null

            // The native side recomputes these from the decoded header; taking width and height
            // from it avoids trusting the chunk walker when the two disagree.
            val dimensions = nativeAnimInfo(handle)
            if (dimensions == null || dimensions.size < 3) {
                nativeCloseAnim(handle)
                return null
            }
            return AnimatedWebpDecoder(
                handle = handle,
                width = dimensions[0],
                height = dimensions[1],
                frameCount = dimensions[2],
            )
        }
    }
}

/*
 * Native entry points in webp_transcode.c. They are top-level, so their JNI names are derived from
 * the file facade (AnimatedWebpDecoderKt), not from the class above:
 * Java_com_moemo_app_media_AnimatedWebpDecoderKt_nativeOpenAnim and friends.
 */
private external fun nativeOpenAnim(bytes: ByteArray): Long

private external fun nativeAnimInfo(handle: Long): IntArray?

private external fun nativeAnimNextFrame(handle: Long, rgbaOut: ByteArray): Int

private external fun nativeCloseAnim(handle: Long)
