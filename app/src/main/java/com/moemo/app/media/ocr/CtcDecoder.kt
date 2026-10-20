package com.moemo.app.media.ocr

/**
 * Greedy CTC decoder for PaddleOCR's recognition output, mirroring the reference `CTCLabelDecode`:
 * class 0 is the blank token, repeated tokens collapse, and class index `i` maps to
 * `characters[i - 1]`.
 *
 * The output tensor is flattened `[batch, timeSteps, classes]` row-major.
 */
object CtcDecoder {

    private const val BLANK = 0

    data class Line(val text: String, val confidence: Float)

    fun decode(output: FloatArray, shape: LongArray, characters: List<String>): List<Line> {
        require(shape.size >= 3) { "unexpected recognition output shape: ${shape.toList()}" }
        val batch = shape[0].toInt()
        val steps = shape[1].toInt()
        val classes = shape[2].toInt()
        require(batch >= 0 && steps >= 0 && classes > 0) { "invalid recognition output shape: ${shape.toList()}" }

        val lines = ArrayList<Line>(batch)
        for (b in 0 until batch) {
            val base = b * steps * classes
            val text = StringBuilder()
            var previous = -1
            var confidenceSum = 0f
            var kept = 0

            for (t in 0 until steps) {
                val offset = base + t * classes
                var bestIndex = 0
                var bestValue = output[offset]
                for (c in 1 until classes) {
                    val value = output[offset + c]
                    if (value > bestValue) {
                        bestValue = value
                        bestIndex = c
                    }
                }

                if (bestIndex != BLANK && bestIndex != previous) {
                    val characterIndex = bestIndex - 1
                    if (characterIndex in characters.indices) {
                        text.append(characters[characterIndex])
                        confidenceSum += bestValue
                        kept++
                    }
                }
                previous = bestIndex
            }

            lines += Line(text.toString(), if (kept > 0) confidenceSum / kept else 0f)
        }
        return lines
    }
}
