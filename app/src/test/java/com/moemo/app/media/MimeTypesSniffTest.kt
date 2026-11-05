package com.moemo.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 按文件头认图片。
 *
 * The share path cannot trust metadata alone: "application/octet-stream" is what several chat apps
 * declare for every file, and the name can be generic, so a real photo can arrive with no usable type
 * at all. These are the signatures the app is willing to act on, byte for byte what each format
 * writes, plus the non-images that must be refused.
 */
class MimeTypesSniffTest {

    @Test
    fun `png is recognised`() {
        assertEquals("image/png", MimeTypes.sniffImage(header(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
    }

    @Test
    fun `jpeg is recognised`() {
        assertEquals("image/jpeg", MimeTypes.sniffImage(header(0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10)))
    }

    @Test
    fun `gif is recognised`() {
        assertEquals("image/gif", MimeTypes.sniffImage("GIF89a".toByteArray() + ByteArray(16)))
    }

    @Test
    fun `webp needs both the RIFF container and its WEBP tag`() {
        val webp = "RIFF".toByteArray() + ByteArray(4) + "WEBP".toByteArray() + ByteArray(8)
        assertEquals("image/webp", MimeTypes.sniffImage(webp))
        // A plain RIFF file is a wave or an avi, not a picture.
        val wav = "RIFF".toByteArray() + ByteArray(4) + "WAVE".toByteArray() + ByteArray(8)
        assertNull(MimeTypes.sniffImage(wav))
    }

    @Test
    fun `bmp is recognised`() {
        assertEquals("image/bmp", MimeTypes.sniffImage("BM".toByteArray() + ByteArray(16)))
    }

    @Test
    fun `heif and avif are told apart by their ftyp brand`() {
        assertEquals("image/heic", MimeTypes.sniffImage(ftyp("heic")))
        assertEquals("image/heic", MimeTypes.sniffImage(ftyp("mif1")))
        assertEquals("image/avif", MimeTypes.sniffImage(ftyp("avif")))
        // An mp4 shares the container but is a video, which this app does not import.
        assertNull(MimeTypes.sniffImage(ftyp("isom")))
    }

    @Test
    fun `documents and junk are refused`() {
        assertNull(MimeTypes.sniffImage("%PDF-1.7".toByteArray()))
        assertNull(MimeTypes.sniffImage(byteArrayOf(0x50, 0x4B, 0x03, 0x04)))
        assertNull(MimeTypes.sniffImage("hello world".toByteArray()))
        assertNull(MimeTypes.sniffImage(ByteArray(0)))
    }

    @Test
    fun `a truncated header is not a match`() {
        assertNull(MimeTypes.sniffImage("GIF".toByteArray()))
        assertNull(MimeTypes.sniffImage(header(0x89, 0x50)))
    }

    @Test
    fun `webm is a sticker source even though it is not an image`() {
        // The import gates (folder scan, file picker) ask isStickerSource, because a WebM declares
        // video/webm and isImage alone would filter out every animation the library stores.
        assertTrue(MimeTypes.isStickerSource("video/webm"))
        assertTrue(MimeTypes.isStickerSource("image/png"))
        assertTrue(MimeTypes.isStickerSource("image/gif"))
        assertTrue(MimeTypes.isStickerSource("IMAGE/PNG"))
        // A real video or a document is still not a sticker.
        assertFalse(MimeTypes.isStickerSource("video/mp4"))
        assertFalse(MimeTypes.isStickerSource("application/pdf"))
        assertFalse(MimeTypes.isStickerSource(null))
        // And the distinction that motivated it: isImage says no to the animated container.
        assertFalse(MimeTypes.isImage("video/webm"))
        assertTrue(MimeTypes.isImage("image/png"))
    }

    @Test
    fun `the picker asks for pictures and webm`() {
        // OpenMultipleDocuments matches on these, so an animation can be chosen by hand at all.
        assertEquals(listOf("image/*", "video/webm"), MimeTypes.IMPORT_SOURCES.toList())
    }

    /**
     * The container predicates compare without lowercasing (they run per tile per recomposition),
     * so what has to stay pinned is the part that is behaviour: the case a sender chose never
     * decides whether moemo can read the file.
     */
    @Test
    fun `container predicates ignore the case the sender used`() {
        assertTrue(MimeTypes.isWebm("VIDEO/WEBM"))
        assertTrue(MimeTypes.isWebm("Video/WebM"))
        assertFalse(MimeTypes.isWebm("video/mp4"))
        assertFalse(MimeTypes.isWebm(null))

        assertTrue(MimeTypes.isCanonical("IMAGE/WEBP"))
        assertTrue(MimeTypes.isCanonical("video/webm"))
        assertFalse(MimeTypes.isCanonical("image/png"))
        assertFalse(MimeTypes.isCanonical(null))

        assertTrue(MimeTypes.isSvg("IMAGE/SVG+XML"))
        assertFalse(MimeTypes.isSvg("image/png"))
    }

    /** The same for the extension rule: an unhelpful name must still land on the declared type. */
    @Test
    fun `extFrom falls back to the declared type in any case`() {
        // No extension at all: the declared type decides, whatever case the sender used.
        assertEquals("webm", MimeTypes.extFrom("clip", "VIDEO/WEBM"))
        assertEquals("jpg", MimeTypes.extFrom("clip", "IMAGE/JPEG"))
        assertEquals("heic", MimeTypes.extFrom("clip", "image/heif"))
        assertEquals("png", MimeTypes.extFrom("clip", null))
        // A usable extension still wins over the declared type.
        assertEquals("png", MimeTypes.extFrom("photo.PNG", "video/webm"))
    }

    private fun header(vararg bytes: Int): ByteArray = ByteArray(bytes.size) { bytes[it].toByte() }

    private fun ftyp(brand: String): ByteArray =
        ByteArray(4) + "ftyp".toByteArray() + brand.toByteArray() + ByteArray(8)
}
