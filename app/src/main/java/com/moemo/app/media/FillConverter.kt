package com.moemo.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import androidx.core.graphics.createBitmap
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.StickerRepository
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Rewrites a sticker into the format chosen for a fill (装填) before it is written to the `Load`
 * folder.
 *
 * The user picks GIF / PNG / JPEG / WEBP/M from the floating window's caption button. The source is
 * left untouched in the library; the expensive conversions (GIF and WebM) live in `cache/fill` and
 * are keyed by the output container and the source file's size and mtime, so tapping the same
 * sticker twice does not encode it twice. PNG/JPEG are a single platform encode and are written to
 * `cache/fill-tmp` for the one copy, so a PNG/JPEG fill can never evict the GIF the import warm-up
 * produced (see [transient]).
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
 *   transparent (see [GifEncoder]). An animation is converted once at import by FFmpeg, with the
 *   filter graph the moe-sticker-bot importer uses (see [AnimatedGifConverter]); a still goes
 *   through the Kotlin encoder because there is no frame stream for FFmpeg to optimise. This is the
 *   cache entry a fill must find already warm.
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
class FillConverter(
    private val context: Context,
    val cache: FillCache = FillCache(File(context.cacheDir, FillCache.DIR)),
) {

    /**
     * A file that can be copied to the gallery, plus the metadata that names it correctly there.
     *
     * [ephemeral] marks a conversion that is not kept in the fill cache (PNG/JPEG): the exporter
     * deletes it once the copy is written.
     */
    data class Prepared(
        val file: File,
        val mimeType: String,
        val extension: String,
        val ephemeral: Boolean = false,
    )

    /**
     * Returns the bytes to write for [sticker] in [format]. [source] is the library original.
     *
     * Runs on the caller's IO dispatcher; the exporter invokes it from its own IO context, so no
     * additional dispatch happens here.
     */
    fun prepare(
        sticker: StickerEntity,
        source: File,
        format: FillFormat,
    ): Prepared {
        // The bytes are trusted before the row: a sticker imported before the canonical containers
        // can carry a stale mime type, and even then it has to be converted from what it really is.
        val kind = MimeTypes.sniffMedia(source) ?: sticker.mimeType
        if (format == FillFormat.WEBP) return prepareNativePair(sticker, source, kind)
        if (kind == format.mimeType) return Prepared(source, format.mimeType, format.extension)

        // GIF and WebM are expensive (frame walk + palette + lossy rewrite) and are what the import
        // warm-up produced, so they are cached. PNG and JPEG are a single frame and a platform
        // encode: the user pays a few milliseconds for them, and caching them would make the cache
        // machinery evict the warm GIF the first time the window was set to PNG or JPEG.
        if (format == FillFormat.GIF) {
            return prepared(sticker, source, format.extension, format.mimeType) { target ->
                writeGif(source, kind, target)
            }
        }
        return transient(format.extension, format.mimeType) { target ->
            when (format) {
                FillFormat.PNG -> writePng(source, kind, target)
                FillFormat.JPEG -> writeJpeg(source, kind, target)
                FillFormat.GIF, FillFormat.WEBP -> error("handled above")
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
        val target = cache.entry(sticker.id, source, extension)
        if (target.exists() && target.length() > 0) return Prepared(target, mimeType, extension)
        target.parentFile?.mkdirs()
        // Written beside the target and renamed into place. A conversion can now be running in the
        // background (the import warm-up), and a fill that arrived meanwhile must never read half a
        // file: the rename is what makes the finished bytes appear all at once.
        val partial = File(target.parentFile, target.name + PART_SUFFIX)
        runCatching { partial.delete() }
        try {
            write(partial)
            if (!partial.renameTo(target)) {
                partial.copyTo(target, overwrite = true)
                partial.delete()
            }
        } catch (error: Throwable) {
            runCatching { partial.delete() }
            runCatching { target.delete() }
            throw error
        }
        if (!target.exists() || target.length() == 0L) error("无法转换图片")
        // Every cached conversion passes through here, so this is the one place the directory's
        // bound is enforced: whatever was written longest ago goes first, and never the file the
        // caller is about to hand over.
        cache.trim(keep = target)
        return Prepared(target, mimeType, extension)
    }

    /**
     * Writes a conversion that is not worth caching into the scratch directory and hands it back as
     * [Prepared.ephemeral]; [StickerExporter] deletes it after the copy is written.
     *
     * The file name is unique per call, so two fills of the same sticker can never race on it.
     */
    private fun transient(extension: String, mimeType: String, write: (File) -> Unit): Prepared {
        val directory = File(context.cacheDir, TRANSIENT_DIR).apply { mkdirs() }
        pruneTransient(directory)
        val target = File.createTempFile("fill-", "." + extension, directory)
        try {
            write(target)
            if (!target.exists() || target.length() == 0L) error("无法转换图片")
        } catch (error: Throwable) {
            runCatching { target.delete() }
            throw error
        }
        return Prepared(target, mimeType, extension, ephemeral = true)
    }

    /** Removes scratch files left behind by a fill that died between the write and the copy. */
    private fun pruneTransient(directory: File) {
        val cutoff = System.currentTimeMillis() - TRANSIENT_MAX_AGE_MS
        directory.listFiles()?.forEach { file ->
            if (file.lastModified() < cutoff) runCatching { file.delete() }
        }
    }

    // region GIF

    private fun writeGif(source: File, kind: String?, target: File) {
        // An animation is the interesting case: FFmpeg decodes it, builds one palette for the whole
        // animation and maps every frame onto it. The source is opened once here just to know
        // whether there is an animation at all, because a still has no frame stream to optimise and
        // stays on the in-process encoder.
        if (openAnimatedFrames(source, kind)?.use { it.frameCount > 0 } == true) {
            AnimatedGifConverter.write(context, source, kind, target)
            return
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


    private companion object {
        const val STILL_FRAME_MS = 100
        const val PNG_QUALITY = 100
        const val JPEG_QUALITY = 92
        const val LOSSLESS_EFFORT = 90
        const val LOSSY_QUALITY = 95
        const val WEBP_EXTENSION = "webp"
        const val WEBM_EXTENSION = "webm"

        /** Scratch directory for conversions that are not cached (PNG/JPEG fills). */
        const val TRANSIENT_DIR = "fill-tmp"

        /** How long a leftover scratch file is kept before the next fill may delete it. */
        const val TRANSIENT_MAX_AGE_MS = 60 * 60 * 1000L

        /** Suffix of a conversion that is still being written; never handed out as a fill. */
        const val PART_SUFFIX = ".part"
    }

    // endregion
}

/**
 * Warms the fill cache for a batch that has just been imported, ahead of the first fill.
 *
 * The conversion the 装填 path used to do on a tap is the expensive half of a fill: every frame is
 * decoded and re-encoded, and a GIF of an animation is 6–10× the size of the file it came from. The
 * import used to convert **every** animation unconditionally, whatever format the floating window
 * was set to, which is how `cacheDir/fill` reached 357 MiB on a device — 88.5% of the app's data,
 * kept for a format the user may never have selected. Nothing else ever removed those files.
 *
 * So the warm-up now follows the setting: [format] is the mode the floating window will fill in.
 * Only [FillFormat.GIF] is worth warming, because only GIF is the expensive, cacheable conversion
 * (see [FillConverter.prepare]); every other mode encodes what it needs on the tap itself, in
 * PNG/JPEG's case into a one-off scratch file that is deleted straight after the copy. When the
 * format is not GIF this returns without touching the disk, and the cache only ever grows when the
 * user actually fills a sticker as GIF.
 *
 * The result lands in the same fill cache a tap would have written, keyed the same way, so the tap
 * finds it and does nothing else. A source that cannot be read leaves the cache empty rather than
 * failing the import, and the directory is left bounded by [FillConverter.cache].
 */
internal suspend fun convertImportedAnimationsToGif(
    converter: FillConverter,
    imageStore: ImageStore,
    stickers: StickerRepository,
    stickerIds: Collection<String>,
    format: FillFormat = FillFormat.DEFAULT,
) {
    if (stickerIds.isEmpty()) return
    if (format != FillFormat.GIF) return
    val rows = runCatching { stickers.findAll(stickerIds) }.getOrNull().orEmpty()
    val animations = rows.filter {
        it.isAnimated && !it.mimeType.equals(FillFormat.GIF.mimeType, ignoreCase = true)
    }
    for (sticker in animations) {
        val storageKey = sticker.storageKey ?: continue
        val source = imageStore.file(storageKey)
        if (!source.exists()) continue
        // FFmpegKit executes synchronously, and one conversion can hold the thread for seconds: keep
        // it off the Default pool the caller launched this walk on.
        withContext(Dispatchers.IO) {
            runCatching { converter.prepare(sticker, source, FillFormat.GIF) }
        }
    }
}
