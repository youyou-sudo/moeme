package dev.moemo.overlay

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * High-speed parallel frame extractor from a local MP4 video using Android's built-in
 * [MediaMetadataRetriever] with GifNom-compatible frame planning:
 * - Duration-based frame count (`ceil(durationCs * fps / 100)`)
 * - Cumulative pixel budget scaling (`min(1, edge / max(w, h), sqrt(budget / (w * h * frames)))`)
 * - Exact centisecond frame delays (`(round((i+1)*len/n) - round(i*len/n)) * 10`, min 20ms)
 * - Parallel worker threads (up to 4 contiguous GOP chunks) writing raw RGBA8888 chunks directly
 *   (zero PNG zlib encode/decode overhead).
 */
object VideoFrameExtractor {
    private data class WorkerChunkResult(
        val fileName: String,
        val delays: List<Int>,
        val error: Throwable? = null,
    )

    @JvmStatic
    fun extractFrames(
        videoPath: String,
        outDir: String,
        maxSide: Int,
        maxFrames: Int,
        targetFps: Int,
    ): String {
        val dir = File(outDir)
        dir.mkdirs()

        val durationMs: Long
        val rawW: Int
        val rawH: Int
        val sourceFps: Double

        val probe = MediaMetadataRetriever()
        try {
            probe.setDataSource(videoPath)
            durationMs = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(100L)
                ?: 2000L
            val metaW = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()
                ?.coerceAtLeast(1)
                ?: 480
            val metaH = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()
                ?.coerceAtLeast(1)
                ?: 480
            val rotation = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()
                ?: 0
            if (rotation == 90 || rotation == 270) {
                rawW = metaH
                rawH = metaW
            } else {
                rawW = metaW
                rawH = metaH
            }
            sourceFps = detectSourceFps(probe, durationMs)
        } finally {
            runCatching { probe.release() }
        }

        val durationCs = max(2L, (durationMs / 10.0).roundToLong())
        val isMaxPreset = targetFps <= 0
        val effectiveFps: Double = if (isMaxPreset) {
            sourceFps.coerceIn(1.0, 50.0)
        } else {
            targetFps.toDouble().coerceIn(4.0, 50.0)
        }

        // GifNom profile edge + cumulative pixel budget
        val edge: Double = when {
            isMaxPreset -> if (maxSide > 0) maxSide.toDouble() else Double.POSITIVE_INFINITY
            targetFps <= 7 -> if (durationCs > 600L) 180.0 else 240.0
            targetFps <= 10 -> if (durationCs > 600L) 240.0 else 320.0
            targetFps <= 15 -> 640.0
            else -> maxSide.coerceIn(120, 1280).toDouble()
        }
        val pixelBudget: Double = when {
            isMaxPreset -> 148_000_000.0
            targetFps <= 7 -> 12_000_000.0
            targetFps <= 10 -> 35_000_000.0
            targetFps <= 15 -> 38_000_000.0
            else -> 38_000_000.0
        }

        val clampedMaxFrames = maxFrames.coerceIn(2, 600)
        val minFrames = if (durationCs >= 4L) 2 else 1
        val desiredCount = ceil(durationCs.toDouble() * effectiveFps / 100.0)
            .toInt()
            .coerceIn(minFrames, clampedMaxFrames)

        val maxDim = max(rawW, rawH).toDouble()
        val edgeScale = if (edge.isInfinite()) 1.0 else (edge / maxDim)
        val totalRawPixels = rawW.toDouble() * rawH.toDouble() * desiredCount.toDouble()
        val budgetScale = if (totalRawPixels > 0.0) sqrt(pixelBudget / totalRawPixels) else 1.0
        val scale = min(1.0, min(edgeScale, budgetScale))
        val dstW = max(2, (rawW * scale).roundToInt())
        val dstH = max(2, (rawH * scale).roundToInt())

        // Parallel extraction across up to 4 workers (contiguous ranges for GOP locality)
        val workerCount = when {
            desiredCount >= 16 -> 4
            desiredCount >= 8 -> 2
            else -> 1
        }

        var results = runExtractionWorkers(
            videoPath = videoPath,
            dir = dir,
            desiredCount = desiredCount,
            durationMs = durationMs,
            durationCs = durationCs,
            dstW = dstW,
            dstH = dstH,
            workerCount = workerCount,
        )

        // Fallback to single worker if parallel codec instances failed on a constrained device
        if (workerCount > 1 && results.any { it.error != null }) {
            dir.listFiles()?.forEach { runCatching { it.delete() } }
            results = runExtractionWorkers(
                videoPath = videoPath,
                dir = dir,
                desiredCount = desiredCount,
                durationMs = durationMs,
                durationCs = durationCs,
                dstW = dstW,
                dstH = dstH,
                workerCount = 1,
            )
        }

        val delaysMs = JSONArray()
        val rgbaChunks = JSONArray()
        var written = 0
        var totalDelayMs = 0L

        for (r in results) {
            if (r.delays.isNotEmpty()) {
                rgbaChunks.put(r.fileName)
                for (d in r.delays) {
                    delaysMs.put(d)
                    totalDelayMs += d
                    written += 1
                }
            }
        }

        val avgDelayMs = if (written > 0) max(20, (totalDelayMs / written).toInt()) else 100

        return JSONObject()
            .put("format", "rgba")
            .put("rgbaChunks", rgbaChunks)
            .put("count", written)
            .put("frameDelayMs", avgDelayMs)
            .put("delaysMs", delaysMs)
            .put("width", dstW)
            .put("height", dstH)
            .put("sourceFps", effectiveFps)
            .toString()
    }

