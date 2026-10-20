package com.moemo.app.ui.resources

import com.moemo.app.media.ocr.OcrModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The 资源 row is the only place the model's status and size are stated, so both are pinned here:
 * a row that claimed 已下载 while showing a wrong size — or a size for a model that is not there —
 * would be worse than no row at all.
 */
class ModelStatusTest {

    @Test
    fun `only a complete model reads as downloaded`() {
        assertEquals("已下载", modelStatusLabel(OcrModelStore.Phase.READY))
        assertEquals("未下载", modelStatusLabel(OcrModelStore.Phase.MISSING))
        assertEquals("未下载", modelStatusLabel(OcrModelStore.Phase.FAILED))
        assertEquals("下载中", modelStatusLabel(OcrModelStore.Phase.DOWNLOADING))
    }

    @Test
    fun `a failed download still reads as not downloaded`() {
        // The leftover files are dropped when an attempt fails, so 资源 must not claim otherwise —
        // the row describes what is on disk, not what was once attempted.
        val failed = OcrModelStore.ModelState(OcrModelStore.Phase.FAILED, error = "网络错误")

        assertEquals("未下载", modelStatusLabel(failed.phase))
        assertEquals(false, failed.downloaded)
    }

    @Test
    fun `the size under the model is reported in megabytes`() {
        // The detector, the recogniser and the dictionary together, as shipped upstream.
        assertEquals("20.5 MB", formatModelSize(21_509_645))
    }

    @Test
    fun `smaller files keep the unit that suits them`() {
        // The character table on its own: binary units, so 148,345 bytes reads as 145 KB rather than
        // the 148 KB the byte count suggests.
        assertEquals("145 KB", formatModelSize(148_345))
        assertEquals("512 B", formatModelSize(512))
        assertEquals("0 B", formatModelSize(0))
    }

    @Test
    fun `progress is a percentage of the whole model, and only while there is a total`() {
        val half = OcrModelStore.ModelState(OcrModelStore.Phase.DOWNLOADING, received = 10, total = 20)
        assertEquals(50, half.percent)

        val unknown = OcrModelStore.ModelState(OcrModelStore.Phase.DOWNLOADING, received = 10, total = 0)
        assertNull(unknown.percent)
    }
}
