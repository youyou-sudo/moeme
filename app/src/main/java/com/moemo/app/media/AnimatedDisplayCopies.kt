package com.moemo.app.media

import android.graphics.Bitmap
import android.os.Build
import com.moemo.app.data.db.StickerEntity
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * The small animated WebP a tile plays instead of decoding the stored animation itself.
 *
 * A grid of WebM stickers used to decode every visible tile at its own resolution, and that is where
 * the memory goes: a 512x512 sticker is two 1 MiB bitmaps plus a 1 MiB frame buffer, ~3 MiB per tile,
 * and a screen of them is a three-hundred-megabyte Graphics footprint behind a library that only
 * looks cheap. libvpx cannot decode smaller — nothing in `vp8dx.h` scales its output — so the one
 * lever is a copy built at the size a tile can actually show: [MAX_SIDE] on the long side. Measured
 * on a real library that copy is 13-15% of the original file and brings a tile down to ~0.19 MiB.
 *
 * The copy is a display artefact and nothing else. The stored file is never rewritten, so exports and
 * shares still hand out the original, and anywhere one sticker is drawn large (the detail sheet) the
 * original is played as before. Nothing records the copy on the row either: it is derivable from the
 * id ([ImageStore.displayCopyKey]), so a caller probes the disk and builds one when it is missing —
 * no write to the database and no schema change. That is also why copies live in
 * [ImageStore.DISPLAY_DIR] beside the legacy `stickers/anim` directory instead of inside it:
 * `StickerRepository.dropAnimatedCopies` deletes that whole directory at startup to clear the 256px
 * copies of an earlier build, and a copy living there would be rebuilt on every launch.
 *
 * Requests for the same sticker collapse into one encode, and the encode runs in a scope of its own,
 * so a tile that scrolls away mid-build still finishes and warms the copy for the next visit.
 */
object AnimatedDisplayCopies {

    /**
     * Longest side of a generated copy, in pixels. A grid tile is smaller than this on any phone, and
     * a 128px copy was measured at 13-15% of its source against 33-41% for the 256px copy an earlier
     * build wrote — the extra pixels were never visible in a tile.
     */
    const val MAX_SIDE = 128

    /**
     * libwebp quality for the copy: this is a display artefact of a display copy, encoded lossy. 60
     * was measured to be indistinguishable at tile size.
     */
    const val QUALITY = 60

    /** How many copies are encoded at once; see [permits]. */
    private const val CONCURRENT_BUILDS = 2

    private const val PART_SUFFIX = ".part"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val builds = mutableMapOf<String, Deferred<Boolean>>()
    private val lock = Mutex()

    /**
     * Stickers whose copy could not be built in this process, so nothing retries them: a corrupt
     * source or a native library that refuses the encode does not become better on the next
     * recomposition, and a tile that failed must fall back to the stored file and stay there.
     */
    private val failed = mutableSetOf<String>()

    /**
     * How many copies are encoded at once. A first visit to the library has a whole screen of tiles
     * ask at the same instant, and each encode decodes every frame of the source and then encodes
     * every frame of the copy: running them all at once would stall the very screen that is trying to
     * start moving. Two fills tiles in quickly without crowding out the frame the user is looking at.
     */
    private val permits = Semaphore(CONCURRENT_BUILDS)

    /**
     * Whether a copy can be shown at all on this device.
     *
     * A copy reaches the screen through coil-gif's animated decoder, which is
     * [android.graphics.ImageDecoder] and therefore API 28+; below that coil-gif falls back to its
     * `Movie`-based GIF decoder, which cannot read an animated WebP and would leave the tile
     * sitting on one frame forever. Freezing every animation is exactly the regression a display copy
     * must not cause, so a device below 28 builds nothing and keeps decoding the stored file as it
     * did before.
     */
    val isPlayable: Boolean get() = canPlayDisplayCopies(Build.VERSION.SDK_INT)

    /** The copy for [sticker] if it is already on disk, without touching the encoder. */
    fun cachedKey(imageStore: ImageStore, stickerId: String): String? {
        val key = imageStore.displayCopyKey(stickerId)
        return key.takeIf { isUsable(imageStore.file(it)) }
    }

