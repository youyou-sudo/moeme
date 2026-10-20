package com.moemo.app.media.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class RecDictionaryTest {

    @Test
    fun `reads the character list under PostProcess`() {
        val yaml = """
            Global:
              model_name: PP-OCRv5_mobile_rec
            PostProcess:
              name: CTCLabelDecode
              character_dict:
              - 一
              - 二
              - 三
        """.trimIndent()

        assertEquals(listOf("一", "二", "三", " "), RecDictionary.parse(yaml))
    }

    @Test
    fun `keeps an explicit trailing space rather than duplicating it`() {
        val yaml = """
            PostProcess:
              character_dict:
              - a
              - ' '
        """.trimIndent()

        assertEquals(listOf("a", " "), RecDictionary.parse(yaml))
    }

    @Test
    fun `stops at the end of the list`() {
        val yaml = """
            PostProcess:
              character_dict:
              - a
              - b
            Other:
              keep: true
        """.trimIndent()

        assertEquals(listOf("a", "b", " "), RecDictionary.parse(yaml))
    }
}
