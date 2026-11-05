package com.moemo.app.media.ocr

/**
 * Turns the probability map produced by the DB text detector into text-line boxes.
 *
 * The reference implementation lets OpenCV find contours, fit a rotated rectangle and offset the
 * polygon ("unclip"). Sticker text is drawn horizontally, so this keeps the parts that matter —
 * binarise, group connected pixels into one region per text line, score it, expand it — and fits an
 * axis-aligned box instead. The result is equivalent for upright text and needs no native vision
 * library.
 *
 * ## Why the data is laid out the way it is
 *
 * A 960x960 detector output is 921,600 values, and the flood fill below touches each of them once
 * with nine neighbour probes. Anything per pixel that is not a primitive is paid 921,600 times, so
 * the layout of the data *is* the optimisation:
 *
 * - **One bitmap, not two boolean arrays.** The old version allocated `foreground` and `visited` as
 *   `BooleanArray(width * height)` — 1.8 MB of fresh objects per recognised image, in an app that
 *   imports images in batches. Here a single `LongArray` holds one bit per pixel, border ring
 *   included, and a pixel is marked "taken" by clearing its own bit: a bit has one meaning ("not
 *   yet claimed"), so there is nothing for a second array to say.
 * - **A padded bitmap instead of bounds checks.** The bitmap has a ring of zeroes around the map, so
 *   the eight neighbours of any pixel are `base + dy * stride + dx` with no comparison against
 *   `width`/`height` per probe. The ring is what makes the inner loop branch-free.
 * - **Coordinates are packed, not divided.** `%` and `/` were on the hot path before, because the
 *   stack held linear indices and every popped pixel had to be split into `x` and `y`. The stack
 *   holds `x shl 16 | y` — shifts instead of integer division — and the padded bit index comes back
 *   from `x` and `y` by multiplication.
 * - **The scratch outlives the call.** [Workspace] carries the bitmap, the stack and the output
 *   columns from one decode to the next, so a second image allocates only the boxes it finds. On
 *   the JVM there is no stack allocation to spend instead; a reused primitive buffer is the same
 *   idea with the lifetime made explicit.
 *
 * [Box] is still a small object because it crosses the module boundary into the recogniser. The
 * columns behind it stay primitive arrays until the end ([Workspace.left] and friends), because a
 * box is what a caller reads, not what the loop computes.
 */
object DetBoxDecoder {

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    data class Params(
        val threshold: Float = 0.3f,
        val boxThreshold: Float = 0.6f,
        val unclipRatio: Float = 1.5f,
        val minSizeBeforeUnclip: Float = 3f,
        val minSizeAfterUnclip: Float = 5f,
        val maxCandidates: Int = 1000,
    )

    /**
     * Scratch for [decode], reused across images.
     *
     * Not thread-safe: the decode it is passed to writes it. The OCR pass recognises one image at a
     * time, so one workspace per decoder — or one per worker thread — is enough;
     * [PaddleOcrEngine] keeps one per worker thread for exactly that reason.
     */
    class Workspace internal constructor() {

        internal var bits = LongArray(0)

        /** Flood-fill stack of packed `x shl 16 | y`. Grows by doubling; never shrinks. */
        internal var stack = IntArray(0)
        internal var stackSize = 0

        private var boxCount = 0
        internal var left = FloatArray(0)
        internal var top = FloatArray(0)
        internal var right = FloatArray(0)
        internal var bottom = FloatArray(0)

        internal fun reset(bitsCount: Int) {
            if (bits.size < bitsCount) bits = LongArray(bitsCount) else bits.fill(0L)
            if (stack.size < INLINE_STACK_CAPACITY) stack = IntArray(INLINE_STACK_CAPACITY)
            stackSize = 0
            boxCount = 0
        }

        internal fun pushStack(value: Int) {
            if (stackSize == stack.size) stack = stack.copyOf(stackSize shl 1)
            stack[stackSize++] = value
        }

        internal fun addBox(addLeft: Float, addTop: Float, addRight: Float, addBottom: Float) {
            if (boxCount == left.size) {
                val capacity = if (left.isEmpty()) INLINE_BOX_CAPACITY else left.size shl 1
                left = left.copyOf(capacity)
                top = top.copyOf(capacity)
                right = right.copyOf(capacity)
                bottom = bottom.copyOf(capacity)
            }
            left[boxCount] = addLeft
            top[boxCount] = addTop
            right[boxCount] = addRight
            bottom[boxCount] = addBottom
            boxCount += 1
        }

