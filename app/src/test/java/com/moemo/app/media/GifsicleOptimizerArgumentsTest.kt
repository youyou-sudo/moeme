package com.moemo.app.media

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The exact gifsicle invocation from the moe-sticker-bot importer: the same optimisation level and
 * the same lossy budget, on the file FFmpeg just wrote. The binary itself is verified on a device by
 * GifsicleOptimizerTest; this pins the arguments that decide the output.
 */
class GifsicleOptimizerArgumentsTest {

    @Test
    fun `the bot's flags are passed in batch mode`() {
        val binary = File("/data/app/lib/arm64/libgifsicle.so")
        val gif = File("/data/user/0/com.moemo.app/cache/fill/sticker.gif.part")

        assertEquals(
            listOf(
                binary.absolutePath,
                "--batch",
                "-O2",
                "--lossy=60",
                gif.absolutePath,
            ),
            GifsicleOptimizer.arguments(binary, gif),
        )
    }
}
