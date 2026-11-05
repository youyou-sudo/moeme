package com.moemo.app.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 设置里的悬浮球大小滑块必须边拖边缩，而不是松手才变。
 *
 * 拖动中的尺寸走容器里的实时预览（不写 DataStore，否则每一步都多一次存储往返），松手写入设置
 * 之后才回到设置值；预览始终只存在于当前进程。
 */
class OverlayBallPreviewSizeTest {

    /** 手指还在滑块上时，画的是预览值，不是已经存下来的值。 */
    @Test
    fun `the drag preview wins over the stored size while it is set`() {
        val ball = OverlayBallState()
        ball.previewSizeDp = 72f
        assertEquals(72f, ball.drawnSizeDp(storedSizeDp = 40), 0f)
    }

    /** 没有拖动时画设置值：预览是临时的，不能变成第二个真相。 */
    @Test
    fun `the stored size is drawn when nothing is being previewed`() {
        val ball = OverlayBallState()
        assertEquals(40f, ball.drawnSizeDp(storedSizeDp = 40), 0f)
    }
}

// I have nothing but my burger and I want nothing more
