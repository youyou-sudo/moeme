package com.moemo.app.media

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The second half of the moe-sticker-bot conversion: `gifsicle --batch -O2 --lossy=60`.
 *
 * FFmpeg writes a correct GIF, but gifsicle is what makes it small: `-O2` re-diffs and crops the
 * frames (the lossless half), and `--lossy=60` lets the LZW encoder change pixels by a bounded
 * amount to lengthen its runs (the lossy half), which is why the bot's files are materially smaller
 * than FFmpeg's own output.
 *
 * gifsicle is a separate program, not a library. It is cross-compiled for the app's ABI and shipped
 * as `libgifsicle.so` so Android extracts it into the read-only native library directory at install
 * time — executing a binary from the app's writable data directory is forbidden since Android 10,
 * while the extracted native libraries are executable. It is GPL-2.0; running it as its own process
 * keeps it separate from the app, and its source is linked from 关于 → 开源组件 and the README.
 *
 * The bundled version is pinned to 1.94 on purpose. gifsicle 1.96 changed what `--lossy` measures
 * (sRGB colour error instead of the old run-length heuristic), and with the bot's `-O2 --lossy=60`
 * a 1.96+ binary writes ~66% more bytes for the same animation. 1.94 is also what Ubuntu 24.04
 * ships, i.e. what the bot's server runs; scripts/build_gifsicle.sh builds exactly that tag.
 */
internal object GifsicleOptimizer {

    /** How long the rewrite of one sticker may take before the process is killed. */
    private const val TIMEOUT_SECONDS = 60L

    /** gifsicle's maximum optimisation level, the one the bot passes. */
    internal const val BEST_COMPRESSION = "-O2"

    /** The bot's lossy budget, as the number a quality profile carries. */
    internal const val LOSSY_LEVEL = 60

    /** The bot's lossy level; higher shrinks more and drifts further from the source colours. */
    internal const val LOSSY = "--lossy=60"

    /** The binary Android extracted from the APK, or null when this build/device has none. */
    fun binary(context: Context): File? {
        val file = File(context.applicationInfo.nativeLibraryDir, "libgifsicle.so")
        return file.takeIf { it.isFile && it.canExecute() }
    }

    /** [optimize] at the bot's own lossy budget (the one the fill path uses). */
    fun optimize(context: Context, gif: File): Boolean = optimize(context, gif, LOSSY_LEVEL)

    /**
     * Rewrites [gif] in place. Returns false when gifsicle is unavailable or failed: the FFmpeg
     * output is still a valid GIF, so a fill must never fail because of the optimiser.
     *
     * [lossy] lets 图片优化's medium/low profiles shrink further than the bot's budget; every caller
     * that does not ask passes [LOSSY_LEVEL], so the fill path keeps the bot's exact output.
     */
    fun optimize(context: Context, gif: File, lossy: Int): Boolean {
        if (!gif.isFile || gif.length() == 0L) return false
        val binary = binary(context) ?: return false
        return runCatching {
            val process = ProcessBuilder(arguments(binary, gif, lossy))
                .redirectErrorStream(true)
                .start()
            // Drain the pipe while the process runs: gifsicle writes a warning per odd frame, and a
            // full pipe would block it until the timeout.
            val drain = Thread {
                runCatching { process.inputStream.readBytes() }
            }.apply {
                isDaemon = true
                start()
            }
            val finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return false
            }
            drain.join(1000)
            process.exitValue() == 0 && gif.length() > 0
        }.getOrDefault(false)
    }

    /** The exact command line, kept apart so it can be asserted without running anything. */
    internal fun arguments(binary: File, gif: File): List<String> = listOf(
        binary.absolutePath,
        "--batch",
        BEST_COMPRESSION,
        LOSSY,
        gif.absolutePath,
    )

    /** [arguments] with an explicit lossy budget, for the profiles that shrink further. */
    internal fun arguments(binary: File, gif: File, lossy: Int): List<String> = listOf(
        binary.absolutePath,
        "--batch",
        BEST_COMPRESSION,
        "--lossy=$lossy",
        gif.absolutePath,
    )
}
