package com.moemo.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长按悬浮球时的查询词生成：整句优先，其次分词，最后对较长的中文片段切 2-gram，
 * 这样「今天心情真不错」也能命中标了「心情」的表情。
 */
class RecommendTextTest {

    @Test
    fun `blank input yields no terms`() {
        assertEquals(emptyList<String>(), recommendationTerms(""))
        assertEquals(emptyList<String>(), recommendationTerms("   "))
    }

    @Test
    fun `the whole trimmed input comes first`() {
        val terms = recommendationTerms("开心")
        assertEquals("开心", terms.first())
    }

    @Test
    fun `splits on spaces and punctuation`() {
        listOf("开心 快乐", "开心，快乐", "开心/快乐").forEach { input ->
            val terms = recommendationTerms(input)
            assertTrue("$input missing 开心: $terms", "开心" in terms)
            assertTrue("$input missing 快乐: $terms", "快乐" in terms)
        }
    }

    @Test
    fun `long chinese runs contribute two-character n-grams`() {
        val terms = recommendationTerms("今天心情真不错")
        // 长度 > 3 的中文串切 2-gram：「心情」是其中一个。
        assertTrue("心情 not in $terms", "心情" in terms)
        // 整句仍然是第一个词。
        assertEquals("今天心情真不错", terms.first())
    }

    @Test
    fun `short chinese runs are kept whole`() {
        val terms = recommendationTerms("摆烂")
        assertTrue("摆烂 not in $terms", "摆烂" in terms)
    }

    @Test
    fun `terms are lowercased and deduplicated`() {
        val terms = recommendationTerms("Happy happy")
        assertEquals(terms.size, terms.distinct().size)
        assertTrue("not lowercased: $terms", terms.all { it == it.lowercase() })
        assertEquals("happy happy", terms.first())
    }
}
