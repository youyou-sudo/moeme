package com.moemo.app.media

import android.graphics.Bitmap
import com.moemo.app.data.db.StickerEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.File

/**
 * The small animated WebP an animation is played from, built on demand.
 *
 * An animated GIF or WebP is an image container the image loader can play by itself, but the canonical
 * animated sticker is a WebM — VP9 with alpha in a container no image decoder here can read, alpha
 * included. So anything that has to *move* is shown from a copy beside the original
 * ([StickerEntity.animatedKey]): [MAX_SIDE] pixels on the long side, encoded from the frames of
 * whatever the original is. That is also why the copy exists at all rather than decoding the
 * original per tile: a full-size sticker decoded for every visible tile is what makes a grid stutter.
 *
 * Two callers share this. The idle background sweep ([TranscodeBackfill]) persists the key on the row,
 * so a copy is found without asking again; and the grid asks for a copy itself the first time it
 * shows a WebM tile, so the animation does not sit on a static poster until a sweep catches up —
 * which is the whole difference between a library that plays and one that only sometimes does.
 *
 * Requests for the same sticker collapse into a single encode, and the encode runs in a scope of its
 * own: a tile that scrolls away mid-build still finishes and warms the copy for next time.
 */
object AnimatedDisplayCopies {

    /** Longest side of a generated copy, in pixels: no tile shows more than this. */
    const val MAX_SIDE = 256

    /** libwebp quality for the copy. It is a display artefact — the original stays as it is. */
    const val QUALITY = 75

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val builds = mutableMapOf<String, Deferred<Boolean>>()
    private val lock = Mutex()

    /**
     * How many copies are encoded at once. A library of animations can have a whole screen of tiles
     * ask at the same moment when it is first shown, and each encode is a native decode plus a native
     * encode: doing them all at once is what would make the grid stutter on the very screen that is
     * trying to start moving. Two is enough that the tiles fill in quickly without crowding out the
     * frame the user is looking at.
     */
    private val permits = Semaphore(CONCURRENT_BUILDS)

    /**
     * The key of a playable animated WebP for [sticker], building it when it is not on disk yet.
     *
     * Null when there is nothing to play from: not an animation, no native encoder, or a source that
     * cannot be read. Waiting for the poster is still correct in that case.
     */
    suspend fun ensure(imageStore: ImageStore, sticker: StickerEntity): String? =
        ensure(imageStore, sticker.id, sticker.isAnimated, sticker.storageKey, sticker.mimeType)

    /**
     * [ensure] for a caller that only has the facts, not the whole row.
     *
     * The category list is that caller: it draws a [com.moemo.app.data.db.CategoryPreview] rather than
     * a sticker, and a preview is exactly the handful of fields this needs. Taking them individually
     * keeps the one build path shared, so a category avatar and a grid tile can never be encoding the
     * same sticker twice — the `builds` map below is keyed by id either way.
     */
    suspend fun ensure(
        imageStore: ImageStore,
        stickerId: String,
        animated: Boolean,
        storageKey: String?,
        mimeType: String?,
    ): String? {
        if (!animated) return null
        val key = imageStore.animatedKey(stickerId)
        val target = imageStore.file(key)
        if (isUsable(target)) return key
        val source = storageKey ?: return null

        val build = lock.withLock {
            builds[stickerId]?.takeIf { it.isActive }
                ?: scope.async {
                    permits.withPermit { build(imageStore, source, mimeType, target) }
                }.also { builds[stickerId] = it }
        }
        return try {
            if (build.await()) key else null
        } finally {
            lock.withLock { if (builds[stickerId] === build) builds.remove(stickerId) }
        }
    }

    /** True when a copy is already on disk, so a caller can record its key without re-encoding. */
    fun isBuilt(imageStore: ImageStore, stickerId: String): Boolean =
        isUsable(imageStore.file(imageStore.animatedKey(stickerId)))

    private fun isUsable(file: File): Boolean = file.exists() && file.length() > 0L

    /**
     * Writes the display copy for the animation at [storageKey]. Returns whether it produced one.
     *
     * Every frame is scaled before it reaches the encoder, so the copy is small and the sticker itself
     * is never re-encoded.
     */
    private fun build(
        imageStore: ImageStore,
        storageKey: String,
        mimeType: String?,
        target: File,
    ): Boolean {
        if (!AnimatedTranscoder.isSupported()) return false
        // An animated WebM needs the native VP9 decoder; without it there are no frames to scale.
        if (MimeTypes.isWebm(mimeType) && !WebmTranscoder.isSupported()) return false
        val source = imageStore.file(storageKey)
        if (!source.exists()) return false
        val frames = openAnimatedFrames(source, mimeType) ?: return false
        val written = frames.use { frames -> encodeInto(frames, target) }
        // A half-written copy would be played as a broken animation, so a failed build leaves nothing.
        if (!written) target.delete()
        return written
    }

    private fun encodeInto(frames: AnimatedFrames, target: File): Boolean {
        val longest = maxOf(frames.width, frames.height)
        val scale = if (longest > MAX_SIDE) MAX_SIDE.toFloat() / longest else 1f
        val width = maxOf(1, Math.round(frames.width * scale))
        val height = maxOf(1, Math.round(frames.height * scale))
        val encoder = AnimatedTranscoder.StreamEncoder(width, height, QUALITY)
        try {
            var added = 0
            frames.forEach { rgba, durationMs ->
                val frame = if (width == frames.width && height == frames.height) {
                    rgba
                } else {
                    scaleFrame(rgba, frames.width, frames.height, width, height)
                }
                val ok = frame != null && encoder.addFrame(frame, durationMs)
                if (ok) added++
                ok
            }
            if (added == 0) return false
            val bytes = encoder.finish() ?: return false
            target.parentFile?.mkdirs()
            target.writeBytes(bytes)
            return true
        } finally {
            encoder.close()
        }
    }

    /** One frame scaled down for the display copy; null when the frame buffer is malformed. */
    private fun scaleFrame(
        rgba: ByteArray,
        width: Int,
        height: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): ByteArray? {
        val bitmap = rgbaToBitmap(rgba, width, height) ?: return null
        val scaled = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
        try {
            val pixels = IntArray(targetWidth * targetHeight)
            scaled.getPixels(pixels, 0, targetWidth, 0, 0, targetWidth, targetHeight)
            val out = ByteArray(targetWidth * targetHeight * 4)
            argbToRgba(pixels, out)
            return out
        } finally {
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
        }
    }

    private const val CONCURRENT_BUILDS = 2
}