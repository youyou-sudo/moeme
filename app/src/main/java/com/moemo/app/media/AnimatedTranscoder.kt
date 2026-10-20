package com.moemo.app.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * Rewrites an animated GIF as a smaller animated WebP.
 *
 * Frames come from the platform GIF decoder ([Movie]), which is the only decoder that can be asked
 * for a specific frame. Encoding goes to libwebp through JNI (`webp_transcode.c`), kept from the
 * previous implementation unchanged.
 */
object AnimatedTranscoder {

    private const val TAG = "MoemoTranscode"

    /**
     * Bumped whenever the encoder's output changes so the copies already on disk are rebuilt.
     * v1 drew every frame onto an uncleared canvas, which left the previous frame showing through
     * the transparency of a GIF. v3 samples each frame's midpoint: sampling at the frame boundary
     * made evenly timed GIFs repeat their first frame, which libwebp then collapsed into a still
     * WebP. v4 builds the copy from [AnimatedFrames], so WebM stickers get one too and each frame
     * is scaled before it reaches the encoder instead of being resampled by the GIF reader.
     */
    const val ENGINE_VERSION = 4

    /** A frame shorter than this would collapse when deltas are recomputed. */
    private const val MIN_FRAME_MS = 10

    /** GIF's own rule: a delay under 2 centiseconds is played as 10. */
    private const val SHORT_DELAY_MS = 100

    /** libwebp effort: 4 is its balanced default, good enough for tiles. */
    private const val ENCODE_METHOD = 4

    @Volatile
    private var libraryLoaded = false

    @Volatile
    private var libraryMissing = false

    data class Result(
        val width: Int,
        val height: Int,
        val frames: Int,
        val bytes: Int,
        val sourceBytes: Int,
        val ms: Long,
    )

    /**
     * Loading is deliberately lazy and non-fatal: the library only ships for some ABIs, and a
     * device without it simply keeps animating the original file.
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
                Log.i(TAG, "native encoder unavailable: ${error.message}")
                false
            }
        }
    }

    /**
     * Streams arbitrary RGBA frames into an animated WebP. [run] is the GIF-file entry point the
     * background pass uses; this one exists for callers that already have decoded frames (the WebM
     * importer and the display-copy builder), so the same native encoder writes both.
     */
    class StreamEncoder(width: Int, height: Int, quality: Int) : AutoCloseable {
        private var handle: Long = if (isSupported()) {
            nativeCreate(width, height, quality, 0, ENCODE_METHOD, 0)
        } else {
            0L
        }

        val isValid: Boolean get() = handle != 0L

        init {
            check(handle != 0L) { "encoder did not start" }
        }

        /** Adds one RGBA_8888 frame. Returns false once the native encoder has failed. */
        fun addFrame(rgba: ByteArray, durationMs: Int): Boolean {
            if (handle == 0L) return false
            return nativeAddFrame(handle, rgba, durationMs)
        }

        /** Finishes the animation and returns the WebP bytes, or null when nothing was encoded. */
        fun finish(): ByteArray? {
            if (handle == 0L) return null
            val bytes = nativeFinish(handle)
            handle = 0L
            return bytes
        }

        override fun close() {
            if (handle != 0L) nativeRelease(handle)
            handle = 0L
        }
    }

