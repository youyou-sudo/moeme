package com.moemo.app.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Movie
import android.os.Build
import androidx.core.graphics.createBitmap
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max

/** One decoded RGBA_8888 frame: four bytes per pixel, row-major, alpha unpremultiplied. */
data class RgbaFrame(val rgba: ByteArray, val width: Int, val height: Int)

/**
 * A sticker's animation, decoded frame by frame regardless of the container it is stored in.
 *
 * The library holds animated stickers as WebM (animated imports), WebP (pre-existing library rows)
 * or GIF (rows imported before the canonical formats existed), and every consumer of frames — the
 * fill converter, the WebM importer, the thumbnail pass — needs the same two things from all three:
 * a fully composited RGBA canvas and how long it stays on screen. Implementations stream one frame at
 * a time so a hundred-frame sticker never materialises as a hundred canvases.
 */
interface AnimatedFrames : AutoCloseable {

    val width: Int
    val height: Int
    val frameCount: Int
    val durationMs: Long

    /**
     * Calls [block] for every frame in display order, with its duration in milliseconds. Returning
     * false stops the walk. The buffer passed in is reused for the next frame; a consumer that keeps
     * it must copy it (as [AnimatedTranscoder.StreamEncoder] does not).
     */
    fun forEach(block: (rgba: ByteArray, durationMs: Int) -> Boolean)

    companion object {
        /** A frame whose delay is unknown: one tenth of a second is GIF's own nominal rate. */
        const val DEFAULT_FRAME_MS = 100

        /** Frames shorter than this are merged by encoders, so they are clamped when emitted. */
        const val MIN_FRAME_MS = 10
    }
}

/**
 * Opens [source] for frame-by-frame decoding, or returns null when it is not an animation this app
 * can read (a still image, an unsupported container, or a device without the native decoder).
 *
 * [mimeType] only decides which reader to try first; the bytes are what actually qualify a file, so
 * a mislabelled row falls through to the next reader instead of failing.
 */
fun openAnimatedFrames(source: File, mimeType: String?): AnimatedFrames? {
    if (!source.exists() || source.length() <= 0L) return null
    val sniffed = MimeTypes.sniffMedia(source) ?: mimeType
    return when {
        sniffed == MimeTypes.WEBM -> WebmFrames.open(source)
        sniffed == "image/webp" -> WebpFrames.open(source) ?: GifFrames.open(source)
        sniffed == "image/gif" -> GifFrames.open(source)
        else -> WebmFrames.open(source) ?: WebpFrames.open(source) ?: GifFrames.open(source)
    }
}

/**
 * Decodes the still artwork of [source], falling back to the first frame of an animation.
 *
 * Used wherever a single picture is needed: the poster thumbnail, a PNG/JPEG fill, and OCR. A WebM
 * has no still decoder on the platform, so its first frame comes from [WebmFrames]; GIF and WebP
 * animations fall through the same path and give their first composited frame.
 */
fun decodeFirstFrame(source: File, mimeType: String?): RgbaFrame? {
    if (!source.exists()) return null
    val kind = MimeTypes.sniffMedia(source) ?: mimeType
    if (kind == MimeTypes.WEBM) return WebmFrames.firstFrame(source)
    if (kind == "image/gif" || kind == "image/webp") {
        openAnimatedFrames(source, kind)?.use { frames ->
            var result: RgbaFrame? = null
            frames.forEach { rgba, _ ->
                result = RgbaFrame(rgba.copyOf(), frames.width, frames.height)
                false
            }
            if (result != null) return result
        }
    }
    return decodeBitmapFrame(source)
}

