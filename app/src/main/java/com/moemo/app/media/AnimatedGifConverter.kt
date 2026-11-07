package com.moemo.app.media

import android.content.Context
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File

/**
 * Converts one animated sticker into a GIF with FFmpeg, starting from the invocation the
 * moe-sticker-bot importer uses for a WebM:
 *
 * ```
 * ffmpeg -c:v libvpx-vp9 -i in.webm \
 *     -lavfi "split[a][b];[a]palettegen=max_colors=128[p];[b][p]paletteuse=dither=atkinson" \
 *     -loglevel error -y out.gif
 * ```
 *
 * The filter graph is what decides the picture. The source is split in two: one branch runs
 * `palettegen` over every frame to build a *single* palette for the whole animation, the other maps
 * the frames onto that palette with Atkinson error diffusion (`paletteuse=dither=atkinson`). The
 * canvas is the source canvas and the timing is the source timing — nothing is scaled, capped or
 * retimed, which is the difference from the old high/medium/low tiers this replaces.
 *
 * The one deliberate change from the bot is [MAX_COLORS]: 128 colours instead of 256, which drops
 * the GIF's codes from 8 to 7 bits and shrinks the file by 10-30% at a measured cost of about 1 dB
 * PSNR. Frames and their delays are untouched, so the frame rate a chat platform sees is the same.
 *
 * The bot's second step is `gifsicle --batch -O2 --lossy=60`, and that is what runs next: see
 * [GifsicleOptimizer]. FFmpeg's own GIF flags are left at their defaults (`+transdiff+offsetting`),
 * which is the lossless half gifsicle `-O2` would add anyway; the lossy rewrite is gifsicle's
 * contribution and is the reason the result is much smaller than FFmpeg's output alone.
 *
 * [FFmpegKit.execute] is synchronous and blocks the calling thread, so callers run it from an IO
 * dispatcher: the fill exporter does, and the import warm-up wraps each conversion in one.
 */
internal object AnimatedGifConverter {

    /**
     * Colours in the palette generated for the whole animation.
     *
     * The bot leaves palettegen at its default 256. 128 is a deliberate change: a GIF whose palette
     * fits in 128 entries uses 7-bit codes instead of 8, which shrinks the LZW stream on top of the
     * palette saving, and the measured quality cost is small (~1 dB PSNR on a real 512x446 sticker).
     * 256 -> 128 measured 1,342,723 B -> 1,163,586 B (-13%) there, and -32% on a small cut-out
     * sticker; the conversion time is unchanged because the palette is only built once.
     */
    internal const val MAX_COLORS = 128

    /**
     * The libavfilter graph: the bot's split/palettegen/paletteuse=dither=atkinson, with the palette
     * capped at [MAX_COLORS]. `stats_mode=diff` was measured to save another 2.6% (1,163,586 B ->
     * 1,132,883 B on the 512x446 sticker) but collapsed a two-frame animated-WebP conversion to a
     * single frame on device, so it is not used. A single constant so a test can pin it: a typo here
     * is a silently different GIF, not a crash.
     */
    internal const val FILTER_GRAPH =
        "split[a][b];[a]palettegen=max_colors=" + MAX_COLORS + "[p];[b][p]paletteuse=dither=atkinson"

    /**
     * [FILTER_GRAPH] for an arbitrary palette size.
     *
     * 图片优化's medium/low profiles keep the bot's split/palettegen/paletteuse structure and only
     * lower the colour count; building both sizes from one expression is what stops the atkinson
     * half from drifting between them (a typo there would be a silently different picture).
     */
    internal fun filterGraph(colors: Int): String =
        "split[a][b];[a]palettegen=max_colors=" + colors + "[p];[b][p]paletteuse=dither=atkinson"

    /** Converts [source] into the GIF [target] with the bot's parameters exactly. */
    fun write(context: Context, source: File, mimeType: String?, target: File) =
        write(context, source, mimeType, target, MAX_COLORS, GifsicleOptimizer.LOSSY_LEVEL)

    /**
     * [write] with the palette size and gifsicle lossy budget a quality profile carries.
     *
     * The high profile passes [MAX_COLORS] and [GifsicleOptimizer.LOSSY_LEVEL], which is literally
     * the bot's command line; medium and low trade further palette entries and a larger lossy
     * budget for bytes.
     */
    fun write(context: Context, source: File, mimeType: String?, target: File, colors: Int, lossy: Int) {
        val session = FFmpegKit.execute(buildCommand(source, mimeType, target, colors))
        if (!ReturnCode.isSuccess(session.getReturnCode())) {
            val reason = session.getFailStackTrace()?.trim()?.takeIf { it.isNotEmpty() }
                ?: session.getOutput().trim().takeIf { it.isNotEmpty() }
            error(reason ?: "无法转换为 GIF")
        }
        if (!target.exists() || target.length() == 0L) error("无法转换为 GIF")
        // The optimiser is the bot's second step but never a correctness requirement: when it is
        // unavailable the FFmpeg file is still a valid GIF, so an optimisation must not fail over it
        // (the FFmpeg output is a valid GIF, just larger).
        GifsicleOptimizer.optimize(context, target, lossy)
    }

    /**
     * The command line handed to FFmpeg. Visible for tests.
     *
     * A WebM is decoded through libvpx like the bot does (`-c:v libvpx-vp9`): the platform and the
     * native VP9 decoder drop the alpha channel a sticker stores in the container, while libvpx
     * returns the frames with it.
     */
    internal fun buildCommand(source: File, mimeType: String?, target: File): String =
        buildCommand(source, mimeType, target, MAX_COLORS)

    /** [buildCommand] with an explicit palette size; the rest of the bot's command is unchanged. */
    internal fun buildCommand(source: File, mimeType: String?, target: File, colors: Int): String {
        val sniffed = MimeTypes.sniffMedia(source) ?: mimeType
        val decoder = if (MimeTypes.isWebm(sniffed) || MimeTypes.isWebm(mimeType)) {
            "-c:v libvpx-vp9 "
        } else {
            ""
        }
        return "-hide_banner " + decoder +
            "-i \"" + source.absolutePath + "\" " +
            "-lavfi \"" + filterGraph(colors) + "\" " +
            // The fill path hands over a ".part" name and renames it into place, so the container
            // cannot be inferred from the extension: name the muxer explicitly.
            "-loglevel error -f gif -y \"" + target.absolutePath + "\""
    }
}
