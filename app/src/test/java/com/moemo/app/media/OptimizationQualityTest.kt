package com.moemo.app.media

import com.moemo.app.data.db.StickerEntity
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The quality profiles are a promise to the user, so the numbers are pinned here rather than left
 * to a comment: 高质量 for an animation must be the moe-sticker-bot GIF pipeline this app already
 * ships (palettegen at 128 colours + paletteuse dither=atkinson, then gifsicle `-O2 --lossy=60`),
 * not a second recipe that merely looks similar. Static art must keep a lossless source lossless
 * and only spend quality on sources that were already lossy.
 *
 * The other half pins the rules the feature rests on: medium/low must give up strictly more than
 * high, a stored quality name must still resolve after a profile is renamed, and a row the app has
 * no way to re-encode (SVG, no stored file) must never enter the optimisation list.
 */
class OptimizationQualityTest {

    @Test
    fun `high animation runs the bot's GIF pipeline`() {
        // The user's explicit requirement: 动图高质量 uses the existing webm→GIF compression
        // parameters. Both halves are asserted against the constants the converter really runs
        // with, and then against the literals the bot passes, so a rename cannot hide a change.
        assertEquals(128, OptimizationQuality.HIGH.gifColors)
        assertEquals(60, OptimizationQuality.HIGH.gifLossy)
        assertEquals(AnimatedGifConverter.MAX_COLORS, OptimizationQuality.HIGH.gifColors)
        assertEquals(GifsicleOptimizer.LOSSY_LEVEL, OptimizationQuality.HIGH.gifLossy)

        val params = OptimizationQuality.HIGH.params(animated = true, lossless = false)
        assertTrue(params, params.contains("max_colors=128"))
        assertTrue(params, params.contains("paletteuse dither=atkinson"))
        assertTrue(params, params.contains("gifsicle -O2 --lossy=60"))

        assertEquals("gif", OptimizationQuality.HIGH.outputExtension(true))
        assertEquals("image/gif", OptimizationQuality.HIGH.outputMimeType(true))
    }

    @Test
    fun `high animation produces the bot's exact ffmpeg command`() {
        // The numbers matching is not enough: the 高质量 command has to equal the command the fill
        // path already runs, or a saved result would not be the bot's output at all.
        val source = File("sticker.webm")
        val target = File("sticker.gif")

        assertEquals(
            AnimatedGifConverter.buildCommand(source, "video/webm", target),
            AnimatedGifConverter.buildCommand(
                source,
                "video/webm",
                target,
                OptimizationQuality.HIGH.gifColors,
            ),
        )
    }

    @Test
    fun `high still art keeps lossless sources lossless and spends quality on lossy ones`() {
        // The losslessness rule has one owner (MediaConverter): encoding a PNG's pixels lossily
        // would throw away detail it really had; encoding a JPEG's pixels losslessly would inflate
        // the file without recovering any. This test pins the profile to that rule for both kinds.
        assertTrue(MediaConverter.isLosslessSource("image/png"))
        assertFalse(MediaConverter.isLosslessSource("image/jpeg"))

        val png = OptimizationQuality.HIGH.params(
            animated = false,
            lossless = MediaConverter.isLosslessSource("image/png"),
        )
        val jpeg = OptimizationQuality.HIGH.params(
            animated = false,
            lossless = MediaConverter.isLosslessSource("image/jpeg"),
        )

        assertTrue(png, png.contains("无损 WebP"))
        assertTrue(jpeg, jpeg.contains("有损 WebP q95"))
        assertNotEquals(png, jpeg)
        assertEquals(95, OptimizationQuality.HIGH.stillQuality)
        assertEquals("webp", OptimizationQuality.HIGH.outputExtension(false))
        assertEquals("image/webp", OptimizationQuality.HIGH.outputMimeType(false))
    }