/** First frame through the platform decoders, which handle still PNG/JPEG/WebP/BMP/HEIC/AVIF. */
internal fun decodeBitmapFrame(source: File): RgbaFrame? {
    // [RgbaFrame] is straight (unpremultiplied) RGBA, and that is what libwebp's ImportRGBA and
    // libvpx's RGBA path consume. Premultiplied pixels are not merely a different representation
    // here: converting one way and back loses precision at low alpha, so an anti-aliased edge
    // decoded and re-encoded came out a channel off — 7 of 36 alpha came back as 0. Asking the
    // decoder for unpremultiplied pixels keeps a lossless source exact through a WebP round trip.
    val options = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inPremultiplied = false
    }
    BitmapFactory.decodeFile(source.absolutePath, options)?.let { return it.toRgbaFrame() }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return runCatching {
            val imageSource = ImageDecoder.createSource(source)
            ImageDecoder.decodeBitmap(imageSource) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                // Same reason as inPremultiplied above; ImageDecoder premultiplies by default.
                decoder.setUnpremultipliedRequired(true)
            }
        }.getOrNull()?.toRgbaFrame()
    }
    return null
}

/** Copies the bitmap's pixels out as RGBA bytes; the bitmap itself is recycled. */
internal fun Bitmap.toRgbaFrame(): RgbaFrame {
    val argb = argbPixels()
    val rgba = ByteArray(width * height * 4)
    argbToRgba(argb, rgba)
    return RgbaFrame(rgba, width, height)
}

internal fun Bitmap.argbPixels(): IntArray {
    val source = if (config == Bitmap.Config.ARGB_8888) this else copy(Bitmap.Config.ARGB_8888, false)
    try {
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        return pixels
    } finally {
        if (source !== this) source.recycle()
    }
}

/** Bitmap pixels are ARGB, libwebp and the encoders here want RGBA byte order. */
internal fun argbToRgba(argb: IntArray, out: ByteArray) {
    for (index in argb.indices) {
        val color = argb[index]
        val at = index * 4
        out[at] = (color shr 16).toByte()
        out[at + 1] = (color shr 8).toByte()
        out[at + 2] = color.toByte()
        out[at + 3] = (color ushr 24).toByte()
    }
}

/**
 * The reverse of [argbToRgba]: a decoded frame back into the packed ARGB the GIF encoder quantises.
 *
 * Shared rather than written a second time in every converter, because the two orders are one
 * transposition away from each other and a mismatch between them would be a picture with red and
 * blue swapped — a bug that reads as "the stickers are wrong" instead of "the buffer is wrong".
 */
internal fun rgbaToArgb(rgba: ByteArray, out: IntArray) {
    for (index in out.indices) {
        val at = index * 4
        out[index] = ((rgba[at + 3].toInt() and 0xFF) shl 24) or
            ((rgba[at].toInt() and 0xFF) shl 16) or
            ((rgba[at + 1].toInt() and 0xFF) shl 8) or
            (rgba[at + 2].toInt() and 0xFF)
    }
}

/** Frame buffer for a width x height animation. */
internal fun rgbaBuffer(width: Int, height: Int): ByteArray = ByteArray(width * height * 4)

// region GIF

/** GIF animation decoded through the platform's Movie class, the only frame-stepping GIF reader. */
private class GifFrames private constructor(
    private val source: File,
    private val movie: Movie,
    private val delays: IntArray,
    override val width: Int,
    override val height: Int,
) : AnimatedFrames {

    override val frameCount: Int get() = delays.size
    override val durationMs: Long get() = delays.sumOf { it.toLong() }

    override fun forEach(block: (rgba: ByteArray, durationMs: Int) -> Boolean) {
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val frame = ByteBuffer.wrap(rgbaBuffer(width, height))
        var start = 0
        try {
            for (index in delays.indices) {
                val delay = delays[index]
                movie.setTime(start + delay / 2)
                bitmap.eraseColor(0)
                movie.draw(canvas, 0f, 0f)
                // Read the composited canvas straight out as RGBA. This used to be
                // getPixels + argbToRgba, which on a OnePlus 8 Pro cost 88ms of a 512x512
                // 50-frame GIF's 114ms decode: getPixels unpacks into an int[] and the loop then
                // swapped every channel by hand. copyPixelsToBuffer is a single native memcpy of
                // the same bytes, 3ms for the same 50 frames, and it is byte-for-byte identical
                // (measured: 0 differing channels over 1572864), because a GIF's alpha is binary
                // so the premultiplied copy the bitmap holds is already exactly the RGBA wanted.
                frame.clear()
                bitmap.copyPixelsToBuffer(frame)
                if (!block(frame.array(), delay)) return
                start += delay
            }
        } finally {
            bitmap.recycle()
        }
    }

    override fun close() = Unit

    companion object {
        fun open(source: File): GifFrames? = runCatching {
            val bytes = source.readBytes()
            val movie = Movie.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val delays = AnimatedTranscoder.parseGifDelays(bytes)
            if (movie.width() <= 0 || movie.height() <= 0 || delays.size < 2) return null
            GifFrames(source, movie, delays, movie.width(), movie.height())
        }.getOrNull()
    }
}

