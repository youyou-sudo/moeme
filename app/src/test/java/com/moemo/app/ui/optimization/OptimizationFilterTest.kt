package com.moemo.app.ui.optimization

import com.moemo.app.data.db.StickerEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The 筛选 tab's rule for what the grid shows.
 *
 * These tests exist because the two things a "make my library smaller" page must get right are
 * invisible in a screenshot: a file bigger than the chosen size must stay in the list (the preset
 * is a floor, not a band, or the 8 MB file the user came to find would be hidden behind a 「≥4 MB」
 * chip), and a row the optimizer cannot read must never be offered — an 优化 button that fails is
 * worse than a shorter list.
 */
class OptimizationFilterTest {

    @Test
    fun `the list never offers a row the optimizer cannot read`() {
        // SVG is drawn by a vector rasteriser; a row without stored bytes has no file to compress;
        // a container that is not a sticker source cannot be re-encoded by ImageOptimizer either.
        // The filter shares that predicate, so none of them may appear under 全部.
        val rows = listOf(
            sticker(id = "png", mimeType = "image/png", fileSize = 5.mb()),
            sticker(id = "svg", mimeType = "image/svg+xml", fileSize = 5.mb()),
            sticker(id = "no-storage-key", mimeType = "image/png", fileSize = 5.mb(), storageKey = null),
            sticker(id = "mp4", mimeType = "video/mp4", fileSize = 5.mb()),
        )

        val filtered = rows.applyOptimizationFilter(OptimizationFilter())

        assertEquals(listOf("png"), filtered.map { it.id })
    }

    @Test
    fun `静态 and 动图 split by motion, so a static GIF is 静态 and an animated GIF is not`() {
        val rows = listOf(
            sticker(id = "static-png", mimeType = "image/png", fileSize = 1.mb()),
            sticker(id = "static-gif", mimeType = "image/gif", fileSize = 1.mb(), isAnimated = false),
            sticker(id = "animated-gif", mimeType = "image/gif", fileSize = 1.mb(), isAnimated = true),
            sticker(id = "webm", mimeType = "video/webm", fileSize = 1.mb(), isAnimated = true),
        )

        assertEquals(
            listOf("static-png", "static-gif"),
            rows.applyOptimizationFilter(OptimizationFilter(type = OptimizationTypeFilter.STILL)).map { it.id },
        )
        assertEquals(
            listOf("animated-gif", "webm"),
            rows.applyOptimizationFilter(OptimizationFilter(type = OptimizationTypeFilter.ANIMATED)).map { it.id },
        )
    }

    @Test
    fun `container chips match the stored format, so GIF includes a static GIF`() {
        // GIF and WebM are animation containers, but the chip asks what the file is stored as, not
        // how it moves: a static GIF is still a GIF and the user filtering for one expects to see it.
        val rows = listOf(
            sticker(id = "png", mimeType = "image/png", fileSize = 1.mb()),
            sticker(id = "jpeg", mimeType = "image/jpeg", fileSize = 1.mb()),
            sticker(id = "webp", mimeType = "image/webp", fileSize = 1.mb()),
            sticker(id = "gif", mimeType = "image/gif", fileSize = 1.mb(), isAnimated = false),
            sticker(id = "webm", mimeType = "video/webm", fileSize = 1.mb(), isAnimated = true),
        )

        assertEquals(
            listOf("gif"),
            rows.applyOptimizationFilter(OptimizationFilter(type = OptimizationTypeFilter.GIF)).map { it.id },
        )
        assertEquals(
            listOf("png"),
            rows.applyOptimizationFilter(OptimizationFilter(type = OptimizationTypeFilter.PNG)).map { it.id },
        )
        assertEquals(
            listOf("jpeg"),
            rows.applyOptimizationFilter(OptimizationFilter(type = OptimizationTypeFilter.JPEG)).map { it.id },
        )
        assertEquals(
            listOf("webp"),
            rows.applyOptimizationFilter(OptimizationFilter(type = OptimizationTypeFilter.WEBP)).map { it.id },
        )
        assertEquals(
            listOf("webm"),
            rows.applyOptimizationFilter(OptimizationFilter(type = OptimizationTypeFilter.WEBM)).map { it.id },
        )
    }

