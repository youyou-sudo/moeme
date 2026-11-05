package com.moemo.app.media.ocr

/**
 * The detector box decoder as it was before the bitmap rewrite, kept verbatim as the specification
 * the rewrite is compared against.
 *
 * Two boolean arrays, a linear-index stack split with `%` and `/`, and boxes discovered in scan
 * order. Nothing calls it in the app; the equivalence test pinning the rewrite and the benchmark
 * that measures the rewrite both read it, which is the only way to state "same answer, cheaper" as
 * something a build can check.
 */
internal object ReferenceDetBoxDecoder {

    fun decode(
        pred: FloatArray,
        width: Int,
        height: Int,
        originalWidth: Int,
        originalHeight: Int,
        params: DetBoxDecoder.Params = DetBoxDecoder.Params(),
    ): List<DetBoxDecoder.Box> {
        val scaleX = originalWidth.toFloat() / width
        val scaleY = originalHeight.toFloat() / height
        val foreground = BooleanArray(width * height) { pred[it] > params.threshold }
        val visited = BooleanArray(width * height)
        val stack = IntArray(width * height)
        val boxes = ArrayList<DetBoxDecoder.Box>()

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

            boxes += DetBoxDecoder.Box(left, top, right, bottom)
        }

        boxes.sortWith(compareBy({ it.top }, { it.left }))
        return boxes
    }

    private const val MIN_PIXELS = 3f
}
