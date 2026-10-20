package com.moemo.app.media

import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What an import stores: the file the user picked, unchanged.
 *
 * An import used to canonicalise — stills to WebP, animations to WebM — so that every later
 * consumer could assume one container per kind of sticker. That conversion was the entire cost of an
 * import (719ms for a 512px 50-frame GIF against 28ms to copy it; 4390ms for a 3000x4000 PNG against
 * 99ms), so the library now keeps the user's bytes and converts only when something asks for a
 * specific format: a fill, or the small WebP a tile plays.
 *
 * These tests pin the things that actually protect the user: that the bytes are kept, and that the
 * extension stored is the one the content really has (a file called `clip.bin` that is really a
 * WebM must be stored as `.webm`, or every extension-based reader skips it).
 */
class MediaConverterTest {

    private val everyKind = listOf(
        "image/png", "image/jpeg", "image/bmp", "image/gif", "image/webp", "image/heic",
        "image/avif", "image/svg+xml", MimeTypes.WEBM, "application/pdf", null,
    )

    @Test
    fun `an import never converts, whatever the file is`() {
        // The whole change in one assertion: no source kind and no device capability makes an import
        // re-encode the file it was handed.
        for (kind in everyKind) {
            for (animated in listOf(false, true)) {
                for (webmSupported in listOf(false, true)) {
                    assertEquals(
                        "kind=" + kind + " animated=" + animated + " webm=" + webmSupported,
                        MediaConverter.Target.ORIGINAL,
                        MediaConverter.decide(kind, animated, webmSupported),
                    )
                }
            }
        }
    }

    @Test
    fun `a canonical file keeps the bytes it already had`() {
        // Re-encoding a file that is already in a container every reader understands would cost
        // quality for nothing. This is the case that has to stay byte-identical.
        assertEquals(MediaConverter.Target.ORIGINAL, MediaConverter.decide("image/webp", false, true))
        assertEquals(MediaConverter.Target.ORIGINAL, MediaConverter.decide(MimeTypes.WEBM, true, true))
    }

    @Test
    fun `lossless sources are still known to be lossless`() {
        // A fill asks this to decide whether its WebP may be lossless. It is not an import concern.
        assertTrue(MediaConverter.isLosslessSource("image/png"))
        assertTrue(MediaConverter.isLosslessSource("image/bmp"))
        assertTrue(MediaConverter.isLosslessSource("image/gif"))
        // A JPEG was already lossy; encoding its decoded pixels losslessly keeps no extra detail.
        assertFalse(MediaConverter.isLosslessSource("image/jpeg"))
        assertFalse(MediaConverter.isLosslessSource("image/heic"))
        assertFalse(MediaConverter.isLosslessSource("image/avif"))
        assertFalse(MediaConverter.isLosslessSource(null))
    }

    @Test
    fun `the stored extension follows the content, not the file name`() {
        // A share can arrive named anything at all. The bytes decide what the app reads, so a
        // container that the app knows gets its own extension even when the name says otherwise.
        assertEquals("webm", MediaConverter.passthroughExtension("video/webm", "clip.bin"))
        assertEquals("webp", MediaConverter.passthroughExtension("image/webp", "sticker.png"))
        assertEquals("svg", MediaConverter.passthroughExtension("image/svg+xml", "icon"))
        // Anything else keeps what it already had, because there is no canonical name for it.
        assertEquals("png", MediaConverter.passthroughExtension("image/png", "photo.png"))
        assertEquals("jpg", MediaConverter.passthroughExtension("image/jpeg", "photo.jpeg"))
    }

    @Test
    fun `a source with no container keeps the name it was picked with`() {
        // An unreadable file still imports; it just keeps whatever extension it arrived with.
        assertEquals("pdf", MediaConverter.passthroughExtension(null, "paper.pdf"))
    }

    @Test
    fun `the canonical targets still name the containers a fill produces`() {
        // FillConverter and the exporter still write these; the vocabulary moved, it did not vanish.
        assertEquals("image/webp", MediaConverter.Target.WEBP.mimeType)
        assertEquals("webp", MediaConverter.Target.WEBP.extension)
        assertEquals("video/webm", MediaConverter.Target.WEBM.mimeType)
        assertEquals("webm", MediaConverter.Target.WEBM.extension)
        // ORIGINAL keeps whatever the source has, so it has no fixed pair.
        assertNull(MediaConverter.Target.ORIGINAL.mimeType)
        assertNull(MediaConverter.Target.ORIGINAL.extension)
    }
}