    @Test
    fun `medium and low give up progressively more than high`() {
        val profiles = listOf(
            OptimizationQuality.HIGH,
            OptimizationQuality.MEDIUM,
            OptimizationQuality.LOW,
        )

        // Fewer palette entries, a larger gifsicle lossy budget, a lower libwebp quality: every
        // axis has to move in the same direction, or a "smaller" profile could silently be the
        // better one (or the worse one than the tier below it).
        assertEquals(listOf(128, 96, 64), profiles.map { it.gifColors })
        assertEquals(listOf(60, 100, 160), profiles.map { it.gifLossy })
        assertEquals(listOf(95, 85, 70), profiles.map { it.stillQuality })
        assertTrue(profiles.zipWithNext().all { (bigger, smaller) -> bigger.gifColors >= smaller.gifColors })
        assertTrue(profiles.zipWithNext().all { (bigger, smaller) -> bigger.gifLossy <= smaller.gifLossy })
        assertTrue(profiles.zipWithNext().all { (bigger, smaller) -> bigger.stillQuality >= smaller.stillQuality })

        // 压缩记录 shows [params] verbatim, so it must name the numbers actually used.
        assertEquals(
            listOf("有损 WebP q95", "有损 WebP q85", "有损 WebP q70"),
            profiles.map { it.params(animated = false, lossless = false) },
        )
    }

    @Test
    fun `a stored quality name still resolves after the app's profiles change`() {
        // A row persists until the user saves or discards it, and pending rows are shown again
        // after a restart. A name this build no longer knows must still render as a safe profile
        // rather than make 优化列表 crash or mark a readable file as junk.
        assertEquals(OptimizationQuality.HIGH, OptimizationQuality.fromName("HIGH"))
        assertEquals(OptimizationQuality.MEDIUM, OptimizationQuality.fromName("medium"))
        assertEquals(OptimizationQuality.LOW, OptimizationQuality.fromName("LOW"))
        assertEquals(OptimizationQuality.HIGH, OptimizationQuality.fromName(null))
        assertEquals(OptimizationQuality.HIGH, OptimizationQuality.fromName("ULTRA"))
    }

    @Test
    fun `only rows the app can re-encode are optimisable`() {
        assertTrue(ImageOptimizer.isOptimizable(sticker("image/png")))
        assertTrue(ImageOptimizer.isOptimizable(sticker("image/jpeg")))
        assertTrue(ImageOptimizer.isOptimizable(sticker("image/webp", animated = true)))
        assertTrue("the bot's own container is a valid animation source", ImageOptimizer.isOptimizable(sticker("video/webm", animated = true)))

        // SVG is stored but has no decoder, so it is deliberately absent from the filter list.
        assertFalse(ImageOptimizer.isOptimizable(sticker("image/svg+xml", storageKey = "stickers/id.svg")))
        // A row without a stored file has nothing to read or replace.
        assertFalse(ImageOptimizer.isOptimizable(sticker("image/png", storageKey = null)))
        // Anything that is not a source the app calls a sticker cannot be read back.
        assertFalse(ImageOptimizer.isOptimizable(sticker("video/mp4", storageKey = "stickers/id.mp4")))
    }

    @Test
    fun `an animation is recognised from its row, its container or its frame count`() {
        // This choice selects between the GIF pipeline and the WebP pipeline; getting it wrong
        // would silently flatten an animation into a single still.
        assertTrue(ImageOptimizer.isAnimated(sticker("video/webm")))
        assertTrue(ImageOptimizer.isAnimated(sticker("image/gif", animated = true)))
        assertTrue(ImageOptimizer.isAnimated(sticker("image/gif", frameCount = 24)))
        assertFalse(ImageOptimizer.isAnimated(sticker("image/webp")))
        assertFalse(ImageOptimizer.isAnimated(sticker("image/jpeg")))
    }

    private fun sticker(
        mime: String,
        storageKey: String? = "stickers/id." + mime.substringAfter('/'),
        animated: Boolean = false,
        frameCount: Int? = null,
    ) = StickerEntity(
        id = "id",
        title = "sticker",
        originalFilename = "sticker." + mime.substringAfter('/'),
        storageKey = storageKey,
        thumbnailKey = "stickers/thumb/id.webp",
        animatedKey = null,
        mimeType = mime,
        fileExt = mime.substringAfter('/'),
        fileSize = 1024,
        width = 512,
        height = 512,
        isAnimated = animated,
        frameCount = frameCount,
        durationMs = null,
        sha256 = null,
        tags = emptyList(),
        categoryId = null,
        searchText = "",
        isFavorite = false,
        useCount = 0,
        lastUsedAt = null,
        source = "test",
        createdAt = 0,
        updatedAt = null,
    )
}
