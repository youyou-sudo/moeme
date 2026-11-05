package com.moemo.app.perf

import com.moemo.app.media.GifEncoder
import com.moemo.app.media.ocr.CtcDecoder
import com.moemo.app.media.ocr.DetBoxDecoder
import com.moemo.app.media.ocr.ReferenceDetBoxDecoder
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.lang.management.ManagementFactory

/**
 * Wall-clock and allocation measurements for the pure-Kotlin hot loops this app owns.
 *
 * These are not pass/fail tests: timing on a shared CI machine is not a property a build can assert
 * (it would be flaky by construction). They exist to make an optimisation claim measurable — the
 * same fixture produces the same work, so a before/after run on one machine is comparable — and they
 * are opt-in so an ordinary `testDebugUnitTest` stays fast and deterministic:
 *
 * ```
 * ./gradlew :app:testDebugUnitTest --tests "com.moemo.app.perf.*" -PmoemoBench=true
 * ```
 *
 * The detector rows measure [ReferenceDetBoxDecoder] (the old implementation) and [DetBoxDecoder]
 * in one JVM, so the comparison does not depend on two machines or two runs of the suite agreeing.
 *
 * The numbers are JVM numbers on the working machine; they rank costs here, they do not predict an
 * ART device. An Android phone is slower by a factor, not by a different ordering.
 */
class HotPathBenchmark {

    /**
     * The three loops that run per imported image or per fill:
     *
     * - the detector box decoder, once per OCR pass over an image, on the detector's 960x960
     *   probability map — 921,600 pixels, nine neighbour probes each inside the flood fill;
     * - [CtcDecoder.decode], once per text line: 40 steps by 6,621 classes, ~265,000 comparisons;
     * - [GifEncoder.encode], once per GIF fill: 512x512 by 12 frames, the size a chat sticker has.
     */
    @Test
    fun benchmarkHotPaths() {
        assumeTrue(
            "run with -PmoemoBench=true to measure the hot paths",
            System.getProperty("moemo.bench") == "true",
        )

        val detPred = detPrediction(960, 960)
        val detShape = longArrayOf(1, 1, 960, 960)
        bench("DetBoxDecoder before", iterations = 40) {
            ReferenceDetBoxDecoder.decode(detPred, 960, 960, 1280, 1280)
        }
        bench("DetBoxDecoder after", iterations = 40) {
            DetBoxDecoder.decode(detPred, detShape, 1280, 1280)
        }
        // The path the app takes: one workspace per worker thread, reused image after image.
        val detWorkspace = DetBoxDecoder.Workspace()
        bench("DetBoxDecoder reused", iterations = 40) {
            DetBoxDecoder.decode(detPred, detShape, 1280, 1280, detWorkspace)
        }

        val ctcOutput = ctcOutput(steps = 40, classes = CTC_CLASSES)
        val ctcShape = longArrayOf(1, 40, CTC_CLASSES.toLong())
        val characters = List(CTC_CLASSES - 1) { "字" }
        bench("CtcDecoder 40x6621", iterations = 200) {
            CtcDecoder.decode(ctcOutput, ctcShape, characters)
        }

        val frames = gifFrames(512, 512, 12)
        bench("GifEncoder 512x512x12", iterations = 5) {
            GifEncoder.encode(512, 512, frames)
        }
    }

    /**
     * Runs [work] [rounds] times and reports the fastest round: the first round pays JIT compilation
     * that later rounds do not, and a mean would charge the optimisation for it.
     */
    private inline fun bench(name: String, iterations: Int, work: () -> Any?) {
        val mx = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        val threadId = Thread.currentThread().id
        repeat(WARMUP) { work() }

        var best = Long.MAX_VALUE
        var allocatedBest = 0L
        repeat(ROUNDS) {
            val allocBefore = mx?.getThreadAllocatedBytes(threadId) ?: -1L
            val started = System.nanoTime()
            repeat(iterations) { work() }
            val elapsed = System.nanoTime() - started
            val allocated = if (mx == null) -1L else mx.getThreadAllocatedBytes(threadId) - allocBefore
            if (elapsed < best) {
                best = elapsed
                allocatedBest = allocated
            }
        }

        val perOpMs = best / iterations / 1_000_000.0
        val perOpKb = allocatedBest / iterations / 1024
        println(
            String.format(
                "%-26s %8.3f ms/op  %10.1f KiB/op  (%d iterations x %d rounds)",
                name,
                perOpMs,
                perOpKb.toDouble(),
                iterations,
                ROUNDS,
            ),
        )
    }

    /** A detector output shaped like a real one: horizontal text bands with soft, noisy edges. */
    private fun detPrediction(width: Int, height: Int): FloatArray {
        val pred = FloatArray(width * height)
        val random = java.util.Random(0x5EED)
        var y0 = 40
        var line = 0
        while (y0 + 50 < height) {
            val bandHeight = 28 + (line % 3) * 10
            val left = 30 + (line * 37) % 160
            val right = width - 40 - (line * 29) % 200
            for (y in y0 until minOf(y0 + bandHeight, height)) {
                for (x in left until minOf(right, width)) {
                    // Edge pixels are weaker, interior pixels near 0.9, and a little noise: what the
                    // binarise-and-flood loop actually sees.
                    val edge = minOf(x - left, right - 1 - x, y - y0, y0 + bandHeight - 1 - y)
                    val base = if (edge < 2) 0.25f + random.nextFloat() * 0.2f else 0.9f
                    pred[y * width + x] = minOf(1f, base + random.nextFloat() * 0.05f)
                }
            }
            y0 += bandHeight + 18
            line += 1
        }
        return pred
    }

    /** CRNN output: a spiky one-hot-ish distribution per time step, as the recogniser produces. */
    private fun ctcOutput(steps: Int, classes: Int): FloatArray {
        val output = FloatArray(steps * classes)
        val random = java.util.Random(0xBEEF)
        for (t in 0 until steps) {
            val offset = t * classes
            val best = random.nextInt(classes)
            for (c in 0 until classes) output[offset + c] = random.nextFloat() * 0.01f
            output[offset + best] = 0.95f + random.nextFloat() * 0.05f
        }
        return output
    }

    /** Flat-coloured frames with gradients and transparent corners: an animated sticker at 512px. */
    private fun gifFrames(width: Int, height: Int, count: Int): List<GifEncoder.Frame> {
        val random = java.util.Random(0xF00D)
        return List(count) { frame ->
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val transparent = (x - width / 2) * (x - width / 2) + (y - height / 2) * (y - height / 2) >
                        (width / 2 - 8) * (width / 2 - 8)
                    pixels[y * width + x] = if (transparent) {
                        0
                    } else {
                        val r = (x + frame * 7) and 0xFF
                        val g = (y + frame * 5) and 0xFF
                        val b = ((r + g) / 2 + random.nextInt(16)) and 0xFF
                        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
            }
            GifEncoder.Frame(pixels, 70)
        }
    }

    private companion object {
        const val WARMUP = 5
        const val ROUNDS = 3
        const val CTC_CLASSES = 6621
    }
}
