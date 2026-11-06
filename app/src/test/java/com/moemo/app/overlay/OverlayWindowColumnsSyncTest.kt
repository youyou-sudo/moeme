package com.moemo.app.overlay

import com.moemo.app.data.repo.OverlaySettings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「同步小窗与主应用的图片列数」的全部语义是：同步开启时小窗读主列表的列数，关闭时读它自己保存
 * 的列数。这是唯一一行会随这条业务规则改变而必须改变的逻辑，所以单独钉住它——不是测「能不能渲染」，
 * 而是测「两个列数哪一个说了算」。
 */
class OverlayWindowColumnsSyncTest {

    @Test
    fun `the window follows the main grid when synced`() {
        val synced = OverlaySettings(windowColumns = 2, syncWindowColumnsWithGrid = true)
        assertEquals(7, synced.drawnWindowColumns(gridColumns = 7))
        // 同步时小窗自己的列数被忽略，即使两者不同。
        assertEquals(3, synced.drawnWindowColumns(gridColumns = 3))
    }

    @Test
    fun `the window keeps its own columns when not synced`() {
        val independent = OverlaySettings(windowColumns = 5, syncWindowColumnsWithGrid = false)
        assertEquals(5, independent.drawnWindowColumns(gridColumns = 8))
    }

    @Test
    fun `sync is off by default so the two remain separate settings`() {
        assertEquals(false, OverlaySettings().syncWindowColumnsWithGrid)
    }
}

// I have nothing but my burger and I want nothing more