    @Test
    fun `a size preset is a floor, not a band, so larger files stay in the list`() {
        // This is the whole reason the page exists. If ≥2 MB meant "between 2 and 3 MB", the 8 MB
        // animation that most needs compressing would be filtered out by the chip named for it.
        val rows = listOf(
            sticker(id = "one-point-nine", mimeType = "image/png", fileSize = 1.9.mb()),
            sticker(id = "two", mimeType = "image/png", fileSize = 2.mb()),
            sticker(id = "three", mimeType = "image/png", fileSize = 3.mb()),
            sticker(id = "eight", mimeType = "image/png", fileSize = 8.mb()),
        )

        assertEquals(
            listOf("two", "three", "eight"),
            rows.applyOptimizationFilter(OptimizationFilter(size = OptimizationSizeFilter.AT_LEAST_2_MB))
                .map { it.id },
        )
        assertEquals(
            listOf("three", "eight"),
            rows.applyOptimizationFilter(OptimizationFilter(size = OptimizationSizeFilter.AT_LEAST_3_MB))
                .map { it.id },
        )
        assertEquals(
            listOf("eight"),
            rows.applyOptimizationFilter(OptimizationFilter(size = OptimizationSizeFilter.AT_LEAST_4_MB))
                .map { it.id },
        )
    }

    @Test
    fun `the custom threshold is a decimal MB amount, not a rounded integer`() {
        // A user looking at a 2.6 MB file types 2.5, not 3: the field accepts decimals so the
        // threshold has to keep them instead of truncating to a whole megabyte.
        val threshold = (2.5 * MEGABYTE_BYTES).toLong()
        val rows = listOf(
            sticker(id = "just-under", mimeType = "image/png", fileSize = threshold - 1),
            sticker(id = "at-threshold", mimeType = "image/png", fileSize = threshold),
        )
        val filter = OptimizationFilter(
            size = OptimizationSizeFilter.CUSTOM,
            customMegabytes = 2.5,
        )

        assertEquals(threshold, filter.minBytes)
        assertEquals(
            listOf("at-threshold"),
            rows.applyOptimizationFilter(filter).map { it.id },
        )
    }

    @Test
    fun `type and size are both required, not either`() {
        val rows = listOf(
            sticker(id = "big-png", mimeType = "image/png", fileSize = 3.mb()),
            sticker(id = "small-png", mimeType = "image/png", fileSize = 1.mb()),
            sticker(id = "big-gif", mimeType = "image/gif", fileSize = 3.mb(), isAnimated = true),
        )

        assertEquals(
            listOf("big-png"),
            rows.applyOptimizationFilter(
                OptimizationFilter(
                    type = OptimizationTypeFilter.PNG,
                    size = OptimizationSizeFilter.AT_LEAST_2_MB,
                ),
            ).map { it.id },
        )
    }

    @Test
    fun `a row with no recorded size only passes 不限`() {
        // An unknown size cannot be shown to clear a minimum; guessing it does would put a file in
        // a list filtered for being large, which is the opposite of what the chip promises.
        val rows = listOf(sticker(id = "unknown", mimeType = "image/png", fileSize = null))

        assertEquals(
            listOf("unknown"),
            rows.applyOptimizationFilter(OptimizationFilter()).map { it.id },
        )
        assertTrue(
            rows.applyOptimizationFilter(
                OptimizationFilter(size = OptimizationSizeFilter.AT_LEAST_2_MB),
            ).isEmpty(),
        )
    }

    @Test
    fun `重置 restores both dimensions, not just the one that was changed`() {
        assertTrue(OptimizationFilter().isDefault)
        assertFalse(OptimizationFilter(type = OptimizationTypeFilter.GIF).isDefault)
        assertFalse(
            OptimizationFilter(size = OptimizationSizeFilter.AT_LEAST_2_MB).isDefault,
        )
    }

    private fun Int.mb(): Long = this * MEGABYTE_BYTES

    /** 1.9 MB and other decimal sizes the size chips deliberately do not have to use. */
    private fun Double.mb(): Long = (this * MEGABYTE_BYTES).toLong()

    /**
     * One row with every field that matters to the filter filled in and everything else neutral.
     * The defaults for the metadata fields are the ones an import leaves behind.
     */
    private fun sticker(
        id: String,
        mimeType: String,
        fileSize: Long?,
        isAnimated: Boolean = false,
        storageKey: String? = "stickers/$id.${mimeType.substringAfterLast('/')}",
    ): StickerEntity {
        val extension = mimeType.substringAfterLast('/').let { if (it == "svg+xml") "svg" else it }
        return StickerEntity(
            id = id,
            title = id,
            originalFilename = "$id.$extension",
            storageKey = storageKey,
            thumbnailKey = null,
            animatedKey = null,
            mimeType = mimeType,
            fileExt = extension,
            fileSize = fileSize,
            width = 100,
            height = 100,
            isAnimated = isAnimated,
            frameCount = if (isAnimated) 10 else null,
            durationMs = if (isAnimated) 1_000L else null,
            sha256 = null,
            tags = emptyList(),
            categoryId = null,
            searchText = id,
            ocrText = null,
            isFavorite = false,
            useCount = 0L,
            lastUsedAt = null,
            source = "import",
            createdAt = 1_000L,
            updatedAt = null,
        )
    }
}