    /**
     * The key of a playable animated WebP for [sticker], building it when it is not on disk yet.
     *
     * Null when there is nothing to play from: not an animation, no native codec, a device that
     * cannot show an animated WebP, a source that cannot be read, or a build that already failed.
     * The caller keeps the poster — or the stored file — in every one of those cases, so it never has
     * to tell "not built yet" apart from "will never exist".
     */
    suspend fun ensure(imageStore: ImageStore, sticker: StickerEntity): String? {
        if (!sticker.isAnimated || !isPlayable) return null
        val stickerId = sticker.id
        val storageKey = sticker.storageKey ?: return null
        val mimeType = sticker.mimeType
        val key = imageStore.displayCopyKey(stickerId)
        val target = imageStore.file(key)
        if (stickerId in failed) return null

        val build = lock.withLock {
            builds[stickerId]?.let { return@withLock it }
            scope.async {
                var built = false
                try {
                    // Both the probe and the encode are here rather than before [lock]: they touch
                    // the filesystem, and the caller awaits this from the main thread.
                    built = isUsable(target) ||
                        runCatching {
                            permits.withPermit { build(imageStore, storageKey, mimeType, target) }
                        }.getOrDefault(false)
                    built
                } finally {
                    // The map only exists to collapse concurrent requests, so the entry goes whatever
                    // happened; and a sticker whose encode came back empty-handed is not asked again
                    // in this process. A corrupt source or a codec that refuses the frame does not
                    // improve on the next recomposition, and the tile has to keep drawing the stored
                    // file instead of spending a decode on a retry every time it scrolls into view.
                    lock.withLock {
                        builds.remove(stickerId)
                        // Not on cancellation: that says nothing about whether the file is buildable.
                        if (!built && currentCoroutineContext().isActive) failed += stickerId
                    }
                }
            }.also { builds[stickerId] = it }
        }
        // The encode never throws (see the `runCatching` above), but awaiting can be cancelled with the
        // tile that asked; that cancellation belongs to the caller and must keep travelling.
        val built = try {
            build.await()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            false
        }
        return if (built) key else null
    }

    /**
     * Throws away the copy of [stickerId] and stops asking for it in this process.
     *
     * For the one failure an encode cannot see coming: the file was written whole and is still
     * unreadable, which only shows up when something draws it. Deleting it is what keeps a broken
     * copy from being found again by [cachedKey]; marking it failed is what keeps a tile that hits
     * this from re-encoding the source on every visit, for the same reason [failed] exists.
     */
    fun discard(imageStore: ImageStore, stickerId: String) {
        val target = imageStore.file(imageStore.displayCopyKey(stickerId))
        // Off the caller's thread: this is called from a draw callback, and both the delete and the
        // bookkeeping touch state the encoder coroutines share.
        scope.launch {
            runCatching { target.delete() }
            lock.withLock { failed += stickerId }
        }
    }

    /** A zero-byte file is what a failed write leaves behind, so length is what makes one usable. */
    private fun isUsable(file: File): Boolean = file.exists() && file.length() > 0L

    /**
     * Writes the display copy of the animation at [storageKey]. Returns whether it produced one.
     *
     * Every frame is scaled before it reaches the encoder, so the copy is small and its encoding cost
     * does not depend on the source size.
     */
    private fun build(
        imageStore: ImageStore,
        storageKey: String,
        mimeType: String?,
        target: File,
    ): Boolean {
        if (!AnimatedTranscoder.isSupported()) return false
        val source = imageStore.file(storageKey)
        // Also answers null for a WebM on a device without libvpx, so no codec check is needed here.
        val frames = openAnimatedFrames(source, mimeType) ?: return false
        return frames.use { encodeInto(it, target) }
    }

    private fun encodeInto(frames: AnimatedFrames, target: File): Boolean {
        val size = displayCopySize(frames.width, frames.height)
        val encoder = runCatching {
            AnimatedTranscoder.StreamEncoder(size.width, size.height, QUALITY)
        }.getOrNull() ?: return false
        try {
            var added = 0
            frames.forEach { rgba, durationMs ->
                val frame = if (size.width == frames.width && size.height == frames.height) {
                    // Already tile-sized: re-scaling would only add a resampling step.
                    rgba
                } else {
                    scaleFrame(rgba, frames.width, frames.height, size.width, size.height)
                }
                val ok = frame != null && encoder.addFrame(frame, durationMs)
                if (ok) added += 1
                ok
            }
            if (added == 0) return false
            val bytes = encoder.finish() ?: return false
            return write(target, bytes)
        } finally {
            encoder.close()
        }
    }

