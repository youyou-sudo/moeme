package com.moemo.app.data.repo

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The custom-seed list 主题色彩's add tile writes, read back through the same parser.
 *
 * This is one comma-separated string in a preferences file, and the files it lands in get restored
 * from backups, written by older builds and occasionally edited by hand. Every one of those is a
 * reason for a colour picker to become unreachable, so the parser is lenient by design and these
 * tests pin that leniency down.
 */
class CustomSeedParsingTest {

    @Test
    fun `an absent key is an empty list, not a failure`() {
        assertEquals(emptyList<Long>(), null.toSeeds())
        assertEquals(emptyList<Long>(), "".toSeeds())
    }

    @Test
    fun `seeds round trip in order`() {
        assertEquals(listOf(1L, 2L, 3L), "1,2,3".toSeeds())
    }

    /** Whitespace around an entry is a formatting accident, not a different colour. */
    @Test
    fun `surrounding spaces are ignored`() {
        assertEquals(listOf(10L, 20L), " 10 , 20 ".toSeeds())
    }

    /**
     * One corrupt entry drops out and the rest survive. Throwing here would take the whole settings
     * screen down over a single stray character in a preferences file.
     */
    @Test
    fun `a corrupt entry is dropped and the rest are kept`() {
        assertEquals(listOf(10L, 30L), "10,oops,30".toSeeds())
    }

    @Test
    fun `duplicates collapse`() {
        assertEquals(listOf(7L), "7,7,7".toSeeds())
    }

    /** Values outside the ARGB range are not colours and are dropped rather than rendered. */
    @Test
    fun `values that are not colours are dropped`() {
        assertEquals(listOf(5L), "0,-1,5,4294967296".toSeeds())
    }

    @Test
    fun `the list never grows past the cap`() {
        val many = (1..40).joinToString(",")
        assertEquals(ThemeSettings.MAX_CUSTOM_SEEDS, many.toSeeds().size)
    }
}