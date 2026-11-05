package com.moemo.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网格里的 WebM 瓦片为什么播的是「显示副本」，以及这份副本的尺寸规则。
 *
 * A WebM tile has no decode-time scaling: libvpx hands back a bitmap at the source resolution, so a
 * 512x512 sticker costs ~3 MiB of bitmaps per visible tile and a screenful pushes the Graphics
 * footprint into the hundreds of megabytes. The only lever is a smaller file to play, which is why
 * [AnimatedDisplayCopies] exists and why the size rule below is the whole saving: a copy that quietly
 * went out at the source size would cost exactly the memory it was built to save.
 */
class AnimatedDisplayCopiesTest {

    @Test
    fun `a grid tile plays a copy at most 128px on its long side`() {
        // The tile is 128px-ish on any phone; the extra pixels of the earlier 256px copy were never
        // visible, and cost twice the bitmap.
        assertEquals(DisplayCopySize(128, 128), displayCopySize(512, 512))
        assertEquals(DisplayCopySize(128, 128), displayCopySize(1080, 1080))
        val copy = displayCopySize(512, 512)
        assertTrue("long side must be the tile size", maxOf(copy.width, copy.height) <= 128)
    }

    @Test
    fun `the aspect ratio is kept so the picture is not stretched`() {
        // A 4:3 animation that came out 128x128 would be squashed inside a tile that crops it.
        assertEquals(DisplayCopySize(128, 96), displayCopySize(512, 384))
        assertEquals(DisplayCopySize(96, 128), displayCopySize(384, 512))
        // An extremely wide one keeps a pixel of height rather than collapsing to nothing.
        assertEquals(DisplayCopySize(128, 1), displayCopySize(4000, 1))
    }

    @Test
    fun `a sticker already smaller than the tile is not scaled up`() {
        // Upscaling would spend bytes and frames to invent pixels the tile cannot show.
        assertEquals(DisplayCopySize(100, 80), displayCopySize(100, 80))
        assertEquals(DisplayCopySize(128, 128), displayCopySize(128, 128))
    }

    @Test
    fun `no size ever exceeds the tile or loses a side`() {
        val sizes = listOf(1 to 1, 2 to 300, 300 to 2, 127 to 129, 129 to 127, 640 to 480, 9 to 16)
        sizes.forEach { (width, height) ->
            val copy = displayCopySize(width, height)
            assertTrue("$width x $height gave $copy", copy.width >= 1 && copy.height >= 1)
            assertTrue("$width x $height gave $copy", maxOf(copy.width, copy.height) <= AnimatedDisplayCopies.MAX_SIDE)
        }
    }

    @Test
    fun `a degenerate source still yields a drawable size`() {
        // Metadata is not trusted: a row with no dimensions must not make the encoder build a 0px copy.
        assertEquals(DisplayCopySize(1, 1), displayCopySize(0, 512))
        assertEquals(DisplayCopySize(1, 1), displayCopySize(512, 0))
        assertEquals(DisplayCopySize(1, 1), displayCopySize(-8, -8))
    }

    @Test
    fun `a copy is only built where an animated webp can be shown`() {
        // coil-gif's animated decoder is ImageDecoder (API 28+). Below that it decodes with Movie,
        // which cannot read an animated WebP: the tile would sit frozen on one frame, which is a worse
        // regression than the memory the copy saves. Those devices keep playing the stored file.
        assertFalse(canPlayDisplayCopies(24))
        assertFalse(canPlayDisplayCopies(27))
        assertTrue(canPlayDisplayCopies(28))
        assertTrue(canPlayDisplayCopies(34))
    }

    @Test
    fun `the copy of a sticker is derived from its id, so deleting one takes it along`() {
        // Nothing records the copy on the row: it is found from a key that still carries the id, and a
        // sticker deleted without its copy would leave a file nothing can name behind.
        val id = "0b6f1e2a-1c3d-4e5f-8a9b-0c1d2e3f4a5b"
        assertEquals(
            "stickers/display/$id.webp",
            ImageStore.displayCopyKeyFor("stickers/thumb/$id.webp", "stickers/$id.webm"),
        )
        // The same string ImageStore.displayCopyKey builds, which is what the tile probes for.
        assertEquals(
            "${ImageStore.DISPLAY_DIR}/$id.webp",
            ImageStore.displayCopyKeyFor("stickers/thumb/$id.webp", "stickers/$id.webm"),
        )
    }

    @Test
    fun `the poster key decides the id when there is no storage key`() {
        // The poster's extension is fixed at .webp, so its name without the extension is always the id
        // — unlike a storage key, which could in principle arrive with no extension at all.
        assertEquals(
            "stickers/display/id-7.webp",
            ImageStore.displayCopyKeyFor("stickers/thumb/id-7.webp", null),
        )
        assertEquals(
            "stickers/display/id-7.webp",
            ImageStore.displayCopyKeyFor(null, "stickers/id-7.webm"),
        )
    }

    @Test
    fun `a row whose keys carry no file name has no copy to delete`() {
        assertNull(ImageStore.displayCopyKeyFor(null, null))
        assertNull(ImageStore.displayCopyKeyFor("", ""))
        assertNull(ImageStore.displayCopyKeyFor("stickers/thumb/", "stickers/"))
    }

    @Test
    fun `a storage key with no extension still yields the copy of its id`() {
        // Deleting a sticker has to take its copy along whatever shape the row's key has; an id with
        // no extension is still the id, not a reason to leave the file behind.
        assertEquals("stickers/display/id-7.webp", ImageStore.displayCopyKeyFor(null, "stickers/id-7"))
        assertEquals("stickers/display/id-7.webp", ImageStore.displayCopyKeyFor(null, "stickers/sub/id-7"))
    }
}

// I have nothing but my burger and I want nothing more