// endregion

// region WebP

/** Animated WebP decoded by libwebp's animation decoder, one composited canvas per frame. */
private class WebpFrames private constructor(
    private val decoder: AnimatedWebpDecoder,
    override val durationMs: Long,
) : AnimatedFrames {

    override val width: Int get() = decoder.width
    override val height: Int get() = decoder.height
    override val frameCount: Int get() = decoder.frameCount

    override fun forEach(block: (rgba: ByteArray, durationMs: Int) -> Boolean) {
        val current = rgbaBuffer(width, height)
        val pending = rgbaBuffer(width, height)
        var held = false
        var previousTimestamp = 0
        var lastDuration = AnimatedFrames.DEFAULT_FRAME_MS
        try {
            while (true) {
                val timestamp = decoder.nextFrame(current)
                if (timestamp < 0) break
                if (held) {
                    lastDuration = max(AnimatedFrames.MIN_FRAME_MS, timestamp - previousTimestamp)
                    if (!block(pending, lastDuration)) return
                }
                current.copyInto(pending)
                held = true
                previousTimestamp = timestamp
            }
            if (held) block(pending, lastDuration)
        } finally {
            decoder.close()
        }
    }

    override fun close() = decoder.close()

    companion object {
        fun open(source: File): WebpFrames? = runCatching {
            val duration = animationInfo(source.readBytes())?.durationMs ?: 0L
            AnimatedWebpDecoder.open(source)?.let { WebpFrames(it, duration) }
        }.getOrNull()
    }
}

// endregion

// region WebM

/** Animated WebM decoded through libvpx; frames arrive fully composited with their alpha. */
private class WebmFrames private constructor(
    private val decoder: WebmTranscoder.Decoder,
) : AnimatedFrames {

    override val width: Int get() = decoder.info.width
    override val height: Int get() = decoder.info.height
    override val frameCount: Int get() = decoder.info.frameCount
    override val durationMs: Long get() = decoder.info.durationMs

    override fun forEach(block: (rgba: ByteArray, durationMs: Int) -> Boolean) {
        val current = rgbaBuffer(width, height)
        val pending = rgbaBuffer(width, height)
        var held = false
        var previousTimestamp = 0
        var lastDuration = AnimatedFrames.DEFAULT_FRAME_MS
        try {
            while (true) {
                val timestamp = decoder.nextFrame(current)
                if (timestamp < 0) break
                if (held) {
                    lastDuration = max(AnimatedFrames.MIN_FRAME_MS, timestamp - previousTimestamp)
                    if (!block(pending, lastDuration)) return
                }
                current.copyInto(pending)
                held = true
                previousTimestamp = timestamp
            }
            if (held) block(pending, lastDuration)
        } finally {
            decoder.close()
        }
    }

    override fun close() = decoder.close()

    companion object {
        fun open(source: File): WebmFrames? = runCatching {
            WebmTranscoder.Decoder.open(source)?.let { WebmFrames(it) }
        }.getOrNull()

        fun firstFrame(source: File): RgbaFrame? = runCatching {
            WebmTranscoder.Decoder.open(source)?.use { decoder ->
                val rgba = rgbaBuffer(decoder.info.width, decoder.info.height)
                if (decoder.nextFrame(rgba) < 0) null
                else RgbaFrame(rgba, decoder.info.width, decoder.info.height)
            }
        }.getOrNull()
    }
}

// endregion

// I have nothing but my burger and I want nothing more
