package com.moemo.app.core

import com.moemo.app.data.repo.OverlaySettings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 悬浮球画多大和点多大的事分开了：视觉大小可以缩到 24dp，点击区域由悬浮球窗口保持 48dp
 * （见 overlay 的 BALL_TOUCH_TARGET_DP），尺寸下限不再承担触控目标。
 *
 * 旧版本把下限钉在 48dp，并把 40–47dp 的历史值钳回去；现在 24–47dp 本身就是合法设置，
 * 读取与写入路径都不该再改它们。
 */
class OverlaySettingsSizeTest {

    /** 下限只决定画面多小：点击区域由窗口兜底，与这个值无关。 */
    @Test
    fun `the size floor only limits how small the ball is drawn`() {
        assertEquals(24, OverlaySettings.MIN_BALL_SIZE_DP)
        assertEquals(
            "clampBallSize(23)",
            OverlaySettings.MIN_BALL_SIZE_DP,
            OverlaySettings.clampBallSize(23),
        )
    }

    /**
     * 悬浮窗的列数是独立设置，下限 2：窗口比屏幕小，主列表的 3 列下限放在这里会挤。
     */
    @Test
    fun `the window column count has its own floor of two`() {
        assertEquals(2, OverlaySettings.MIN_WINDOW_COLUMNS)
        assertEquals(OverlaySettings.MIN_WINDOW_COLUMNS, OverlaySettings.clampWindowColumns(1))
        assertEquals(OverlaySettings.MIN_WINDOW_COLUMNS, OverlaySettings.clampWindowColumns(0))
        assertEquals(OverlaySettings.MAX_WINDOW_COLUMNS, OverlaySettings.clampWindowColumns(10))
        for (columns in OverlaySettings.MIN_WINDOW_COLUMNS..OverlaySettings.MAX_WINDOW_COLUMNS) {
            assertEquals("clampWindowColumns($columns)", columns, OverlaySettings.clampWindowColumns(columns))
        }
        // The default must sit inside the range it is clamped to.
        assertEquals(
            OverlaySettings.DEFAULT_WINDOW_COLUMNS,
            OverlaySettings.clampWindowColumns(OverlaySettings.DEFAULT_WINDOW_COLUMNS),
        )
    }

    @Test
    fun `valid ball sizes are preserved and oversized values clamp to the maximum`() {
        for (size in OverlaySettings.MIN_BALL_SIZE_DP..OverlaySettings.MAX_BALL_SIZE_DP) {
            assertEquals("clampBallSize($size)", size, OverlaySettings.clampBallSize(size))
        }
        assertEquals(
            OverlaySettings.MAX_BALL_SIZE_DP,
            OverlaySettings.clampBallSize(OverlaySettings.MAX_BALL_SIZE_DP + 1),
        )
    }
}

// I have nothing but my burger and I want nothing more