    @Throws(IllegalStateException::class)
    fun run(
        source: File,
        target: File,
        maxSide: Int,
        quality: Int,
        minimizeSize: Boolean = false,
    ): Result {
        check(isSupported()) { "native encoder unavailable" }
        val started = System.currentTimeMillis()

        val sourceBytes = source.readBytes()
        val movie = Movie.decodeByteArray(sourceBytes, 0, sourceBytes.size)
            ?: error("not a GIF")
        val sourceWidth = movie.width()
        val sourceHeight = movie.height()
        val delays = parseGifDelays(sourceBytes)
        if (sourceWidth <= 0 || sourceHeight <= 0 || delays.size < 2) error("not animated")

        val scale = minOf(1f, maxSide.toFloat() / maxOf(sourceWidth, sourceHeight))
        val width = maxOf(1, Math.round(sourceWidth * scale))
        val height = maxOf(1, Math.round(sourceHeight * scale))

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(width.toFloat() / sourceWidth, height.toFloat() / sourceHeight)
        val frame = ByteArray(width * 4 * height)
        val buffer = ByteBuffer.wrap(frame)

        var handle = nativeCreate(width, height, quality, 0, ENCODE_METHOD, if (minimizeSize) 1 else 0)
        if (handle == 0L) {
            bitmap.recycle()
            error("encoder did not start")
        }

        var encoded: ByteArray? = null
        var frames = 0
        try {
            var start = 0
            for (delay in delays) {
                // Sample the middle of the frame's display interval, not its exact start. Movie
                // treats a timestamp equal to the next frame's start as still belonging to the
                // previous frame, so sampling at [start] made every frame in an evenly timed GIF
                // look like the first one and libwebp collapsed the animation into a still image.
                movie.setTime(start + delay / 2)
                // Movie composites a whole frame internally, disposal included, and that frame is
                // transparent wherever the GIF is. Drawing it over the previous frame would let the
                // old frame show through that transparency, so the canvas is reset first; otherwise
                // a GIF with an alpha channel ends up with its played frames lingering underneath.
                bitmap.eraseColor(Color.TRANSPARENT)
                movie.draw(canvas, 0f, 0f)
                buffer.clear()
                bitmap.copyPixelsToBuffer(buffer)
                if (!nativeAddFrame(handle, frame, delay)) break
                frames += 1
                start += delay
            }
            if (frames > 0) {
                encoded = nativeFinish(handle)
                handle = 0
            }
        } finally {
            if (handle != 0L) nativeRelease(handle)
            bitmap.recycle()
        }

        val bytes = encoded
        if (bytes == null || bytes.isEmpty()) error("encode produced nothing")

        target.parentFile?.mkdirs()
        FileOutputStream(target).use { it.write(bytes) }

        return Result(
            width = width,
            height = height,
            frames = frames,
            bytes = bytes.size,
            sourceBytes = sourceBytes.size,
            ms = System.currentTimeMillis() - started,
        )
    }

    /**
     * Per-frame delays in milliseconds, walked out of the GIF's block structure the same way the
     * metadata reader does it.
     */
    fun parseGifDelays(bytes: ByteArray): IntArray {
        if (bytes.size < 13) return IntArray(0)
        if (bytes[0] != 'G'.code.toByte() || bytes[1] != 'I'.code.toByte() || bytes[2] != 'F'.code.toByte()) {
            return IntArray(0)
        }

        var offset = 13
        val screenPacked = bytes[10].toInt() and 0xff
        if (screenPacked and 0x80 != 0) {
            offset += 3 * (1 shl ((screenPacked and 0x07) + 1))
        }

        val delays = ArrayList<Int>()
        var pending = 0
        while (offset < bytes.size) {
            val block = bytes[offset++].toInt() and 0xff
            if (block == 0x3b) break
            if (block == 0x21) {
                val label = bytes.getOrNull(offset++)?.toInt()?.and(0xff) ?: break
                var first = true
                while (offset < bytes.size) {
                    val size = bytes[offset++].toInt() and 0xff
                    if (size == 0) break
                    if (label == 0xf9 && first && size >= 4 && offset + 2 < bytes.size) {
                        pending = (bytes[offset + 1].toInt() and 0xff) or ((bytes[offset + 2].toInt() and 0xff) shl 8)
                    }
                    first = false
                    offset += size
                }
            } else if (block == 0x2c) {
                if (offset + 9 > bytes.size) break
                val imagePacked = bytes[offset + 8].toInt() and 0xff
                offset += 9
                if (imagePacked and 0x80 != 0) {
                    offset += 3 * (1 shl ((imagePacked and 0x07) + 1))
                }
                offset += 1 // LZW minimum code size
                while (offset < bytes.size) {
                    val size = bytes[offset++].toInt() and 0xff
                    if (size == 0) break
                    offset += size
                }
                val centis = pending
                pending = 0
                delays += if (centis < 2) SHORT_DELAY_MS else maxOf(MIN_FRAME_MS, centis * 10)
            } else {
                break
            }
        }
        return delays.toIntArray()
    }

    private external fun nativeCreate(
        width: Int,
        height: Int,
        quality: Int,
        lossless: Int,
        method: Int,
        minimizeSize: Int,
    ): Long

    private external fun nativeAddFrame(handle: Long, rgba: ByteArray, durationMs: Int): Boolean

    private external fun nativeFinish(handle: Long): ByteArray?

    private external fun nativeRelease(handle: Long)
}