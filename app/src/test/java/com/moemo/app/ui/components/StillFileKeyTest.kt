package com.moemo.app.ui.components

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 分类图标和格子里的图一样，优先用磁盘上的海报：海报是 GIF 的第一帧、保留透明通道，所以一个
 * 动图分类的图标也不会自己动起来。海报还没生成时才回退到原图。
 */
class StillFileKeyTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the poster wins while it is on disk`() {
        onDisk(THUMB)
        assertEquals(THUMB, stillFileKey(folder.root, THUMB, ORIGINAL))
    }

    @Test
    fun `a poster key with no file behind it falls back to the original`() {
        assertEquals(ORIGINAL, stillFileKey(folder.root, THUMB, ORIGINAL))
    }

    @Test
    fun `a sticker that never got a poster uses its original`() {
        assertEquals(ORIGINAL, stillFileKey(folder.root, null, ORIGINAL))
    }

    @Test
    fun `no keys means nothing to draw`() {
        assertNull(stillFileKey(folder.root, null, null))
    }

    private fun onDisk(key: String) {
        val file = File(folder.root, key)
        file.parentFile?.mkdirs()
        file.createNewFile()
    }

    private companion object {
        const val THUMB = "stickers/thumb/id-1.webp"
        const val ORIGINAL = "stickers/id-1.gif"
    }
}