        /**
         * [boxCount] boxes in reading order, materialised once.
         *
         * A stable insertion sort on index keys rather than `sortWith(compareBy(...))`: the boxes
         * arrive almost sorted (the scan is row-major), the count is a handful, and this keeps the
         * order the previous comparator produced — equal tops compare by left, ties keep discovery
         * order.
         */
        internal fun boxes(): List<Box> {
            if (boxCount == 0) return emptyList()
            if (order.size < boxCount) order = IntArray(boxCount)
            val index = order
            for (i in 0 until boxCount) index[i] = i
            for (i in 1 until boxCount) {
                val current = index[i]
                var j = i - 1
                while (j >= 0 && compareBoxes(index[j], current) > 0) {
                    index[j + 1] = index[j]
                    j -= 1
                }
                index[j + 1] = current
            }
            return List(boxCount) { position ->
                val i = index[position]
                Box(left[i], top[i], right[i], bottom[i])
            }
        }

        private fun compareBoxes(a: Int, b: Int): Int {
            val byTop = java.lang.Float.compare(top[a], top[b])
            return if (byTop != 0) byTop else java.lang.Float.compare(left[a], left[b])
        }

        private var order = IntArray(0)
    }

    /**
     * @param pred flattened probability map, shape `[1, 1, height, width]`
     * @param originalWidth/height the coordinate space the returned boxes are expressed in
     */
    fun decode(
        pred: FloatArray,
        shape: LongArray,
        originalWidth: Int,
        originalHeight: Int,
        params: Params = Params(),
    ): List<Box> = decode(pred, shape, originalWidth, originalHeight, params, Workspace())

    /** [decode] with caller-owned scratch and default [Params]. */
    fun decode(
        pred: FloatArray,
        shape: LongArray,
        originalWidth: Int,
        originalHeight: Int,
        workspace: Workspace,
    ): List<Box> = decode(pred, shape, originalWidth, originalHeight, Params(), workspace)

