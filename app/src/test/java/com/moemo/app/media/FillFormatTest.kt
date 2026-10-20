package com.moemo.app.media

import org.junit.Assert.assertEquals
import org.junit.Test

/** The caption button reads the mode's label, and storage resolves names defensively. */
class FillFormatTest {

    @Test
    fun `the webp mode is labelled WEBP-M because it covers two containers`() {
        // The label is what the floating window's caption button shows, so it has to name the pair:
        // a still fills as WebP, an animation as WebM.
        assertEquals("WEBP/M", FillFormat.WEBP.label)
    }

    @Test
    fun `every label is upper case`() {
        // The modes are one list on one button, so a lower-case entry would read as a different kind
        // of thing rather than as the next choice in the same list. The slash is the only character
        // allowed to differ from the enum name.
        for (format in FillFormat.entries) {
            assertEquals(
                "`" + format.name + "` must be shown in capitals",
                format.name,
                format.label.replace("/M", ""),
            )
            assertEquals(
                "the label must already be upper case: " + format.label,
                format.label.uppercase(),
                format.label,
            )
        }
    }

    @Test
    fun `webp-m writes webp for a still and webm for an animation`() {
        val still = FillFormat.WEBP.target(animated = false)
        assertEquals("webp", still.extension)
        assertEquals("image/webp", still.mimeType)

        val animation = FillFormat.WEBP.target(animated = true)
        assertEquals("webm", animation.extension)
        // video/webm, not image/webp: MediaStore files it under Video and the gallery plays it.
        assertEquals("video/webm", animation.mimeType)
    }

    @Test
    fun `every other mode writes one container whether the source moves or not`() {
        for (format in listOf(FillFormat.GIF, FillFormat.PNG, FillFormat.JPEG)) {
            for (animated in listOf(false, true)) {
                val target = format.target(animated)
                assertEquals(format.toString(), format.extension, target.extension)
                assertEquals(format.toString(), format.mimeType, target.mimeType)
            }
        }
    }

    @Test
    fun `each format carries a matching extension and mime type`() {
        assertEquals("gif", FillFormat.GIF.extension)
        assertEquals("image/gif", FillFormat.GIF.mimeType)
        assertEquals("png", FillFormat.PNG.extension)
        assertEquals("image/png", FillFormat.PNG.mimeType)
        assertEquals("jpg", FillFormat.JPEG.extension)
        assertEquals("image/jpeg", FillFormat.JPEG.mimeType)
        assertEquals("webp", FillFormat.WEBP.extension)
        assertEquals("image/webp", FillFormat.WEBP.mimeType)
    }

    @Test
    fun `unknown stored names fall back to the default`() {
        assertEquals(FillFormat.DEFAULT, FillFormat.fromStored(null))
        assertEquals(FillFormat.DEFAULT, FillFormat.fromStored("TIFF"))
        assertEquals(FillFormat.WEBP, FillFormat.fromStored("WEBP"))
    }
}