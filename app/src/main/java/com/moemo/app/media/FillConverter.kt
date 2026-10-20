package com.moemo.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import androidx.core.graphics.createBitmap
import com.moemo.app.data.db.StickerEntity
import java.io.File
import java.io.FileOutputStream

/**
 * Rewrites a sticker into the format chosen for a fill (装填) before it is written to the `Load`
 * folder.
 *
 * The user picks GIF / PNG / JPEG / WEBP/M from the floating window's caption button. The source is
 * left untouched in the library; a converted copy lives in `cache/fill` and is keyed by the output
 * container and the source file's size and mtime, so tapping the same sticker twice does not encode
 * it twice.
 *
 * The library stores animated stickers as WebM (VP9 + alpha) and stills as WebP, while rows imported
 * before the canonical formats existed are GIF/PNG/JPEG/WebP. Frames therefore never come from a
 * platform still decoder here: [AnimatedFrames] is the one reader that understands all three
 * animation containers, and [decodeFirstFrame] gives the first composited frame of any of them. A
 * WebM is never handed to BitmapFactory, which has no decoder for it.
 *
 * What each format can hold:
 *
 * - GIF: animated sources stay animated, with every frame and its own duration; still sources become
 *   a one-frame GIF. GIF transparency is binary, so the encoder keeps fully transparent pixels
 *   transparent (see [GifEncoder]).
 * - PNG: the first frame, alpha preserved.
 * - JPEG: the first frame over white; JPEG has no alpha.
 * - WEBP/M ([FillFormat.WEBP]): the library's own pair, so the container follows the source. A still
 *   source goes through [StillWebpEncoder] as WebP — lossless when the source was lossless,
 *   near-transparent quality when it was already lossy — and an animated source goes through
 *   [WebmTranscoder] as WebM (VP9, encoded by libvpx) at the source's own size and frame timing.
 *   Alpha is preserved either way.
 *
 * A source that already is the container the fill would write is handed back as-is: re-encoding it
 * would only lose quality, and a canonical WebP or WebM import must keep its exact bytes.
 */
class FillConverter(private val context: Context) {

    /** A file that can be copied to the gallery, plus the metadata that names it correctly there. */
    data class Prepared(
        val file: File,
        val mimeType: String,
        val extension: String,
    )

    /**
     * Returns the bytes to write for [sticker] in [format]. [source] is the library original.
     *
     * Runs on the caller's IO dispatcher; the exporter invokes it from its own IO context, so no
     * additional dispatch happens here.
     */
    fun prepare(sticker: StickerEntity, source: File, format: FillFormat): Prepared {
        // The bytes are trusted before the row: a sticker imported before the canonical containers
        // can carry a stale mime type, and even then it has to be converted from what it really is.
        val kind = MimeTypes.sniffMedia(source) ?: sticker.mimeType
        if (format == FillFormat.WEBP) return prepareNativePair(sticker, source, kind)
        if (kind == format.mimeType) return Prepared(source, format.mimeType, format.extension)

        return prepared(sticker, source, format.extension, format.mimeType) { target ->
            when (format) {
                FillFormat.GIF -> writeGif(source, kind, target)
                FillFormat.PNG -> writePng(source, kind, target)
                FillFormat.JPEG -> writeJpeg(source, kind, target)
                // WEBP returned above, before an output container had to be chosen.
                FillFormat.WEBP -> error("WEBP is handled by prepareNativePair")
            }
        }
    }

    /**
     * The WEBP/M mode: the container follows the source, because the library keeps stills as WebP
     * and animations as WebM. A sticker already in its container is handed through; otherwise the
     * still encoder or the VP9 encoder writes the fill.
     */
    private fun prepareNativePair(sticker: StickerEntity, source: File, kind: String): Prepared {
        // A WebM is the animated canonical container by definition; no frame reader has to be
        // opened just to learn that it moves.
        if (MimeTypes.isWebm(kind)) return Prepared(source, MimeTypes.WEBM, WEBM_EXTENSION)

        val animation = openAnimatedFrames(source, kind)
        if (animation != null) {
            return animation.use { frames ->
                prepared(sticker, source, WEBM_EXTENSION, MimeTypes.WEBM) { target ->
                    writeWebm(frames, target)
                }
            }
        }
        // A still source: a WebP can be handed through, anything else is encoded.
        if (kind == MimeTypes.WEBP) return Prepared(source, MimeTypes.WEBP, WEBP_EXTENSION)
        return prepared(sticker, source, WEBP_EXTENSION, MimeTypes.WEBP) { target ->
            writeStillWebp(source, kind, target)
        }
    }

