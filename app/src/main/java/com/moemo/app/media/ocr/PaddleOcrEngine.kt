package com.moemo.app.media.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * PaddleOCR (PP-OCR mobile) inference on top of ONNX Runtime. Runs the DB text detector and the
 * CRNN recogniser that PaddleOCR ships for Android.
 *
 * Channel order follows the official Android SDK and the models' `inference.yml`: the detector is
 * fed BGR, the recogniser RGB. Detector output is decoded to upright boxes by [DetBoxDecoder] and
 * each box is cropped and recognised with [CtcDecoder].
 */
class PaddleOcrEngine private constructor(
    private val environment: OrtEnvironment,
    private val detSession: OrtSession,
    private val recSession: OrtSession,
    private val detInputName: String,
    private val recInputName: String,
    private val detOutputName: String,
    private val recOutputName: String,
    private val characters: List<String>,
) : OcrEngine {

    override val available: Boolean get() = true

    /**
     * One decoder scratch per worker thread: [DetBoxDecoder.decode] reuses its bitmap and stack, and
     * the OCR pass runs on [Dispatchers.Default], whose threads are a small reused pool.
     */
    private val detWorkspaces: ThreadLocal<DetBoxDecoder.Workspace> =
        object : ThreadLocal<DetBoxDecoder.Workspace>() {
            override fun initialValue(): DetBoxDecoder.Workspace = DetBoxDecoder.Workspace()
        }

    override suspend fun recognize(file: File): String? = withContext(Dispatchers.Default) {
        val bitmap = decode(file) ?: return@withContext null
        try {
            val boxes = detect(bitmap)
            if (boxes.isEmpty()) return@withContext ""

            val text = StringBuilder()
            for (box in boxes) {
                val line = recognizeBox(bitmap, box)
                if (line.isNotBlank()) {
                    if (text.isNotEmpty()) text.append('\n')
                    text.append(line.trim())
                }
            }
            text.toString()
        } catch (t: Throwable) {
            Log.w(TAG, "OCR failed for ${file.name}", t)
            null
        } finally {
            bitmap.recycle()
        }
    }

    override fun close() {
        runCatching { detSession.close() }
        runCatching { recSession.close() }
    }

    /** Decodes the image, subsampling large photos so detection stays cheap. */
    private fun decode(file: File): Bitmap? {
        if (!file.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, MAX_DECODE_SIDE)
        }
        return runCatching { BitmapFactory.decodeFile(file.path, options) }.getOrNull()
    }

    private fun detect(bitmap: Bitmap): List<DetBoxDecoder.Box> {
        val input = detInputSize(bitmap.width, bitmap.height)
        val scaled = if (input.width != bitmap.width || input.height != bitmap.height) {
            Bitmap.createScaledBitmap(bitmap, input.width, input.height, true)
        } else {
            null
        }
        val source = scaled ?: bitmap
        try {
            val data = toChw(source, rgb = false, mean = DET_MEAN, std = DET_STD)
            val (output, shape) = run(
                session = detSession,
                inputName = detInputName,
                outputName = detOutputName,
                data = data,
                shape = longArrayOf(1, 3, source.height.toLong(), source.width.toLong()),
            )
            return DetBoxDecoder.decode(
                output,
                shape,
                bitmap.width,
                bitmap.height,
                detWorkspaces.get(),
            )
        } finally {
            scaled?.recycle()
        }
    }

    private fun recognizeBox(bitmap: Bitmap, box: DetBoxDecoder.Box): String {
        val left = floor(box.left).toInt().coerceIn(0, bitmap.width - 1)
        val top = floor(box.top).toInt().coerceIn(0, bitmap.height - 1)
        val right = ceil(box.right).toInt().coerceIn(left + 1, bitmap.width)
        val bottom = ceil(box.bottom).toInt().coerceIn(top + 1, bitmap.height)

        val rawCrop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        // A tall region is likely stacked text; the recogniser reads left-to-right, so turn it.
        val crop = if (rawCrop.height >= rawCrop.width * VERTICAL_CROP_RATIO) {
            rotateCounterClockwise(rawCrop)
        } else {
            rawCrop
        }
        try {
            val targetWidth = max(ceil(REC_HEIGHT * crop.width.toDouble() / crop.height).toInt(), 1)
                .coerceAtMost(REC_MAX_WIDTH)
            val resized = if (targetWidth != crop.width) {
                Bitmap.createScaledBitmap(crop, targetWidth, REC_HEIGHT, true)
            } else {
                crop
            }
            try {
                val data = toChw(resized, rgb = true, mean = REC_MEAN, std = REC_STD)
                val (output, shape) = run(
                    session = recSession,
                    inputName = recInputName,
                    outputName = recOutputName,
                    data = data,
                    shape = longArrayOf(1, 3, REC_HEIGHT.toLong(), resized.width.toLong()),
                )
                return CtcDecoder.decode(output, shape, characters).firstOrNull()?.text.orEmpty()
            } finally {
                if (resized !== crop) resized.recycle()
            }
        } finally {
            crop.recycle()
            if (crop !== rawCrop) rawCrop.recycle()
        }
    }

    private fun rotateCounterClockwise(source: Bitmap): Bitmap {
        val matrix = android.graphics.Matrix().apply { postRotate(-90f) }
        val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        return rotated
    }

    /**
     * Normalises a bitmap into a `[3, height, width]` CHW float tensor. [rgb] selects the channel
     * order; mean/std are applied per output channel.
     */
    private fun toChw(bitmap: Bitmap, rgb: Boolean, mean: FloatArray, std: FloatArray): FloatArray {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val plane = width * height
        val data = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val pixel = pixels[i]
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            val c0 = if (rgb) r else b
            val c2 = if (rgb) b else r
            data[i] = (c0 / 255f - mean[0]) / std[0]
            data[plane + i] = (g / 255f - mean[1]) / std[1]
            data[2 * plane + i] = (c2 / 255f - mean[2]) / std[2]
        }
        return data
    }

    private fun run(
        session: OrtSession,
        inputName: String,
        outputName: String,
        data: FloatArray,
        shape: LongArray,
    ): Pair<FloatArray, LongArray> {
        val tensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), shape)
        val result = try {
            session.run(mapOf(inputName to tensor))
        } finally {
            tensor.close()
        }
        try {
            val value = result.get(outputName).orElse(null)
                ?: error("missing output '$outputName'")
            val outputTensor = value as? OnnxTensor
                ?: error("output '$outputName' is not a tensor")
            val buffer = outputTensor.floatBuffer.duplicate().apply { rewind() }
            val values = FloatArray(buffer.remaining())
            buffer.get(values)
            return values to outputTensor.info.shape
        } finally {
            result.close()
        }
    }

    private fun detInputSize(width: Int, height: Int): Size {
        val shortest = min(width, height).coerceAtLeast(1)
        var ratio = if (shortest < DET_MIN_SIDE) DET_MIN_SIDE.toDouble() / shortest else 1.0
        var newWidth = (width * ratio).toInt()
        var newHeight = (height * ratio).toInt()
        val longest = max(newWidth, newHeight)
        if (longest > DET_MAX_SIDE) {
            ratio *= DET_MAX_SIDE.toDouble() / longest
            newWidth = (width * ratio).toInt()
            newHeight = (height * ratio).toInt()
        }
        return Size(
            width = multipleOf32(newWidth),
            height = multipleOf32(newHeight),
        )
    }

    private fun multipleOf32(value: Int): Int = max(Math.round(value / 32.0).toInt() * 32, 32)

    private fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
        var size = 1
        while (max(width, height) / (size * 2) >= maxSide) size *= 2
        return size
    }

    private data class Size(val width: Int, val height: Int)

    companion object {
        private const val TAG = "PaddleOcr"

        /** Longest side kept when decoding, so detection cost stays bounded on large photos. */
        const val MAX_DECODE_SIDE = 1280

        private const val DET_MIN_SIDE = 64
        private const val DET_MAX_SIDE = 960
        private const val REC_HEIGHT = 48
        private const val REC_MAX_WIDTH = 3200

        /** Above this height/width ratio a crop is treated as vertical text and rotated. */
        private const val VERTICAL_CROP_RATIO = 1.5f

        private val DET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val DET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        private val REC_MEAN = floatArrayOf(0.5f, 0.5f, 0.5f)
        private val REC_STD = floatArrayOf(0.5f, 0.5f, 0.5f)

        internal fun create(
            environment: OrtEnvironment,
            detSession: OrtSession,
            recSession: OrtSession,
            characters: List<String>,
        ): PaddleOcrEngine = PaddleOcrEngine(
            environment = environment,
            detSession = detSession,
            recSession = recSession,
            detInputName = detSession.inputNames.iterator().next(),
            recInputName = recSession.inputNames.iterator().next(),
            detOutputName = detSession.outputNames.iterator().next(),
            recOutputName = recSession.outputNames.iterator().next(),
            characters = characters,
        )
    }
}
