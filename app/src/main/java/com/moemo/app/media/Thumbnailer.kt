package com.moemo.app.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Poster thumbnails: a downscaled first frame the grid can show while animations are paused.
 * Ported from the previous `ImportFiles.thumbnail`.
 */
object Thumbnailer {

    const val THUMB_MAX = 256
    const val THUMB_QUALITY = 82

    data class Size(val width: Int, val height: Int)

    /** Natural size of the source, or null when it cannot be decoded. */
    fun sourceSize(source: File): Size? {
        if (!source.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        return Size(bounds.outWidth, bounds.outHeight)
    }

    /**
     * Writes a downscaled WEBP copy of [source] to [dest] and returns the *source's* natural size,
     * matching the previous behaviour.
     */
    @Suppress("DEPRECATION")
    fun create(source: File, dest: File, maxSide: Int = THUMB_MAX, quality: Int = THUMB_QUALITY): Size? {
        val natural = sourceSize(source) ?: return null
        dest.parentFile?.mkdirs()

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(natural.width, natural.height, maxSide)
        }
        val decoded = BitmapFactory.decodeFile(source.path, options) ?: return null

        val longest = maxOf(decoded.width, decoded.height)
        val scale = if (longest > maxSide) maxSide.toFloat() / longest else 1f
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                decoded,
                maxOf(1, Math.round(decoded.width * scale)),
                maxOf(1, Math.round(decoded.height * scale)),
                true,
            )
        } else {
            decoded
        }

        val encoded = try {
            writeWebp(scaled, dest, quality)
        } finally {
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }

        if (!encoded) {
            dest.delete()
            return null
        }
        return natural
    }

    /**
     * Writes a downscaled WEBP copy of an already-decoded frame to [dest].
     *
     * A WebM poster cannot go through [create]: the platform has no still VP9 decoder, so the first
     * frame arrives as RGBA bytes instead of a file BitmapFactory can read. Like [create], this
     * returns the *source's* natural size, or null when the frame is malformed or the encode failed.
     */
    fun createFromRgba(
        rgba: ByteArray,
        width: Int,
        height: Int,
        dest: File,
        maxSide: Int = THUMB_MAX,
        quality: Int = THUMB_QUALITY,
    ): Size? {
        val bitmap = rgbaToBitmap(rgba, width, height) ?: return null
        try {
            val longest = maxOf(width, height)
            val scale = if (longest > maxSide) maxSide.toFloat() / longest else 1f
            val scaled = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    bitmap,
                    maxOf(1, Math.round(width * scale)),
                    maxOf(1, Math.round(height * scale)),
                    true,
                )
            } else {
                bitmap
            }
            try {
                dest.parentFile?.mkdirs()
                if (!writeWebp(scaled, dest, quality)) {
                    dest.delete()
                    return null
                }
                return Size(width, height)
            } finally {
                if (scaled !== bitmap) scaled.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun writeWebp(bitmap: Bitmap, dest: File, quality: Int): Boolean {
        // WEBP became lossy-only from API 30; before that the plain enum is it.
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }
        return FileOutputStream(dest).use { out: OutputStream -> bitmap.compress(format, quality, out) }
    }

    /** Power-of-two subsample, so a large photo is never decoded at full size. */
    private fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
        var size = 1
        while (maxOf(width, height) / (size * 2) >= maxSide) {
            size *= 2
        }
        return size
    }
}

/**
 * A straight (unpremultiplied) ARGB bitmap from RGBA_8888 bytes, or null when the buffer does not
 * match the canvas. Shared with the display-copy builder, which scales decoded frames the same way.
 */
internal fun rgbaToBitmap(rgba: ByteArray, width: Int, height: Int): Bitmap? {
    if (width <= 0 || height <= 0 || rgba.size < width * height * 4) return null
    val pixels = IntArray(width * height)
    for (index in pixels.indices) {
        val at = index * 4
        pixels[index] = ((rgba[at + 3].toInt() and 0xFF) shl 24) or
            ((rgba[at].toInt() and 0xFF) shl 16) or
            ((rgba[at + 1].toInt() and 0xFF) shl 8) or
            (rgba[at + 2].toInt() and 0xFF)
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}