    /**
     * Writes [write]'s output into the fill cache and returns it, reusing an earlier conversion of
     * the same sticker in the same output container.
     */
    private fun prepared(
        sticker: StickerEntity,
        source: File,
        extension: String,
        mimeType: String,
        write: (File) -> Unit,
    ): Prepared {
        val target = cacheFile(sticker, source, extension)
        if (target.exists() && target.length() > 0) return Prepared(target, mimeType, extension)
        target.parentFile?.mkdirs()
        runCatching { target.delete() }
        try {
            write(target)
        } catch (error: Throwable) {
            runCatching { target.delete() }
            throw error
        }
        if (!target.exists() || target.length() == 0L) error("无法转换图片")
        return Prepared(target, mimeType, extension)
    }

    // region GIF

    private fun writeGif(source: File, kind: String?, target: File) {
        val animation = openAnimatedFrames(source, kind)
        if (animation != null) {
            val written = animation.use { frames -> writeGifFrames(frames, target) }
            if (written) return
        }

        // A still source (or an animation the decoder could not produce a frame for) becomes a
        // one-frame GIF. Transparency survives as GIF's binary transparency.
        val frame = decodeFirstFrame(source, kind) ?: error("无法读取图片")
        val pixels = IntArray(frame.width * frame.height)
        rgbaToArgb(frame.rgba, pixels)
        target.writeBytes(
            GifEncoder.encode(
                width = frame.width,
                height = frame.height,
                frames = listOf(GifEncoder.Frame(pixels, STILL_FRAME_MS)),
            ),
        )
    }

    /**
     * Streams one composited canvas at a time into [GifEncoder.Writer], which buffers the palette
     * and the LZW stream rather than the whole animation. Returns false when no frame decoded, so
     * the caller can fall back to the still path.
     */
    private fun writeGifFrames(animation: AnimatedFrames, target: File): Boolean {
        val writer = GifEncoder.Writer(
            animation.width,
            animation.height,
            loop = true,
            threads = gifEncoderThreads(animation.frameCount),
        )
        try {
            val pixels = IntArray(animation.width * animation.height)
            var frames = 0
            animation.forEach { rgba, durationMs ->
                rgbaToArgb(rgba, pixels)
                // GIF is played in centiseconds; a duration under 10ms would round away, so the
                // frame keeps at least the shortest delay the format can express.
                writer.addFrame(pixels, durationMs.coerceAtLeast(AnimatedFrames.MIN_FRAME_MS))
                frames += 1
                true
            }
            if (frames == 0) return false
            target.writeBytes(writer.finish())
            return true
        } finally {
            writer.close()
        }
    }

    /**
     * How many frames to encode at once. Frames are independent, so a multi-frame fill can use a
     * few cores; below [PARALLEL_MIN_FRAMES] the hand-off costs more than it saves, and capping at
     * [MAX_GIF_ENCODER_THREADS] leaves the decoder and the rest of the app room to run.
     */
    private fun gifEncoderThreads(frameCount: Int): Int {
        if (frameCount < PARALLEL_MIN_FRAMES) return 1
        return (Runtime.getRuntime().availableProcessors() - 1)
            .coerceIn(1, MAX_GIF_ENCODER_THREADS)
    }

    // endregion

    // region still formats

    private fun writePng(source: File, kind: String?, target: File) {
        val bitmap = firstFrameBitmap(source, kind) ?: error("无法读取图片")
        try {
            FileOutputStream(target).use { sink ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, sink)) error("无法编码图片")
            }
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * JPEG cannot store transparency. Painting the picture over white is the convention every
     * gallery app uses when it converts a transparent sticker, and leaves no black fringe.
     */
    private fun writeJpeg(source: File, kind: String?, target: File) {
        val bitmap = firstFrameBitmap(source, kind) ?: error("无法读取图片")
        val flattened = createBitmap(bitmap.width, bitmap.height)
        try {
            val canvas = Canvas(flattened)
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(bitmap, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            FileOutputStream(target).use { sink ->
                if (!flattened.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, sink)) error("无法编码图片")
            }
        } finally {
            flattened.recycle()
            bitmap.recycle()
        }
    }

    // endregion

    // region WEBM