    private fun runExtractionWorkers(
        videoPath: String,
        dir: File,
        desiredCount: Int,
        durationMs: Long,
        durationCs: Long,
        dstW: Int,
        dstH: Int,
        workerCount: Int,
    ): List<WorkerChunkResult> {
        val results = arrayOfNulls<WorkerChunkResult>(workerCount)
        val chunkSize = (desiredCount + workerCount - 1) / workerCount

        if (workerCount == 1) {
            results[0] = extractChunkRange(
                videoPath = videoPath,
                dir = dir,
                chunkIdx = 0,
                startIdx = 0,
                endIdx = desiredCount,
                desiredCount = desiredCount,
                durationMs = durationMs,
                durationCs = durationCs,
                dstW = dstW,
                dstH = dstH,
            )
            return listOf(results[0]!!)
        }

        val threads = ArrayList<Thread>(workerCount)
        for (w in 0 until workerCount) {
            val startIdx = w * chunkSize
            val endIdx = min(desiredCount, startIdx + chunkSize)
            if (startIdx >= endIdx) {
                results[w] = WorkerChunkResult("chunk_$w.rgba", emptyList())
                continue
            }
            val t = Thread({
                results[w] = extractChunkRange(
                    videoPath = videoPath,
                    dir = dir,
                    chunkIdx = w,
                    startIdx = startIdx,
                    endIdx = endIdx,
                    desiredCount = desiredCount,
                    durationMs = durationMs,
                    durationCs = durationCs,
                    dstW = dstW,
                    dstH = dstH,
                )
            }, "moemo-frame-$w")
            t.start()
            threads.add(t)
        }
        for (t in threads) {
            runCatching { t.join() }
        }
        return results.map { it ?: WorkerChunkResult("", emptyList()) }
    }

    private fun extractChunkRange(
        videoPath: String,
        dir: File,
        chunkIdx: Int,
        startIdx: Int,
        endIdx: Int,
        desiredCount: Int,
        durationMs: Long,
        durationCs: Long,
        dstW: Int,
        dstH: Int,
    ): WorkerChunkResult {
        val fileName = "chunk_$chunkIdx.rgba"
        val outFile = File(dir, fileName)
        val delays = ArrayList<Int>(endIdx - startIdx)
        val frameByteCount = dstW * dstH * 4
        val pixelBytes = ByteArray(frameByteCount)
        val pixelBuf = ByteBuffer.wrap(pixelBytes)
        val retriever = MediaMetadataRetriever()

        return try {
            retriever.setDataSource(videoPath)
            val bitmapParams = if (Build.VERSION.SDK_INT >= 28) {
                MediaMetadataRetriever.BitmapParams().apply {
                    preferredConfig = Bitmap.Config.ARGB_8888
                }
            } else {
                null
            }

            BufferedOutputStream(FileOutputStream(outFile), 262_144).use { bos ->
                for (i in startIdx until endIdx) {
                    val tickStart = ((i.toDouble() * durationCs.toDouble()) / desiredCount.toDouble()).roundToLong()
                    val tickEnd = (((i + 1).toDouble() * durationCs.toDouble()) / desiredCount.toDouble()).roundToLong()
                    val frameDelayMs = max(20L, (tickEnd - tickStart) * 10L)

                    val timeUs = ((i.toDouble() * durationMs.toDouble()) / desiredCount.toDouble())
                        .roundToLong()
                        .coerceAtMost(max(0L, durationMs - 10L)) * 1000L

                    val rawBmp: Bitmap? = if (Build.VERSION.SDK_INT >= 28 && bitmapParams != null) {
                        retriever.getScaledFrameAtTime(
                            timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST,
                            dstW,
                            dstH,
                            bitmapParams,
                        )
                    } else if (Build.VERSION.SDK_INT >= 27) {
                        retriever.getScaledFrameAtTime(
                            timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST,
                            dstW,
                            dstH,
                        )
                    } else {
                        retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    }
                    if (rawBmp == null) continue

                    var cur: Bitmap = rawBmp
                    try {
                        if (cur.width != dstW || cur.height != dstH) {
                            val scaled = Bitmap.createScaledBitmap(cur, dstW, dstH, true)
                            if (scaled !== cur) {
                                cur.recycle()
                                cur = scaled
                            }
                        }
                        if (cur.config != Bitmap.Config.ARGB_8888) {
                            val argb = cur.copy(Bitmap.Config.ARGB_8888, false)
                            if (argb != null && argb !== cur) {
                                cur.recycle()
                                cur = argb
                            }
                        }
                        if (cur.config == Bitmap.Config.ARGB_8888 && cur.byteCount == frameByteCount) {
                            pixelBuf.clear()
                            cur.copyPixelsToBuffer(pixelBuf)
                            bos.write(pixelBytes)
                            delays.add(frameDelayMs.toInt())
                        }
                    } finally {
                        cur.recycle()
                    }
                }
            }
            WorkerChunkResult(fileName, delays, null)
        } catch (t: Throwable) {
            runCatching { outFile.delete() }
            WorkerChunkResult(fileName, emptyList(), t)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun detectSourceFps(retriever: MediaMetadataRetriever, durationMs: Long): Double {
        val captureFps = retriever
            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
            ?.toDoubleOrNull()
        if (captureFps != null && captureFps > 0.5 && captureFps <= 120.0) {
            return captureFps
        }
        if (Build.VERSION.SDK_INT >= 28 && durationMs > 0L) {
            val frameCount = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                ?.toLongOrNull()
            if (frameCount != null && frameCount >= 2L) {
                val computed = (frameCount.toDouble() * 1000.0) / durationMs.toDouble()
                if (computed > 0.5 && computed <= 120.0) {
                    return computed
                }
            }
        }
        return 24.0
    }
}
