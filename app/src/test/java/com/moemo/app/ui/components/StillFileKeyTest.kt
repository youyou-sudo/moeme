package com.moemo.app.ui.components

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 分类图标和格子里的图一样，优先用磁盘上的海报：海报是 GIF/WebM 的第一帧、保留透明通道，所以一个
 * 动图分类的图标也不会自己动起来。海报还没生成时，静态原图回退到原图；动图则由动画自己出图。
 *
 * A WebM is the case this rule exists for: it has no still decoder, so handing the original to one
 * draws nothing at all — a blank tile in a selection and the folder glyph on a category mark. A GIF or
 * animated WebP, on the other hand, is a picture: the still decoder takes its first frame.
 */
class StillFileKeyTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the poster wins while it is on disk`() {
        onDisk(THUMB)
        onDisk(ORIGINAL_GIF)
        assertEquals(THUMB, stillFileKey(folder.root, THUMB, ORIGINAL_WEBM, originalIsStill = false))
        assertEquals(THUMB, stillFileKey(folder.root, THUMB, ORIGINAL_GIF, originalIsStill = true))
    }

    @Test
    fun `a poster key with no file behind it falls back to a still original`() {
        onDisk(ORIGINAL_GIF)
        assertEquals(
            ORIGINAL_GIF,
            stillFileKey(folder.root, THUMB, ORIGINAL_GIF, originalIsStill = true),
        )
    }

    @Test
    fun `a still sticker that never got a poster uses its original`() {
        assertEquals(
            ORIGINAL_GIF,
            stillFileKey(folder.root, null, ORIGINAL_GIF, originalIsStill = true),
        )
    }

    @Test
    fun `a webm with no poster has no still to draw`() {
        // No still decoder can read a WebM, so the original is not a fallback: the tile plays the
        // animation instead (see WebmSticker), and a surface that cannot play keeps its glyph.
        assertNull(stillFileKey(folder.root, null, ORIGINAL_WEBM, originalIsStill = false))
        assertNull(stillFileKey(folder.root, MISSING_THUMB, ORIGINAL_WEBM, originalIsStill = false))
    }

    @Test
    fun `a half-written poster is not a poster`() {
        // A failed encode leaves an empty file; offering it would blank the tile just as surely.
        emptyOnDisk(THUMB)
        onDisk(ORIGINAL_GIF)
        assertEquals(
            ORIGINAL_GIF,
            stillFileKey(folder.root, THUMB, ORIGINAL_GIF, originalIsStill = true),
        )
        assertNull(stillFileKey(folder.root, THUMB, ORIGINAL_WEBM, originalIsStill = false))
    }

    @Test
    fun `no keys means nothing to draw`() {
        assertNull(stillFileKey(folder.root, null, null, originalIsStill = true))
    }

    /** A picture on disk: the rule treats a zero-byte file as a failed write, so it must have bytes. */
    private fun onDisk(key: String) {
        val file = File(folder.root, key)
        file.parentFile?.mkdirs()
        file.writeBytes(byteArrayOf(1))
    }

    /** What a failed encode leaves behind: a file that exists and holds nothing. */
    private fun emptyOnDisk(key: String) {
        val file = File(folder.root, key)
        file.parentFile?.mkdirs()
        file.createNewFile()
    }

    private companion object {
        const val THUMB = "stickers/thumb/id-1.webp"
        const val MISSING_THUMB = "stickers/thumb/gone.webp"
        const val ORIGINAL_GIF = "stickers/id-1.gif"
        const val ORIGINAL_WEBM = "stickers/id-1.webm"
    }
}
