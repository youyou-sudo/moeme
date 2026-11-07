package com.moemo.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import com.moemo.app.data.db.StickerEntity
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Re-encodes one stored sticker into the smaller file 图片优化 offers to save.
 *
 * Two pipelines, because the two kinds of sticker can shrink in different ways:
 *
 * - An animation always becomes a GIF through [AnimatedGifConverter], i.e. FFmpeg's split /
 *   palettegen / paletteuse graph followed by gifsicle. This is the app's existing bot pipeline, and
 *   高质量 specifically runs it with the same palette size and lossy budget the bot uses. Nothing is
 *   scaled or retimed, so the frame rate a chat platform sees is the source's.
 * - A still is decoded at full resolution and written as WebP with [StillWebpEncoder], which keeps
 *   alpha exactly. The platform encoder is the fallback for a device without the vendored library:
 *   it writes a valid WebP (lossy before API 30) instead of failing the optimisation.
 *
 * The result is written beside its destination as a `.part` file and renamed into place once the
 * encode finished. The pending list draws these files and a comparison can open one while another
 * is being written; a half-written WebP would decode as nothing at all.
 *
 * [destinationKey] is chosen by the caller (see ImageOptimizationRepository) so the repository owns
 * the naming and the file never looks like a library original.
 */
class ImageOptimizer(private val context: Context, private val images: ImageStore) {

    /**
     * What one optimisation produced. [bytes] is the size on disk (the number 优化列表's
     * "原 ⇒ 优化后" chip is computed from), [params] is the human-readable record of the compression.
     */
    data class Result(
        val key: String,
        val mimeType: String,
        val fileExt: String,
        val bytes: Long,
        val params: String,
    )

    fun supports(sticker: StickerEntity): Boolean = isOptimizable(sticker)

    /**
     * Optimises [sticker] at [quality] into [destinationKey] and returns what was written.
     *
     * Runs on the IO dispatcher: FFmpegKit's execute blocks its thread for the whole conversion, and
     * a full-resolution still decode plus a WebP encode is equally not work for the main thread.
     * Throws with a Chinese message when the picture cannot be read or encoded; the repository turns
     * that into a batch failure rather than touching the original.
     */
    suspend fun optimize(
        sticker: StickerEntity,
        quality: OptimizationQuality,
        destinationKey: String,
    ): Result = withContext(Dispatchers.IO) {
        if (!supports(sticker)) error("这张图片不支持优化")
        val storageKey = sticker.storageKey ?: error("这张图片没有原图文件，无法优化")
        val source = images.file(storageKey)
        if (!source.isFile || source.length() == 0L) error("原图文件不存在，无法优化")

        // The bytes decide what the picture really is: rows imported before the canonical containers
        // existed can carry a stale mime type, and the reader has to convert from what it is.
        val kind = MimeTypes.sniffMedia(source) ?: sticker.mimeType
        val animated = isAnimated(sticker)

        val destination = images.file(destinationKey)
        destination.parentFile?.mkdirs()
        val partial = File(destination.parentFile, destination.name + PART_SUFFIX)
        runCatching { partial.delete() }
        try {
            val lossless: Boolean
            val width: Int?
            val height: Int?
            if (animated) {
                AnimatedGifConverter.write(context, source, kind, partial, quality.gifColors, quality.gifLossy)
                // The GIF keeps the source canvas; the row's dimensions are the source's.
                lossless = false
                width = sticker.width
                height = sticker.height
            } else {
                lossless = quality == OptimizationQuality.HIGH && MediaConverter.isLosslessSource(kind)
                val size = writeStill(source, kind, quality, lossless, partial)
                width = size.first
                height = size.second
            }
            if (!partial.isFile || partial.length() == 0L) error("无法生成优化文件")
            if (!partial.renameTo(destination)) {
                partial.copyTo(destination, overwrite = true)
                partial.delete()
            }
            if (!destination.isFile || destination.length() == 0L) error("无法生成优化文件")
            Result(
                key = destinationKey,
                mimeType = quality.outputMimeType(animated),
                fileExt = quality.outputExtension(animated),
                bytes = destination.length(),
                params = params(quality, animated, lossless, width, height),
            )
        } catch (cancelled: CancellationException) {
            runCatching { partial.delete() }
            throw cancelled
        } catch (outOfMemory: OutOfMemoryError) {
            runCatching { partial.delete() }
            error("图片过大，内存不足，无法优化")
        } catch (error: Throwable) {
            runCatching { partial.delete() }
            throw error
        }
    }

