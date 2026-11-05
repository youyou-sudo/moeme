package com.moemo.app.media

import android.graphics.Bitmap
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Looped playback of one stored animated WebM.
 *
 * The library keeps an animation as WebM (VP9 with the alpha stream in BlockAdditions), a container no
 * image loader here can decode, so a surface that wants to show one `moving` decodes it through
 * [WebmTranscoder] instead of asking Coil for a picture. That used to be answered with a 256px animated
 * WebP copy beside every animation; this class is what replaces the copy: the stored file is played
 * directly, at its own resolution and its own frame timing, so there is one file per sticker and the
 * grid shows exactly what was imported.
 *
 * Decoding happens on [Dispatchers.Default] because [WebmTranscoder.Decoder.nextFrame] is a blocking
 * native call: a frame is two VP9 decodes (colour and alpha) plus the RGBA compose, which measured
 * about 2ms for a 512x446 sticker on a OnePlus 8 Pro. Frames are published through [run]'s callback,
 * so the caller decides where they are drawn; the bitmap handed out is reused two frames later, which
 * is why a caller must not keep it.
 *
 * Pacing follows the container's timestamps rather than a fixed delay: a frame is published when its
 * timestamp is due, so the animation runs at the speed it was exported at. A frame that is more than
 * [LATE_FRAME_NS] behind is dropped instead of played in a burst after a stall.
 */
internal class WebmPlayback(private val file: File) : AutoCloseable {

    /** One decoded frame and the moment, in milliseconds from the start of the loop, it is shown. */
    data class Frame(val bitmap: Bitmap, val timestampMs: Int)

    private var decoder: WebmTranscoder.Decoder? = null

    /** The RGBA canvas `nextFrame` writes into: one buffer, reused for every frame. */
    private var rgba: ByteArray? = null
    private var rgbaBuffer: ByteBuffer? = null

    /** Two frames, alternating: the decoder fills the next one while the drawer holds the other. */
    private val bitmaps = arrayOfNulls<Bitmap>(2)
    private var next = 0

    /**
     * Plays the animation until the calling coroutine is cancelled, or until the end when [looping] is
     * false. [singleFrame] publishes the first frame and stops, which is how a paused surface (a
     * category avatar being dragged, say) gets a picture without keeping a decoder running.
     *
     * [publish] is called on the caller's dispatcher and must not retain the bitmap: the next frame
     * overwrites the other buffer and this one comes back around two frames later.
     */
    suspend fun run(
        looping: Boolean,
        singleFrame: Boolean = false,
        publish: suspend (Bitmap) -> Unit,
    ) {
        withContext(Dispatchers.Default) {
            if (!open()) return@withContext
            try {
                var start = System.nanoTime()
                var frame = decode() ?: return@withContext
                while (currentCoroutineContext().isActive) {
                    val due = start + frame.timestampMs * NANOS_PER_MS
                    val wait = due - System.nanoTime()
                    if (wait > 0L) {
                        delay(wait / NANOS_PER_MS)
                    } else if (wait < -LATE_FRAME_NS && !singleFrame) {
                        // A stall (a long GC pause, a saturated device) must not be repaid as a burst of
                        // frames: drop what is already late and pick the animation up at the clock.
                        frame = decode() ?: break
                        continue
                    }
                    publish(frame.bitmap)
                    if (singleFrame) return@withContext

                    val nextFrame = decode()
                    if (nextFrame == null) {
                        if (!looping) return@withContext
                        if (!rewind()) return@withContext
                        start = System.nanoTime()
                        frame = decode() ?: return@withContext
                        continue
                    }
                    frame = nextFrame
                }
            } finally {
                close()
            }
        }
    }

    override fun close() {
        decoder?.close()
        decoder = null
    }

    private fun open(): Boolean {
        if (decoder != null) return true
        // A file that vanished between the row being read and the tile composing is a poster, not a
        // crash: reading the bytes is the one step here that can fail with an I/O error.
        val opened = runCatching { WebmTranscoder.Decoder.open(file) }.getOrNull() ?: return false
        val info = opened.info
        if (info.width <= 0 || info.height <= 0) {
            opened.close()
            return false
        }
        decoder = opened
        val buffer = ByteArray(info.width * info.height * 4)
        rgba = buffer
        rgbaBuffer = ByteBuffer.wrap(buffer)
        return true
    }

    /** Restarts the stream from its first frame; the container is parsed again, which measured 0.1ms. */
    private fun rewind(): Boolean {
        decoder?.close()
        decoder = null
        return open()
    }

    /** The next frame, or null at the end of the stream (also on a corrupt frame: a sticker that
     * cannot be decoded must keep its poster rather than loop forever on an error). */
    private fun decode(): Frame? {
        val current = decoder ?: return null
        val buffer = rgba ?: return null
        // Premultiplied on the way out of the decoder: a Bitmap that Canvas will draw has to hold
        // premultiplied pixels, and the conversion is a per-pixel multiply the native pass does once.
        val timestamp = current.nextFrame(buffer, premultiplied = true)
        if (timestamp < 0) return null
        val bitmap = bitmaps[next] ?: Bitmap.createBitmap(
            current.info.width,
            current.info.height,
            Bitmap.Config.ARGB_8888,
        ).also { bitmaps[next] = it }
        next = 1 - next
        val pixels = rgbaBuffer ?: return null
        pixels.rewind()
        bitmap.copyPixelsFromBuffer(pixels)
        return Frame(bitmap, timestamp)
    }

    private companion object {
        const val NANOS_PER_MS = 1_000_000L

        /** How far behind the clock a frame may be before it is skipped instead of shown. */
        const val LATE_FRAME_NS = 100L * NANOS_PER_MS
    }
}

// I have nothing but my burger and I want nothing more
