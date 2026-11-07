package com.moemo.app.media

/**
 * The three compression profiles 图片优化 offers, and the numbers behind them.
 *
 * HIGH is deliberately not a new recipe: it is exactly the moe-sticker-bot GIF pipeline this app
 * already ships for animations (palettegen at [gifColors] colours, paletteuse dither=atkinson, then
 * gifsicle `-O2 --lossy=[gifLossy]`). A 高质量 result that differed from the bot's would mean two
 * definitions of "high quality" for the same sticker, and the user asked for the existing one.
 * Static art is held back even further: a lossless source (PNG/BMP/static GIF) stays lossless,
 * and an already-lossy source (JPEG/HEIC/WebP) is re-encoded at near-transparent quality, which is
 * the smallest loss the format allows.
 *
 * MEDIUM and LOW trade picture quality for bytes — fewer palette entries and a larger gifsicle
 * lossy budget for animations, a lower libwebp quality for stills. They are ordered strictly by
 * how much they give up; a test pins the ordering so the profiles can never quietly collide.
 *
 * [label] and [description] are UI copy; [params] is the human-readable record stored on every
 * optimisation row (压缩记录), so a row saved by an earlier build still explains itself after the
 * defaults here change.
 */
enum class OptimizationQuality(
    val label: String,
    val description: String,
    /** Palette entries the whole animation is quantised to (FFmpeg palettegen max_colors). */
    val gifColors: Int,
    /** gifsicle's lossy budget; higher lets the LZW encoder drift further from the source colours. */
    val gifLossy: Int,
    /** libwebp quality for a lossy still re-encode (and the platform fallback's quality). */
    val stillQuality: Int,
) {
    HIGH("高质量", "动图沿用 webm→GIF 压缩参数；静态图尽量不损画质", 128, 60, 95),
    MEDIUM("中质量", "更小的文件，细节有可见损失", 96, 100, 85),
    LOW("低质量", "体积最小，画质明显下降", 64, 160, 70);

    /** The container an optimisation of this profile produces. Animated art is always GIF. */
    fun outputExtension(isAnimated: Boolean): String = if (isAnimated) "gif" else "webp"

    /** The media type matching [outputExtension]. */
    fun outputMimeType(isAnimated: Boolean): String = if (isAnimated) "image/gif" else "image/webp"

    /**
     * What was done to the picture, in words the 压缩记录 section can show as-is.
     *
     * [lossless] only matters for stills and must come from [MediaConverter.isLosslessSource], which
     * is the rule the encoder actually applies: encoding a JPEG's pixels losslessly would inflate the
     * file without recovering any detail.
     */
    fun params(animated: Boolean, lossless: Boolean): String = when {
        animated ->
            "palettegen max_colors=$gifColors + paletteuse dither=atkinson；" +
                "gifsicle -O2 --lossy=$gifLossy"
        lossless -> "无损 WebP"
        else -> "有损 WebP q$stillQuality"
    }

    companion object {
        /**
         * The profile a stored [name] denotes. Unknown names fall back to [HIGH]: rows written by a
         * newer build can name a profile this build does not have, and dropping their label — or
         * worse, treating a valid pending file as junk — would lose work the user did not ask to
         * lose. HIGH is also the least destructive choice if a row really is mislabelled.
         */
        fun fromName(name: String?): OptimizationQuality =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: HIGH
    }
}