    /**
     * Streams the animation into VP9 with alpha through the same native encoder the import path
     * uses, at the source's own size and frame timing: a fill must not downgrade the sticker.
     */
    private fun writeWebm(animation: AnimatedFrames, target: File) {
        if (!WebmTranscoder.isSupported()) error("此设备不支持 WebM 编码")
        val encoder = WebmTranscoder.Encoder(animation.width, animation.height)
        try {
            if (!encoder.isValid) error("无法编码 WebM")
            var frames = 0
            animation.forEach { rgba, durationMs ->
                val added = encoder.addFrame(rgba, durationMs)
                if (added) frames += 1
                added
            }
            if (frames == 0) error("无法编码 WebM")
            val bytes = encoder.finish() ?: error("无法编码 WebM")
            if (bytes.isEmpty()) error("无法编码 WebM")
            target.writeBytes(bytes)
        } finally {
            encoder.close()
        }
    }

    /**
     * One still WebP with alpha. Lossless for sources that were lossless (PNG/BMP/GIF), lossy at a
     * near-transparent quality for sources that were already lossy (JPEG/HEIC/AVIF): re-encoding
     * those losslessly would only inflate the file without recovering any detail.
     */
    private fun writeStillWebp(source: File, kind: String?, target: File) {
        val frame = decodeFirstFrame(source, kind) ?: error("无法读取图片")
        val lossless = kind == "image/png" || kind == "image/bmp" || kind == "image/gif"
        val bytes = StillWebpEncoder.encode(
            rgba = frame.rgba,
            width = frame.width,
            height = frame.height,
            lossless = lossless,
            quality = if (lossless) LOSSLESS_EFFORT else LOSSY_QUALITY,
        )
        if (bytes != null && bytes.isNotEmpty()) {
            target.writeBytes(bytes)
            return
        }
        // The vendored libwebp only ships for the app's native ABI. When it cannot load, the
        // platform encoder still writes a WebP (lossy before API 30) instead of failing the fill.
        writePlatformWebp(frame, target)
    }

    private fun writePlatformWebp(frame: RgbaFrame, target: File) {
        val bitmap = frame.toBitmap()
        try {
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            FileOutputStream(target).use { sink ->
                if (!bitmap.compress(format, LOSSY_QUALITY, sink)) error("无法编码图片")
            }
        } finally {
            bitmap.recycle()
        }
    }

    // endregion

    // region helpers

    /** The first composited frame as an ARGB_8888 bitmap; [decodeFirstFrame] never opens a WebM
     * through the platform still decoders, which cannot read one. */
    private fun firstFrameBitmap(source: File, kind: String?): Bitmap? =
        decodeFirstFrame(source, kind)?.toBitmap()

    private fun RgbaFrame.toBitmap(): Bitmap {
        val pixels = IntArray(width * height)
        rgbaToArgb(rgba, pixels)
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /** AnimatedFrames hands frames out as RGBA; Bitmap and [GifEncoder] want packed ARGB. */
    private fun rgbaToArgb(rgba: ByteArray, out: IntArray) {
        for (index in out.indices) {
            val at = index * 4
            out[index] = ((rgba[at + 3].toInt() and 0xff) shl 24) or
                ((rgba[at].toInt() and 0xff) shl 16) or
                ((rgba[at + 1].toInt() and 0xff) shl 8) or
                (rgba[at + 2].toInt() and 0xff)
        }
    }

    private fun cacheFile(sticker: StickerEntity, source: File, extension: String): File {
        val directory = File(context.cacheDir, CACHE_DIR).apply { mkdirs() }
        val id = sticker.id.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val key = "$id-${source.length()}-${source.lastModified()}-$extension"
        val target = File(directory, "$key.$extension")
        // One sticker only ever needs one cached conversion at a time; dropping the previous
        // format's copy keeps the cache from growing with every selection.
        directory.listFiles()?.forEach { file ->
            if (file.name.startsWith("$id-") && file.absolutePath != target.absolutePath) {
                runCatching { file.delete() }
            }
        }
        return target
    }

    private companion object {
        const val CACHE_DIR = "fill"
        const val STILL_FRAME_MS = 100
        const val PNG_QUALITY = 100
        const val JPEG_QUALITY = 92
        const val LOSSLESS_EFFORT = 90
        const val LOSSY_QUALITY = 95
        const val WEBP_EXTENSION = "webp"
        const val WEBM_EXTENSION = "webm"
        const val PARALLEL_MIN_FRAMES = 4
        const val MAX_GIF_ENCODER_THREADS = 6
    }

    // endregion
}

// I have nothing but my burger and I want nothing more