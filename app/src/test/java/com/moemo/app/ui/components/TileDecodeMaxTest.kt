package com.moemo.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 一格网格按它实际画多大来解码，而不是一律按海报的 256px。
 *
 * A 9-column tile is ~101px on a 1080px-wide screen while the poster is 256px, so decoding at the
 * poster size costs 6.4x the pixels of what is on screen on every tile that becomes visible — and
 * because the size is inside Coil's memory-cache key, it also decides whether the look-ahead and the
 * tile can share one entry. These tests pin the two things that must not drift: a dense grid decodes
 * small, and neighbouring column counts land on the *same* bucket so changing columns does not
 * re-decode the whole screen.
 */
class TileDecodeMaxTest {

    @Test
    fun `a nine-column tile decodes at the tile's size, not at the 256px poster`() {
        // (1080 - 2*42dp - 8*4dp) / 9 at 2.625 density is ~101px. It rounds to 96, and 256 was the
        // measured cost this exists to remove: 7x the pixels of what is on screen, per tile.
        assertEquals(96, tileDecodeMax(101))
    }

    @Test
    fun `a three-column tile keeps the poster size, because the tile is wider than the poster`() {
        assertEquals(256, tileDecodeMax(325))
    }

    @Test
    fun `nearby widths share one bucket, so a pinch does not re-decode the screen`() {
        // A 96px and a 100px tile are the same cache entry.
        assertEquals(tileDecodeMax(96), tileDecodeMax(100))
    }

    @Test
    fun `the sizes a phone lands on are within eight pixels of the tile`() {
        // The 3..9 column ladder on a 1080px-wide screen at 2.625 density, plus the floating
        // window's 2-column tile. A tile may not be magnified by more than half a quantum, and the
        // poster ceiling is allowed to cap it.
        mapOf(
            325 to 256,
            241 to 240,
            185 to 192,
            157 to 160,
            131 to 128,
            114 to 112,
            101 to 96,
            38 to 32,
        ).forEach { (width, expected) ->
            val decode = tileDecodeMax(width)
            assertEquals("decode for ${width}px tile", expected, decode)
            assertTrue(
                "decode for ${width}px tile is $decode, more than half a quantum short",
                decode >= width - 8 || decode == STICKER_DECODE_MAX,
            )
        }
    }

    @Test
    fun `a collapsed tile still asks for a real bitmap`() {
        assertEquals(16, tileDecodeMax(0))
        assertEquals(16, tileDecodeMax(1))
    }
}
