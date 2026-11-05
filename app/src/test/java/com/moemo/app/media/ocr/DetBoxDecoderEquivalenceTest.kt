package com.moemo.app.media.ocr

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/**
 * The bitmap rewrite of [DetBoxDecoder] has to be the *same decoder*, not a similar one: the boxes
 * it returns are what gets cropped and fed to the recogniser, and a one-pixel drift or a different
 * candidate under the cap changes the text that is indexed for search.
 *
 * So this compares it against the previous implementation, transcribed below as the specification.
 * The random cases cover small maps (words, rows and the border ring all interacting), no
 * foreground at all, and maps whose region count straddles [DetBoxDecoder.Params.maxCandidates] —
 * the cap is what makes discovery order observable, because it keeps whichever candidates were
 * found first.
 */
class DetBoxDecoderEquivalenceTest {

    private val params = DetBoxDecoder.Params()

    @Test
    fun `matches the previous implementation on structured maps`() {
        val maps = listOf(
            // One solid block with a margin, exactly the border-adjacent case the ring exists for.
            solid(24, 24) { x, y -> x in 1..22 && y in 3..20 },
            // Two lines, a hole, and a single stray pixel that is too small to become a box.
            combine(
                solid(40, 40) { x, _ -> x in 4..35 },
                solid(40, 40) { _, y -> y in 4..7 || y in 20..23 },
            ),
            combine(
                solid(32, 32) { _, y -> y in 2..29 },
                solid(32, 32) { x, _ -> x % 8 == 0 },
            ),
            // Empty, and fully foreground.
            FloatArray(16 * 16),
            FloatArray(20 * 20) { 0.99f },
            // Right at the binary threshold: strictly greater survives, equal does not.
            FloatArray(12 * 12) { params.threshold },
        )
        for (pred in maps) {
            val side = kotlin.math.sqrt(pred.size.toDouble()).toInt()
            assertSame(pred, side, side, "structured ${side}x$side")
        }
    }

    @Test
    fun `matches the previous implementation on random maps`() {
        val random = Random(0x5EED)
        repeat(120) { case ->
            val width = random.nextInt(1, 48)
            val height = random.nextInt(1, 48)
            // Probabilities clustered around the two thresholds, so regions sit either side of both
            // the binary and the box-confidence cut instead of always clearing them.
            val pred = FloatArray(width * height) {
                when (random.nextInt(4)) {
                    0 -> 0f
                    1 -> 0.3f + random.nextFloat() * 0.1f
                    2 -> 0.55f + random.nextFloat() * 0.1f
                    else -> 0.85f + random.nextFloat() * 0.15f
                }
            }
            assertSame(pred, width, height, "random case $case ${width}x$height")
        }
    }

    @Test
    fun `matches the previous implementation under the candidate cap`() {
        val random = Random(0xC0FFEE)
        repeat(40) { case ->
            val width = 32
            val height = 32
            // Many small regions: which ones survive a low cap is discoverable order, so this fails
            // if the rewrite scans pixels in a different order.
            val pred = FloatArray(width * height)
            for (y in 2 until 30 step 3) {
                for (x in 2 until 30 step 3) pred[y * width + x] = 0.95f
            }
            for (i in pred.indices) if (random.nextInt(10) == 0) pred[i] = 0.9f
            for (cap in 1..5) {
                assertSame(pred, width, height, "cap case $case cap $cap", params.copy(maxCandidates = cap))
            }
        }
    }

    @Test
    fun `a reused workspace sees no pixels from the previous image`() {
        // Different sizes so the bitmap, the stack and the box columns all have to be re-provisioned
        // or cleared; a leaked bit here would invent a box out of the previous image's pixels.
        val workspace = DetBoxDecoder.Workspace()
        val big = FloatArray(64 * 64) { 0.95f }
        val small = FloatArray(12 * 12) { 0.95f }
        val empty = FloatArray(20 * 30)

        DetBoxDecoder.decode(big, longArrayOf(1, 1, 64, 64), 64, 64, params, workspace)
        DetBoxDecoder.decode(small, longArrayOf(1, 1, 12, 12), 12, 12, params, workspace)
        val afterEmpty = DetBoxDecoder.decode(empty, longArrayOf(1, 1, 30, 20), 30, 20, params, workspace)

        assertEquals(emptyList<DetBoxDecoder.Box>(), afterEmpty)
        val again = DetBoxDecoder.decode(small, longArrayOf(1, 1, 12, 12), 12, 12, params, workspace)
        assertEquals(ReferenceDetBoxDecoder.decode(small, 12, 12, 12, 12, params), again)
    }

    /** A workspace-sized bitmap must not round a map that does not divide by 64 into stray pixels. */
    @Test
    fun `word boundaries do not leak between rows`() {
        val width = 63 // one bit short of a word: the last bit of every row shares a word with the ring
        val height = 7
        val pred = FloatArray(width * height)
        // Pixels on both sides of a word boundary get foreground; a ring that is not zero would join
        // them into one region.
        for (y in 1..5) {
            pred[y * width + 61] = 0.95f
            pred[y * width + 62] = 0.95f
        }
        assertSame(pred, width, height, "word boundary")
    }

    private fun assertSame(
        pred: FloatArray,
        width: Int,
        height: Int,
        label: String,
        params: DetBoxDecoder.Params = this.params,
    ) {
        val originalWidth = width * 2
        val originalHeight = height * 3
        val shape = longArrayOf(1, 1, height.toLong(), width.toLong())
        val expected = ReferenceDetBoxDecoder.decode(pred, width, height, originalWidth, originalHeight, params)
        val actual = DetBoxDecoder.decode(pred, shape, originalWidth, originalHeight, params)
        assertEquals("$label: box count", expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("$label: box $i", expected[i], actual[i])
        }
    }

    private fun solid(width: Int, height: Int, inside: (Int, Int) -> Boolean): FloatArray =
        FloatArray(width * height) { index ->
            val x = index % width
            val y = index / width
            if (inside(x, y)) 0.95f else 0f
        }

    /** Element-wise maximum, i.e. the same as binarising two maps separately and unioning them. */
    private fun combine(a: FloatArray, b: FloatArray): FloatArray =
        FloatArray(a.size) { maxOf(a[it], b[it]) }
}
