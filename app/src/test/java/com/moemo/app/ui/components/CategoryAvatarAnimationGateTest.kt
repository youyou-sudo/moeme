package com.moemo.app.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分类头像到底允不允许播动图——它有两个各自独立、必须求与的理由。
 *
 * 一是 T1 的页面级/生命周期级门控（[stickerAnimationsAllowed]）：三页 keep-composed，停在设置页时
 * 分类胶囊条与分类列表行的头像仍会解码动图，这是 AnimatedImageTh 归不了零的残留来源。二是本文件
 * 所属的 [CategoryAvatar] 早就有的「拖动时不动」——被拖动的那一行在手指下移动，再叠一层运动是噪音。
 *
 * 两个理由谁都不能覆盖谁：页面活跃不能解除拖动时的暂停，拖动时的暂停也不能让非当前页偷偷播。
 * 这正是 [categoryAvatarsAnimate] 把 `&& !dragging` 放在页面门控之后而不是并列覆盖的原因。
 */
class CategoryAvatarAnimationGateTest {

    @Test
    fun `an avatar on a page the user is not on stays still even while resumed`() {
        // 回归场景：停在设置页时分类页的分类头像仍在后台解码动图。resumed + 未开减少动效，但页面
        // 不活跃——它必须停。
        assertFalse(
            categoryAvatarsAnimate(
                pageActive = false,
                windowResumed = true,
                reduceMotion = false,
                dragging = false,
            ),
        )
    }

    @Test
    fun `an avatar on the visible page animates while resumed and not dragging`() {
        assertTrue(
            categoryAvatarsAnimate(
                pageActive = true,
                windowResumed = true,
                reduceMotion = false,
                dragging = false,
            ),
        )
    }

    @Test
    fun `reduced motion keeps avatars as posters even on the visible page`() {
        assertFalse(
            categoryAvatarsAnimate(
                pageActive = true,
                windowResumed = true,
                reduceMotion = true,
                dragging = false,
            ),
        )
    }

    @Test
    fun `a dragged avatar stays still even on the visible page`() {
        // 原有语义不能被新加的页面活跃态覆盖：页面活跃且前台，但正在拖动 → 停。
        assertFalse(
            categoryAvatarsAnimate(
                pageActive = true,
                windowResumed = true,
                reduceMotion = false,
                dragging = true,
            ),
        )
    }
}
