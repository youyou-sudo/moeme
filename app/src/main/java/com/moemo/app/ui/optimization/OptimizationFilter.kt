package com.moemo.app.ui.optimization

import com.moemo.app.data.db.StickerEntity
import com.moemo.app.media.ImageOptimizer
import com.moemo.app.media.MimeTypes

/**
 * The unit a size preset names: a binary megabyte, the same one `formatBytes` shows a file in, so
 * 「≥2 MB」 means the number a tile prints is at least 2.0 MB rather than 2 000 000 bytes. If the
 * preset and the label disagreed, a 1.9 MB tile would sit under a select reading 「≥2 MB」 and the
 * filter would look broken to the one person it is supposed to help.
 */
internal const val MEGABYTE_BYTES: Long = 1024L * 1024L

/**
 * The file-type options in the 类型 select above the grid.
 *
 * 静态/动图 ask about motion and the rest ask about the container, because both are questions
 * someone opening a "make these smaller" page actually asks: 动图 finds the animations, whose
 * high-quality path is the app's existing WebM→GIF pipeline, while GIF / WebM narrow by what the
 * animation is stored as. PNG / JPEG / WebP narrow the stills, whose lossless and lossy
 * treatments differ — a PNG can stay lossless, a JPEG cannot.
 */
enum class OptimizationTypeFilter(val label: String) {
    ALL("全部"),
    STILL("静态"),
    ANIMATED("动图"),
    GIF("GIF"),
    PNG("PNG"),
    JPEG("JPEG"),
    WEBP("WebP"),
    WEBM("WebM"),
}

/**
 * The size options in the 大小 select.
 *
 * Every preset is a **minimum**, not a band: this page exists to reclaim bytes, so 「≥4 MB」 means
 * "show me everything big enough to be worth compressing". A file larger than the preset is exactly
 * what the user came to find; a band would hide the 8 MB file behind a 「≥4 MB」 preset, which is the
 * opposite of useful.
 */
enum class OptimizationSizeFilter(val label: String, val megabytes: Double?) {
    UNLIMITED("不限", null),
    AT_LEAST_2_MB("≥2 MB", 2.0),
    AT_LEAST_3_MB("≥3 MB", 3.0),
    AT_LEAST_4_MB("≥4 MB", 4.0),

    /** The one preset whose number comes from the dialog rather than from the list. */
    CUSTOM("自定义", null),
}

/**
 * What the 筛选 tab is currently filtered to.
 *
 * The custom number is kept on the filter rather than in the dialog so reopening 自定义 edits the
 * value the user last chose instead of starting from an empty field, and so a filter can be
 * described (and tested) without the dialog being on screen.
 */
data class OptimizationFilter(
    val type: OptimizationTypeFilter = OptimizationTypeFilter.ALL,
    val size: OptimizationSizeFilter = OptimizationSizeFilter.UNLIMITED,
    /** The last number entered in the 自定义 dialog, in MB. */
    val customMegabytes: Double? = null,
) {
    /** The floor in bytes; zero for 不限, which every row clears. */
    val minBytes: Long
        get() {
            val megabytes = if (size == OptimizationSizeFilter.CUSTOM) {
                customMegabytes
            } else {
                size.megabytes
            }
            return megabytes?.let { (it * MEGABYTE_BYTES).toLong() } ?: 0L
        }

    /** True when nothing is excluded, which is what 重置 restores. */
    val isDefault: Boolean
        get() = type == OptimizationTypeFilter.ALL && size == OptimizationSizeFilter.UNLIMITED
}

/**
 * The rows the 筛选 grid draws, in the order the library emitted them.
 *
 * Top-level and pure rather than a private method of the screen, so the rule for "what this page
 * can actually compress" is pinned by a unit test instead of by whatever a device happens to show.
 */
internal fun List<StickerEntity>.applyOptimizationFilter(filter: OptimizationFilter): List<StickerEntity> =
    filter { sticker -> sticker.matchesOptimizationFilter(filter) }

internal fun StickerEntity.matchesOptimizationFilter(filter: OptimizationFilter): Boolean {
    // SVG is drawn by a vector rasteriser rather than by the image pipeline, so it is neither a
    // file ImageOptimizer can read nor one whose bytes it could replace. Hiding it is better than
    // offering an 优化 button that would fail on the one format the library stores but cannot
    // compress.
    if (!isOptimizable()) return false
    if (!matchesType(filter.type)) return false
    // An unknown size passes only 不限: a minimum claim cannot be checked against a size that was
    // never recorded, and guessing it qualifies would put a file in a list filtered for being large.
    return (fileSize ?: 0L) >= filter.minBytes
}

/**
 * Whether this row can be handed to the optimizer at all.
 *
 * [ImageOptimizer.isOptimizable] is the one owner of that rule: a copy here would let the filter
 * offer a tile whose 优化 button the encoder refuses for a container it cannot read. Keeping the
 * same predicate is what makes the tile, the batch and the failure message agree.
 */
internal fun StickerEntity.isOptimizable(): Boolean = ImageOptimizer.isOptimizable(this)

private fun StickerEntity.matchesType(type: OptimizationTypeFilter): Boolean = when (type) {
    OptimizationTypeFilter.ALL -> true
    OptimizationTypeFilter.STILL -> !isAnimated
    OptimizationTypeFilter.ANIMATED -> isAnimated
    OptimizationTypeFilter.GIF -> mimeType.isMime("image/gif")
    OptimizationTypeFilter.PNG -> mimeType.isMime("image/png")
    OptimizationTypeFilter.JPEG -> mimeType.isMime("image/jpeg")
    OptimizationTypeFilter.WEBP -> mimeType.isMime("image/webp")
    OptimizationTypeFilter.WEBM -> MimeTypes.isWebm(mimeType)
}

private fun String?.isMime(expected: String): Boolean =
    this != null && equals(expected, ignoreCase = true)
