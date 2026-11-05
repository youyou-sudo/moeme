package com.moemo.app.media

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The conversion itself runs inside FFmpeg, so what this module owns is the command line: the
 * decoder (libvpx for a WebM, because only it keeps the alpha channel) and the filter graph the
 * moe-sticker-bot importer uses. A wrong flag here does not crash — it silently produces a
 * different GIF — so both are pinned by tests rather than by a comment.
 */
class AnimatedGifConverterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var source: File
    private lateinit var target: File

    @Before
    fun setUp() {
        source = temp.newFile("sticker.webm").also {
            // The EBML magic is enough for the mime sniffer to call this a WebM.
            it.writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()))
        }
        target = File(temp.root, "sticker.gif")
    }

    @Test
    fun `a webm is decoded through libvpx`() {
        val command = AnimatedGifConverter.buildCommand(source, "video/webm", target)

        assertTrue(command, command.contains("-c:v libvpx-vp9"))
    }

    @Test
    fun `the bot filter graph is the one that runs`() {
        val command = AnimatedGifConverter.buildCommand(source, "video/webm", target)

        assertTrue(
            command,
            command.contains(
                "-lavfi \"split[a][b];[a]palettegen=max_colors=128[p];[b][p]paletteuse=dither=atkinson\"",
            ),
        )
        assertTrue(
            "palettegen and paletteuse must be the two halves of one split, not two passes",
            AnimatedGifConverter.FILTER_GRAPH ==
                "split[a][b];[a]palettegen=max_colors=" + AnimatedGifConverter.MAX_COLORS +
                "[p];[b][p]paletteuse=dither=atkinson",
        )
    }

    @Test
    fun `an animated webp is not forced through the vp9 decoder`() {
        val webp = temp.newFile("sticker.webp").apply {
            writeBytes(byteArrayOf(0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x45, 0x42, 0x50))
        }

        val command = AnimatedGifConverter.buildCommand(webp, "image/webp", target)

        assertFalse(command, command.contains("libvpx-vp9"))
    }

    @Test
    fun `the output is written as gif over the part file`() {
        val part = File(temp.root, "sticker.gif.part")

        val command = AnimatedGifConverter.buildCommand(source, "video/webm", part)

        assertTrue("the fill path writes a .part file", command.contains("-f gif"))
        assertTrue(command, command.contains("-y"))
        assertTrue(command, command.contains("-loglevel error"))
        assertTrue("the source is quoted", command.contains("-i \"" + source.absolutePath + "\""))
        assertTrue("the target is quoted", command.endsWith("\"" + part.absolutePath + "\""))
    }
}
