package com.moemo.app.media.ocr

/**
 * Turns the probability map produced by the DB text detector into text-line boxes.
 *
 * The reference implementation lets OpenCV find contours, fit a rotated rectangle and offset the
 * polygon ("unclip"). Sticker text is drawn horizontally, so this keeps the parts that matter —
 * binarise, group connected pixels into one region per text line, score it, expand it — and fits an
 * axis-aligned box instead. The result is equivalent for upright text and needs no native vision
 * library.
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
     * @param pred flattened probability map, shape `[1, 1, height, width]`
     * @param originalWidth/height the coordinate space the returned boxes are expressed in
     */
    fun decode(
        pred: FloatArray,
        shape: LongArray,
        originalWidth: Int,
        originalHeight: Int,
        params: Params = Params(),
    ): List<Box> {
        require(shape.size >= 4) { "unexpected detection output shape: ${shape.toList()}" }
        val height = shape[2].toInt()
        val width = shape[3].toInt()
        require(width > 0 && height > 0 && pred.size >= width * height) {
            "invalid detection output: shape=${shape.toList()} size=${pred.size}"
        }

        val scaleX = originalWidth.toFloat() / width
        val scaleY = originalHeight.toFloat() / height
        val foreground = BooleanArray(width * height) { pred[it] > params.threshold }
        val visited = BooleanArray(width * height)
        val stack = IntArray(width * height)
        val boxes = ArrayList<Box>()

        for (start in 0 until width * height) {
            if (!foreground[start] || visited[start]) continue

            var stackSize = 0
            stack[stackSize++] = start
            visited[start] = true

            var minX = width
            var minY = height
            var maxX = -1
            var maxY = -1
            var count = 0
            var probabilitySum = 0f

            while (stackSize > 0) {
                val index = stack[--stackSize]
                val x = index % width
                val y = index / width
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                count++
                probabilitySum += pred[index]

                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= height) continue
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = x + dx
                        if (nx < 0 || nx >= width) continue
                        val neighbour = ny * width + nx
                        if (foreground[neighbour] && !visited[neighbour]) {
                            visited[neighbour] = true
                            stack[stackSize++] = neighbour
                        }
                    }
                }
            }

            if (boxes.size >= params.maxCandidates) break

            val boxWidth = (maxX - minX + 1).toFloat()
            val boxHeight = (maxY - minY + 1).toFloat()
            if (minOf(boxWidth, boxHeight) < params.minSizeBeforeUnclip) continue
            if (probabilitySum / count < params.boxThreshold) continue

            // Approximates DB's unclip: offset outward by area * ratio / perimeter. The detector
            // predicts a shrunk region per line, so this grows it back over the glyph edges.
            val offset = (boxWidth * boxHeight * params.unclipRatio) / (2f * (boxWidth + boxHeight))
            val left = ((minX - offset) * scaleX).coerceIn(0f, originalWidth.toFloat())
            val top = ((minY - offset) * scaleY).coerceIn(0f, originalHeight.toFloat())
            val right = ((maxX + 1 + offset) * scaleX).coerceIn(0f, originalWidth.toFloat())
            val bottom = ((maxY + 1 + offset) * scaleY).coerceIn(0f, originalHeight.toFloat())

            val scaledMinSide = minOf(params.minSizeAfterUnclip * scaleX, params.minSizeAfterUnclip * scaleY)
            if (right - left < scaledMinSide || bottom - top < scaledMinSide) continue
            if (right - left <= MIN_PIXELS || bottom - top <= MIN_PIXELS) continue

            boxes += Box(left, top, right, bottom)
        }

        boxes.sortWith(compareBy({ it.top }, { it.left }))
        return boxes
    }

    private const val MIN_PIXELS = 3f
}
