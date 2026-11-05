package com.moemo.app.media

import java.io.ByteArrayOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ThreadFactory
import kotlin.math.roundToInt

/**
 * A small, dependency-free GIF89a encoder.
 *
 * It exists for the fill (装填) path: the platform can decode GIFs but has no GIF *encoder*, so
 * "save this PNG as a GIF" and "save this WebP animation as a GIF" have to be written here. The
 * encoder is pure Kotlin on purpose — no `android.graphics` — which also makes it testable with
 * plain JVM unit tests and `javax.imageio`.
 *
 * Layout:
 *
 * - header + logical screen descriptor carrying a 256-entry global colour table (taken from the
 *   first frame, so decoders that refuse a local-table-only file still open it);
 * - Netscape 2.0 looping extension once, before the second frame;
 * - per frame: graphics control extension with delay, transparent index and a disposal method,
 *   an image descriptor with its own local colour table and offset, then GIF LZW data in 255-byte
 *   sub-blocks.
 *
 * Transparent pixels become palette index 0, and every opaque colour goes into indices 1..255.
 * GIF only knows binary transparency, so alpha is thresholded at [GIF_ALPHA_THRESHOLD]. Frames are
 * treated as fully composited canvases, and a frame may be stored as a rectangle of one: the
 * packing mode ([FramePacking]) decides whether that rectangle is the whole canvas, the box the
 * artwork occupies, or only the pixels that changed, and which disposal method goes with it.
 *
 * The fill path is a tap in the floating window, so every hot loop here is written for a phone,
 * not for a desktop: primitive hash tables instead of boxed maps, a counting sort in the median
 * cut, and one streaming LZW dictionary that is reset rather than reallocated. The buffers a frame
 * needs are reused by [Writer] across the whole animation.
 */
object GifEncoder {

    /** One fully composited frame: row-major ARGB pixels and how long it stays on screen. */
    data class Frame(val pixels: IntArray, val durationMs: Int)

    /** Encodes [frames] into one GIF. Convenience wrapper around [Writer]. */
    fun encode(
        width: Int,
        height: Int,
        frames: List<Frame>,
        loop: Boolean = true,
    ): ByteArray {
        require(frames.isNotEmpty()) { "a GIF needs at least one frame" }
        val writer = Writer(width, height, loop)
        frames.forEach { writer.addFrame(it.pixels, it.durationMs) }
        return writer.finish()
    }

    /**
     * How a [Writer] stores each frame inside the file.
     *
     * The three modes write the same frames at the same delays; they differ in how much of each
     * canvas a frame has to repeat, which is what the size of an animated GIF really is (the image
     * data is 99.5% of the bytes, the headers do not matter).
     *
     * - [FULL] is the original encoding: the whole canvas, disposal 2, and transparency only for
     *   the pixels the artwork itself leaves empty. Correct for every picture and the baseline the
     *   other two are measured against.
     * - [CONTENT] crops each frame to the box that holds its opaque pixels. Every frame still
     *   redraws itself and is disposed to background afterwards, so frames never depend on each
     *   other — which is what keeps transparency exact. A moving sticker only stores the box the
     *   character occupies, not the empty canvas around it.
     * - [DELTA] stores only the pixels that changed since the previous frame, with an unchanged
     *   pixel written as the transparent index and disposal 1 to keep the previous canvas. This is
     *   the mode the experiments found to be the whole game on screen-recorded material
     *   (transdiff alone accounts for more than half the file), and it is only valid when the
     *   source has no transparency at all: a transparent pixel in a delta chain cannot erase what
     *   the previous frame drew. [Writer] refuses such a frame rather than ghost it, and the caller
     *   falls back to [CONTENT].
     */
    enum class FramePacking { FULL, CONTENT, DELTA }

    /**
     * The knobs the in-process encoder exposes: how many colours a frame's palette may hold, and
     * how its pixels are packed. [maxColors] is 255 by default because index 0 is reserved for
     * transparency. Animated stickers are written by FFmpeg now (see [AnimatedGifConverter]), so
     * this encoder is what turns a still image into its one-frame GIF.
     */
    data class Options(
        val maxColors: Int = MAX_PALETTE,
        val packing: FramePacking = FramePacking.FULL,
    )

