package com.moemo.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 文件夹名取自 SAF tree 文档 id 的最后一段，用来给文件夹导入建同名分类。 */
class FolderNameTest {

    @Test
    fun `reads the name after the volume separator`() {
        assertEquals("moemo", folderNameFromTreeDocumentId("primary:DCIM/moemo"))
    }

    @Test
    fun `reads the name after the volume separator and leading slashes`() {
        assertEquals("faces", folderNameFromTreeDocumentId("raw:/sdcard/Pictures/faces"))
    }

    @Test
    fun `reads a nested name`() {
        assertEquals("表情包", folderNameFromTreeDocumentId("primary:DCIM/moemo/表情包"))
    }

    @Test
    fun `ignores trailing slashes`() {
        assertEquals("moemo", folderNameFromTreeDocumentId("primary:DCIM/moemo/"))
    }

    @Test
    fun `reads a name that is the whole id`() {
        assertEquals("moemo", folderNameFromTreeDocumentId("moemo"))
    }

    @Test
    fun `no name for blank or missing ids`() {
        assertNull(folderNameFromTreeDocumentId(null))
        assertNull(folderNameFromTreeDocumentId(""))
        assertNull(folderNameFromTreeDocumentId("  "))
        assertNull(folderNameFromTreeDocumentId("primary:/"))
    }
}