    /**
     * Puts [bytes] at [target] whole or not at all.
     *
     * The write goes to a neighbouring `.part` file that is then renamed into place, because another
     * tile may be probing this exact path while the encode runs: a half-written animation would be
     * read as a real copy (it exists and is not empty), played as garbage, and kept.
     *
     * [File.renameTo] rather than `Files.move(..., REPLACE_EXISTING)`: `java.nio.file` is API 26 and this
     * app runs on 24. Within one directory `renameTo` is `rename(2)`, which is atomic and replaces an
     * existing target on every filesystem the app's private storage uses, so it already has the property
     * that made the alternative worth considering.
     */
    private fun write(target: File, bytes: ByteArray): Boolean {
        val part = File(target.parentFile, target.name + PART_SUFFIX)
        return runCatching {
            target.parentFile?.mkdirs()
            part.writeBytes(bytes)
            if (!part.renameTo(target)) {
                part.delete()
                false
            } else {
                true
            }
        }.getOrElse {
            part.delete()
            false
        }
    }

    /**
     * One frame scaled down for the display copy; null when the frame buffer is malformed.
     *
     * The conversions are the library's own: [rgbaToBitmap] turns straight RGBA into the ARGB bitmap a
     * Canvas scaler wants, and [argbToRgba] turns the result back into the straight RGBA libwebp's
     * `ImportRGBA` takes. Both already handle alpha the way the rest of the media package does, so the
     * copy cannot disagree with a thumbnail about what an edge pixel is.
     */
    private fun scaleFrame(
        rgba: ByteArray,
        width: Int,
        height: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): ByteArray? {
        val bitmap = rgbaToBitmap(rgba, width, height) ?: return null
        try {
            val scaled = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
            try {
                val pixels = IntArray(targetWidth * targetHeight)
                scaled.getPixels(pixels, 0, targetWidth, 0, 0, targetWidth, targetHeight)
                val out = ByteArray(targetWidth * targetHeight * 4)
                argbToRgba(pixels, out)
                return out
            } finally {
                if (scaled !== bitmap) scaled.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }
}

/** Width and height a copy of an animation is built at. */
internal data class DisplayCopySize(val width: Int, val height: Int)

/**
 * Whether a copy can be shown on an API level, written out so the version gate is pinned by a test
 * rather than by a constant that only exists on a device.
 *
 * 28 is where [android.graphics.ImageDecoder] arrives, and coil-gif's animated decoder is that class;
 * below it coil-gif decodes GIFs with `Movie`, which cannot read an animated WebP. A copy handed to
 * that decoder would draw its first frame and stay there, so those devices build none and keep playing
 * the stored file.
 */
internal fun canPlayDisplayCopies(sdkInt: Int): Boolean = sdkInt >= 28

/**
 * The size a copy of a [sourceWidth] x [sourceHeight] animation is built at: [maxSide] on the long
 * side, the aspect ratio kept, and nothing ever scaled up.
 *
 * Pure so the rule is pinned by a unit test rather than by whatever a device happens to encode: the
 * long side is what decides the tile's bitmap, and a copy that quietly went out at the source size
 * would cost exactly the memory the copy exists to save.
 */
internal fun displayCopySize(
    sourceWidth: Int,
    sourceHeight: Int,
    maxSide: Int = AnimatedDisplayCopies.MAX_SIDE,
): DisplayCopySize {
    if (sourceWidth <= 0 || sourceHeight <= 0) return DisplayCopySize(1, 1)
    val longest = maxOf(sourceWidth, sourceHeight)
    if (longest <= maxSide) return DisplayCopySize(sourceWidth, sourceHeight)
    val scale = maxSide.toFloat() / longest
    return DisplayCopySize(
        width = maxOf(1, Math.round(sourceWidth * scale)),
        height = maxOf(1, Math.round(sourceHeight * scale)),
    )
}

// I have nothing but my burger and I want nothing more
