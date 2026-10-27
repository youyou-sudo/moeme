package com.moemo.app.ui.settings

import com.moemo.app.data.repo.ColorMode
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 主题模式预览必须表达该模式将实际使用的明暗方案。
 *
 * 浅色与深色曾经共用同一个布尔参数，因此两张卡都绘制浅色界面；用户选择深色时看到的预览
 * 却仍是浅色。null 单独代表系统的明暗混合预览，不能与两种固定模式混在一起。
 */
class AppearancePreviewModeTest {

    @Test
    fun `light and dark modes resolve to different preview palettes`() {
        assertEquals(false, ColorMode.LIGHT.previewDarkness())
        assertEquals(true, ColorMode.DARK.previewDarkness())
    }

    @Test
    fun `system mode keeps the split light and dark preview`() {
        assertEquals(null, ColorMode.SYSTEM.previewDarkness())
    }
}

// I have nothing but my burger and I want nothing more
