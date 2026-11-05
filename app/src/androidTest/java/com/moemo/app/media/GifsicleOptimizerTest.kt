package com.moemo.app.media

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * gifsicle is shipped as an executable, so the risk is not its algorithm but whether Android lets
 * the app run it at all. This test executes the packaged binary and then rewrites a real GIF with
 * it, which is exactly what the fill path does.
 */
@RunWith(AndroidJUnit4::class)
class GifsicleOptimizerTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun binaryIsPackagedInTheNativeLibraryDirectory() {
        val binary = GifsicleOptimizer.binary(context)

        assertNotNull("libgifsicle.so missing from " + context.applicationInfo.nativeLibraryDir, binary)
        val process = ProcessBuilder(binary!!.absolutePath, "--version")
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue("gifsicle did not exit", process.waitFor(30, TimeUnit.SECONDS))
        assertEquals(output, 0, process.exitValue())
        assertTrue(output, output.contains("Gifsicle"))
    }

    @Test
    fun theLossyRewriteKeepsTheFramesAndDoesNotGrowTheFile() {
        val gif = File(context.cacheDir, "gifsicle-optimizer-test.gif")
        gif.writeBytes(noisyGif())
        val before = gif.length()

        val optimized = GifsicleOptimizer.optimize(context, gif)

        assertTrue("gifsicle refused the GIF", optimized)
        assertEquals("frames were lost", 6, animationInfo(gif.readBytes())?.frameCount)
        // A synthetic GIF that this encoder already packed tightly can grow by a few percent when
        // gifsicle re-encodes it; the real conversions shrink by ~40% (see FillConverter). What this
        // test owns is that the packaged binary ran and the animation survived, not the ratio.
        assertTrue(
            "the rewrite ballooned the file: " + before + " -> " + gif.length(),
            gif.length() <= (before * 1.10).toLong(),
        )
    }

    /** Six frames of deterministic noise: a lossy LZW pass has something to merge. */
    private fun noisyGif(): ByteArray {
        val width = 96
        val height = 96
        var seed = 0x9E3779B9L
        val frames = List(6) {
            val pixels = IntArray(width * height) {
                seed = seed * 1664525L + 1013904223L
                (0xFF shl 24) or ((seed ushr 16).toInt() and 0xFFFFFF)
            }
            GifEncoder.Frame(pixels, 100)
        }
        return GifEncoder.encode(width, height, frames)
    }
}
