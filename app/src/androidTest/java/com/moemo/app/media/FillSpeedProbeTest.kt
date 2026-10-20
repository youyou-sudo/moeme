package com.moemo.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moemo.app.data.db.StickerEntity
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * TEMPORARY probe: where does a GIF fill spend its wall-clock time on a real device?
 * Logcat tag: FillSpeedProbe. Deleted before the change is handed over.
 */
@RunWith(AndroidJUnit4::class)
class FillSpeedProbeTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sandbox = File(context.cacheDir, "fill-speed-probe")

    @Before
    fun setUp() {
        sandbox.deleteRecursively()
        check(sandbox.mkdirs() || sandbox.isDirectory) { "cannot create " + sandbox }
    }

    @Test
    fun probe() {
        Log.i(TAG, "device=" + Build.MANUFACTURER + " " + Build.MODEL + " sdk=" + Build.VERSION.SDK_INT)
        if (!WebmTranscoder.isSupported()) {
            Log.i(TAG, "webm unsupported; animated probe skipped")
            return
        }
        val source = animatedWebm(WIDTH, HEIGHT, FRAMES)
        Log.i(TAG, "source " + source.length() / 1024 + " KB")
        // First GifEncoder use in this process: this is the cold-JIT number a user pays on the
        // first fill after launch.
        probeFull(source)
        probeDecode(source)
        val decoded = decodeFrames(source)
        probeConversion(source)
        probeParallel(decoded)
        probeStill(stillPng(512, 512))
    }

    private fun probeStill(source: File) {
        val converter = FillConverter(context)
        repeat(3) { run ->
            clearFillCache()
            val started = System.nanoTime()
            val prepared = converter.prepare(sticker("still"), source, FillFormat.GIF)
            Log.i(TAG, "still full[" + run + "]=" + ms(started) + "ms bytes=" + prepared.file.length())
        }
    }

    private fun probeDecode(source: File) {
        repeat(3) { run ->
            val started = System.nanoTime()
            val frames = openAnimatedFrames(source, MimeTypes.WEBM) ?: error("no decoder")
            var count = 0
            frames.use {
                it.forEach { _, _ ->
                    count += 1
                    true
                }
            }
            Log.i(TAG, "decode[" + run + "]=" + ms(started) + "ms frames=" + count)
        }
    }

    private fun probeConversion(source: File) {
        val frames = ArrayList<ByteArray>(FRAMES)
        openAnimatedFrames(source, MimeTypes.WEBM)?.use { animation ->
            animation.forEach { rgba, _ ->
                frames.add(rgba.copyOf())
                true
            }
        }
        repeat(3) { run ->
            val pixels = IntArray(WIDTH * HEIGHT)
            val started = System.nanoTime()
            frames.forEach { rgba -> rgbaToArgb(rgba, pixels) }
            Log.i(TAG, "rgbaToArgb[" + run + "]=" + ms(started) + "ms frames=" + frames.size)
        }
    }

    private fun probeParallel(frames: List<IntArray>) {
        var reference: ByteArray? = null
        for (threads in 1..8) {
            repeat(2) { run ->
                val started = System.nanoTime()
                val writer = GifEncoder.Writer(WIDTH, HEIGHT, loop = true, threads = threads)
                try {
                    frames.forEach { writer.addFrame(it, FRAME_MS) }
                    val bytes = writer.finish()
                    val same = reference?.let { it.contentEquals(bytes) } ?: true
                    if (reference == null) reference = bytes
                    Log.i(
                        TAG,
                        "encode(threads=" + threads + ",run=" + run + ")=" + ms(started) +
                            "ms bytes=" + bytes.size + " hash=" + sha256(bytes) + " same=" + same,
                    )
                } finally {
                    writer.close()
                }
            }
        }
    }

    private fun probeFull(source: File) {
        val converter = FillConverter(context)
        repeat(4) { run ->
            clearFillCache()
            val started = System.nanoTime()
            val prepared = converter.prepare(sticker("animated"), source, FillFormat.GIF)
            Log.i(
                TAG,
                "full[" + run + "]=" + ms(started) + "ms bytes=" + prepared.file.length() +
                    " hash=" + sha256(prepared.file.readBytes()),
            )
        }
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { String.format("%02x", it) }
    }

    private fun decodeFrames(source: File): List<IntArray> {
        val frames = ArrayList<IntArray>(FRAMES)
        val animation = openAnimatedFrames(source, MimeTypes.WEBM) ?: error("no decoder")
        animation.use {
            it.forEach { rgba, _ ->
                val argb = IntArray(WIDTH * HEIGHT)
                rgbaToArgb(rgba, argb)
                frames.add(argb)
                true
            }
        }
        return frames
    }

    /** The exact loop FillConverter runs between the decoder and GifEncoder. */
    private fun rgbaToArgb(rgba: ByteArray, out: IntArray) {
        for (index in out.indices) {
            val at = index * 4
            out[index] = ((rgba[at + 3].toInt() and 0xff) shl 24) or
                ((rgba[at].toInt() and 0xff) shl 16) or
                ((rgba[at + 1].toInt() and 0xff) shl 8) or
                (rgba[at + 2].toInt() and 0xff)
        }
    }

    private fun animatedWebm(width: Int, height: Int, frames: Int): File {
        val target = File(sandbox, "probe.webm")
        WebmTranscoder.Encoder(width, height).use { encoder ->
            check(encoder.isValid) { "webm encoder invalid" }
            for (frame in 0 until frames) {
                check(encoder.addFrame(frameRgba(width, height, frame), FRAME_MS)) { "frame rejected" }
            }
            val bytes = encoder.finish()
            assertNotNull("webm encoder produced nothing", bytes)
            target.writeBytes(bytes!!)
        }
        return target
    }

    private fun frameRgba(width: Int, height: Int, frame: Int): ByteArray {
        val out = ByteArray(width * height * 4)
        val radius = (width / 2 - 12) * (width / 2 - 12)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val dx = x - width / 2
                val dy = y - height / 2
                val argb = if (dx * dx + dy * dy >= radius) {
                    0
                } else {
                    val r = (x * 255 / width + frame * 5) and 0xFF
                    val g = (y * 255 / height) and 0xFF
                    val b = ((x + y) * 3 + frame * 7) and 0xFF
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                val at = (y * width + x) * 4
                out[at] = (argb shr 16).toByte()
                out[at + 1] = (argb shr 8).toByte()
                out[at + 2] = argb.toByte()
                out[at + 3] = (argb ushr 24).toByte()
            }
        }
        return out
    }

    private fun stillPng(width: Int, height: Int): File {
        val target = File(sandbox, "still.png")
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT)
        val paint = Paint()
        for (y in 0 until height) {
            paint.color = Color.rgb(y * 255 / height, 40, 255 - y * 255 / height)
            canvas.drawRect(0f, y.toFloat(), width.toFloat(), (y + 1).toFloat(), paint)
        }
        FileOutputStream(target).use { sink -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, sink)) }
        bitmap.recycle()
        return target
    }

    private fun clearFillCache() {
        File(context.cacheDir, "fill").deleteRecursively()
    }

    private fun sticker(id: String): StickerEntity = StickerEntity(
        id = id + "-" + UUID.randomUUID(),
        title = "probe",
        originalFilename = "probe.webm",
        storageKey = null,
        thumbnailKey = null,
        animatedKey = null,
        mimeType = MimeTypes.WEBM,
        fileExt = "webm",
        fileSize = null,
        width = null,
        height = null,
        isAnimated = true,
        frameCount = null,
        durationMs = null,
        sha256 = null,
        tags = emptyList(),
        categoryId = null,
        searchText = "",
        isFavorite = false,
        useCount = 0,
        lastUsedAt = null,
        source = "probe",
        createdAt = 0,
        updatedAt = null,
    )

    private fun ms(started: Long): Long = (System.nanoTime() - started) / 1_000_000

    private companion object {
        const val TAG = "FillSpeedProbe"
        const val WIDTH = 400
        const val HEIGHT = 400
        const val FRAMES = 20
        const val FRAME_MS = 80
    }
}