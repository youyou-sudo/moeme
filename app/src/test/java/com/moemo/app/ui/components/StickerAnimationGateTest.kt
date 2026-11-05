package com.moemo.app.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网格里的动图到底允不允许播——三页 keep-composed 时代的核心判定。
 *
 * The three tab pages are kept composed for the whole session (AppRoot's pager), so a grid that is
 * not the page on screen is still alive and, before this gate, still decoding every frame: the
 * measured 48% AnimatedImageTh / 29.6% RenderThread while the user sat on 设置. The first test is
 * that exact situation and must stay false — it is the reason the gate exists, not a corner case.
 *
 * The gate is page-level, never scroll-level: pausing while scrolling swapped tiles to their posters
 * and dropped the decoded animation (Coil caches no animated result), which flashed on every gesture.
 * A page boundary is safe because the poster under the animation covers the restart, so a returned
 * page may resume — see [StickerImage].
 */
class StickerAnimationGateTest {

    @Test
    fun `a page the user is not on does not animate even while the window is resumed`() {
        // The regression: 首页 stays composed while 设置 is on screen. Resumed + no reduced motion,
        // but the page is inactive — the home grid must not keep decoding in the background.
        assertFalse(
            stickerAnimationsAllowed(
                pageActive = false,
                windowResumed = true,
                reduceMotion = false,
            ),
        )
    }

    @Test
    fun `the page on screen animates while the window is resumed`() {
        assertTrue(
            stickerAnimationsAllowed(
                pageActive = true,
                windowResumed = true,
                reduceMotion = false,
            ),
        )
    }

    @Test
    fun `a backgrounded window stops even the page it was last on`() {
        // Same freshness as the WebM check, extended to GIF/animated WebP, which otherwise keep
        // decoding in the background because they animate themselves.
        assertFalse(
            stickerAnimationsAllowed(
                pageActive = true,
                windowResumed = false,
                reduceMotion = false,
            ),
        )
    }

    @Test
    fun `reduced motion keeps posters still on the visible page`() {
        assertFalse(
            stickerAnimationsAllowed(
                pageActive = true,
                windowResumed = true,
                reduceMotion = true,
            ),
        )
    }
}
