package com.moemo.app.core

import com.moemo.app.data.repo.OverlaySettings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 悬浮球同时就是它的触摸目标，因此尺寸下限必须是 48dp。
 *
 * 旧版本允许保存 40–47dp；读取路径必须把这些历史值钳回 48dp，否则升级后仍会留下一个
 * 无法可靠点按的悬浮球。写入路径复用同一个钳制函数，因此新值也不会再次越界。
 */
class OverlaySettingsSizeTest {

    @Test
    fun `ball size never drops below the 48dp touch target`() {
        assertEquals(48, OverlaySettings.MIN_BALL_SIZE_DP)
        for (storedSize in 40..47) {
            assertEquals(
                "clampBallSize($storedSize)",
                OverlaySettings.MIN_BALL_SIZE_DP,
                OverlaySettings.clampBallSize(storedSize),
            )
        }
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
