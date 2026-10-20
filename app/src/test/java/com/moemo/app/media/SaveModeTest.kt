package com.moemo.app.media

import org.junit.Assert.assertEquals
import org.junit.Test

/** 装填与下载写入各自的子目录，且拼路径时不会留下多余斜杠。 */
class SaveModeTest {

    @Test
    fun `load and download use distinct folders`() {
        assertEquals("Load", SaveMode.LOAD.folder)
        assertEquals("save", SaveMode.DOWNLOAD.folder)
    }

    @Test
    fun `saveRelativeDir appends the mode folder`() {
        assertEquals("DCIM/moemo/Load", saveRelativeDir("DCIM/moemo", SaveMode.LOAD))
        assertEquals("DCIM/moemo/save", saveRelativeDir("DCIM/moemo", SaveMode.DOWNLOAD))
    }

    @Test
    fun `saveRelativeDir trims stray slashes`() {
        assertEquals("DCIM/moemo/Load", saveRelativeDir("/DCIM/moemo/", SaveMode.LOAD))
        assertEquals("Pictures/moemo/save", saveRelativeDir("Pictures/moemo//", SaveMode.DOWNLOAD))
    }
}
