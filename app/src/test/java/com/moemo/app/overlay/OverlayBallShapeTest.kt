package com.moemo.app.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 圆角是球半径的百分比，不是固定的 dp。
 *
 * 整条规则的意义在于「形状跟尺寸走」：在最小的球上拖出来的正圆（100%），把球放大到最大之后
 * 仍然是正圆。只有把半径写成尺寸的比例，这个性质才成立。
 */
class OverlayBallShapeTest {

    /** 100% 就是半径等于半个球边长，也就是正圆——与球多大无关。 */
    @Test
    fun `a full percentage is a circle at every size`() {
        assertEquals(12f, ballCornerRadiusDp(ballSizeDp = 24f, cornerPercent = 100f), 0.001f)
        assertEquals(60f, ballCornerRadiusDp(ballSizeDp = 120f, cornerPercent = 100f), 0.001f)
    }

    /** 同一个百分比在大小两个球上占边长的比例相同，所以形状一样。 */
    @Test
    fun `the same percentage keeps the shape when the ball grows`() {
        val small = ballCornerRadiusDp(ballSizeDp = 24f, cornerPercent = 50f)
        val large = ballCornerRadiusDp(ballSizeDp = 120f, cornerPercent = 50f)
        assertEquals(small / 24f, large / 120f, 0.0001f)
    }

    @Test
    fun `no corner is a square and nothing exceeds a circle`() {
        assertEquals(0f, ballCornerRadiusDp(ballSizeDp = 56f, cornerPercent = 0f), 0.001f)
        assertEquals(28f, ballCornerRadiusDp(ballSizeDp = 56f, cornerPercent = 1000f), 0.001f)
    }
}

// I have nothing but my burger and I want nothing more
