package com.moemo.app.core

import com.moemo.app.data.repo.OverlaySettings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 旧版本把圆角存成 dp，升级时要按「当时那一对 dp 与球大小」折成比例，外观才不会跳。
 *
 * 这一步只能在启动时做一次：晚一点用户已经拖过尺寸滑块，dp 与尺寸就不是同一对了，
 * 折算出来的比例会随尺寸漂移。
 */
class OverlaySettingsCornerTest {

    @Test
    fun `the legacy dp corner converts to the percentage that looked the same`() {
        // 24dp 的球上 12dp 正好是正圆；默认的 56dp 球上同一个 12dp 只有四成多。
        assertEquals(100, OverlaySettings.cornerPercentOf(cornerDp = 12, ballSizeDp = 24))
        assertEquals(43, OverlaySettings.cornerPercentOf(cornerDp = 12, ballSizeDp = 56))
        assertEquals(0, OverlaySettings.cornerPercentOf(cornerDp = 0, ballSizeDp = 56))
    }

    @Test
    fun `a legacy corner past half the ball clamps to a circle`() {
        assertEquals(100, OverlaySettings.cornerPercentOf(cornerDp = 60, ballSizeDp = 24))
        assertEquals(OverlaySettings.MAX_BALL_CORNER_PERCENT, OverlaySettings.clampBallCornerPercent(140))
    }
}
