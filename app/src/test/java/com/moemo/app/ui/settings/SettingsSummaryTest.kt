package com.moemo.app.ui.settings

import com.moemo.app.data.repo.ColorMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one line 设置 shows for a group it no longer shows inline.
 *
 * 外观 was collapsed into a single entry, and that entry carries the current value of the two things
 * people open 外观 to change. The summary is the whole justification for collapsing it: a row reading
 * only "外观" would hide the answer to "is it already dark?", which is the question that sends people
 * into the page in the first place — and that answer can change without the user ever leaving 设置.
 */
class SettingsSummaryTest {

    @Test
    fun `the summary names the colour mode and the column count`() {
        assertEquals("深色 · 每行 3 张", appearanceSummary(false, ColorMode.DARK, 3))
        assertEquals("浅色 · 每行 7 张", appearanceSummary(false, ColorMode.LIGHT, 7))
    }

    /**
     * The wallpaper palette is what the app is actually showing when it is on, so it takes the word
     * over the mode's own name: 颜色模式 still says 系统 while the screen follows the wallpaper.
     */
    @Test
    fun `the wallpaper palette overrides the colour mode in the summary`() {
        assertEquals("跟随壁纸 · 每行 5 张", appearanceSummary(true, ColorMode.DARK, 5))
        assertEquals("跟随壁纸 · 每行 5 张", appearanceSummary(true, ColorMode.LIGHT, 5))
    }

    /** One line, however much text it carries — the entry is a title-length row, not a paragraph. */
    @Test
    fun `the summary stays a single readable line`() {
        val summary = appearanceSummary(true, ColorMode.SYSTEM, 9)
        assertTrue("summary must not wrap: $summary", '\n' !in summary)
        assertTrue("summary is too long to read at a glance: $summary", summary.length <= 24)
    }
}