    /**
     * The still pipeline: full-resolution decode, then WebP.
     *
     * [lossless] is decided by the caller from [MediaConverter.isLosslessSource]: encoding a JPEG's
     * pixels losslessly would inflate the file without recovering detail, so only sources that were
     * lossless stay lossless at 高质量. Returns the decoded picture's size for the params record.
     */
    private fun writeStill(
        source: File,
        kind: String?,
        quality: OptimizationQuality,
        lossless: Boolean,
        target: File,
    ): Pair<Int, Int> {
        // Bounds first, never a full decode: a 100 MP photo must be refused before allocating its
        // ARGB buffer, not after the OutOfMemoryError that allocation causes.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("无法读取图片")
        if (bounds.outWidth.toLong() * bounds.outHeight.toLong() > MAX_PIXELS) {
            error("图片分辨率过大（${bounds.outWidth}×${bounds.outHeight}），无法优化")
        }
        val bitmap = decodeStill(source) ?: error("无法读取图片")
        try {
            val frame = bitmap.toRgbaFrame()
            val bytes = StillWebpEncoder.encode(
                rgba = frame.rgba,
                width = frame.width,
                height = frame.height,
                lossless = lossless,
                quality = if (lossless) LOSSLESS_EFFORT else quality.stillQuality,
            )
            if (bytes != null && bytes.isNotEmpty()) {
                target.writeBytes(bytes)
            } else {
                writePlatformWebp(bitmap, lossless, quality.stillQuality, target)
            }
            return bitmap.width to bitmap.height
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * The still decoder: the platform's own readers, preferring an unpremultiplied ARGB_8888 bitmap.
     *
     * Unpremultiplied matters: [StillWebpEncoder] consumes straight RGBA, and asking for premultiplied
     * pixels then undoing it loses precision at low alpha — an anti-aliased edge came back one channel
     * off through exactly that round trip (see [decodeBitmapFrame]).
     */
    private fun decodeStill(source: File): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPremultiplied = false
            inScaled = false
        }
        BitmapFactory.decodeFile(source.absolutePath, options)?.let { return it }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        // ImageDecoder reads HEIC/AVIF the BitmapFactory of some devices cannot, which is the same
        // reason the library's own frame reader falls back to it.
        return try {
            val imageSource = ImageDecoder.createSource(source)
            ImageDecoder.decodeBitmap(imageSource) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                decoder.setUnpremultipliedRequired(true)
            }
        } catch (outOfMemory: OutOfMemoryError) {
            throw outOfMemory
        } catch (error: Exception) {
            null
        }
    }

    /**
     * [Bitmap.compress] as the fallback when the vendored libwebp is unavailable.
     *
     * API 30 gained a lossless WebP mode, so a lossless source keeps that promise there; below 30 the
     * platform only writes lossy WebP, which is still smaller than the source and better than making
     * the optimisation fail on a device that cannot encode.
     */
    private fun writePlatformWebp(bitmap: Bitmap, lossless: Boolean, lossyQuality: Int, target: File) {
        val supportsLossless = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val format = when {
            !lossless -> if (supportsLossless) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            supportsLossless -> Bitmap.CompressFormat.WEBP_LOSSLESS
            else -> {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
        }
        val quality = if (lossless) 100 else lossyQuality
        FileOutputStream(target).use { sink ->
            if (!bitmap.compress(format, quality, sink)) error("无法编码图片")
        }
    }

    private fun params(
        quality: OptimizationQuality,
        animated: Boolean,
        lossless: Boolean,
        width: Int?,
        height: Int?,
    ): String {
        val base = quality.params(animated, lossless)
        return if (width != null && height != null && width > 0 && height > 0) {
            "$base；${width}×${height}"
        } else {
            base
        }
    }

    companion object {
        /** The file suffix a conversion is written under before it is renamed into place. */
        internal const val PART_SUFFIX = ".part"

        /** libwebp's effort level for a lossless encode, same value [FillConverter] uses. */
        private const val LOSSLESS_EFFORT = 90

        /**
         * Refuse pictures above 24 megapixels instead of decoding them.
         *
         * At 4 bytes a pixel an ARGB_8888 bitmap of this size is ~96 MB, and a bigger photo is
         * exactly the kind the user keeps for its resolution: the optimisation would either fail with
         * an opaque OutOfMemoryError or swap the phone to death, so it fails with a readable message
         * before allocating anything.
         */
        private const val MAX_PIXELS = 24_000_000L

        /**
         * Whether 图片优化 may touch this row.
         *
         * Pure and cheap on purpose: the filter grid asks this for every tile, so it must not touch
         * the disk. Two things are never optimisable — a row with no stored file (nothing to read),
         * and SVG, which the app has no encoder for and deliberately keeps out of the filter list.
         * A container the app cannot decode is refused too: MimeTypes.isStickerSource is the same gate
         * an import uses.
         */
        fun isOptimizable(sticker: StickerEntity): Boolean {
            if (sticker.storageKey == null) return false
            if (MimeTypes.isSvg(sticker.mimeType)) return false
            return MimeTypes.isStickerSource(sticker.mimeType)
        }

        /**
         * Whether the row is an animation, i.e. which of the two pipelines it takes.
         *
         * The row's own facts are the source of truth, because that is what the importer recorded and
         * what the grid uses to decide playback; a WebM is a moving container by definition here, and
         * a frame count above one catches an animation whose flag was lost.
         */
        fun isAnimated(sticker: StickerEntity): Boolean =
            sticker.isAnimated || MimeTypes.isWebm(sticker.mimeType) || (sticker.frameCount ?: 0) > 1
    }
}