    /** [decode] with caller-owned scratch; same result, no per-image allocation. */
    fun decode(
        pred: FloatArray,
        shape: LongArray,
        originalWidth: Int,
        originalHeight: Int,
        params: Params,
        workspace: Workspace,
    ): List<Box> {
        require(shape.size >= 4) { "unexpected detection output shape: ${shape.toList()}" }
        val height = shape[2].toInt()
        val width = shape[3].toInt()
        require(width > 0 && height > 0 && pred.size >= width * height) {
            "invalid detection output: shape=${shape.toList()} size=${pred.size}"
        }
        require(width < PACK_LIMIT && height < PACK_LIMIT) {
            "detection output ${width}x$height is too large to index with a packed coordinate"
        }

        val scaleX = originalWidth.toFloat() / width
        val scaleY = originalHeight.toFloat() / height
        val threshold = params.threshold

        // Padded bitmap: one extra row and column on each side, all zero. A neighbour probe inside
        // the fill is then index arithmetic and a bit test, with no bounds comparison at all.
        val stride = width + 2
        val words = (stride * (height + 2) + 63) ushr 6
        workspace.reset(words)
        val foreground = workspace.bits
        var source = 0
        for (y in 1..height) {
            var bit = y * stride + 1
            val end = bit + width
            while (bit < end) {
                if (pred[source] > threshold) {
                    val at = bit ushr 6
                    foreground[at] = foreground[at] or (1L shl (bit and 63))
                }
                bit += 1
                source += 1
            }
        }

        var accepted = 0
        var wordIndex = 0
        scan@ while (wordIndex < words) {
            var word = foreground[wordIndex]
            while (word != 0L) {
                val bitIndex = (wordIndex shl 6) + java.lang.Long.numberOfTrailingZeros(word)
                word = word and (word - 1)
                // A region claimed earlier in this word cleared its pixels; the local copy of the
                // word still lists them, so ask the bitmap instead of trusting the copy.
                if ((foreground[bitIndex ushr 6] ushr (bitIndex and 63)) and 1L == 0L) continue

                // One division per region rather than per pixel: a seed is the only index that
                // arrives as a linear offset. The bitmap's ring guarantees x and y are >= 1.
                val seedY = bitIndex / stride
                val seedX = bitIndex - seedY * stride
                foreground[bitIndex ushr 6] =
                    foreground[bitIndex ushr 6] and (1L shl (bitIndex and 63)).inv()
                workspace.stackSize = 0
                workspace.pushStack((seedX shl 16) or seedY)

                var minX = seedX - 1
                var maxX = seedX - 1
                var minY = seedY - 1
                var maxY = seedY - 1
                var count = 0
                var probabilitySum = 0f

                while (workspace.stackSize > 0) {
                    val packed = workspace.stack[--workspace.stackSize]
                    val x = packed ushr 16
                    val y = packed and PACK_MASK
                    val px = x - 1
                    val py = y - 1
                    if (px < minX) minX = px
                    if (px > maxX) maxX = px
                    if (py < minY) minY = py
                    if (py > maxY) maxY = py
                    count++
                    probabilitySum += pred[py * width + px]

                    val base = y * stride + x
                    val above = base - stride
                    val below = base + stride
                    // All eight probes, in one place. The ring is what keeps them inside the
                    // bitmap, and a claimed neighbour is marked by clearing its bit.
                    claim(foreground, workspace, above - 1, x - 1, y - 1)
                    claim(foreground, workspace, above, x, y - 1)
                    claim(foreground, workspace, above + 1, x + 1, y - 1)
                    claim(foreground, workspace, base - 1, x - 1, y)
                    claim(foreground, workspace, base + 1, x + 1, y)
                    claim(foreground, workspace, below - 1, x - 1, y + 1)
                    claim(foreground, workspace, below, x, y + 1)
                    claim(foreground, workspace, below + 1, x + 1, y + 1)
                }

                if (accepted >= params.maxCandidates) break@scan

                val boxWidth = (maxX - minX + 1).toFloat()
                val boxHeight = (maxY - minY + 1).toFloat()
                if (minOf(boxWidth, boxHeight) < params.minSizeBeforeUnclip) continue
                if (probabilitySum / count < params.boxThreshold) continue

                // Approximates DB's unclip: offset outward by area * ratio / perimeter. The
                // detector predicts a shrunk region per line, so this grows it back over the glyph
                // edges.
                val offset = (boxWidth * boxHeight * params.unclipRatio) / (2f * (boxWidth + boxHeight))
                val left = ((minX - offset) * scaleX).coerceIn(0f, originalWidth.toFloat())
                val top = ((minY - offset) * scaleY).coerceIn(0f, originalHeight.toFloat())
                val right = ((maxX + 1 + offset) * scaleX).coerceIn(0f, originalWidth.toFloat())
                val bottom = ((maxY + 1 + offset) * scaleY).coerceIn(0f, originalHeight.toFloat())

                val scaledMinSide = minOf(
                    params.minSizeAfterUnclip * scaleX,
                    params.minSizeAfterUnclip * scaleY,
                )
                if (right - left < scaledMinSide || bottom - top < scaledMinSide) continue
                if (right - left <= MIN_PIXELS || bottom - top <= MIN_PIXELS) continue

                workspace.addBox(left, top, right, bottom)
                accepted += 1
            }
            wordIndex += 1
        }

        return workspace.boxes()
    }

    /**
     * Claims the pixel at padded [bitIndex] for the current region and pushes it, when it is
     * foreground. Returns whether it was.
     *
     * The [x]/[y] are the padded coordinates of that bit, carried so the pushed entry needs no
     * re-derivation.
     */
    private fun claim(
        foreground: LongArray,
        workspace: Workspace,
        bitIndex: Int,
        x: Int,
        y: Int,
    ): Boolean {
        val at = bitIndex ushr 6
        val mask = 1L shl (bitIndex and 63)
        if (foreground[at] and mask == 0L) return false
        foreground[at] = foreground[at] and mask.inv()
        workspace.pushStack((x shl 16) or y)
        return true
    }

    /**
     * A packed coordinate is `x shl 16 | y`, so neither side may reach 65,536. The detector caps its
     * input at 960px ([PaddleOcrEngine]); this is a guard, not a case the app can reach.
     */
    private const val PACK_LIMIT = 1 shl 16
    private const val PACK_MASK = 0xFFFF
    private const val MIN_PIXELS = 3f
    private const val INLINE_STACK_CAPACITY = 64
    private const val INLINE_BOX_CAPACITY = 8
}

// I have nothing but my burger and I want nothing more
