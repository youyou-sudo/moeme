package com.moemo.app.media

import android.content.Context
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 列表直接播 WebM：帧真的会来，顺序和节奏跟着容器走，结尾会绕回开头。
 *
 * The grid no longer keeps a 256px animated WebP beside every animation: it decodes the stored WebM
 * with [WebmPlayback]. What a device test can pin about that is the part a screenshot cannot: the file
 * produces more than one frame, the frames are the ones that were encoded, their timestamps are the
 * container's own (a fixed delay would drift), and a loop restarts instead of freezing on the last
 * frame. A player that stops after one frame is exactly the "animated sticker that never moves" this
 * test exists to catch.
 */
@RunWith(AndroidJUnit4::class)
class WebmPlaybackTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sandbox = File(context.cacheDir, "webm-playback-test")

    @Before
    fun setUp() {
        sandbox.deleteRecursively()
        check(sandbox.mkdirs() || sandbox.isDirectory) { "cannot create test root $sandbox" }
    }

    @After
    fun tearDown() {
        sandbox.deleteRecursively()
    }

    @Test
    fun everyFrameArrivesAtTheTimingTheFileDeclares() = runBlocking {
        assumeTrue(WebmTranscoder.isSupported())
        val file = animation(listOf(Color.RED, Color.GREEN, Color.BLUE), frameMs = 100)
        val seen = mutableListOf<Int>()

        val started = System.nanoTime()
        withTimeout(5_000) {
            WebmPlayback(file).use { playback ->
                playback.run(looping = false) { bitmap ->
                    assertTrue("a frame has no pixels", bitmap.width > 0 && bitmap.height > 0)
                    seen += bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                }
            }
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertEquals("a three-frame animation must not collapse into fewer", 3, seen.size)
        assertColour(Color.RED, seen[0])
        assertColour(Color.GREEN, seen[1])
        assertColour(Color.BLUE, seen[2])
        // Three frames at 100ms each: the last one is due 200ms in. A player that ignored the
        // container timing (or decoded them all at once) would finish far below this.
        assertTrue("frames did not follow the container timing (took ${elapsedMs}ms)", elapsedMs >= 150)
    }

    @Test
    fun aPausedSurfaceStillGetsOneFrame() = runBlocking {
        assumeTrue(WebmTranscoder.isSupported())
        val file = animation(listOf(Color.RED, Color.GREEN, Color.BLUE), frameMs = 100)
        var frames = 0
        withTimeout(5_000) {
            WebmPlayback(file).use { playback ->
                playback.run(looping = true, singleFrame = true) { frames += 1 }
            }
        }
        assertEquals("a paused surface decodes exactly one frame", 1, frames)
    }

    @Test
    fun loopingStartsOverInsteadOfEndingOnTheLastFrame() = runBlocking {
        assumeTrue(WebmTranscoder.isSupported())
        val file = animation(listOf(Color.RED, Color.GREEN, Color.BLUE), frameMs = 80)
        val seen = mutableListOf<Int>()
        // A loop of three 80ms frames: a second is several passes, and the timeout is the test
        // ending, not the player stopping.
        runCatching {
            withTimeout(1_000) {
                WebmPlayback(file).use { playback ->
                    playback.run(looping = true) { bitmap ->
                        seen += bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                    }
                }
            }
        }
        assertTrue("the animation stopped after one pass (" + seen.size + " frames)", seen.size >= 4)
        // The second pass repeats the first frame; without a rewind the colour sequence would just
        // stop at blue.
        assertColour(Color.RED, seen[0])
        assertColour(Color.RED, seen[3])
    }

    @Test
    fun aFrameIsPremultipliedBeforeItIsHandedOver() = runBlocking {
        assumeTrue(WebmTranscoder.isSupported())
        // Half-transparent white: straight alpha would keep the colour at 255, premultiplied alpha
        // brings it down to about the mask. Canvas refuses a non-premultiplied bitmap outright, so
        // this is the difference between a playing tile and a crash on the first drawn frame.
        val file = animation(listOf(Color.WHITE), frameMs = 100, alpha = 128)
        var premultiplied = false
        var alpha = 0
        // getPixel() un-premultiplies a premultiplied bitmap (white reads back as 255), so the stored
        // bytes are what has to be inspected: they are what Canvas will blend with.
        var stored: ByteArray = ByteArray(0)
        withTimeout(5_000) {
            WebmPlayback(file).use { playback ->
                playback.run(looping = false, singleFrame = true) { bitmap ->
                    premultiplied = bitmap.isPremultiplied
                    alpha = Color.alpha(bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
                    val buffer = ByteBuffer.allocate(bitmap.byteCount)
                    bitmap.copyPixelsToBuffer(buffer)
                    stored = buffer.array()
                }
            }
        }
        assertTrue("the frame must be premultiplied for Canvas", premultiplied)
        assertChannel("alpha", 128, alpha)
        val offset = ((SIZE / 2) * SIZE + SIZE / 2) * 4
        assertChannel("stored red", 128, stored[offset].toInt() and 0xFF)
        assertChannel("stored green", 128, stored[offset + 1].toInt() and 0xFF)
        assertChannel("stored blue", 128, stored[offset + 2].toInt() and 0xFF)
        assertChannel("stored alpha", 128, stored[offset + 3].toInt() and 0xFF)
    }

    @Test
    fun aMissingFilePublishesNothing() = runBlocking {
        var frames = 0
        WebmPlayback(File(sandbox, "gone.webm")).use { playback ->
            playback.run(looping = true) { frames += 1 }
        }
        assertEquals(0, frames)
    }

    /** One channel, within what the lossy encode and the quantised alpha mask can move it. */
    private fun assertChannel(name: String, expected: Int, actual: Int) {
        assertTrue(name + " was " + actual + ", expected about " + expected, abs(expected - actual) <= 24)
    }

    /**
     * The decoded colour of a solid frame, within what a lossy VP9 encode can move it. Comparing
     * exact ARGB would make this test fail on the encoder's quantiser rather than on the player.
     */
    private fun assertColour(expected: Int, actual: Int) {
        val tolerance = 16
        val message = "expected " + Integer.toHexString(expected) + ", got " + Integer.toHexString(actual)
        assertTrue(message, abs(Color.red(expected) - Color.red(actual)) <= tolerance)
        assertTrue(message, abs(Color.green(expected) - Color.green(actual)) <= tolerance)
        assertTrue(message, abs(Color.blue(expected) - Color.blue(actual)) <= tolerance)
    }

    /** A tiny WebM of solid-colour frames, written by the library's own encoder. */
    private fun animation(colors: List<Int>, frameMs: Int, alpha: Int = 0xFF): File {
        val file = File(sandbox, "animation.webm")
        WebmTranscoder.Encoder(SIZE, SIZE).use { encoder ->
            for (color in colors) {
                val rgba = ByteArray(SIZE * SIZE * 4)
                for (pixel in 0 until SIZE * SIZE) {
                    val at = pixel * 4
                    rgba[at] = ((color shr 16) and 0xFF).toByte()
                    rgba[at + 1] = ((color shr 8) and 0xFF).toByte()
                    rgba[at + 2] = (color and 0xFF).toByte()
                    rgba[at + 3] = alpha.toByte()
                }
                check(encoder.addFrame(rgba, frameMs)) { "frame rejected by the encoder" }
            }
            file.writeBytes(checkNotNull(encoder.finish()) { "encoder produced nothing" })
        }
        return file
    }

    private companion object {
        const val SIZE = 32
    }
}