    /**
     * Streaming variant: only the current frame and its palette are held while encoding, which
     * matters for animations that can hold hundreds of frames. The quantization buffers are reused
     * from frame to frame, so a long animation does not allocate a histogram per frame.
     *
     * [threads] encodes frames on a small worker pool. Frames are independent — each has its own
     * palette and LZW stream — and only their order in the file is fixed, so workers produce the
     * exact bytes the synchronous writer would; a phone that spent a second on a 20-frame fill was
     * spending almost all of it on per-frame quantization.
     */
    class Writer(
        private val width: Int,
        private val height: Int,
        private val loop: Boolean = true,
        threads: Int = 1,
        private val options: Options = Options(),
    ) : AutoCloseable {
        init {
            require(width > 0 && height > 0) { "GIF dimensions must be positive" }
            require(threads >= 1) { "threads must be positive" }
            require(options.maxColors in 1..MAX_PALETTE) {
                "maxColors must be 1.." + MAX_PALETTE + ", got " + options.maxColors
            }
        }

        private val out = ByteArrayOutputStream()
        private var framesWritten = 0
        private var loopWritten = false
        private var headerWritten = false
        private var finished = false
        private var finishedBytes: ByteArray? = null

        /** The original synchronous path: one encoder owns this writer's scratch. */
        private val sequentialEncoder: FrameEncoder? =
            if (threads == 1) FrameEncoder(options.maxColors) else null

        /**
         * Parallel path state. At most [maxQueued] frame regions exist at once, so a 60-frame
         * sticker never materialises as 60 full-size frames on the heap.
         */
        private val maxQueued = if (threads == 1) 0 else threads + 1
        private val encoderPool: ArrayBlockingQueue<FrameEncoder>? =
            if (threads == 1) null else ArrayBlockingQueue<FrameEncoder>(threads).apply {
                repeat(threads) { add(FrameEncoder(options.maxColors)) }
            }
        private val executor: ExecutorService? =
            if (threads == 1) null else Executors.newFixedThreadPool(
                threads,
                ThreadFactory { runnable ->
                    Thread(runnable, "gif-fill-encoder").apply { isDaemon = true }
                },
            )
        private val pending = ArrayDeque<PendingFrame>()
        private val buffers = ArrayDeque<IntArray>()

        /**
         * The frame that has been handed in but not encoded yet.
         *
         * One frame is held back on purpose. A frame identical to the one before it is not written
         * at all — it only lengthens the frame before it — and the delay lives in the graphic
         * control extension, which is already written by the time the duplicate would arrive. It is
         * also what lets [FramePacking.DELTA] compare against the canvas the decoder is showing.
         */
        private var heldPixels: IntArray? = null
        private var heldDurationMs = 0

        /** The composited canvas the decoder shows after the last frame that was emitted. */
        private var previousCanvas: IntArray? = null

        /**
         * A recycled canvas buffer. Held frames and the delta baseline are the only two full-size
         * arrays alive at a time, so an animation of a hundred frames allocates two, not a hundred.
         */
        private var spareCanvas: IntArray? = null

        /** Adds one fully composited ARGB canvas. */
        fun addFrame(pixels: IntArray, durationMs: Int) {
            check(!finished) { "cannot add a frame after finish()" }
            require(pixels.size == width * height) {
                "expected " + (width * height) + " pixels, got " + pixels.size
            }
            val held = heldPixels
            if (held != null) {
                if (held.contentEquals(pixels)) {
                    heldDurationMs += durationMs
                    return
                }
                emitHeld(held)
            }
            // The decoder hands out a reused buffer, so the held frame owns a copy.
            val copy = spareCanvas?.takeIf { it.size == pixels.size } ?: IntArray(pixels.size)
            spareCanvas = null
            pixels.copyInto(copy)
            heldPixels = copy
            heldDurationMs = durationMs
        }

        /** Writes the trailer and returns the complete file. Repeated calls return the same bytes. */
        fun finish(): ByteArray {
            finishedBytes?.let { return it }
            heldPixels?.let { emitHeld(it) }
            heldPixels = null
            check(framesWritten + pending.size > 0) { "a GIF needs at least one frame" }
            while (pending.isNotEmpty()) writeNext()
            out.write(TRAILER)
            finished = true
            executor?.shutdown()
            return out.toByteArray().also { finishedBytes = it }
        }

        /**
         * Abandons the writer after a failed conversion: queued frames are cancelled and worker
         * threads stop. Safe after [finish], where it only repeats the shutdown.
         */
        override fun close() {
            heldPixels = null
            if (!finished) {
                finished = true
                pending.forEach { it.future.cancel(true) }
                pending.clear()
            }
            executor?.shutdownNow()
        }

        /**
         * Turns the held canvas into the region this frame has to store, and queues that region.
         *
         * The delta baseline only advances in [FramePacking.DELTA]; the other modes do not read it,
         * but keeping it as the recycled buffer saves an allocation per frame in every mode.
         */
        private fun emitHeld(pixels: IntArray) {
            val region = when (options.packing) {
                FramePacking.FULL -> Region(pixels, 0, 0, width, height, DISPOSAL_RESTORE)
                FramePacking.CONTENT -> contentRegion(pixels)
                FramePacking.DELTA -> deltaRegion(pixels)
            }
            spareCanvas = previousCanvas
            previousCanvas = pixels
            submit(region)
        }

        /** Queues one encoded frame: straight through when encoding alone, on a worker otherwise. */
        private fun submit(region: Region) {
            val executor = executor
            val durationMs = heldDurationMs
            if (executor == null) {
                writeFrame(sequentialEncoder!!.encode(region, durationMs))
                return
            }

            if (pending.size >= maxQueued) writeNext()
            val buffer = acquireBuffer(region.pixels.size)
            region.pixels.copyInto(buffer)
            val pool = encoderPool!!
            val queued = Region(buffer, region.left, region.top, region.width, region.height, region.disposal)
            pending.addLast(
                PendingFrame(
                    pixels = buffer,
                    future = executor.submit(
                        Callable {
                            // FrameEncoder is not thread-safe; the pool lends one to one task.
                            val encoder = pool.take()
                            try {
                                encoder.encode(queued, durationMs)
                            } finally {
                                pool.put(encoder)
                            }
                        },
                    ),
                ),
            )
        }

        /**
         * The part of the canvas that has opaque pixels: the frame is drawn onto a canvas the
         * previous frame's disposal cleared, so the empty margin around a sticker never has to be
         * stored. A frame that is entirely transparent becomes one transparent pixel, which keeps
         * its delay without costing a canvas.
         */
        private fun contentRegion(pixels: IntArray): Region {
            var minX = width
            var minY = height
            var maxX = -1
            var maxY = -1
            for (y in 0 until height) {
                val row = y * width
                for (x in 0 until width) {
                    if ((pixels[row + x] ushr 24) < GIF_ALPHA_THRESHOLD) continue
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
            if (maxX < 0) return Region(IntArray(1), 0, 0, 1, 1, DISPOSAL_RESTORE)
            return crop(pixels, minX, minY, maxX, maxY, DISPOSAL_RESTORE, skipUnchanged = false)
        }

        /**
         * The pixels that changed since the last emitted frame, cropped to their bounding box.
         *
         * Unchanged pixels are written as index 0, the transparent index, which tells the decoder
         * to keep the pixel that is already on screen. Pixels that equal compares as "same" are the
         * ones the previous frame put there — the comparison is on the colour, not the alpha, so
         * the slight alpha drift a VP9 decoder produces in a still area does not defeat it.
         */
        private fun deltaRegion(pixels: IntArray): Region {
            val previous = previousCanvas
            var minX = width
            var minY = height
            var maxX = -1
            var maxY = -1
            for (y in 0 until height) {
                val row = y * width
                for (x in 0 until width) {
                    val index = row + x
                    val color = pixels[index]
                    if (previous == null) {
                        // Nothing is on screen yet: every opaque pixel is new, and the transparent
                        // ones already are what the blank canvas shows.
                        if ((color ushr 24) < GIF_ALPHA_THRESHOLD) continue
                    } else {
                        if (samePixel(previous[index], color)) continue
                        // A transparent pixel cannot erase what the previous frame drew: the only
                        // "draw nothing" instruction GIF has leaves the old pixel in place. Refuse
                        // the frame instead of ghosting it; the caller re-encodes in CONTENT mode.
                        if ((color ushr 24) < GIF_ALPHA_THRESHOLD) throw TransparentFrameException()
                    }
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
            if (maxX < 0) return Region(IntArray(1), 0, 0, 1, 1, DISPOSAL_NONE)
            return crop(pixels, minX, minY, maxX, maxY, DISPOSAL_NONE, skipUnchanged = true)
        }

        /**
         * Copies the [minX]..[maxX] x [minY]..[maxY] box. With [skipUnchanged] the pixels the
         * previous frame already shows become index 0; without it every pixel keeps its colour.
         */
        private fun crop(
            pixels: IntArray,
            minX: Int,
            minY: Int,
            maxX: Int,
            maxY: Int,
            disposal: Int,
            skipUnchanged: Boolean,
        ): Region {
            val regionWidth = maxX - minX + 1
            val regionHeight = maxY - minY + 1
            val previous = if (skipUnchanged) previousCanvas else null
            val region = IntArray(regionWidth * regionHeight)
            for (row in 0 until regionHeight) {
                val from = (minY + row) * width + minX
                val to = row * regionWidth
                for (column in 0 until regionWidth) {
                    val color = pixels[from + column]
                    region[to + column] =
                        if (previous != null && samePixel(previous[from + column], color)) 0 else color
                }
            }
            return Region(region, minX, minY, regionWidth, regionHeight, disposal)
        }

        /**
         * Whether two composited pixels look the same to a GIF decoder.
         *
         * A GIF pixel is either fully opaque or fully transparent, so alpha only has to agree on
         * which side of [GIF_ALPHA_THRESHOLD] it is on; the colour only matters while both are opaque.
         */
        private fun samePixel(before: Int, after: Int): Boolean {
            val wasOpaque = (before ushr 24) >= GIF_ALPHA_THRESHOLD
            val isOpaque = (after ushr 24) >= GIF_ALPHA_THRESHOLD
            if (wasOpaque != isOpaque) return false
            return !isOpaque || ((before and 0xFFFFFF) == (after and 0xFFFFFF))
        }

        /** Appends one encoded frame in call order, around the file-level header and loop block. */
        private fun writeFrame(frame: EncodedFrame) {
            if (!headerWritten) {
                writeHeader(frame.palette)
                headerWritten = true
            }
            if (framesWritten == 1 && loop && !loopWritten) {
                writeNetscapeLoop()
                loopWritten = true
            }
            out.write(frame.bytes)
            framesWritten += 1
        }

        private fun writeNext() {
            val frame = pending.removeFirst()
            val encoded = try {
                frame.future.get()
            } catch (error: ExecutionException) {
                throw error.cause ?: error
            } finally {
                releaseBuffer(frame.pixels)
            }
            writeFrame(encoded)
        }

        private fun acquireBuffer(size: Int): IntArray {
            val reused = buffers.removeLastOrNull()
            return if (reused != null && reused.size == size) reused else IntArray(size)
        }

        private fun releaseBuffer(buffer: IntArray) {
            if (buffers.size < maxQueued) buffers.addLast(buffer)
        }

        /**
         * Writes the header and a 256-entry global colour table taken from the first frame.
         *
         * Every frame still carries its own local table, so the global one is not used for drawing.
         * It is written because Android's platform decoders (BitmapFactory / ImageDecoder) reject a
         * GIF that has only local tables, while the older Movie decoder accepts either. A global
         * table costs 768 bytes and makes the result openable everywhere, including by other apps
         * that receive a filled sticker.
         */
        private fun writeHeader(firstPalette: IntArray) {
            out.write("GIF89a".toByteArray(Charsets.US_ASCII))
            writeShort(width)
            writeShort(height)
            // Global table present, 8-bit colour resolution, 256 entries.
            out.write(0xF7)
            out.write(0x00)
            out.write(0x00)
            // Index 0 is the transparent slot, matching every local table below.
            out.write(0x00)
            out.write(0x00)
            out.write(0x00)
            for (colour in firstPalette) {
                out.write((colour shr 16) and 0xFF)
                out.write((colour shr 8) and 0xFF)
                out.write(colour and 0xFF)
            }
            var written = firstPalette.size + 1
            while (written < 256) {
                out.write(0x00)
                out.write(0x00)
                out.write(0x00)
                written += 1
            }
        }

        private fun writeNetscapeLoop() {
            out.write(0x21)
            out.write(0xFF)
            out.write(0x0B)
            out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
            out.write(0x03)
            out.write(0x01)
            out.write(0x00)
            out.write(0x00)
            out.write(0x00)
        }

        private fun writeShort(value: Int) {
            out.write(value and 0xFF)
            out.write((value shr 8) and 0xFF)
        }
    }

    /** One frame's completed bytes plus the palette the global table needs on frame one. */
    private class EncodedFrame(val palette: IntArray, val bytes: ByteArray)

    private class PendingFrame(val pixels: IntArray, val future: Future<EncodedFrame>)

    /**
     * The part of the canvas one frame stores: its pixels, where it is drawn, and how long the
     * decoder keeps it before disposing of it.
     */
    private class Region(
        val pixels: IntArray,
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
        val disposal: Int,
    )

    /**
     * The frame asked to be stored as a delta but needs to erase a pixel the previous frame drew.
     * GIF has no erase instruction (the transparent index means "keep what is there"), so the fill
     * path catches this once and re-encodes the animation in [FramePacking.CONTENT].
     */
    class TransparentFrameException : RuntimeException("a delta frame cannot erase a pixel")

    /**
     * Encodes one frame independently: the graphic control extension, the image descriptor with its
     * local colour table, and the LZW stream. An instance owns one set of quantization/LZW buffers,
     * so a worker pool lends an instance to one thread at a time.
     */
    private class FrameEncoder(private val maxColors: Int) {
        private val out = ByteArrayOutputStream()
        private val quantizer = Quantizer(maxColors)
        private val dictionary = LzwDictionary()

        fun encode(region: Region, durationMs: Int): EncodedFrame {
            val frame = quantizer.quantize(region.pixels)
            out.reset()
            writeGraphicControl(frame, durationMs, region.disposal)
            writeImageDescriptor(region, frame)
            writeLocalColourTable(frame)
            writeLzw(frame)
            return EncodedFrame(frame.palette, out.toByteArray())
        }

        private fun writeGraphicControl(frame: Quantized, durationMs: Int, disposal: Int) {
            val centis = centiseconds(durationMs)
            // The disposal decides whether the next frame inherits this one; the transparency flag
            // only matters when there is actually a transparent index in use.
            val packed = disposal or if (frame.hasTransparent) TRANSPARENT_FLAG else 0
            out.write(0x21)
            out.write(0xF9)
            out.write(0x04)
            out.write(packed)
            out.write(centis and 0xFF)
            out.write((centis shr 8) and 0xFF)
            out.write(TRANSPARENT_INDEX)
            out.write(0x00)
        }

        private fun writeImageDescriptor(region: Region, frame: Quantized) {
            out.write(0x2C)
            writeShort(region.left)
            writeShort(region.top)
            writeShort(region.width)
            writeShort(region.height)
            // Local colour table present, N = colourTableBits - 1, not interlaced.
            out.write(0x80 or (frame.colourTableBits - 1))
        }

        /**
         * Entry 0 is the transparent slot; the frame's palette follows; the remaining slots are
         * padded with black so the table is exactly 2^N entries as the descriptor promises.
         */
        private fun writeLocalColourTable(frame: Quantized) {
            val entries = 1 shl frame.colourTableBits
            out.write(0x00)
            out.write(0x00)
            out.write(0x00)
            for (colour in frame.palette) {
                out.write((colour shr 16) and 0xFF)
                out.write((colour shr 8) and 0xFF)
                out.write(colour and 0xFF)
            }
            var written = frame.palette.size + 1
            while (written < entries) {
                out.write(0x00)
                out.write(0x00)
                out.write(0x00)
                written += 1
            }
        }

        private fun writeLzw(frame: Quantized) {
            out.write(frame.minCodeSize)

            // A fresh bit writer per frame: it owns the 255-byte sub-block buffer, and a reset
            // writer here cannot inherit half-written bits from an earlier frame.
            val bits = BitWriter(out)
            val clearCode = 1 shl frame.minCodeSize
            val endCode = clearCode + 1
            var nextCode = endCode + 1
            var codeSize = frame.minCodeSize + 1
            dictionary.reset()

            bits.write(clearCode, codeSize)
            var prefix = frame.indices[0].toInt() and 0xFF
            for (index in 1 until frame.indices.size) {
                val suffix = frame.indices[index].toInt() and 0xFF
                val key = (prefix shl 8) or suffix
                // A miss inserts the entry when the dictionary still has room, in the same probe.
                val known = dictionary.lookup(key, if (nextCode < MAX_CODE) nextCode else -1)
                if (known >= 0) {
                    prefix = known
                    continue
                }

                bits.write(prefix, codeSize)
                if (nextCode < MAX_CODE) {
                    nextCode += 1
                    // The decoder is exactly one dictionary entry behind the encoder: it adds an
                    // entry when it reads the *next* code. So the encoder may only widen after its
                    // next free slot is already past 2^codeSize, or the code that crosses the
                    // boundary is written with more bits than the decoder is still reading.
                    if (nextCode > (1 shl codeSize) && codeSize < MAX_CODE_BITS) codeSize += 1
                } else {
                    bits.write(clearCode, codeSize)
                    dictionary.reset()
                    nextCode = endCode + 1
                    codeSize = frame.minCodeSize + 1
                }
                prefix = suffix
            }
            bits.write(prefix, codeSize)
            bits.write(endCode, codeSize)
            bits.flush()
        }

        private fun writeShort(value: Int) {
            out.write(value and 0xFF)
            out.write((value shr 8) and 0xFF)
        }
    }

    // region quantisation

    /** One frame after palette mapping: the table bits, the mapped indices and alpha presence. */
    private class Quantized(
        val colourTableBits: Int,
        val minCodeSize: Int,
        val palette: IntArray,
        val indices: ByteArray,
        val hasTransparent: Boolean,
    )

    private fun centiseconds(durationMs: Int): Int {
        val raw = (durationMs.coerceAtLeast(0) / 10.0).roundToInt()
        // GIF's own rule: a delay under 2cs is played as 10cs. Keep a positive frame visible.
        val centis = if (raw > 0 && raw < 2) 2 else raw
        return centis.coerceIn(0, 0xFFFF)
    }

    /**
     * Maps composited ARGB frames onto a per-frame palette.
     *
     * Pictures with at most [maxColors] distinct opaque colours keep those colours exactly, and
     * the index buffer is filled during the same pass that discovers them. Larger pictures go
     * through a 5-bit-per-channel histogram and median cut: the bins make the pass linear in
     * pixels, while the cut still spends entries where the colours actually are.
     *
     * The histogram, palette and index buffers live on the instance so an animation reuses them:
     * the GIF path runs on a phone while the floating window is waiting for a tap to land.
     */
    private class Quantizer(private val maxColors: Int) {

        private val bins = IntArray(HIST_SIZE)
        private val sumR = IntArray(HIST_SIZE)
        private val sumG = IntArray(HIST_SIZE)
        private val sumB = IntArray(HIST_SIZE)
        private val binToPalette = ByteArray(HIST_SIZE)
        private var indices = ByteArray(0)

        /**
         * Exact-colour path: a primitive open-addressing table instead of `HashMap<Int, Int>`.
         * The LZW loop, the histogram and the index mapping all probe per pixel, and boxing the
         * key on every probe is what made a fill take seconds on a mid-range phone.
         */
        private val exactKeys = IntArray(EXACT_CAPACITY) { -1 }
        private val exactValues = IntArray(EXACT_CAPACITY)
        private val exactPalette = IntArray(MAX_PALETTE)
        private var exactSize = 0
        private var overflow = false
        private var hasTransparent = false

        /** Median-cut scratch, sized to the largest key set seen, reused frame to frame. */
        private var keysScratch = IntArray(0)
        private var meanScratch = IntArray(0)
        private var sortScratch = IntArray(0)
        private val sortCounts = IntArray(256)
        private val sortStarts = IntArray(256)

        fun quantize(pixels: IntArray): Quantized {
            exactKeys.fill(-1)
            exactSize = 0
            overflow = false
            hasTransparent = false

            val out = indexBuffer(pixels.size)
            if (scanExactColours(pixels, out)) {
                val palette = exactPalette.copyOf(exactSize)
                return quantified(palette, out)
            }

            val palette = quantiseWithMedianCut(pixels, out)
            return quantified(palette, out)
        }

        /**
         * Collects the exact opaque colours while writing their palette indices, returning false as
         * soon as a 256th colour proves the frame needs quantization. The partial index buffer is
         * then overwritten by the median-cut path.
         */
        private fun scanExactColours(pixels: IntArray, out: ByteArray): Boolean {
            var lastArgb = -1
            var lastIndex = 0
            for (i in pixels.indices) {
                val argb = pixels[i]
                if (argb == lastArgb) {
                    out[i] = lastIndex.toByte()
                    continue
                }
                if ((argb ushr 24) < GIF_ALPHA_THRESHOLD) {
                    hasTransparent = true
                    out[i] = TRANSPARENT_INDEX.toByte()
                    lastArgb = argb
                    lastIndex = TRANSPARENT_INDEX
                    continue
                }

                val key = argb and 0xFFFFFF
                val slot = exactSlot(key)
                if (exactKeys[slot] == -1) {
                    if (exactSize == maxColors) {
                        overflow = true
                        return false
                    }
                    exactKeys[slot] = key
                    // GIF index 0 is the transparent slot, so palette entry i is written as i + 1.
                    exactValues[slot] = exactSize + 1
                    exactPalette[exactSize] = key
                    exactSize += 1
                }
                val value = exactValues[slot]
                out[i] = value.toByte()
                lastArgb = argb
                lastIndex = value
            }
            return true
        }

        /** Histogram, median cut, then one pass mapping every pixel onto the cut palette. */
        private fun quantiseWithMedianCut(pixels: IntArray, out: ByteArray): IntArray {
            bins.fill(0)
            sumR.fill(0)
            sumG.fill(0)
            sumB.fill(0)
            // The exact-colour scan may have stopped before the first transparent pixel, so the
            // answer is computed again here.
            hasTransparent = false
            for (argb in pixels) {
                if ((argb ushr 24) < GIF_ALPHA_THRESHOLD) {
                    hasTransparent = true
                    continue
                }
                val bin = histogramBin(argb)
                bins[bin] += 1
                sumR[bin] += (argb shr 16) and 0xFF
                sumG[bin] += (argb shr 8) and 0xFF
                sumB[bin] += argb and 0xFF
            }

            val palette = medianCut()
            for (bin in bins.indices) {
                val count = bins[bin]
                if (count == 0) continue
                val r = sumR[bin] / count
                val g = sumG[bin] / count
                val b = sumB[bin] / count
                binToPalette[bin] = (nearest(palette, r, g, b) + 1).toByte()
            }

            var lastArgb = -1
            var lastIndex = 0
            for (i in pixels.indices) {
                val argb = pixels[i]
                if (argb == lastArgb) {
                    out[i] = lastIndex.toByte()
                    continue
                }
                val value = if ((argb ushr 24) < GIF_ALPHA_THRESHOLD) {
                    TRANSPARENT_INDEX
                } else {
                    binToPalette[histogramBin(argb)].toInt() and 0xFF
                }
                out[i] = value.toByte()
                lastArgb = argb
                lastIndex = value
            }
            return palette
        }

        private fun quantified(palette: IntArray, indices: ByteArray): Quantized {
            // The table must hold the transparent slot plus every palette colour, and GIF requires
            // an LZW minimum code size of at least 2 bits.
            var bits = 2
            while ((1 shl bits) < palette.size + 1) bits += 1
            // Use the conventional 8-bit minimum code size even for a small palette. Android's Skia
            // GIF decoder rejects the 2-4 bit values this encoder used first (ImageIO and Pillow
            // accept them), and 8-bit works everywhere; the larger code dictionary costs only
            // encoder memory.
            return Quantized(
                colourTableBits = bits,
                minCodeSize = 8,
                palette = palette,
                indices = indices,
                hasTransparent = hasTransparent,
            )
        }

        private fun indexBuffer(size: Int): ByteArray {
            if (indices.size != size) indices = ByteArray(size)
            return indices
        }

        /**
         * Returns the slot holding [key], or the first empty slot on its probe chain. The table can
         * never overflow: it is sized for twice [MAX_PALETTE] entries and insertion stops at the
         * 256th colour, when the frame moves to the histogram path.
         */
        private fun exactSlot(key: Int): Int {
            var slot = (key * HASH_GOLDEN ushr EXACT_HASH_SHIFT) and EXACT_MASK
            while (true) {
                val stored = exactKeys[slot]
                if (stored == key || stored == -1) return slot
                slot = (slot + 1) and EXACT_MASK
            }
        }

        /**
         * Median cut over the non-empty 5-bit histogram bins, returning at most [maxColors]
         * colours.
         *
         * Each box caches the means' channel ranges when it is created, so choosing the next box
         * to split is constant time per box; splitting uses a stable counting sort over the 256
         * possible channel means instead of `sortedBy`, which boxed every bin key and re-derived
         * all the channel means on every comparison.
         */
        private fun medianCut(): IntArray {
            var keyCount = 0
            for (bin in bins.indices) if (bins[bin] > 0) keyCount += 1
            if (keyCount == 0) return IntArray(0)

            if (keysScratch.size < keyCount) keysScratch = IntArray(keyCount)
            var at = 0
            var total = 0L
            for (bin in bins.indices) {
                val count = bins[bin]
                if (count == 0) continue
                keysScratch[at++] = bin
                total += count
            }
            if (meanScratch.size < keyCount) meanScratch = IntArray(keyCount)
            if (sortScratch.size < keyCount) sortScratch = IntArray(keyCount)

            val boxes = ArrayList<Box>(maxColors)
            boxes.add(boxOf(keysScratch.copyOf(keyCount), total))

            while (boxes.size < maxColors) {
                var pick = -1
                var pickRange = 0
                for (i in boxes.indices) {
                    val box = boxes[i]
                    if (box.size > 1 && box.range > pickRange) {
                        pick = i
                        pickRange = box.range
                    }
                }
                if (pick < 0) break

                val box = boxes.removeAt(pick)
                val channel = box.channel
                val channelSums = when (channel) {
                    0 -> sumR
                    1 -> sumG
                    else -> sumB
                }
                // Sort by the exact channel mean, not by its 5-bit bucket: keys in the same bucket
                // can still have different means (their other two channels differ), and the split
                // point has to land where the legacy boxed sort put it or the palette drifts.
                val means = meanScratch
                for (i in 0 until box.size) {
                    val key = box.keys[i]
                    means[i] = channelSums[key] / bins[key]
                }
                val counts = sortCounts
                for (value in 0 until 256) counts[value] = 0
                for (i in 0 until box.size) counts[means[i]] += 1
                var start = 0
                for (value in 0 until 256) {
                    sortStarts[value] = start
                    start += counts[value]
                }
                for (value in 0 until 256) counts[value] = sortStarts[value]
                val scratch = sortScratch
                for (i in 0 until box.size) {
                    // Counting sort with input order preserved: a stable sort in O(keys + 256).
                    scratch[counts[means[i]]++] = box.keys[i]
                }

                val half = box.total / 2
                var running = 0L
                var split = 1
                for (i in 0 until box.size) {
                    running += bins[scratch[i]]
                    if (running >= half) {
                        split = (i + 1).coerceIn(1, box.size - 1)
                        break
                    }
                }
                boxes.add(boxOf(scratch.copyOfRange(0, split), running))
                boxes.add(boxOf(scratch.copyOfRange(split, box.size), box.total - running))
            }

            val palette = IntArray(boxes.size)
            for (i in boxes.indices) {
                val box = boxes[i]
                var r = 0L
                var g = 0L
                var b = 0L
                var count = 0L
                for (key in box.keys) {
                    r += sumR[key]
                    g += sumG[key]
                    b += sumB[key]
                    count += bins[key]
                }
                val n = count.coerceAtLeast(1)
                palette[i] = (((r / n).toInt() and 0xFF) shl 16) or
                    (((g / n).toInt() and 0xFF) shl 8) or
                    ((b / n).toInt() and 0xFF)
            }
            return palette
        }

        /** A box of histogram keys with the channel ranges of its bins' mean colours cached. */
        private class Box(
            val keys: IntArray,
            val total: Long,
            val rMin: Int,
            val rMax: Int,
            val gMin: Int,
            val gMax: Int,
            val bMin: Int,
            val bMax: Int,
        ) {
            val size: Int get() = keys.size
            val range: Int get() = maxOf(rMax - rMin, gMax - gMin, bMax - bMin)
            val channel: Int
                get() {
                    val rr = rMax - rMin
                    val gg = gMax - gMin
                    val bb = bMax - bMin
                    return if (rr >= gg && rr >= bb) 0 else if (gg >= bb) 1 else 2
                }
        }

        private fun boxOf(keys: IntArray, total: Long): Box {
            var rMin = 255
            var rMax = 0
            var gMin = 255
            var gMax = 0
            var bMin = 255
            var bMax = 0
            for (key in keys) {
                // Keys come from the histogram, so the bin always has at least one pixel.
                val n = bins[key]
                val r = sumR[key] / n
                val g = sumG[key] / n
                val b = sumB[key] / n
                if (r < rMin) rMin = r
                if (r > rMax) rMax = r
                if (g < gMin) gMin = g
                if (g > gMax) gMax = g
                if (b < bMin) bMin = b
                if (b > bMax) bMax = b
            }
            return Box(keys, total, rMin, rMax, gMin, gMax, bMin, bMax)
        }

        private fun nearest(palette: IntArray, r: Int, g: Int, b: Int): Int {
            var best = 0
            var bestDistance = Int.MAX_VALUE
            for (i in palette.indices) {
                val colour = palette[i]
                val dr = r - ((colour shr 16) and 0xFF)
                val dg = g - ((colour shr 8) and 0xFF)
                val db = b - (colour and 0xFF)
                val distance = dr * dr + dg * dg + db * db
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = i
                    if (distance == 0) break
                }
            }
            return best
        }
    }

    // endregion

    /** The 5-bit-per-channel histogram bin of an ARGB colour, masks folded into three shifts. */
    private fun histogramBin(argb: Int): Int =
        ((argb and 0xF80000) shr 9) or ((argb and 0x00F800) shr 6) or ((argb and 0xF8) shr 3)

    /**
     * The LZW dictionary as two primitive arrays.
     *
     * At most 2^12 codes are live at once, so a 2^13-slot table stays below half full and a linear
     * probe almost always hits on the first try. `HashMap<Int, Int>` boxed both the key and the
     * value on every pixel and was the second-largest cost of a GIF fill after quantization.
     */
    private class LzwDictionary {
        private val keys = IntArray(LZW_CAPACITY) { -1 }
        private val values = IntArray(LZW_CAPACITY)

        fun reset() {
            keys.fill(-1)
        }

        /**
         * Returns the code stored for [key]. When [insert] is non-negative and the key is absent,
         * the entry is added under that code and -1 is returned: a miss needs one probe, not two.
         */
        fun lookup(key: Int, insert: Int): Int {
            var slot = (key * HASH_GOLDEN ushr LZW_HASH_SHIFT) and LZW_MASK
            while (true) {
                val stored = keys[slot]
                if (stored == key) return values[slot]
                if (stored == -1) {
                    if (insert >= 0) {
                        keys[slot] = key
                        values[slot] = insert
                    }
                    return -1
                }
                slot = (slot + 1) and LZW_MASK
            }
        }
    }

    /**
     * Packs variable-width codes LSB-first, as GIF's LZW stream requires, and emits the 255-byte
     * sub-blocks as they fill. The old writer buffered the whole frame's LZW data in a second
     * `ByteArrayOutputStream` and copied it out afterwards; nothing needs that copy.
     */
    private class BitWriter(private val out: ByteArrayOutputStream) {
        private val block = ByteArray(MAX_SUB_BLOCK)
        private var blockSize = 0
        private var buffer = 0
        private var bits = 0

        fun write(code: Int, size: Int) {
            buffer = buffer or (code shl bits)
            bits += size
            while (bits >= 8) {
                block[blockSize++] = (buffer and 0xFF).toByte()
                if (blockSize == MAX_SUB_BLOCK) flushBlock()
                buffer = buffer ushr 8
                bits -= 8
            }
        }

        fun flush() {
            if (bits > 0) {
                block[blockSize++] = (buffer and 0xFF).toByte()
                buffer = 0
                bits = 0
                if (blockSize == MAX_SUB_BLOCK) flushBlock()
            }
            flushBlock()
            out.write(0x00)
        }

        private fun flushBlock() {
            if (blockSize == 0) return
            out.write(blockSize)
            out.write(block, 0, blockSize)
            blockSize = 0
        }
    }
}

/** GIF has binary transparency; anything below this is the transparent index. */
internal const val GIF_ALPHA_THRESHOLD = 128

/** 255 opaque colours + the transparent index. */
private const val MAX_PALETTE = 255

private const val TRANSPARENT_INDEX = 0
private const val TRANSPARENT_FLAG = 0x01
/** Leave the frame on the canvas: what a delta chain needs the frame before it to do. */
private const val DISPOSAL_NONE = 1 shl 2

/** Restore the frame's rectangle to the background before the next frame is drawn. */
private const val DISPOSAL_RESTORE = 2 shl 2

private const val MAX_SUB_BLOCK = 255
private const val MAX_CODE_BITS = 12
private const val MAX_CODE = 1 shl MAX_CODE_BITS
private const val TRAILER = 0x3B

/** 5 bits per channel: the histogram is 32 x 32 x 32 bins. */
private const val HIST_SIZE = 1 shl 15

/** Twice the largest exact palette, so the open-addressing table stays below half full. */
private const val EXACT_CAPACITY = 512
private const val EXACT_MASK = EXACT_CAPACITY - 1
private const val EXACT_HASH_SHIFT = 23

/** 2^13 slots for at most 2^12 live LZW codes. */
private const val LZW_CAPACITY = 1 shl 13
private const val LZW_MASK = LZW_CAPACITY - 1
private const val LZW_HASH_SHIFT = 19

/** The golden-ratio odd multiplier, for hash spreading; overflow of the Int product is intended. */
private const val HASH_GOLDEN = -1640531527

// I have nothing but my burger and I want nothing more