package com.moemo.app.core

import com.moemo.app.data.repo.GridSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 主列表每行图片数量在 3..9 之间逐档可调，越界的值吸附到最近的一端。
 *
 * 3 是列表的下限：一屏只放一两张时每张都要占满宽度，翻起来比缩略图还累。悬浮窗是另一套列数
 * （[com.moemo.app.data.repo.OverlaySettings.windowColumns]，下限 2），见 OverlaySettingsSizeTest。
 *
 * 这个值直接就是网格的列数：写进 preferences 的必须是网格能渲染的列数，0 列或 10 列会让
 * LazyVerticalGrid 收到一个它没法布局的参数；同时也不能把用户选中的偶数偷偷改成奇数——那样
 * 滑杆会在两档之间来回跳，看起来像是没跟上手指。
 */
class GridSettingsColumnsTest {

    @Test
    fun `the adjustable range is 3 to 9 and the default sits inside it`() {
        assertEquals(3, GridSettings.MIN_COLUMNS)
        assertEquals(9, GridSettings.MAX_COLUMNS)
        assertEquals(4, GridSettings.DEFAULT_COLUMNS)
        assertTrue(
            "default is outside the adjustable range",
            GridSettings.DEFAULT_COLUMNS in GridSettings.MIN_COLUMNS..GridSettings.MAX_COLUMNS,
        )
    }

    @Test
    fun `every count in range is left alone, even or odd`() {
        for (count in GridSettings.MIN_COLUMNS..GridSettings.MAX_COLUMNS) {
            assertEquals("clampColumns($count)", count, GridSettings.clampColumns(count))
        }
    }

    @Test
    fun `out of range counts clamp to the nearest end`() {
        for (low in listOf(-100, -1, 0)) {
            assertEquals(
                "clampColumns($low)",
                GridSettings.MIN_COLUMNS,
                GridSettings.clampColumns(low),
            )
        }
        for (high in listOf(10, 11, 99, 1000)) {
            assertEquals(
                "clampColumns($high)",
                GridSettings.MAX_COLUMNS,
                GridSettings.clampColumns(high),
            )
        }
    }

    @Test
    fun `a clamped count is always renderable`() {
        for (count in -8..20) {
            val clamped = GridSettings.clampColumns(count)
            assertTrue(
                "clampColumns($count) = $clamped is outside 3..9",
                clamped in GridSettings.MIN_COLUMNS..GridSettings.MAX_COLUMNS,
            )
        }
    }
}

// I have nothing but my burger and I want nothing more
