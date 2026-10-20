package com.moemo.app.core

/**
 * Search terms derived from the text the user is currently typing, used to look up matching
 * stickers. Used by the floating ball's long-press recommendation.
 *
 * The whole input is tried first (so a short Chinese phrase matches as one substring), then the
 * space/punctuation separated tokens, then two-character n-grams over each CJK run. The n-grams
 * are what let a longer Chinese sentence ("今天心情真不错") still match a sticker tagged "心情".
 *
 * Order is significant: earlier terms are looked up first, so the most specific match wins.
 */
fun recommendationTerms(input: String): List<String> {
    val normalized = input.trim().lowercase()
    if (normalized.isEmpty()) return emptyList()

    val terms = LinkedHashSet<String>()
    terms += normalized

    val chunks = normalized.split(NON_WORD).filter { it.isNotBlank() }
    chunks.forEach { terms += it }

    chunks.forEach { chunk ->
        CJK_RUN.findAll(chunk).forEach { match ->
            val run = match.value
            if (run.length <= CJK_NGRAM_MAX) {
                terms += run
            } else {
                for (index in 0..run.length - CJK_NGRAM_SIZE) {
                    terms += run.substring(index, index + CJK_NGRAM_SIZE)
                }
            }
        }
    }

    return terms.filter { it.isNotBlank() }
}

private val NON_WORD = Regex("[\\s\\p{P}\\p{S}]+")
private val CJK_RUN = Regex("[\\u3400-\\u4dbf\\u4e00-\\u9fff]+")
private const val CJK_NGRAM_SIZE = 2
private const val CJK_NGRAM_MAX = 3
